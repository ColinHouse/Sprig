package sprig.compiler.cli;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import sprig.compiler.Compilation;
import sprig.compiler.Compiler;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.Span;
import sprig.compiler.front.ParserFrontend;
import sprig.compiler.gen.JavaGenerator;
import sprig.compiler.project.DependencyResolver;
import sprig.compiler.sem.ImportNames;

/**
 * A successful, warning-free compile records its inputs and source maps next to
 * its classes. Look only in the bounded javac cache, so pruning a class tree
 * also discards its index. No Java object deserialization or saved source text.
 */
final class RunCache {
    record Hit(Path classes, JavaGenerator.Output output, String mainNote) {}

    private static final String MANIFEST = "sprig-run.bin";
    private static final int MAX_BYTES = 16 << 20;
    private final Path root;
    private final DependencyResolver.Result graph;
    private final String identity;

    private RunCache(Path root, DependencyResolver.Result graph, String identity) {
        this.root = root;
        this.graph = graph;
        this.identity = identity;
    }

    static RunCache open(Path root, Path entry, DependencyResolver.Result graph,
                         String runtime, String classpath) {
        try {
            MessageDigest key = MessageDigest.getInstance("SHA-256");
            JavacCache.feed(key, "sprig-run-v1");
            JavacCache.feed(key, entry.toAbsolutePath().normalize().toString());
            JavacCache.feed(key, System.getProperty("java.home"));
            JavacCache.feed(key, System.getProperty("java.runtime.version"));
            JavacCache.feed(key, System.getProperty("sprig.home"));
            JavacCache.feed(key, runtime);
            JavacCache.feed(key, classpath);
            // A rebuild can change the frontend without changing compilerVersion.
            Path jar = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!Files.isRegularFile(jar)) return null;
            JavacCache.feedFile(key, jar);
            if (graph != null) {
                for (DependencyResolver.Package pkg : graph.packages) {
                    JavacCache.feed(key, pkg.sourceRoot.toString());
                    JavacCache.feed(key, pkg.manifestSha);
                }
                JavacCache.feedFile(key, graph.root.root.resolve("sprig.lock"));
            }
            return new RunCache(root, graph, HexFormat.of().formatHex(key.digest()));
        } catch (Exception unavailable) {
            return null;
        }
    }

    Hit lookup() {
        if (!Files.isDirectory(root)) return null;
        try (var entries = Files.list(root)) {
            for (Path entry : entries.toList()) {
                String key = entry.getFileName().toString();
                if (key.length() != 64 || !Files.isRegularFile(entry.resolve(MANIFEST))) continue;
                Hit hit = read(key, entry.resolve(MANIFEST));
                if (hit != null) return hit;
            }
        } catch (IOException | RuntimeException unavailable) {
            // An unreadable cache is just a cold run.
        }
        return null;
    }

    private Hit read(String key, Path manifest) {
        try (var file = new DataInputStream(new BufferedInputStream(Files.newInputStream(manifest), 512))) {
            // Read only a short header for unrelated programs. A rebuild of
            // identical Java replaces the manifest rather than growing a list.
            if (!identity.equals(file.readUTF()) || !key.equals(file.readUTF())) return null;
            byte[] bytes = file.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES || bytes.length <= 32) return null;
            int end = bytes.length - 32;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(bytes, 0, end);
            if (!MessageDigest.isEqual(digest.digest(), Arrays.copyOfRange(bytes, end, bytes.length))) return null;
            var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, end));
            int modules = count(in);
            Diagnostics diagnostics = new Diagnostics();
            for (int i = 0; i < modules; i++) {
                Path path = Path.of(in.readUTF());
                JavacCache.feedFile(digest, path);
                if (!MessageDigest.isEqual(in.readNBytes(32), digest.digest())) return null;
                // A symlink or a package can point elsewhere even when the old
                // file still exists. Re-resolve imports with the current graph.
                for (int n = count(in); n > 0; n--) {
                    Path target = Compiler.resolveFileImport(path, in.readUTF(), graph, diagnostics,
                            path.toUri().toString(), null);
                    if (target == null || !target.equals(Path.of(in.readUTF()))) return null;
                }
            }
            if (modules == 0 || !diagnostics.all().isEmpty()) return null;
            JavaGenerator.Output output = new JavaGenerator.Output();
            output.mainClass = in.readUTF();
            String note = in.readUTF();
            for (int n = count(in); n > 0; n--) {
                String source = in.readUTF();
                output.uris.put(source, in.readUTF());
                Map<Integer, Span> lines = new LinkedHashMap<>();
                for (int m = count(in); m > 0; m--) {
                    lines.put(in.readInt(), new Span(in.readInt(), in.readInt(), in.readInt(),
                            in.readInt(), in.readInt(), in.readInt()));
                }
                output.lineMaps.put(source, lines);
            }
            if (in.available() != 0) return null;
            Path classes = JavacCache.lookup(root, key);
            return classes == null ? null : new Hit(classes, output, note.isEmpty() ? null : note);
        } catch (Exception stale) {
            return null;
        }
    }

    private static int count(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > in.available()) throw new IOException("Invalid run cache record count");
        return count;
    }

    void store(String key, Compilation compilation, JavaGenerator.Output output, String note) {
        if (key == null || JavacCache.lookup(root, key) == null) return;
        Path temp = null;
        try {
            var data = new ByteArrayOutputStream();
            var out = new DataOutputStream(data);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            out.writeInt(compilation.modules.size());
            for (Module module : compilation.modules) {
                out.writeUTF(module.path.toString());
                JavacCache.feedFile(digest, module.path);
                // Never associate classes with a change made while javac ran.
                if (!module.source.equals(ParserFrontend.readSource(module.path))) return;
                out.write(digest.digest());
                var imports = module.imports.stream().filter(imp -> imp.fileImport).toList();
                out.writeInt(imports.size());
                for (Decl.Import imp : imports) {
                    Module target = module.importedModules.get(ImportNames.aliasFor(imp));
                    if (target == null) return;
                    out.writeUTF(imp.pathOrClass);
                    out.writeUTF(target.path.toString());
                }
            }
            out.writeUTF(output.mainClass);
            out.writeUTF(note == null ? "" : note);
            out.writeInt(output.lineMaps.size());
            for (var source : output.lineMaps.entrySet()) {
                out.writeUTF(source.getKey());
                out.writeUTF(output.uris.get(source.getKey()));
                out.writeInt(source.getValue().size());
                for (var line : source.getValue().entrySet()) {
                    Span span = line.getValue();
                    out.writeInt(line.getKey());
                    out.writeInt(span.startLine);
                    out.writeInt(span.startColumn);
                    out.writeInt(span.endLine);
                    out.writeInt(span.endColumn);
                    out.writeInt(span.startOffset);
                    out.writeInt(span.endOffset);
                }
                if (data.size() > MAX_BYTES - 32) return;
            }
            out.write(digest.digest(data.toByteArray()));
            Path entry = root.resolve(key);
            temp = Files.createTempFile(entry, "run-", ".tmp");
            try (var file = new DataOutputStream(Files.newOutputStream(temp))) {
                file.writeUTF(identity);
                file.writeUTF(key);
                data.writeTo(file);
            }
            Files.move(temp, entry.resolve(MANIFEST), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temp = null;
        } catch (Exception unavailable) {
            // Cache I/O is optional, including atomic moves.
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); } catch (IOException ignored) { }
            }
        }
    }
}
