package sprig.runtime.web;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import sprig.runtime.SprigError;

/** A single connection, usable only during its writer callback. */
public final class HostEventWriter {
    private final Thread owner = Thread.currentThread();
    private final OutputStream output;
    private boolean ended;

    HostEventWriter(OutputStream output) {
        this.output = output;
    }

    public void send(String data, String event, boolean hasId, String id) {
        if (owner != Thread.currentThread() || ended) {
            throw new SprigError("event writer is only available inside its callback");
        }
        checkField(event);
        checkField(id);
        StringBuilder frame = new StringBuilder();
        if (!event.isEmpty()) frame.append("event: ").append(event).append('\n');
        if (hasId) frame.append("id: ").append(id).append('\n');
        for (String line : data.split("\\r\\n|\\r|\\n", -1)) {
            frame.append("data: ").append(line).append('\n');
        }
        frame.append('\n');
        try {
            output.write(frame.toString().getBytes(StandardCharsets.UTF_8));
            output.flush();
        } catch (IOException failed) {
            ended = true;
            throw new SprigError("event stream closed", failed);
        }
    }

    private static void checkField(String value) {
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\0') >= 0)
            throw new SprigError("an event name or id cannot contain a line break or NUL");
    }

    void finish() {
        ended = true;
    }
}
