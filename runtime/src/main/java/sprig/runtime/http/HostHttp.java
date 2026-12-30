package sprig.runtime.http;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import sprig.runtime.SprigBytes;
import sprig.runtime.NonNull;
import sprig.runtime.SprigError;
import sprig.runtime.SprigList;

/** JDK HTTP transport mechanics. Public application semantics live in sprig-http. */
public final class HostHttp {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private HostHttp() {}

    /**
     * Send one blocking request. Header pairs alternate name/value strings;
     * response headers are returned as a sorted, lower-case indexed snapshot.
     */
    public static HttpResponseData send(String method, String url, SprigList<String> headerPairs,
                                        boolean hasBody, String body, long timeoutMillis) {
        return send(method, url, headerPairs, hasBody, body, timeoutMillis, 0);
    }

    public static boolean sameHeaderName(String a, String b) {
        return a.equalsIgnoreCase(b);
    }

    @NonNull public static String encodeComponent(String value) {
        String hex = "0123456789ABCDEF";
        StringBuilder out = new StringBuilder();
        for (byte octet : value.getBytes(StandardCharsets.UTF_8)) {
            int c = Byte.toUnsignedInt(octet);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                    || c == '-' || c == '.' || c == '_' || c == '~') out.append((char) c);
            else out.append('%').append(hex.charAt(c >> 4)).append(hex.charAt(c & 15));
        }
        return out.toString();
    }

    public static HttpResponseData send(String method, String url, SprigList<String> headerPairs,
                                        boolean hasBody, String body, long timeoutMillis, long maxRedirects) {
        return sendBytes(method, url, headerPairs, hasBody,
                SprigBytes.fromJava(body.getBytes(StandardCharsets.UTF_8)), timeoutMillis, maxRedirects, 0);
    }

    private static HttpClient client(long connectMillis) {
        if (connectMillis < 0) throw new SprigError("HTTP connect_timeout_ms must be nonnegative");
        if (connectMillis == 0) return CLIENT;
        return HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connectMillis))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @NonNull
    public static HttpResponseData sendBytes(String method, String url, SprigList<String> headers,
            boolean hasBody, SprigBytes body, long timeout, long redirects, long connectMillis) {
        HttpClient client = client(connectMillis);
        try {
            var response = fetch(client, method, url, headers, hasBody, body.toJava(), timeout, redirects,
                    HttpResponse.BodyHandlers.ofByteArray(), ignored -> {});
            return new HttpResponseData(response.statusCode(), response.body(),
                    responseHeaderPairs(response.headers().map()));
        } finally {
            if (client != CLIENT) client.shutdownNow();
        }
    }

    @NonNull
    public static HostLines open(String method, String url, SprigList<String> headers,
            boolean hasBody, SprigBytes body, long timeout, long redirects,
            long connectMillis, long idleMillis, long maxLine) {
        if (idleMillis < 0) throw new SprigError("HTTP idle_timeout_ms must be nonnegative");
        if (maxLine <= 0 || maxLine > Integer.MAX_VALUE) throw new SprigError("invalid HTTP max_line_bytes");
        HttpClient client = client(connectMillis);
        try {
            var response = fetch(client, method, url, headers, hasBody, body.toJava(), timeout, redirects,
                    HttpResponse.BodyHandlers.ofPublisher(), HostHttp::discard);
            var meta = new HttpResponseData(response.statusCode(), new byte[0],
                    responseHeaderPairs(response.headers().map()));
            return new HostLines(meta, response.body(), client == CLIENT ? null : client,
                    idleMillis == 0 ? timeout : idleMillis, (int) maxLine);
        } catch (RuntimeException | Error problem) {
            if (client != CLIENT) client.shutdownNow();
            throw problem;
        }
    }

    private static void discard(Flow.Publisher<List<ByteBuffer>> body) {
        body.subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.cancel(); }
            @Override public void onNext(List<ByteBuffer> ignored) {}
            @Override public void onError(Throwable ignored) {}
            @Override public void onComplete() {}
        });
    }

    private static <T> HttpResponse<T> fetch(HttpClient client, String method, String url,
            SprigList<String> headerPairs, boolean hasBody, byte[] body, long timeoutMillis, long maxRedirects,
            HttpResponse.BodyHandler<T> handler, Consumer<T> discard) {
        if (maxRedirects < 0) throw new SprigError("HTTP max_redirects must be nonnegative");
        if (timeoutMillis <= 0) throw new SprigError("HTTP timeout_ms must be greater than zero");
        if (headerPairs == null || headerPairs.size() % 2 != 0)
            throw new SprigError("Invalid HTTP request header list");
        URI uri = parseUri(url);
        long start = System.nanoTime();
        boolean keepHeaders = true;
        boolean dropEntity = false;
        for (long hop = 0; ; hop++) {
            long left = timeoutMillis - (System.nanoTime() - start) / 1_000_000;
            if (left <= 0) throw new SprigError("HTTP request timed out");
            HttpResponse<T> response = exchange(client, uri, method, keepHeaders ? headerPairs : null,
                    hasBody, body, dropEntity, left, handler, discard);
            int code = response.statusCode();
            String location = response.headers().firstValue("location").orElse(null);
            if (maxRedirects == 0 || location == null
                    || !(code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
                return response;
            }
            discard.accept(response.body());
            if (hop == maxRedirects) throw new SprigError("HTTP redirect limit exceeded");
            URI next = redirectUri(uri, location);
            if (code == 303 && !method.equals("HEAD") || (code == 301 || code == 302) && method.equals("POST")) {
                method = "GET";
                hasBody = false;
                dropEntity = true;
            }
            if (!uri.getScheme().equalsIgnoreCase(next.getScheme()) || !uri.getHost().equalsIgnoreCase(next.getHost())
                    || port(uri) != port(next)) {
                if (hasBody) throw new SprigError("HTTP redirect cannot resend a body to another origin");
                keepHeaders = false;
            }
            uri = next;
        }
    }

    private static int port(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return uri.getScheme().equalsIgnoreCase("https") ? 443 : 80;
    }

    static URI redirectUri(URI from, String location) {
        try {
            // URI.resolve("?new") would otherwise discard the final path segment.
            URI next = location.startsWith("?")
                    ? parseUri(from.toString().split("[?#]", 2)[0] + location)
                    : parseUri(from.resolve(location).toString());
            if (from.getScheme().equalsIgnoreCase("https") && next.getScheme().equalsIgnoreCase("http"))
                throw new SprigError("HTTP redirect from https to http is refused");
            return next;
        } catch (IllegalArgumentException failure) {
            throw new SprigError("Invalid HTTP redirect location", failure);
        }
    }

    private static <T> HttpResponse<T> exchange(HttpClient client, URI uri, String method,
            SprigList<String> headerPairs, boolean hasBody, byte[] body, boolean dropEntity, long timeoutMillis,
            HttpResponse.BodyHandler<T> handler, Consumer<T> discard) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri);
        try {
            for (long i = 0; headerPairs != null && i < headerPairs.size(); i += 2) {
                if (dropEntity && headerPairs.get(i).regionMatches(true, 0, "content-", 0, 8)) continue;
                request.header(headerPairs.get(i), headerPairs.get(i + 1));
            }
            HttpRequest.BodyPublisher publisher = hasBody
                    ? HttpRequest.BodyPublishers.ofByteArray(body)
                    : HttpRequest.BodyPublishers.noBody();
            request.method(method, publisher);
        } catch (IllegalArgumentException | NullPointerException failure) {
            throw new SprigError("Invalid HTTP method or request header", failure);
        }

        // HttpRequest.timeout can run through the entire response body on recent
        // JDKs. For streaming, bound the wait for headers, then each read separately.
        try {
            var future = client.sendAsync(request.build(), handler);
            try {
                return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | InterruptedException stopped) {
                if (!future.cancel(true)) future.thenAccept(response -> discard.accept(response.body()));
                if (stopped instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    throw new SprigError("HTTP request interrupted", stopped);
                }
                throw new SprigError("HTTP request timed out", stopped);
            } catch (ExecutionException failed) {
                Throwable cause = failed.getCause();
                if (cause instanceof HttpTimeoutException) throw new SprigError("HTTP request timed out", cause);
                throw new SprigError("HTTP transport failure (" + cause.getClass().getSimpleName() + ")", cause);
            }
        } catch (IllegalArgumentException | SecurityException failure) {
            // What the client refuses to send at all is a failed request too, not a Java exception.
            throw new SprigError("HTTP request refused by the client (" + failure.getClass().getSimpleName() + ")", failure);
        }
    }

    private static URI parseUri(String value) {
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if (!uri.isAbsolute() || uri.getHost() == null || scheme == null
                    || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                throw new SprigError("HTTP URL must be an absolute http or https URI with a host");
            }
            // java.net.URI keeps any number as the port; the client would fail on it with
            // an IllegalArgumentException of its own.
            if (uri.getPort() > 65535) {
                throw new SprigError("HTTP URL port must be at most 65535: " + uri.getPort());
            }
            return uri;
        } catch (URISyntaxException | IllegalArgumentException failure) {
            throw new SprigError("Invalid HTTP URI", failure);
        }
    }

    static String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException failure) {
            throw new SprigError("HTTP response body is not valid UTF-8", failure);
        }
    }

    private static List<String> responseHeaderPairs(Map<String, List<String>> headers) {
        List<String> result = new ArrayList<>();
        headers.entrySet().stream().sorted(Comparator.comparing(Map.Entry::getKey)).forEach(entry -> {
            String name = entry.getKey().toLowerCase(java.util.Locale.ROOT);
            for (String value : entry.getValue()) {
                result.add(name);
                result.add(value);
            }
        });
        return result;
    }
}
