package com.cobblegames.clans.chat;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.sync.Resp;
import com.cobblegames.clans.util.SingleThread;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Raw-RESP chat transport, same recipe as {@code sync/RespRedisNotifier}: subscriber thread {@code RiskersClans-ChatRedis} (backoff 1..30 s) on
 * {@code <channel>:chat}, publisher/command thread {@code RiskersClans-ChatRedis-Pub} (PUBLISH, SET/GET/DEL of the toggle key
 * {@code <channel>:chat:toggle:<uuid>}). The server thread only enqueues.
 */
public final class RespChatBus implements ChatBus {
    private static final int MAX_QUEUED = 256;
    private static final long STALE_MS = 10_000L;

    private volatile boolean running;
    private volatile boolean connected;
    private volatile Socket subSocket;
    private Thread subThread;
    private volatile SingleThread pub;
    private ClansConfig cfg;
    private String chan = "";
    private Socket pubSocket;                       // publisher thread only
    private InputStream pubIn;
    private OutputStream pubOut;
    private final AtomicInteger queued = new AtomicInteger();
    private final java.util.Set<UUID> pendingDel = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile long pendingBackoffUntil;

    @Override public boolean enabled() { return true; }
    @Override public boolean connected() { return connected; }

    @Override
    public synchronized void start(ClansConfig config, Consumer<ClanChatMessage> onMessage) {
        if (running) return;
        this.cfg = config;
        this.chan = config.redis.channel + ":chat";
        this.running = true;
        this.pub = new SingleThread("RiskersClans-ChatRedis-Pub");
        this.subThread = new Thread(() -> subscribeLoop(onMessage), "RiskersClans-ChatRedis");
        this.subThread.setDaemon(true);
        this.subThread.start();
    }

    @Override
    public void publish(ClanChatMessage m, Runnable onFail) {
        SingleThread p = pub;
        if (!running || p == null || queued.get() >= MAX_QUEUED) { onFail.run(); return; }
        queued.incrementAndGet();
        String payload = m.toJson();
        long enq = System.currentTimeMillis();
        p.run(() -> {
            try {
                // a backed-up queue (Redis blackholed: 3 s per op) must not deliver minutes-old chat: drop it and tell the sender
                if (System.currentTimeMillis() - enq > STALE_MS) { onFail.run(); return; }
                flushPendingDel();
                exec("PUBLISH", chan, payload);
            } catch (IOException e) {
                ClansMod.LOGGER.debug("[RiskersClans] chat redis publish fallo: {}", e.toString());
                onFail.run();
            } finally {
                queued.decrementAndGet();
            }
        });
    }

    @Override
    public void saveToggle(UUID player, long clanId, boolean on, long ttlSeconds) {
        SingleThread p = pub;
        if (!running || p == null) return;
        if (on) pendingDel.remove(player);          // a newer ON supersedes an unsent DEL
        else pendingDel.add(player);                // an OFF is remembered until Redis confirmed it: never dropped
        if (queued.get() >= MAX_QUEUED) return;     // the pending set is flushed by the next task
        queued.incrementAndGet();
        p.run(() -> {
            try {
                if (on) exec("SET", key(player), String.valueOf(clanId), "EX", String.valueOf(Math.max(1L, ttlSeconds)));
                else flushPendingDel();
            } catch (IOException e) {
                ClansMod.LOGGER.debug("[RiskersClans] chat redis toggle fallo: {}", e.toString());
            } finally {
                queued.decrementAndGet();
            }
        });
    }

    /** Publisher thread. Sends the unconfirmed DELs; on a failure keeps them and backs off briefly so a dead Redis does not double every op. */
    private void flushPendingDel() {
        if (pendingDel.isEmpty() || System.currentTimeMillis() < pendingBackoffUntil) return;
        for (UUID u : List.copyOf(pendingDel)) {
            try {
                exec("DEL", key(u));
                pendingDel.remove(u);
            } catch (IOException e) {
                pendingBackoffUntil = System.currentTimeMillis() + 2_000L;
                return;
            }
        }
    }

    @Override
    public void loadToggle(UUID player, Consumer<Long> cb) {
        SingleThread p = pub;
        if (!running || p == null || queued.get() >= MAX_QUEUED) { cb.accept(null); return; }
        queued.incrementAndGet();
        p.run(() -> {
            Long clan = null;
            try {
                flushPendingDel();
                Object v = exec("GET", key(player));
                if (v != null) {
                    try { clan = Long.parseLong(String.valueOf(v).trim()); } catch (NumberFormatException ignored) { }
                }
            } catch (IOException e) {
                ClansMod.LOGGER.debug("[RiskersClans] chat redis lectura de toggle fallo: {}", e.toString());
            } finally {
                queued.decrementAndGet();
            }
            cb.accept(clan);
        });
    }

    private String key(UUID u) { return chan + ":toggle:" + u; }

    @Override
    public synchronized void close() {
        running = false;
        connected = false;
        Socket s = subSocket;
        if (s != null) { try { s.close(); } catch (IOException ignored) { } }
        if (subThread != null) subThread.interrupt();
        if (pub != null) pub.run(this::closePub);
        pub = null;
        subThread = null;
    }

    // ---- subscriber thread ----------------------------------------------------------------------------------------

    private void subscribeLoop(Consumer<ClanChatMessage> cb) {
        long backoff = 1_000L;
        boolean warned = false;
        while (running) {
            try (Socket s = open()) {
                subSocket = s;
                OutputStream out = s.getOutputStream();
                InputStream in = new BufferedInputStream(s.getInputStream(), 4096);
                auth(out, in, false);
                out.write(Resp.encode("SUBSCRIBE", chan));
                out.flush();
                Resp.read(in);
                backoff = 1_000L;
                warned = false;
                connected = true;
                ClansMod.LOGGER.info("[RiskersClans] chat de clan suscrito a {}", chan);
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
                    ClansMod.LOGGER.warn("[RiskersClans] chat de clan: redis no disponible (solo este servidor): {}", e.toString());
                    warned = true;
                }
            } finally {
                connected = false;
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

    private void handle(Object reply, Consumer<ClanChatMessage> cb) {
        if (!(reply instanceof List<?> l) || l.size() < 3 || !"message".equals(l.get(0))) return;
        ClanChatMessage m = ClanChatMessage.parse(String.valueOf(l.get(2)));
        if (m != null) {
            try { cb.accept(m); } catch (RuntimeException e) { ClansMod.LOGGER.debug("[RiskersClans] chat remoto: {}", e.toString()); }
        }
    }

    // ---- publisher / command thread -------------------------------------------------------------------------------

    private Object exec(String... args) throws IOException {
        try {
            if (pubSocket == null) {
                pubSocket = open();
                pubSocket.setSoTimeout(3_000);
                pubOut = pubSocket.getOutputStream();
                pubIn = new BufferedInputStream(pubSocket.getInputStream(), 1024);
                auth(pubOut, pubIn, true);
            }
            pubOut.write(Resp.encode(args));
            pubOut.flush();
            return Resp.read(pubIn);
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

    /** AUTH, and SELECT redis.database for the command connection (keys live in a database; pub/sub channels are global). */
    private void auth(OutputStream out, InputStream in, boolean select) throws IOException {
        String pw = cfg.redis.password;
        if (pw != null && !pw.isEmpty()) {
            out.write(Resp.encode("AUTH", pw));
            out.flush();
            Resp.read(in);
        }
        if (select) {
            out.write(Resp.encode("SELECT", String.valueOf(cfg.redis.database)));
            out.flush();
            Resp.read(in);
        }
    }
}
