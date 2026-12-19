package com.cobblegames.clans.sync;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.util.SingleThread;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;

/**
 * v3 change hints over Redis pub/sub (design 3.3). Hints only: the DB poll stays the source of truth, so Redis down = poll only.
 * <ul>
 *   <li>Own thread {@code RiskersClans-Redis} runs the subscriber with exponential backoff (1 s .. 30 s) and, after EVERY (re)subscribe,
 *       calls the callback with clanId 0 meaning "re-sync now" (avoids the dead-subscriber failure seen with Carbon on 10-17).</li>
 *   <li>Publishing is queued on a second thread {@code RiskersClans-Redis-Pub}; {@link #publish} never blocks and drops hints when the
 *       queue is backed up.</li>
 *   <li>Payload {@code node|clanId|version}; messages from this node's own id are ignored. Nothing sensitive is ever sent.</li>
 * </ul>
 * The configured redis.database is not used: pub/sub channels are global to a Redis server, only the channel name matters.
 */
public final class RespRedisNotifier implements RedisNotifier {
    private static final int MAX_QUEUED = 256;

    private volatile boolean running;
    private volatile Socket subSocket;
    private Thread subThread;
    private volatile SingleThread pub;
    private ClansConfig cfg;
    private String nodeId = "";
    private Socket pubSocket;                       // publisher thread only
    private InputStream pubIn;                      // publisher thread only
    private OutputStream pubOut;                    // publisher thread only
    private final AtomicInteger queued = new AtomicInteger();

    @Override
    public synchronized void start(ClansConfig config, LongConsumer onClanChanged) {
        if (running) return;
        this.cfg = config;
        this.nodeId = config.nodeId;
        this.running = true;
        this.pub = new SingleThread("RiskersClans-Redis-Pub");
        this.subThread = new Thread(() -> subscribeLoop(onClanChanged), "RiskersClans-Redis");
        this.subThread.setDaemon(true);
        this.subThread.start();
    }

    @Override
    public void publish(long clanId, long version) {
        SingleThread p = pub;
        if (!running || p == null) return;
        if (queued.get() >= MAX_QUEUED) return;
        queued.incrementAndGet();
        String payload = nodeId + "|" + clanId + "|" + version;
        p.run(() -> {
            try {
                sendPublish(payload);
            } catch (IOException e) {
                ClansMod.LOGGER.debug("[RiskersClans] redis publish fallo (solo era un aviso): {}", e.toString());
            } finally {
                queued.decrementAndGet();
            }
        });
    }

    @Override
    public synchronized void close() {
        running = false;
        Socket s = subSocket;
        if (s != null) { try { s.close(); } catch (IOException ignored) { } }
        if (subThread != null) subThread.interrupt();
        // SingleThread.close() would wait up to 3 s for the queue to drain; this runs at shutdown on a thread that must not wait on I/O,
        // so only the socket is closed (queued behind pending publishes) and the daemon thread is left to die with the JVM.
        if (pub != null) pub.run(this::closePub);
        pub = null;
        subThread = null;
    }

    // ---- subscriber thread ---------------------------------------------------------------------------------------------------

    private void subscribeLoop(LongConsumer cb) {
        long backoff = 1_000L;
        boolean warned = false;
        while (running) {
            try (Socket s = open()) {
                subSocket = s;
                OutputStream out = s.getOutputStream();
                InputStream in = new BufferedInputStream(s.getInputStream(), 4096);
                auth(out, in);
                out.write(Resp.encode("SUBSCRIBE", cfg.redis.channel));
                out.flush();
                Resp.read(in);                                  // ["subscribe", channel, 1]
                backoff = 1_000L;
                warned = false;
                ClansMod.LOGGER.info("[RiskersClans] redis suscrito a {}", cfg.redis.channel);
                cb.accept(0L);                                  // re-sync after every (re)connect
                s.setSoTimeout(30_000);
                while (running) {
                    Object o;
                    try {
                        o = Resp.read(in);
                    } catch (SocketTimeoutException idle) {
                        out.write(Resp.encode("PING"));
                        out.flush();
                        continue;
                    }
                    handle(o, cb);
                }
            } catch (IOException | RuntimeException e) {
                if (running && !warned) {
                    ClansMod.LOGGER.warn("[RiskersClans] redis no disponible (solo poll): {}", e.toString());
                    warned = true;
                }
            } finally {
                subSocket = null;
            }
            if (!running) break;
            try {
                Thread.sleep(backoff);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
            backoff = Math.min(backoff * 2, 30_000L);
        }
    }

    private void handle(Object reply, LongConsumer cb) {
        if (!(reply instanceof List<?> l) || l.size() < 3 || !"message".equals(l.get(0))) return;
        long id = parseClanId(String.valueOf(l.get(2)), nodeId);
        if (id >= 0) cb.accept(id);
    }

    /** @return the clan id from {@code node|clanId|version}, or -1 when the message is malformed or came from {@code ownNode}. */
    static long parseClanId(String payload, String ownNode) {
        String[] p = payload.split("\\|");
        if (p.length < 3) return -1L;
        if (p[0].equals(ownNode)) return -1L;
        try { return Long.parseLong(p[1]); } catch (NumberFormatException e) { return -1L; }
    }

    // ---- publisher thread ----------------------------------------------------------------------------------------------------

    private void sendPublish(String payload) throws IOException {
        try {
            if (pubSocket == null) {
                pubSocket = open();
                pubSocket.setSoTimeout(3_000);
                pubOut = pubSocket.getOutputStream();
                pubIn = new BufferedInputStream(pubSocket.getInputStream(), 1024);
                auth(pubOut, pubIn);
            }
            pubOut.write(Resp.encode("PUBLISH", cfg.redis.channel, payload));
            pubOut.flush();
            Resp.read(pubIn);
        } catch (IOException e) {
            closePub();
            throw e;
        }
    }

    private void closePub() {
        if (pubSocket != null) { try { pubSocket.close(); } catch (IOException ignored) { } }
        pubSocket = null;
        pubIn = null;
        pubOut = null;
    }

    // ---- shared --------------------------------------------------------------------------------------------------------------

    private Socket open() throws IOException {
        Socket s = new Socket();
        s.setTcpNoDelay(true);
        s.setKeepAlive(true);
        try {
            s.connect(new InetSocketAddress(cfg.redis.host, cfg.redis.port), 3_000);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
        return s;
    }

    private void auth(OutputStream out, InputStream in) throws IOException {
        String pw = cfg.redis.password;
        if (pw == null || pw.isEmpty()) return;
        out.write(Resp.encode("AUTH", pw));
        out.flush();
        Resp.read(in);
    }
}
