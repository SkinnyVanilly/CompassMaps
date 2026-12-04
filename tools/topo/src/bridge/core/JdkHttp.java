package bridge.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** HTTP through java.net.HttpURLConnection (the same on Android and on a computer), with its own careful redirects. */
public final class JdkHttp implements Http {
    private static final int MAX_BODY = 64 * 1024 * 1024;
    private final int readTimeoutMs;

    public JdkHttp() { this(90_000); }

    /** readTimeoutMs: how long to wait for the answer (a map data request can take minutes). */
    public JdkHttp(int readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }

    @Override
    public Response send(String method, String url, Map<String, String> headers, byte[] body) throws IOException {
        // Redirects are followed here, not by HttpURLConnection: to another host only plain headers go along (no key or token in any
        // header, whatever its name), and never from https down to http.
        URL u = new URL(url);
        Map<String, String> h = headers;
        for (int hop = 0; ; hop++) {
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            try {
                c.setRequestMethod(method);
                c.setConnectTimeout(20_000);
                c.setReadTimeout(readTimeoutMs);
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                if (h != null) for (Map.Entry<String, String> e : h.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
                if (body != null || "POST".equals(method)) {
                    byte[] b = body == null ? new byte[0] : body;
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(b.length);
                    try (java.io.OutputStream o = c.getOutputStream()) { o.write(b); }
                }
                int status = c.getResponseCode();
                String loc = c.getHeaderField("Location");
                if (isRedirect(status) && loc != null) {
                    if (hop >= MAX_REDIRECTS) throw new IOException("too many redirects");
                    URL next = new URL(u, loc);
                    if ("https".equalsIgnoreCase(u.getProtocol()) && !"https".equalsIgnoreCase(next.getProtocol()))
                        throw new IOException("redirect away from https refused");
                    if (!sameOrigin(u, next)) h = plainOnly(h);
                    if (status == 303 || ((status == 301 || status == 302) && !"GET".equals(method))) { method = "GET"; body = null; }
                    u = next;
                    continue;
                }
                InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                byte[] got = in == null ? new byte[0] : readAll(in);
                return new Response(status, got, c.getHeaderField("Retry-After"));
            } finally {
                c.disconnect();
            }
        }
    }

    static final int MAX_REDIRECTS = 5;
    /** The headers that may go to another host after a redirect (nothing that could hold a key, a token or a cookie). */
    static final Set<String> PLAIN = new HashSet<>(Arrays.asList("accept", "accept-language", "user-agent", "content-type"));

    static boolean isRedirect(int status) { return status == 301 || status == 302 || status == 303 || status == 307 || status == 308; }

    static boolean sameOrigin(URL a, URL b) {
        return a.getProtocol().equalsIgnoreCase(b.getProtocol()) && a.getHost().equalsIgnoreCase(b.getHost())
            && (a.getPort() < 0 ? a.getDefaultPort() : a.getPort()) == (b.getPort() < 0 ? b.getDefaultPort() : b.getPort());
    }

    static Map<String, String> plainOnly(Map<String, String> h) {
        Map<String, String> out = new LinkedHashMap<>();
        if (h != null) for (Map.Entry<String, String> e : h.entrySet()) if (PLAIN.contains(e.getKey().toLowerCase(Locale.ROOT))) out.put(e.getKey(), e.getValue());
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BODY) throw new IOException("answer too large");
            }
            return out.toByteArray();
        }
    }
}
