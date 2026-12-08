package sprig.runtime.web;

import com.sun.net.httpserver.Headers;

/** Immutable request transport snapshot. URI interpretation stays in the library. */
public final class HostRequest {
    private final String method, path, query, body;
    private final Headers headers;
    private final boolean bodyTooLarge;
    public HostRequest(String method, String path, String query, String body, Headers headers) {
        this(method, path, query, body, headers, false);
    }
    private HostRequest(String method, String path, String query, String body, Headers headers, boolean bodyTooLarge) {
        this.method = method; this.path = path; this.query = query; this.body = body; this.headers = headers;
        this.bodyTooLarge = bodyTooLarge;
    }

    /** A request whose body was longer than the server's limit: the server did not keep it. */
    static HostRequest withBodyTooLarge(String method, String path, String query, Headers headers) {
        return new HostRequest(method, path, query, "", headers, true);
    }
    public String method() { return method; }
    public String rawPath() { return path; }
    public String rawQuery() { return query; }

    /** Whether the body was longer than the server's limit. There is then no body to ask for. */
    public boolean bodyTooLarge() { return bodyTooLarge; }

    /**
     * The body as UTF-8 text. Throws {@link BodyTooLarge} for a request whose
     * body the server did not keep, so such a body is never taken for an
     * empty one; the server answers 413 when that reaches it.
     */
    public String body() {
        if (bodyTooLarge) throw new BodyTooLarge("Request body too large");
        return body;
    }
    public String header(String name) { return headers.getFirst(name); }
}
