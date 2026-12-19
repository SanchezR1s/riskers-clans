package com.cobblegames.clans.sync;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal RESP2 codec: just enough for AUTH / SELECT / PUBLISH / SUBSCRIBE / PING, so the mod needs no Redis client library.
 * Replies decode to String (simple and bulk strings), Long (integers), List&lt;Object&gt; (arrays) or null (nil). Pure.
 */
public final class Resp {
    private Resp() {}

    /** Error reply (-ERR ...). */
    public static final class RedisError extends IOException {
        public RedisError(String m) { super(m); }
    }

    public static byte[] encode(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64);
        writeAscii(out, "*" + args.length + "\r\n");
        for (String a : args) {
            byte[] b = a.getBytes(StandardCharsets.UTF_8);
            writeAscii(out, "$" + b.length + "\r\n");
            out.write(b, 0, b.length);
            writeAscii(out, "\r\n");
        }
        return out.toByteArray();
    }

    public static Object read(InputStream in) throws IOException {
        int type = in.read();
        if (type < 0) throw new IOException("conexion cerrada");
        switch (type) {
            case '+': return line(in);
            case '-': throw new RedisError(line(in));
            case ':': return Long.parseLong(line(in));
            case '$': {
                int len = Integer.parseInt(line(in));
                if (len < 0) return null;
                byte[] b = in.readNBytes(len);
                if (b.length != len) throw new IOException("respuesta truncada");
                in.readNBytes(2);       // CRLF
                return new String(b, StandardCharsets.UTF_8);
            }
            case '*': {
                int n = Integer.parseInt(line(in));
                if (n < 0) return null;
                List<Object> items = new ArrayList<>(n);
                for (int i = 0; i < n; i++) items.add(read(in));
                return items;
            }
            default:
                throw new IOException("tipo RESP desconocido: " + (char) type);
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(16);
        while (true) {
            int c = in.read();
            if (c < 0) throw new IOException("conexion cerrada");
            if (c == '\r') {
                int n = in.read();
                if (n != '\n') throw new IOException("CRLF esperado");
                return sb.toString();
            }
            sb.append((char) c);
            if (sb.length() > 1_000_000) throw new IOException("linea demasiado larga");
        }
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        out.write(b, 0, b.length);
    }
}
