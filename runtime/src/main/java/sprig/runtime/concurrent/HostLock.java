package sprig.runtime.concurrent;

import java.util.concurrent.locks.ReentrantLock;
import sprig.runtime.SprigError;

/** A mutual-exclusion lock; reentrant on one thread. */
public final class HostLock {
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * Takes the lock; {@link #release} gives it back. locked() in
     * {@code @std/concurrent.spr} pairs the two in a try/finally, so the
     * work's result stays a Sprig value and may be null when its type allows.
     */
    public void acquire() {
        lock.lock();
    }

    /** Gives back a lock that the calling thread took with {@link #acquire}. */
    public void release() {
        if (!lock.isHeldByCurrentThread()) throw new SprigError("the lock is not held by this thread");
        lock.unlock();
    }

    public boolean isHeldByCurrentThread() {
        return lock.isHeldByCurrentThread();
    }
}
