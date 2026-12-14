package sprig.compiler.cli;

import java.io.ByteArrayOutputStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The modes of a bundle archive with more entries than a ZIP directory counts
 * in 16 bits. Such an archive ends in ZIP64 records, and its plain end record
 * holds 0xFFFF and 0xFFFFFFFF where the count and the directory's offset
 * stand; reading that offset as a position once ended the build with an
 * IndexOutOfBoundsException. check_bundle.py compiles and runs this.
 */
public final class ArchiveModesProbe {
    public static void main(String[] args) throws Exception {
        int count = 70_000;
        List<Integer> modes = new ArrayList<>();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(buffer)) {
            for (int i = 0; i < count; i++) {
                out.putNextEntry(new ZipEntry(String.format("entry%05d", i)));
                out.closeEntry();
                modes.add(0100000 | (i % 2 == 0 ? 0755 : 0644));
            }
        }
        byte[] bytes = buffer.toByteArray();
        BundleCommand.applyUnixModes(bytes, modes);
        Path archive = Path.of(args[0]);
        Files.write(archive, bytes);
        try (FileSystem zip = FileSystems.newFileSystem(archive, Map.of("enablePosixFileAttributes", true))) {
            for (int i : new int[] {0, 1, 65_534, 65_535, 65_536, count - 2, count - 1}) {
                Set<PosixFilePermission> permissions =
                        Files.getPosixFilePermissions(zip.getPath(String.format("entry%05d", i)));
                boolean executable = permissions.contains(PosixFilePermission.OWNER_EXECUTE);
                if (executable != (i % 2 == 0)) {
                    throw new AssertionError("entry " + i + " has " + permissions);
                }
            }
        }
        System.out.println(count + " entries: modes kept");
    }
}
