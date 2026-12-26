package app.cleartube;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

final class ShareServer implements Closeable {
    private static final String PAGE = """
            <!doctype html><html lang=en><meta charset=utf-8>
            <meta name=viewport content="width=device-width,initial-scale=1">
            <title>ClearTube</title><style>
            body{background:#101513;color:#e4ede7;font:18px system-ui;margin:10vh auto;padding:24px;max-width:440px}
            h1{color:#a7e8cb}input,button{display:block;box-sizing:border-box;width:100%;border:0;
            border-radius:10px;font:inherit;padding:16px;margin:14px 0;background:#26352e;color:white}
            button{background:#a7e8cb;font-weight:bold;color:#101513}</style><h1>cleartube</h1>
            """;
    private static final String FORM = """
            <form method=post><label>YouTube link
            <input name=url inputmode=url autocomplete=off autocapitalize=none spellcheck=false
            placeholder="Paste a YouTube link" maxlength=2048 required></label>
            <button>Play on TV</button></form>
            """;
    private final ServerSocket listener;
    private final String path;
    private final LongSupplier clock;
    private final int idleMillis;
    private volatile Socket client;
    private long expires;
    private String accepted;

    ShareServer(InetAddress address, LongSupplier clock, int idleMillis) throws IOException {
        this.clock = clock;
        this.idleMillis = idleMillis;
        SecureRandom random = new SecureRandom();
        String alphabet = "23456789abcdefghjkmnpqrstuvwxyz";
        StringBuilder token = new StringBuilder("/");
        for (int i = 0; i < 20; i++) token.append(alphabet.charAt(random.nextInt(alphabet.length())));
        path = token.toString();
        listener = new ServerSocket(0, 8, address);
    }

    String url() {
        return "http://" + listener.getInetAddress().getHostAddress() + ":" + listener.getLocalPort() + path;
    }

    // Serial dispatch makes the first valid submission consume the entire session.
    String serve(Consumer<String> status) throws IOException {
        expires = clock.getAsLong() + idleMillis;
        try {
            while (!listener.isClosed() && accepted == null && clock.getAsLong() < expires) {
                listener.setSoTimeout((int) Math.max(1, expires - clock.getAsLong()));
                try {
                    client = listener.accept();
                } catch (SocketTimeoutException timeout) { continue; }
                try (Socket socket = client) {
                    if (listener.isClosed()) break;
                    handle(socket, status);
                } catch (IOException ignored) {
                    // Browsers may abandon speculative connections or disconnect before the reply.
                } catch (IllegalArgumentException malformed) {
                    status.accept("Unreadable request. Reopen the HTTP link in your browser.");
                } finally { client = null; }
            }
            return accepted;
        } finally { close(); }
    }

    private void handle(Socket socket, Consumer<String> status) throws IOException {
        socket.setSoTimeout((int) Math.max(1, Math.min(2000, expires - clock.getAsLong())));
        long deadline = Math.min(expires, clock.getAsLong() + 5000);
        InputStream in = new BufferedInputStream(socket.getInputStream());
        StringBuilder header = new StringBuilder();
        while (header.length() < 8192) {
            int c = in.read();
            if (c < 0 || clock.getAsLong() >= deadline) return;
            if (header.length() == 0 && c == 0x16) {
                // TLS ClientHello from a browser trying an automatic HTTPS upgrade.
                status.accept("HTTPS attempted. Open the exact http:// address on your phone.");
                return;
            }
            header.append((char) c);
            if (c == '\n' && header.indexOf("\r\n\r\n", header.length() - 4) >= 0) break;
        }
        String[] lines = header.toString().split("\r\n");
        if (header.length() >= 8192 || lines.length == 0) return;
        String[] request = lines[0].split(" ");
        if (request.length != 3 || !request[1].equals(path)) {
            if (request.length == 3 && request[1].equals("/"))
                status.accept("Phone reached TV. Include the full path after the port.");
            reply(socket, "404 Not Found", "Scan the current QR code or enter the full address shown on TV.");
            return;
        }
        if (request[0].equals("GET")) {
            expires = clock.getAsLong() + idleMillis;
            reply(socket, "200 OK", FORM);
            status.accept("Link opened. Paste a YouTube link on your phone.");
            return;
        }
        int length = -1;
        boolean form = false;
        for (String line : lines) {
            String key = line.toLowerCase(Locale.ROOT);
            if (key.startsWith("content-length:")) {
                if (length != -1) return;
                length = Integer.parseInt(key.substring(15).trim());
            }
            if (key.startsWith("transfer-encoding:")) return;
            if (key.startsWith("content-type:")) form = key.substring(13).trim().startsWith("application/x-www-form-urlencoded");
        }
        if (!request[0].equals("POST") || !form || length < 1 || length > 8192) {
            reply(socket, "400 Bad Request", "Reopen the link and submit a shorter URL.");
            return;
        }
        byte[] body = new byte[length];
        for (int pos = 0; pos < length;) {
            int n = in.read(body, pos, length - pos);
            if (n < 0 || clock.getAsLong() >= deadline) return;
            pos += n;
        }
        String data = new String(body, StandardCharsets.US_ASCII);
        expires = clock.getAsLong() + idleMillis;
        if (data.startsWith("url=") && !data.contains("&")) {
            try { accepted = videoId(URLDecoder.decode(data.substring(4), "UTF-8")); }
            catch (IllegalArgumentException ignored) { /* malformed percent escape */ }
        }
        if (accepted == null) {
            status.accept("Invalid video link. Try again on your phone.");
            reply(socket, "400 Bad Request", "<p>Paste a YouTube video, Shorts or live link.</p>" + FORM);
        } else {
            reply(socket, "200 OK", "Sent to your TV. You can close this page.");
        }
    }

    static String videoId(String text) {
        try {
            URI uri = URI.create(text.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme())) return null;
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() != -1) return null;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String route = uri.getRawPath();
            String id = null;
            if (host.equals("youtu.be") || host.equals("www.youtu.be")) {
                if (route.length() > 1) id = route.substring(1);
            } else if (host.matches("((www|m|music)\\.)?youtube\\.com")) {
                if (route.equals("/watch") && uri.getRawQuery() != null) {
                    for (String field : uri.getRawQuery().split("&")) {
                        if (!field.startsWith("v=")) continue;
                        if (id != null) return null;
                        id = field.substring(2);
                    }
                } else if (route.startsWith("/shorts/") || route.startsWith("/live/")) {
                    id = route.substring(route.indexOf('/', 1) + 1);
                }
            }
            return id != null && id.matches("[A-Za-z0-9_-]{11}") ? id : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    private static void reply(Socket socket, String status, String content) throws IOException {
        byte[] body = (PAGE + content).getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + "\r\nContent-Type: text/html; charset=utf-8\r\n"
                + "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\n"
                + "Connection: close\r\nContent-Length: " + body.length + "\r\n\r\n";
        OutputStream out = socket.getOutputStream();
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
    }

    @Override public void close() {
        try { listener.close(); } catch (IOException ignored) {}
        Socket socket = client;
        if (socket != null) try { socket.close(); } catch (IOException ignored) {}
    }
}
