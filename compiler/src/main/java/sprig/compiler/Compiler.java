package sprig.compiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.Phase;
import sprig.compiler.diag.Span;
import sprig.compiler.front.AstBuilder;
import sprig.compiler.front.ParserFrontend;
import sprig.compiler.sem.NameResolver;
import sprig.compiler.sem.TypeChecker;

/**
 * Compiler driver: loads the module closure, then runs name resolution followed
 * by static type checking. Code generation is a separate phase over the result.
 */
public final class Compiler {
    private final Diagnostics diagnostics;
    private final Set<String> loadedSyntaxOnly = new LinkedHashSet<>();

    public Compiler(Diagnostics diagnostics) {
        this.diagnostics = diagnostics;
    }

    /** Parse one file without semantics (used by the syntax test tier). */
    public Module parseOnly(Path file) throws IOException {
        return parseOnly(file, ParserFrontend.readSource(file));
    }

    public Module parseOnly(Path file, String source) {
        var tree = ParserFrontend.parse(file, file.toUri().toString(), source, diagnostics);
        if (diagnostics.hasErrors()) {
            return null;
        }
        AstBuilder builder = new AstBuilder(file.toUri().toString(), diagnostics);
        return builder.build(file, tree);
    }

    public Compilation compile(Path mainFile) throws IOException {
        return compile(mainFile, null);
    }

    /** For test --against, substitute only the old clauses before name resolution.
     * No imports, initializers, default arguments or body from the baseline execute. */
    public Compilation compile(Path mainFile, Decl.Func previous) throws IOException {
        Map<Path, Module> modules = new LinkedHashMap<>();
        List<Module> order = new ArrayList<>();
        load(mainFile.toAbsolutePath().normalize(), modules, order, new ArrayList<>());
        Module main = modules.get(mainFile.toAbsolutePath().normalize());
        if (main != null && previous != null && !diagnostics.hasErrors()) {
            Decl.Func now = main.findFunction(previous.name);
            if (now != null) {
                List<sprig.compiler.ast.Stmt> body = new ArrayList<>();
                body.addAll(previous.contracts());
                for (var stmt : now.body) {
                    if (!(stmt instanceof sprig.compiler.ast.Stmt.Contract)) body.add(stmt);
                }
                var checked = new Decl.Func(now.name, now.params, now.returnTypeRef, now.throwsRefs, body);
                checked.nameSpan = now.nameSpan;
                checked.span = now.span;
                checked.rethrows = now.rethrows;
                main.decls.set(main.decls.indexOf(now), checked);
            }
        }
        // A recoverable front-end error (an if expression still missing its else)
        // keeps a well-formed AST, so the later phases run on it for the editor;
        // the program still does not compile.
        if (main == null || diagnostics.hasBlockingErrors()) {
            return new Compilation(main, order, Compilation.Stage.LOADED);
        }
        for (Module module : order) {
            new NameResolver(diagnostics).declare(module);
        }
        if (diagnostics.hasBlockingErrors()) {
            return new Compilation(main, order, Compilation.Stage.DECLARED);
        }
        for (Module module : order) {
            NameResolver resolver = new NameResolver(diagnostics);
            resolver.resolveBodies(module);
        }
        if (diagnostics.hasBlockingErrors()) {
            return new Compilation(main, order, Compilation.Stage.RESOLVED);
        }
        TypeChecker checker = new TypeChecker(diagnostics);
        for (Module module : order) {
            checker.check(module);
        }
        return new Compilation(main, order, Compilation.Stage.CHECKED);
    }

    /**
     * Unsaved editor buffers: a module whose absolute path is a key is read
     * from this map instead of the file system. Paths must be absolute and
     * normalized.
     */
    private Map<Path, String> overlays = Map.of();

    public Compiler setOverlays(Map<Path, String> overlays) {
        this.overlays = Map.copyOf(overlays);
        return this;
    }

    private Module parseFile(Path file) throws IOException {
        String overlay = overlays.get(file);
        String text = overlay != null ? overlay : ParserFrontend.readSource(file);
        String uri = overlay != null ? file.toUri().toString() : file.toAbsolutePath().toUri().toString();
        var tree = ParserFrontend.parse(file, uri, text, diagnostics);
        if (diagnostics.hasErrors()) {
            // ANTLR error recovery can leave incomplete parse trees whose child
            // nodes are absent (e.g. `let x = ` has no expression). Never hand
            // such a tree to the AST builder: report the lexical/syntax
            // diagnostics and stop this module's front end here.
            return new Module(file, file.toUri().toString(), List.of());
        }
        AstBuilder builder = new AstBuilder(file.toUri().toString(), diagnostics);
        Module module = builder.build(file, tree);
        module.source = text;
        return module;
    }

    private Module load(Path abs, Map<Path, Module> modules, List<Module> order, List<Path> stack)
            throws IOException {
        Module existing = modules.get(abs);
        if (existing != null) {
            return existing;
        }
        if (stack.contains(abs)) {
            StringBuilder cycle = new StringBuilder();
            for (Path path : stack) {
                cycle.append(path.getFileName()).append(" -> ");
            }
            cycle.append(abs.getFileName());
            diagnostics.add(Diagnostic.error(Codes.NAME_IMPORT_CYCLE, Phase.NAME,
                    "Circular module import: " + cycle, abs.toUri().toString(), null));
            return null;
        }
        if (!overlays.containsKey(abs) && !Files.isRegularFile(abs)) {
            diagnostics.add(Diagnostic.error(Codes.NAME_IMPORT, Phase.NAME,
                    "Cannot find imported module: " + abs, abs.toUri().toString(), null));
            return null;
        }
        stack.add(abs);
        Module module = parseFile(abs);
        for (Decl.Import imp : module.imports) {
            String alias = sprig.compiler.sem.ImportNames.aliasFor(imp);
            if (imp.fileImport) {
                Path dependency = resolveFileImport(abs, imp.pathOrClass, importResolver, diagnostics, module.uri, imp.span);
                if (dependency != null) {
                    Module dependencyModule = load(dependency, modules, order, stack);
                    if (dependencyModule != null && alias != null) {
                        module.importedModules.put(alias, dependencyModule);
                        module.dependencyClosure.put(dependency, dependencyModule);
                    }
                }
            } else {
                Class<?> clazz = loadJavaClass(imp.pathOrClass);
                if (clazz == null) {
                    diagnostics.add(Diagnostic.error(Codes.JVM_CLASS, Phase.JVM,
                            "Cannot load Java class '" + imp.pathOrClass + "'",
                            module.uri, imp.span)
                            .withHint("Check the class name and the compile classpath."));
                } else if (clazz.getPackageName().isEmpty()) {
                    // Generated code lives in a named package (sprig.user, or a
                    // project's own below it), and Java forbids referencing a type
                    // from the unnamed package there. Reject the import now instead
                    // of failing later inside javac.
                    diagnostics.add(Diagnostic.error(Codes.JVM_CLASS, Phase.JVM,
                            "Java class '" + clazz.getName() + "' is in the unnamed package "
                                    + "and cannot be referenced from generated Sprig code",
                            module.uri, imp.span)
                            .withHint("Move the Java class into a named package."));
                } else {
                    sprig.compiler.jvm.JvmDeprecation.warnImport(diagnostics, clazz, module.uri, imp.span);
                    if (alias != null) {
                        module.javaImports.put(alias, clazz);
                    }
                }
            }
        }
        stack.remove(stack.size() - 1);
        modules.put(abs, module);
        order.add(module);
        return module;
    }

    /** Both a cold compile and a cached run must use today's exports and actual import targets. */
    public static Path resolveFileImport(Path from, String spec, FileImportResolver resolver,
                                         Diagnostics diagnostics, String uri, Span span) {
        if (spec.startsWith("@std/")) {
            return sprig.compiler.project.StdLibrary.resolve(spec, diagnostics, uri, span);
        }
        if (resolver != null) return resolver.resolve(from, spec, diagnostics, uri, span);
        Path base = from.getParent() == null ? Path.of(".") : from.getParent();
        return base.resolve(spec).normalize().toAbsolutePath();
    }

    /** Resolves a file import in project context (package deps, exports). */
    public interface FileImportResolver {
        Path resolve(Path fromFile, String spec, Diagnostics diagnostics, String uri, Span span);
    }

    private FileImportResolver importResolver;

    public Compiler setImportResolver(FileImportResolver resolver) {
        this.importResolver = resolver;
        return this;
    }

    /**
     * The entries of a {@code --classpath-file}: one JAR or directory per
     * line, in order, blank lines and {@code #} comments ignored. A build
     * tool's classpath of several hundred JARs exceeds the Windows
     * command-line limit as one argument, so it is handed over this way.
     */
    public static java.util.List<String> readClasspathFile(java.nio.file.Path listing) throws java.io.IOException {
        java.util.List<String> entries = new java.util.ArrayList<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(listing, java.nio.charset.StandardCharsets.UTF_8)) {
                String entry = line.strip();
                if (!entry.isEmpty() && !entry.startsWith("#")) {
                    entries.add(entry);
                }
            }
        } catch (java.io.IOException e) {
            throw new java.io.IOException("--classpath-file could not be read: " + listing, e);
        }
        return entries;
    }

    /** Loads a class without running static initializers. */
    public static Class<?> loadJavaClass(String name) {
        String candidate = name;
        while (true) {
            try {
                return Class.forName(candidate, false, sprig.compiler.jvm.JvmClasspath.loader());
            } catch (ClassNotFoundException | LinkageError e) {
                int dot = candidate.lastIndexOf('.');
                if (dot < 0) {
                    return null;
                }
                candidate = candidate.substring(0, dot) + "$" + candidate.substring(dot + 1);
            }
        }
    }
}
