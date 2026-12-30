package sprig.runtime;

/** Early top-level access or another call after the module failed to start. */
public final class SprigInitializationError extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public SprigInitializationError(String message) {
        super(message);
    }

    public SprigInitializationError(String message, Throwable cause) {
        super(message, cause);
    }
}
