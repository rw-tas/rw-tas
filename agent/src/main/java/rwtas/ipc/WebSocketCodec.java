package rwtas.ipc;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Dependency-free Java 8 RFC 6455 WebSocket handshake and frame codec for the
 * embedded localhost TAS companion bridge.
 */
public final class WebSocketCodec {

    private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    public static final int MAX_FRAME_BYTES = 4 * 1024 * 1024; // 4 MiB safety cap

    public static final int OPCODE_CONT = 0x0;
    public static final int OPCODE_TEXT = 0x1;
    public static final int OPCODE_BINARY = 0x2;
    public static final int OPCODE_CLOSE = 0x8;
    public static final int OPCODE_PING = 0x9;
    public static final int OPCODE_PONG = 0xA;

    private WebSocketCodec() {
    }

    public static final class Frame {
        public final boolean fin;
        public final int opcode;
        public final byte[] payload;

        public Frame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload != null ? payload : new byte[0];
        }

        public String payloadAsUtf8() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    /** Computes RFC 6455 {@code Sec-WebSocket-Accept} from a client {@code Sec-WebSocket-Key}. */
    public static String computeAcceptKey(String clientKey) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] digest = sha1.digest((clientKey.trim() + WS_GUID).getBytes(StandardCharsets.ISO_8859_1));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 unavailable", e);
        }
    }

    /**
     * Performs the server-side RFC 6455 HTTP Upgrade handshake on {@code in}/{@code out}.
     * Rejects non-loopback browser {@code Origin} headers to prevent cross-site WebSocket hijacking.
     */
    public static boolean performServerHandshake(InputStream in, OutputStream out) throws IOException {
        String requestLine = readHttpLine(in);
        if (requestLine == null || !requestLine.startsWith("GET ")) {
            sendHttpError(out, "400 Bad Request");
            return false;
        }
        Map<String, String> headers = new LinkedHashMap<String, String>();
        int headerCount = 0;
        while (true) {
            String line = readHttpLine(in);
            if (line == null || line.isEmpty()) {
                break;
            }
            if (++headerCount > 64) {
                sendHttpError(out, "431 Request Header Fields Too Large");
                return false;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                headers.put(name, value);
            }
        }

        String upgrade = headers.get("upgrade");
        String wsKey = headers.get("sec-websocket-key");
        if (upgrade == null || !"websocket".equalsIgnoreCase(upgrade) || wsKey == null || wsKey.isEmpty()) {
            sendHttpError(out, "400 Bad Request");
            return false;
        }

        String origin = headers.get("origin");
        if (!isAllowedLocalOrigin(origin)) {
            sendHttpError(out, "403 Forbidden");
            return false;
        }

        String accept = computeAcceptKey(wsKey);
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        return true;
    }

    /**
     * Validates an HTTP {@code Origin} header against strict loopback-only browser origins.
     *
     * <p>Java {@code null} (absent {@code Origin} header, typical for native/Python clients) is
     * allowed. Literal {@code "null"} (sandboxed iframes / {@code file://} pages), non-HTTP(S)
     * schemes, userinfo ({@code @}), paths/queries/fragments, invalid ports, and suffix-spoofed
     * hosts (e.g. {@code http://localhost.evil.com}) are strictly rejected.</p>
     */
    public static boolean isAllowedLocalOrigin(String origin) {
        if (origin == null) {
            return true;
        }
        String trimmed = origin.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return false;
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            return false;
        }
        if (uri.isOpaque()) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            return false;
        }
        if (uri.getRawUserInfo() != null || uri.getUserInfo() != null) {
            return false;
        }
        String rawPath = uri.getRawPath();
        if ((rawPath != null && !rawPath.isEmpty())
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            return false;
        }
        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority == null || rawAuthority.indexOf('@') >= 0) {
            return false;
        }
        return isAllowedHostAndPort(uri.getHost(), uri.getPort(), rawAuthority);
    }

    private static boolean isAllowedHostAndPort(String host, int port, String rawAuthority) {
        if (host == null) {
            return false;
        }
        String hostLower = host.toLowerCase(Locale.ROOT);
        boolean allowedHost = "127.0.0.1".equals(hostLower)
                || "localhost".equals(hostLower)
                || "[::1]".equals(hostLower)
                || "::1".equals(hostLower);
        if (!allowedHost) {
            return false;
        }
        if (port == -1) {
            return rawAuthority.equalsIgnoreCase(host);
        }
        if (port < 1 || port > 65535) {
            return false;
        }
        return rawAuthority.equalsIgnoreCase(host + ":" + port);
    }

    private static void sendHttpError(OutputStream out, String status) throws IOException {
        String resp = "HTTP/1.1 " + status + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private static String readHttpLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b == -1) {
                return buf.size() == 0 ? null : new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
            }
            if (b == '\n') {
                byte[] arr = buf.toByteArray();
                int len = arr.length;
                if (len > 0 && prev == '\r') {
                    len--;
                }
                return new String(arr, 0, len, StandardCharsets.ISO_8859_1);
            }
            if (buf.size() >= 8192) {
                throw new IOException("HTTP header line too long");
            }
            buf.write(b);
            prev = b;
        }
    }

    /** Reads a single RFC 6455 frame from {@code in}, returning {@code null} on clean EOF. */
    public static Frame readFrame(InputStream in) throws IOException {
        int b0 = in.read();
        if (b0 == -1) {
            return null;
        }
        int b1 = readByteOrEof(in);
        boolean fin = (b0 & 0x80) != 0;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long payloadLen = b1 & 0x7F;

        if (payloadLen == 126) {
            int hi = readByteOrEof(in);
            int lo = readByteOrEof(in);
            payloadLen = ((hi & 0xFF) << 8) | (lo & 0xFF);
        } else if (payloadLen == 127) {
            payloadLen = 0L;
            for (int i = 0; i < 8; i++) {
                payloadLen = (payloadLen << 8) | (readByteOrEof(in) & 0xFFL);
            }
        }

        if (payloadLen < 0L || payloadLen > MAX_FRAME_BYTES) {
            throw new IOException("WebSocket frame exceeds max size: " + payloadLen);
        }

        byte[] maskKey = null;
        if (masked) {
            maskKey = new byte[4];
            readFully(in, maskKey, 0, 4);
        }

        byte[] payload = new byte[(int) payloadLen];
        if (payload.length > 0) {
            readFully(in, payload, 0, payload.length);
            if (masked) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] = (byte) (payload[i] ^ maskKey[i & 3]);
                }
            }
        }
        return new Frame(fin, opcode, payload);
    }

    /** Writes an unmasked server-to-client RFC 6455 frame. */
    public static void writeServerFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
        byte[] data = payload != null ? payload : new byte[0];
        int len = data.length;
        ByteArrayOutputStream header = new ByteArrayOutputStream(10);
        header.write(0x80 | (opcode & 0x0F));
        if (len <= 125) {
            header.write(len);
        } else if (len <= 65535) {
            header.write(126);
            header.write((len >>> 8) & 0xFF);
            header.write(len & 0xFF);
        } else {
            header.write(127);
            long l = len & 0xFFFFFFFFL;
            for (int shift = 56; shift >= 0; shift -= 8) {
                header.write((int) ((l >>> shift) & 0xFFL));
            }
        }
        out.write(header.toByteArray());
        if (len > 0) {
            out.write(data);
        }
        out.flush();
    }

    public static void writeServerText(OutputStream out, String text) throws IOException {
        writeServerFrame(out, OPCODE_TEXT, text.getBytes(StandardCharsets.UTF_8));
    }

    public static void writeServerClose(OutputStream out, int statusCode) throws IOException {
        byte[] body = new byte[]{(byte) ((statusCode >>> 8) & 0xFF), (byte) (statusCode & 0xFF)};
        writeServerFrame(out, OPCODE_CLOSE, body);
    }

    public static InputStream wrapBuffered(InputStream raw) {
        return raw instanceof BufferedInputStream ? raw : new BufferedInputStream(raw, 8192);
    }

    private static int readByteOrEof(InputStream in) throws IOException {
        int b = in.read();
        if (b == -1) {
            throw new EOFException("Unexpected EOF in WebSocket frame");
        }
        return b;
    }

    private static void readFully(InputStream in, byte[] dst, int off, int len) throws IOException {
        int read = 0;
        while (read < len) {
            int n = in.read(dst, off + read, len - read);
            if (n == -1) {
                throw new EOFException("Unexpected EOF while reading WebSocket payload");
            }
            read += n;
        }
    }
}
