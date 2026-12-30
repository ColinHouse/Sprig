package sprig.runtime;

import java.util.Arrays;
import java.util.Objects;

/** An immutable binary value. No mutable array alias crosses the JVM boundary. */
public final class SprigBytes {
    private final byte[] data;

    private SprigBytes(byte[] owned) {
        data = owned;
    }

    public static SprigBytes fromJava(byte[] bytes) {
        return new SprigBytes(Objects.requireNonNull(bytes, "byte array").clone());
    }

    public byte[] toJava() {
        return data.clone();
    }

    public long length() {
        return data.length;
    }

    public long byteAt(long index) {
        if (index < 0 || index >= data.length) {
            throw new IndexOutOfBoundsException("Bytes index " + index + " is out of bounds for length " + data.length);
        }
        return Byte.toUnsignedInt(data[(int) index]);
    }

    public SprigBytes slice(long start, long end) {
        if (start < 0 || end < start || end > data.length) {
            throw new IndexOutOfBoundsException("Bytes slice [" + start + ", " + end
                    + ") is out of bounds for length " + data.length);
        }
        if (start == 0 && end == data.length) return this;
        return new SprigBytes(Arrays.copyOfRange(data, (int) start, (int) end));
    }

    @Override public boolean equals(Object other) {
        return this == other || other instanceof SprigBytes bytes && Arrays.equals(data, bytes.data);
    }

    @Override public int hashCode() {
        return Arrays.hashCode(data);
    }

    @Override public String toString() {
        return "Bytes(" + data.length + ")";
    }
}
