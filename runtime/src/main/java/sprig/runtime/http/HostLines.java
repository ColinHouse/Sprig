package sprig.runtime.http;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import sprig.runtime.NonNull;
import sprig.runtime.SprigError;

/** The scoped line reader used by sprig-http. Demand is one batch at a time. */
public final class HostLines implements Flow.Subscriber<List<ByteBuffer>>, AutoCloseable {
    private record Batch(List<ByteBuffer> data, Throwable failure) {}

    // One requested batch and, potentially, its terminal notification.
    private final ArrayBlockingQueue<Batch> queue = new ArrayBlockingQueue<>(2);
    private final HttpResponseData metadata;
    private final HttpClient owned;
    private final long idleMillis;
    private final int maxLine;
    private volatile Flow.Subscription subscription;
    private volatile boolean closed;
    private Iterator<ByteBuffer> buffers = Collections.emptyIterator();
    private ByteBuffer buffer = ByteBuffer.allocate(0);
    private boolean received, ended, afterCR;

    HostLines(HttpResponseData metadata, Flow.Publisher<List<ByteBuffer>> publisher,
              HttpClient owned, long idleMillis, int maxLine) {
        this.metadata = metadata;
        this.owned = owned;
        this.idleMillis = idleMillis;
        this.maxLine = maxLine;
        publisher.subscribe(this);
    }

    @NonNull public HttpResponseData metadata() { return metadata; }

    @Override public void onSubscribe(Flow.Subscription value) {
        subscription = value;
        if (closed) value.cancel();
        else value.request(1);
    }
    @Override public void onNext(List<ByteBuffer> bytes) { queue.add(new Batch(bytes, null)); }
    @Override public void onError(Throwable failure) { queue.add(new Batch(null, failure)); }
    @Override public void onComplete() { queue.add(new Batch(null, null)); }

    private boolean advance() {
        while (!buffer.hasRemaining()) {
            if (ended) return false;
            if (buffers.hasNext()) {
                buffer = buffers.next();
                continue;
            }
            if (received) subscription.request(1);
            Batch batch;
            try {
                batch = queue.poll(idleMillis, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new SprigError("HTTP stream interrupted", interrupted);
            }
            if (batch == null) throw new SprigError("HTTP stream idle timeout");
            if (batch.failure() != null) throw new SprigError("HTTP stream failed", batch.failure());
            received = true;
            if (batch.data() == null) {
                ended = true;
                return false;
            }
            buffers = batch.data().iterator();
        }
        return true;
    }

    /** LF, CR and CRLF terminate a line. Decode only after all its bytes arrived. */
    public String readLine() {
        if (closed) throw new SprigError("HTTP stream is closed");
        if (Thread.currentThread().isInterrupted()) throw new SprigError("HTTP stream interrupted");
        var line = new ByteArrayOutputStream();
        while (advance()) {
            byte b = buffer.get();
            if (afterCR) {
                afterCR = false;
                if (b == '\n') continue;
            }
            if (b == '\r' || b == '\n') {
                afterCR = b == '\r';
                return HostHttp.decodeUtf8(line.toByteArray());
            }
            if (line.size() == maxLine) throw new SprigError("HTTP line exceeds max_line_bytes");
            line.write(b);
        }
        return line.size() == 0 ? null : HostHttp.decodeUtf8(line.toByteArray());
    }

    @Override public void close() {
        closed = true;
        Flow.Subscription active = subscription;
        if (active != null) active.cancel();
        if (owned != null) owned.shutdownNow();
    }
}
