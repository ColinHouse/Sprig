package sprig.runtime.web;

import sprig.runtime.SprigError;

/** The body of a request that was longer than the server's limit, and so was never read. */
public final class BodyTooLarge extends SprigError {
    public BodyTooLarge(String message) { super(message); }
}
