package sprig.runtime.host;

import java.io.IOException;
import java.nio.file.Path;

public final class RemovalGuard {
    public static void main(String[] args) throws IOException {
        Path here = Path.of("").toRealPath();
        for (Path candidate : new Path[]{here.getRoot(), here, here.getParent()}) {
            try {
                HostFiles.removableDirectory(candidate.toString());
                throw new AssertionError("allowed " + candidate);
            } catch (HostFiles.Failure expected) {
                // No call to the mutating operation on a real root or ancestor.
            }
        }
    }
}
