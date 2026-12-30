package sprig.runtime.web;

import java.util.LinkedHashMap;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import sprig.runtime.Fn1;
import sprig.runtime.SprigBytes;

/** Buffered bytes or one scoped event writer, with a status and headers. */
public final class HostResponse {
    final int status;
    byte[] body;
    Fn1<HostEventWriter, Boolean> stream;
    final Map<String, String> headers = new LinkedHashMap<>();
    public HostResponse(long status, String body, String contentType) {
        if (status < 200 || status > 599) throw new IllegalArgumentException("HTTP status must be 200..599");
        this.status = (int) status; this.body = body.getBytes(StandardCharsets.UTF_8);
        header("Content-Type", contentType);
    }
    public void binary(SprigBytes bytes) {
        if (body.length > 0 || stream != null) throw new IllegalArgumentException("conflicting response bodies");
        body = bytes.toJava();
    }
    public void events(Fn1<HostEventWriter, Boolean> writer) {
        if (body.length > 0) throw new IllegalArgumentException("conflicting response bodies");
        stream = java.util.Objects.requireNonNull(writer);
    }
    public void header(String name, String value) {
        if (!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+") || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)
            throw new IllegalArgumentException("invalid response header");
        // Framing is owned by the HTTP transport, never the application.
        if (name.equalsIgnoreCase("Content-Length") || name.equalsIgnoreCase("Transfer-Encoding"))
            throw new IllegalArgumentException("transport owns HTTP framing");
        headers.put(name, value);
    }
}
