package bridge.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** One HTTP call. The phone uses {@link JdkHttp}; the tests use a fake service. */
public interface Http {
    /** body: null for none (sent with the Content-Type header given in headers). */
    Response send(String method, String url, Map<String, String> headers, byte[] body) throws IOException;

    final class Response {
        public final int status;
        public final byte[] body;
        /** The Retry-After header, or null. */
        public final String retryAfter;

        public Response(int status, byte[] body, String retryAfter) {
            this.status = status;
            this.body = body == null ? new byte[0] : body;
            this.retryAfter = retryAfter;
        }

        public boolean ok() { return status >= 200 && status < 300; }

        public String text() { return new String(body, StandardCharsets.UTF_8); }
    }
}
