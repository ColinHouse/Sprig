package sprig.compiler.jvm;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.ForwardingJavaFileObject;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import sprig.compiler.diag.Span;

/** Give javac's program classes a JSR-45 Sprig stratum. Keep the original Java line table. */
public final class SourceMaps extends ForwardingJavaFileManager<StandardJavaFileManager> {
    private final Map<Path, byte[]> maps = new HashMap<>();

    SourceMaps(StandardJavaFileManager files, Map<Path, Map<Integer, Span>> lines,
               Map<Path, String> uris) throws IOException {
        super(files);
        for (var entry : lines.entrySet()) {
            Path java = entry.getKey();
            String map = text(java, uris.get(java), entry.getValue());
            if (!map.isEmpty()) maps.put(java.normalize(), modifiedUtf8(map));
        }
    }

    /** Also part of the javac cache key. A blank line can move a breakpoint without changing Java. */
    public static String text(Path java, String uri, Map<Integer, Span> lines) {
        if (uri == null || lines == null || lines.isEmpty()) return "";
        String source = Path.of(URI.create(uri)).getFileName().toString();
        if (source.contains("\n") || source.contains("\r")) return "";
        var map = new StringBuilder("SMAP\n").append(java.getFileName())
                .append("\nSprig\n*S Sprig\n*F\n+ 1 ").append(source).append('\n')
                .append(source).append("\n*L\n");
        lines.forEach((line, span) -> map.append(span.startLine + 1).append("#1:").append(line).append('\n'));
        return map.append("*E\n").toString();
    }

    // Each UTF-16 code unit needs at most three bytes. Use bounded chunks
    // because writeUTF has a u2 length and SourceDebugExtension has a u4.
    private static byte[] modifiedUtf8(String map) throws IOException {
        var result = new ByteArrayOutputStream(map.length());
        var chunk = new ByteArrayOutputStream();
        var data = new DataOutputStream(chunk);
        for (int start = 0; start < map.length();) {
            int end = Math.min(map.length(), start + 0xffff / 3);
            data.writeUTF(map.substring(start, end));
            result.write(chunk.toByteArray(), 2, chunk.size() - 2);
            chunk.reset();
            start = end;
        }
        return result.toByteArray();
    }

    @Override public JavaFileObject getJavaFileForOutput(Location where, String name,
            JavaFileObject.Kind kind, FileObject sibling) throws IOException {
        var file = super.getJavaFileForOutput(where, name, kind, sibling);
        // javac supplies the source as sibling even for local and anonymous classes.
        if (sibling == null || kind != JavaFileObject.Kind.CLASS) return file;
        byte[] map = maps.get(Path.of(sibling.toUri()).normalize());
        if (map == null) return file;
        return new ForwardingJavaFileObject<>(file) {
            @Override public OutputStream openOutputStream() {
                return new ByteArrayOutputStream() {
                    @Override public void close() throws IOException {
                        try (var out = new DataOutputStream(file.openOutputStream())) {
                            writeMapped(out, toByteArray(), map);
                        }
                    }
                };
            }
        };
    }

    // JDK 21 has no standard class-file API. Append a UTF8 constant and
    // a class attribute without changing any existing index or method byte.
    private static void writeMapped(DataOutputStream out, byte[] bytes, byte[] map) throws IOException {
        var raw = new ByteArrayInputStream(bytes);
        var in = new DataInputStream(raw);
        in.skipNBytes(8); // magic, minor, major
        int count = in.readUnsignedShort();
        ClassFilePool.read(in, count, null);
        int poolEnd = bytes.length - raw.available();
        in.skipNBytes(6); // access, this, super
        in.skipNBytes(2L * in.readUnsignedShort());
        skipMembers(in); // fields
        skipMembers(in); // methods
        int attributes = bytes.length - raw.available();
        int size = in.readUnsignedShort();
        if (count == 0xffff || size == 0xffff) {
            out.write(bytes); // no room for optional debug metadata
            return;
        }
        out.write(bytes, 0, 8);
        out.writeShort(count + 1);
        out.write(bytes, 10, poolEnd - 10);
        out.writeByte(1);
        out.writeUTF("SourceDebugExtension");
        out.write(bytes, poolEnd, attributes - poolEnd);
        out.writeShort(size + 1);
        raw.transferTo(out);
        out.writeShort(count);
        out.writeInt(map.length);
        out.write(map);
    }

    private static void skipMembers(DataInputStream in) throws IOException {
        int members = in.readUnsignedShort();
        for (int i = 0; i < members; i++) {
            in.skipNBytes(6);
            int attributes = in.readUnsignedShort();
            for (int j = 0; j < attributes; j++) {
                in.skipNBytes(2);
                in.skipNBytes(Integer.toUnsignedLong(in.readInt()));
            }
        }
    }
}
