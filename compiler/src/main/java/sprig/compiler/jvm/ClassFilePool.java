package sprig.compiler.jvm;

import java.io.DataInputStream;
import java.io.IOException;

/** Walk the constant pool, retaining strings only for readers that need them. */
final class ClassFilePool {
    private ClassFilePool() {}

    static void read(DataInputStream in, int count, String[] utf8) throws IOException {
        for (int i = 1; i < count; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1 -> {
                    if (utf8 == null) in.skipNBytes(in.readUnsignedShort());
                    else utf8[i] = in.readUTF();
                }
                case 3, 4, 9, 10, 11, 12, 17, 18 -> in.readInt();
                case 5, 6 -> {
                    in.readLong();
                    i++; // long and double occupy two entries
                }
                case 7, 8, 16, 19, 20 -> in.readUnsignedShort();
                case 15 -> in.skipNBytes(3);
                default -> throw new IOException("unknown constant pool tag " + tag);
            }
        }
    }
}
