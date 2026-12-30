import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import sprig.runtime.ModuleStart;
import sprig.runtime.SprigInitializationError;
import sprig.runtime.concurrent.HostPool;

/** Check the submission boundary independently of a generated entry point. */
public final class StartContext {
    private static void nested(ModuleStart module) {
        try {
            module.run(() -> { throw new AssertionError("started twice"); });
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    public static void main(String[] args) throws Exception {
        HostPool pool = new HostPool(1);
        try {
            // A pre-existing worker, a child and a grandchild, then unrelated work.
            Thread worker = pool.submit(Thread::currentThread).joinWithin(10000);
            ModuleStart outer = new ModuleStart("outer");
            ModuleStart inner = new ModuleStart("inner");
            outer.run(() -> inner.run(() -> {
                Thread thread = pool.submit(() -> {
                    nested(outer);
                    nested(inner);
                    return Thread.currentThread();
                }).joinWithin(10000);
                if (worker != thread) throw new AssertionError("worker was replaced");
            }));
            if (pool.submit(ModuleStart::current).joinWithin(10000) != ModuleStart.current())
                throw new AssertionError("worker kept another task's initialization context");
        } finally {
            pool.shutdownNow();
        }

        // A reader parked on the condition must wake up on failure too.
        ModuleStart broken = new ModuleStart("broken");
        Exception original = new Exception("missing");
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        FutureTask<Throwable> start = new FutureTask<>(() -> {
            try {
                broken.run(() -> {
                    running.countDown();
                    if (!release.await(30, TimeUnit.SECONDS)) throw new AssertionError("start timed out");
                    throw original;
                });
                throw new AssertionError("started");
            } catch (Exception expected) {
                return expected;
            }
        });
        Thread.ofVirtual().start(start);
        if (!running.await(20, TimeUnit.SECONDS)) throw new AssertionError("did not start");
        FutureTask<Throwable> reader = new FutureTask<>(() -> {
            try {
                broken.run(() -> { throw new AssertionError("ran again"); });
                throw new AssertionError("reader got through");
            } catch (SprigInitializationError expected) {
                if (!expected.getMessage().contains("broken")) throw new AssertionError(expected);
                return expected.getCause();
            }
        });
        Thread waiter = Thread.ofVirtual().start(reader);
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (waiter.getState() != Thread.State.WAITING) {
                if (reader.isDone() || System.nanoTime() > deadline) throw new AssertionError("did not wait");
                Thread.yield();
            }
        } finally {
            release.countDown();
        }
        if (start.get(20, TimeUnit.SECONDS) != original || reader.get(20, TimeUnit.SECONDS) != original)
            throw new AssertionError("cause lost");
    }
}
