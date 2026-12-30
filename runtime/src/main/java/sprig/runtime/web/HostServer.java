package sprig.runtime.web;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import sprig.runtime.Fn1;
import sprig.runtime.ModuleStart;
import sprig.runtime.SprigError;

/** JDK transport/lifetime boundary. No routing, JSON or OpenAPI policy. */
public final class HostServer {
    private final HttpServer server;
    private final ExecutorService executor;
    private final ExecutorService writers;
    private final Semaphore streamSlots;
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
     * After its answer, the server reads and throws away a refused body that is
     * at most this much longer than the limit, so that a client which sends
     * its whole body before it reads gets to the answer: 8 MiB.
     */
    private static final long DISCARDED_PAST_LIMIT = 8L << 20;

    /**
     * As above, with the longest request body the server keeps, in bytes. The
     * request of a longer body reaches the handler without it
     * ({@link HostRequest#bodyTooLarge()}): the body is never held in memory.
     */
    public HostServer(String host, long port, long maxBodyBytes, Fn1<HostRequest, HostResponse> handler) {
        this(host, port, maxBodyBytes, 64, handler);
    }

    public HostServer(String host, long port, long maxBodyBytes, long maxStreams,
                      Fn1<HostRequest, HostResponse> handler) {
        if (maxStreams <= 0 || maxStreams > Integer.MAX_VALUE) throw new SprigError("invalid max_streams");
        streamSlots = new Semaphore((int) maxStreams);
        if (port < 0 || port > 65535) throw new SprigError("port must be 0..65535");
        if (host == null || host.isBlank()) throw new SprigError("host must not be blank");
        if (maxBodyBytes < 0) throw new SprigError("max_body_bytes must not be negative");
        try { server = HttpServer.create(new java.net.InetSocketAddress(host, (int) port), 0); }
        catch (IOException | IllegalArgumentException error) { throw new SprigError("cannot bind HTTP server to " + host + ":" + port, error); }
        // One request at a time keeps the first synchronous library's mutable routes/database state explicit.
        executor = Executors.newSingleThreadExecutor();
        writers = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        ModuleStart.Context context = ModuleStart.current();
        server.createContext("/", exchange -> {
            try (var ignored = context.enter()) {
                handle(exchange, maxBodyBytes, handler);
            }
        });
        server.start();
    }
    private void handle(HttpExchange exchange, long maxBodyBytes, Fn1<HostRequest, HostResponse> handler)
            throws IOException {
        boolean handedOff = false;
        try {
            HostResponse response;
            Body body = null;
            try {
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getRawPath();
                String query = exchange.getRequestURI().getRawQuery() == null ? "" : exchange.getRequestURI().getRawQuery();
                body = readBody(exchange, maxBodyBytes);
                response = handler.apply(body.bytes() == null
                        ? HostRequest.withBodyTooLarge(method, path, query, exchange.getRequestHeaders())
                        : new HostRequest(method, path, query, body.bytes(), exchange.getRequestHeaders(), false));
                if (response == null) throw new IllegalStateException("null HTTP response");
            } catch (BadRequest error) {
                response = new HostResponse(400, "Bad request", "text/plain; charset=utf-8");
            } catch (BodyTooLarge error) {
                // A handler asked for a body that was not read, and let the refusal escape.
                response = new HostResponse(413, "Request body too large", "text/plain; charset=utf-8");
            } catch (RuntimeException error) {
                response = new HostResponse(500, "Internal server error", "text/plain; charset=utf-8");
            }
            for (var header : response.headers.entrySet()) exchange.getResponseHeaders().set(header.getKey(), header.getValue());
            boolean refused = body != null && body.bytes() == null;
            // What is left of a refused body is still on its way, so this connection carries no further request.
            if (refused) exchange.getResponseHeaders().set("Connection", "close");
            byte[] bytes = response.body;
            if (response.status == 204 || response.status == 304 || exchange.getRequestMethod().equals("HEAD")) {
                exchange.sendResponseHeaders(response.status, -1);
            } else if (response.stream != null && !refused) {
                if (!streamSlots.tryAcquire()) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                try {
                    exchange.sendResponseHeaders(response.status, 0);
                    startStream(exchange, response.stream);
                    handedOff = true;
                } finally {
                    if (!handedOff) streamSlots.release();
                }
            } else {
                exchange.sendResponseHeaders(response.status, bytes.length);
                exchange.getResponseBody().write(bytes);
                // On the wire before anything more is read: a client that waits for the
                // answer before it sends its body would wait for a server that waits for it.
                exchange.getResponseBody().flush();
            }
            // The answer is out, but a client that sends its whole body before it reads
            // has not seen it yet. What it is still sending is read and thrown away, up
            // to the bound, so that it gets there; past the bound the connection is cut.
            if (refused) discard(exchange.getRequestBody(), body.toDiscard());
        } finally {
            if (!handedOff) exchange.close();
        }
    }

    // Keep the serialized router free for ordinary requests while a stream
    // waits. No more than maxStreams exchanges may retain a writer.
    private void startStream(HttpExchange exchange, Fn1<HostEventWriter, Boolean> write) {
        ModuleStart.Context context = ModuleStart.current();
        writers.execute(() -> {
            try (exchange; var ignored = context.enter()) {
                HostEventWriter writer = new HostEventWriter(exchange.getResponseBody());
                try {
                    write.apply(writer);
                } catch (RuntimeException failed) {
                    // The status and headers are already on the wire. Close
                    // without writing the error or another HTTP response.
                } finally {
                    writer.finish();
                }
            } finally {
                streamSlots.release();
            }
        });
    }

    /**
     * A request body as the server took it: its bytes, or none for a body
     * longer than the limit, with how much of what is still coming is read
     * and thrown away after the answer.
     */
    private record Body(byte[] bytes, long toDiscard) {}

    /**
     * The request body, or none when it is longer than the limit. A length
     * that the request declares is compared before a byte of the body is
     * read. A body sent in chunks declares none: it is read up to one byte
     * past the limit, which is enough to know. A Java array holds fewer than
     * 2^31 bytes, so no limit above that is of use.
     */
    private static Body readBody(HttpExchange exchange, long maxBodyBytes) throws IOException {
        long bound = maxBodyBytes > Long.MAX_VALUE - DISCARDED_PAST_LIMIT
                ? Long.MAX_VALUE : maxBodyBytes + DISCARDED_PAST_LIMIT;
        String declared = exchange.getRequestHeaders().getFirst("Content-Length");
        if (declared != null) {
            try {
                long length = Long.parseLong(declared.trim());
                // Too long to keep. Within the bound all of it is thrown away later; beyond it, none is read.
                if (length > maxBodyBytes) return new Body(null, length <= bound ? length : 0);
            } catch (NumberFormatException notANumber) {
                // Nothing to compare: the bytes that arrive are counted instead.
            }
        }
        int most = (int) Math.min(maxBodyBytes, Integer.MAX_VALUE - 1L);
        byte[] bytes = exchange.getRequestBody().readNBytes(most + 1);
        return bytes.length > most ? new Body(null, bound - bytes.length) : new Body(bytes, 0);
    }

    /** Reads and throws away up to {@code most} bytes of a request body; its end or a failure stops it. */
    private static void discard(InputStream body, long most) {
        byte[] buffer = new byte[8192];
        try {
            for (long left = most; left > 0; ) {
                int count = body.read(buffer, 0, (int) Math.min(buffer.length, left));
                if (count < 0) return;
                left -= count;
            }
        } catch (IOException gone) {
            // The client went away, or the exchange is closed already: nobody is left to answer.
        }
    }
    public long port() { return server.getAddress().getPort(); }
    public synchronized void stop() {
        if (!stopped) { stopped = true; server.stop(0); executor.shutdownNow(); writers.shutdownNow(); }
    }
}
