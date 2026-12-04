package bridge.core.maps;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/**
 * Downloads one map file (up to ~2 GB) into a partial file, resuming where an earlier try stopped (an HTTP Range request), then checks
 * its sha256 and only then puts it in place (an older version stays readable until the new one is checked). Stopped (no Wi-Fi, the
 * phone stops the work): the partial file stays for the next try. A wrong checksum: the partial file is deleted.
 */
public final class MapDownload {
    private MapDownload() {}

    /** The partial file and the place it goes when checked (the app: the folder through Android's document access; tests: memory). */
    public interface Part {
        /** Bytes already there (0 when there is no partial file). */
        long size() throws IOException;

        OutputStream append() throws IOException;

        /** Empties the partial file and writes from the start. */
        OutputStream restart() throws IOException;

        InputStream read() throws IOException;

        void delete() throws IOException;

        /** Renames the partial file over the map file (replacing an older one). */
        void commit() throws IOException;
    }

    public static final class Opened {
        public final int status;
        public final InputStream body;
        public final Runnable close;

        public Opened(int status, InputStream body, Runnable close) { this.status = status; this.body = body; this.close = close; }
    }

    /** A GET of url, from byte `from` on (a Range request when from > 0). */
    public interface Net {
        Opened open(String url, long from) throws IOException;
    }

    public interface Progress {
        void at(long bytes, long total);

        /** True when the work should stop now (the partial file is kept). */
        boolean stopped();
    }

    /** Downloads e into part. Returns normally when the map is in place; throws when not (the message says why). */
    public static void run(MapCatalog.Entry e, Part part, Net net, Progress p) throws IOException {
        run(e.url, e.bytes, e.sha256, part, net, p);
    }

    /**
     * The same for any file of a known size; sha256 null: no checksum is published (the route data, RouteData), so only the size is
     * checked.
     */
    public static void run(String url, long bytes, String sha256, Part part, Net net, Progress p) throws IOException {
        long have = part.size();
        if (have > bytes) { part.delete(); have = 0; }
        if (have < bytes) {
            Opened o = net.open(url, have);
            try {
                OutputStream out;
                if (have > 0 && o.status == 206) out = part.append();
                else if (o.status == 200) { out = part.restart(); have = 0; } // the server sent the whole file: start again
                else if (o.status == 416) { part.delete(); throw new IOException("the download has to start again"); }
                else throw new IOException("HTTP " + o.status);
                try (OutputStream os = out; InputStream in = o.body) {
                    byte[] buf = new byte[256 * 1024];
                    int n; long last = 0;
                    while ((n = in.read(buf)) > 0) {
                        if (have + n > bytes) throw new IOException("the file is bigger than the map list says");
                        os.write(buf, 0, n); have += n;
                        if (have - last >= 1_000_000 || have == bytes) { last = have; p.at(have, bytes); }
                        if (p.stopped()) throw new InterruptedIOException("stopped");
                    }
                }
            } finally { if (o.close != null) o.close.run(); }
            if (have < bytes) throw new IOException("the download was cut off at " + MapCatalog.size(have));
        }
        if (sha256 != null) {
            String got = sha256(part.read());
            if (!got.equalsIgnoreCase(sha256)) { part.delete(); throw new IOException("checksum"); }
        }
        part.commit();
    }

    static String sha256(InputStream in) throws IOException {
        try (InputStream is = in) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException x) { throw new IOException(x); }
    }

    /** The phone's Net: HttpURLConnection (follows GitHub's redirect to its file host; the Range header goes along). */
    public static final Net JDK = (url, from) -> {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20_000); c.setReadTimeout(60_000); c.setInstanceFollowRedirects(true); c.setUseCaches(false);
        c.setRequestProperty("User-Agent", "CompassBridge (offline maps for MyCompass)");
        if (from > 0) c.setRequestProperty("Range", "bytes=" + from + "-");
        int st = c.getResponseCode();
        InputStream body = st >= 400 ? c.getErrorStream() : c.getInputStream();
        return new Opened(st, body == null ? new java.io.ByteArrayInputStream(new byte[0]) : body, c::disconnect);
    };
}
