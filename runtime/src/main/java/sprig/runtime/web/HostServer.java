package sprig.runtime.web;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import sprig.runtime.Fn1;
import sprig.runtime.SprigError;

/** JDK transport/lifetime boundary. No routing, JSON or OpenAPI policy. */
public final class HostServer {
    private final HttpServer server;
    private final ExecutorService executor;
    private boolean stopped;

    /** The longest request body, in bytes, of a server that is given no limit of its own: 1 MiB. */
    public static final long DEFAULT_MAX_BODY_BYTES = 1L << 20;

    public HostServer(long port, Fn1<HostRequest, HostResponse> handler) {
        this("127.0.0.1", port, handler);
    }

    /** Binds the given host name or address; "0.0.0.0" listens on every interface. */
    public HostServer(String host, long port, Fn1<HostRequest, HostResponse> handler) {
        this(host, port, DEFAULT_MAX_BODY_BYTES, handler);
    }

    /**
     * As above, with the longest request body the server reads, in bytes. The
     * request of a longer body reaches the handler without it
     * ({@link HostRequest#bodyTooLarge()}), and what is left of the body is
     * not read.
     */
    public HostServer(String host, long port, long maxBodyBytes, Fn1<HostRequest, HostResponse> handler) {
        if (port < 0 || port > 65535) throw new SprigError("port must be 0..65535");
        if (host == null || host.isBlank()) throw new SprigError("host must not be blank");
        if (maxBodyBytes < 0) throw new SprigError("max_body_bytes must not be negative");
        try { server = HttpServer.create(new java.net.InetSocketAddress(host, (int) port), 0); }
        catch (IOException | IllegalArgumentException error) { throw new SprigError("cannot bind HTTP server to " + host + ":" + port, error); }
        // One request at a time keeps the first synchronous library's mutable routes/database state explicit.
        executor = Executors.newSingleThreadExecutor();
        server.setExecutor(executor);
        server.createContext("/", exchange -> handle(exchange, maxBodyBytes, handler));
        server.start();
    }
    private static void handle(HttpExchange exchange, long maxBodyBytes, Fn1<HostRequest, HostResponse> handler) throws IOException {
        try {
            HostResponse response;
            boolean unread = false;
            try {
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getRawPath();
                String query = exchange.getRequestURI().getRawQuery() == null ? "" : exchange.getRequestURI().getRawQuery();
                byte[] body = readBody(exchange, maxBodyBytes);
                unread = body == null;
                response = handler.apply(unread
                        ? HostRequest.withBodyTooLarge(method, path, query, exchange.getRequestHeaders())
                        : new HostRequest(method, path, query, HostCodec.utf8(body), exchange.getRequestHeaders()));
                if (response == null) throw new IllegalStateException("null HTTP response");
            } catch (java.nio.charset.CharacterCodingException | BadRequest error) {
                response = new HostResponse(400, "Bad request", "text/plain; charset=utf-8");
            } catch (BodyTooLarge error) {
                // A handler asked for a body that was not read, and let the refusal escape.
                response = new HostResponse(413, "Request body too large", "text/plain; charset=utf-8");
            } catch (RuntimeException error) {
                response = new HostResponse(500, "Internal server error", "text/plain; charset=utf-8");
            }
            for (var header : response.headers.entrySet()) exchange.getResponseHeaders().set(header.getKey(), header.getValue());
            // What is left of an unread body is still on its way, so this connection carries no further request.
            if (unread) exchange.getResponseHeaders().set("Connection", "close");
            byte[] bytes = response.body.getBytes(StandardCharsets.UTF_8);
            if (response.status == 204 || response.status == 304 || exchange.getRequestMethod().equals("HEAD")) {
                exchange.sendResponseHeaders(response.status, -1);
            } else {
                exchange.sendResponseHeaders(response.status, bytes.length);
                exchange.getResponseBody().write(bytes);
                // On the wire before close(): closing an exchange first reads some of an
                // unread request body, and a client that waits for the answer sends none.
                exchange.getResponseBody().flush();
            }
        } finally { exchange.close(); }
    }

    /**
     * The request body, or null when it is longer than the limit. A length
     * that the request declares is compared before a byte of the body is
     * read. A body sent in chunks declares none: it is read up to one byte
     * past the limit, which is enough to know. A Java array holds fewer than
     * 2^31 bytes, so no limit above that is of use.
     */
    private static byte[] readBody(HttpExchange exchange, long maxBodyBytes) throws IOException {
        String declared = exchange.getRequestHeaders().getFirst("Content-Length");
        if (declared != null) {
            try {
                if (Long.parseLong(declared.trim()) > maxBodyBytes) return null;
            } catch (NumberFormatException notANumber) {
                // Nothing to compare: the bytes that arrive are counted instead.
            }
        }
        int most = (int) Math.min(maxBodyBytes, Integer.MAX_VALUE - 1L);
        byte[] body = exchange.getRequestBody().readNBytes(most + 1);
        return body.length > most ? null : body;
    }
    public long port() { return server.getAddress().getPort(); }
    public synchronized void stop() {
        if (!stopped) { stopped = true; server.stop(0); executor.shutdownNow(); }
    }
}
