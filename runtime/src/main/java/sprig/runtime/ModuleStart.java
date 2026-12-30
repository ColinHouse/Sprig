package sprig.runtime;

import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;

/** One start per generated module, including imports made through Java entry points. */
public final class ModuleStart {
    private static final int NEW = 0, RUNNING = 1, READY = 2, FAILED = 3;
    private final String name;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition finished = lock.newCondition();
    private volatile int state = NEW;
    private Throwable failure;

    public ModuleStart(String name) {
        this.name = name;
    }

    public boolean ready() {
        return state == READY;
    }

    @FunctionalInterface
    public interface Body {
        void run() throws Exception;
    }

    public void run(Body body) throws Exception {
        if (ready()) return;
        Context parent = current();
        lock.lock();
        try {
            while (state == RUNNING) {
                // The starting thread may itself be waiting for this task.
                if (parent.contains(this)) return;
                finished.awaitUninterruptibly();
            }
            if (state == READY) return;
            if (state == FAILED) {
                throw new SprigInitializationError("Sprig module '" + name + "' failed to initialize", failure);
            }
            state = RUNNING;
        } finally {
            lock.unlock();
        }

        Throwable error = null;
        try {
            CURRENT.set(new Context(this, parent));
            body.run();
        } catch (Throwable thrown) {
            error = thrown;
            throw thrown;
        } finally {
            restore(parent);
            lock.lock();
            try {
                failure = error;
                state = error == null ? READY : FAILED;
                finished.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    // A task inherits the submitter's open initializers, never the history
    // of a reused pool thread. Parent links are immutable across threads.
    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();
    private static final Context EMPTY = new Context(null, null);

    public static Context current() {
        Context context = CURRENT.get();
        return context == null ? EMPTY : context;
    }

    private static void restore(Context context) {
        if (context == EMPTY) CURRENT.remove();
        else CURRENT.set(context);
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override void close();
    }

    public static final class Context {
        private final ModuleStart module;
        private final Context parent;

        private Context(ModuleStart module, Context parent) {
            this.module = module;
            this.parent = parent;
        }

        private boolean contains(ModuleStart target) {
            for (Context c = this; c != EMPTY; c = c.parent) {
                if (c.module == target) return true;
            }
            return false;
        }

        /** Restore even on failure, also when the callback runs synchronously on its submitter. */
        public Scope enter() {
            Context previous = current();
            if (this == EMPTY || this == previous) return () -> {};
            Context active = previous;
            if (previous == EMPTY) {
                active = this;
            } else {
                // A callback registered in one initializer may be invoked
                // from another. Both chains must remain re-entrant.
                for (Context c = this; c != EMPTY; c = c.parent) {
                    if (c.module.state == RUNNING && !active.contains(c.module)) {
                        active = new Context(c.module, active);
                    }
                }
            }
            if (active == previous) return () -> {};
            CURRENT.set(active);
            return () -> restore(previous);
        }
    }

    /** Bind a Java functional adapter once, along with the context that registered it. */
    public static <T, R> R adapt(T value, BiFunction<T, Context, R> adapter) {
        return adapter.apply(value, current());
    }
}
