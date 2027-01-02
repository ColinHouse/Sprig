package sprig.compiler.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Token;
import sprig.compiler.Compilation;
import sprig.compiler.Compiler;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.ast.Stmt;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.parser.SprigLexer;
import sprig.compiler.project.DependencyResolver;
import sprig.compiler.types.ClassType;
import sprig.compiler.types.EnumType;
import sprig.compiler.types.ListType;
import sprig.compiler.types.Type;
import sprig.runtime.test.ContractProbe;

/** Opt-in generation and baseline selection for the normal project test runner. */
final class ContractTests {
    private ContractTests() {}

    static final class Invalid extends Exception {
        Invalid(String message) { super(message); }
    }

    record Target(Request request, String name, Decl.Func previous) {
        Diagnostic locate(Diagnostic error, Map<String, Object> details) {
            if (previous == null || !name.equals(details.get("function"))) return error;
            // A range from the old revision must not underline a line of
            // the working copy that may now contain unrelated code.
            String uri = request.against.equals("HEAD") ? null
                    : Path.of(request.against).toAbsolutePath().normalize().toUri().toString();
            return Diagnostic.error(error.code, error.phase, error.message, uri, error.span)
                    .withHint(error.hint).withData(error.data);
        }
    }

    static final class Request {
        boolean enabled;
        private long seed;
        private int samples = ContractProbe.DEFAULT_SAMPLES;
        private int start;
        private final Set<String> flags = new LinkedHashSet<>();
        String against;
        private Path save;
        private boolean saved;

        void option(String key, String value) {
            if (!flags.add(key) || value.isBlank()) throw new IllegalArgumentException();
            switch (key) {
                case "--seed" -> seed = Long.parseLong(value);
                case "--samples" -> samples = Integer.parseInt(value);
                case "--replay" -> start = Integer.parseInt(value);
                case "--against" -> against = value;
                case "--save" -> save = Path.of(value).toAbsolutePath().normalize();
                default -> throw new IllegalArgumentException();
            }
        }

        String validate() {
            if (!enabled && !flags.isEmpty()) return "Contract search options need --contracts";
            if (samples < 1 || samples > ContractProbe.MAX_SAMPLES) return "--samples must be 1 to 100000";
            if (start < 0 || start >= ContractProbe.MAX_SAMPLES) return "--replay must be a sample index from 0 to 99999";
            if (flags.contains("--replay")) {
                if (flags.contains("--samples")) return "Choose --replay or --samples";
                samples = 1;
            }
            return null;
        }

        List<Target> select(Path source, Path testsRoot, String filter, List<Map<String, Object>> changes)
                throws IOException, Invalid {
            if (!Files.isRegularFile(source) || !source.toString().endsWith(".spr"))
                throw new Invalid("Give --contracts one .spr module in the project.");
            Module now = parse(source, null);
            Module old = against == null ? null : against.equals("HEAD")
                    ? parse(source, "HEAD") : parse(Path.of(against).toAbsolutePath().normalize(), null);
            Set<String> names = new LinkedHashSet<>();
            for (Decl decl : now.decls) if (candidate(decl)) names.add(decl.name);
            if (old != null) for (Decl decl : old.decls) if (candidate(decl)) names.add(decl.name);
            List<Target> targets = new ArrayList<>();
            for (String name : names) {
                if (filter != null && !filter.equals(name)) continue;
                Decl.Func current = now.findFunction(name);
                Decl.Func prior = old == null ? null : old.findFunction(name);
                if (current == null || current.modulePrivate)
                    throw new Invalid("Baseline function '" + name + "' is missing or no longer public.");
                if (current.isGeneric() || current.rethrows || !current.throwsRefs.isEmpty())
                    throw new Invalid("Supply explicit tests for generic or throwing function '" + name + "'.");
                List<String> before = rules(prior);
                List<String> after = rules(current);
                if (!after.isEmpty()) targets.add(new Target(this, name, null));
                if (old == null) continue;
                if (!before.isEmpty() && !compatible(prior, current))
                    throw new Invalid("Cannot apply the old contract to the changed signature of '" + name + "'.");
                if (!before.equals(after)) {
                    changes.add(change(name, before, after));
                    if (!before.isEmpty()) {
                        String prefix = against.equals("HEAD") ? "HEAD:" : "";
                        for (var clause : prior.contracts()) clause.sourceName = prefix + old.path.getFileName();
                        targets.add(new Target(this, name, prior));
                    }
                }
            }
            if (targets.isEmpty()) throw new Invalid("No public function with an executable contract"
                    + (filter == null ? "." : " named '" + filter + "'."));
            if (save != null) {
                if (targets.stream().map(Target::name).distinct().count() != 1)
                    throw new Invalid("Select one function with --filter before saving.");
                if (!testsRoot.equals(save.getParent()) || !save.toString().endsWith(".spr")
                        || Files.exists(save, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(testsRoot))
                    throw new Invalid("--save needs a new .spr file directly under tests/.");
            }
            return targets;
        }

        // Called by the single consumer in discovery order, independently of
        // worker completion order. Save the first reproducible case only.
        void saveRegression(Path root, Map<String, Object> data) {
            if (save == null || saved || !(data.get("regression") instanceof String regression)) return;
            saved = true;
            try {
                Files.createDirectories(save.getParent());
                Files.writeString(save, regression, StandardOpenOption.CREATE_NEW);
                data.put("saved", root.relativize(save).toString().replace('\\', '/'));
            } catch (IOException e) {
                data.put("exportError", "Cannot create " + save + ": " + e.getMessage());
            }
        }
    }

    // Read a local blob directly. Do not check out files or execute an old program.
    private static String blob(Path source, String ref) throws IOException, Invalid {
        ProcessBuilder git = new ProcessBuilder("git", "cat-file", "blob", ref + ":./" + source.getFileName())
                .directory(source.getParent().toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        git.environment().put("GIT_NO_LAZY_FETCH", "1");
        Process child = git.start();
        try (var bytes = child.getInputStream()) {
            String text = new String(bytes.readAllBytes(), StandardCharsets.UTF_8);
            if (child.waitFor() != 0) throw new Invalid("No local " + ref + " version of " + source.getFileName());
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Invalid("Interrupted while reading baseline");
        } finally {
            child.destroy();
        }
    }

    static Module parse(Path path, String revision) throws IOException, Invalid {
        if (!Files.isRegularFile(path)) throw new Invalid("Missing contract source " + path);
        Diagnostics diagnostics = new Diagnostics();
        Compiler compiler = new Compiler(diagnostics);
        Module module = revision == null ? compiler.parseOnly(path) : compiler.parseOnly(path, blob(path, revision));
        if (module == null || diagnostics.hasErrors())
            throw new Invalid("Cannot read contracts in " + path + ": " + diagnostics.all().get(0).format());
        return module;
    }

    static boolean candidate(Decl decl) {
        return decl instanceof Decl.Func f && !f.modulePrivate && !f.contracts().isEmpty();
    }

    static boolean compatible(Decl.Func old, Decl.Func current) {
        if (old.isGeneric() || !old.returnTypeRef.display().equals(current.returnTypeRef.display())
                || old.params.size() != current.params.size()) return false;
        for (int i = 0; i < old.params.size(); i++) {
            var a = old.params.get(i);
            var b = current.params.get(i);
            if (!a.name.equals(b.name) || !a.typeRef.display().equals(b.typeRef.display())) return false;
        }
        return true;
    }

    static List<String> rules(Decl.Func func) {
        if (func == null) return List.of();
        return func.contracts().stream().map(c -> c.keyword() + " " + c.text).toList();
    }

    static Map<String, Object> change(String name, List<String> before, List<String> after) {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("function", name);
        change.put("before", before);
        change.put("after", after);
        change.put("removed", without(before, after));
        change.put("added", without(after, before));
        return change;
    }

    private static List<String> without(List<String> from, List<String> other) {
        List<String> out = new ArrayList<>(from);
        for (String entry : other) out.remove(entry);
        return out;
    }

    static Map<String, String> environment(Path temporary, Target target) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("SPRIG_TEST_TMPDIR", temporary.toString());
        if (target != null) {
            env.put("SPRIG_TEST_SEED", Long.toString(target.request.seed));
            env.put("SPRIG_TEST_START", Integer.toString(target.request.start));
            env.put("SPRIG_TEST_SAMPLES", Integer.toString(target.request.samples));
        }
        return env;
    }

    static Map<String, Object> read(Path temp, Target target, Compilation compilation,
                                    DependencyResolver.Result graph, Path root, int exit, boolean timedOut)
            throws IOException {
        Path file = temp.getParent().resolve("contract.properties");
        if (timedOut) return Map.of();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            if (target != null && exit == 0) return Map.of("problem", "Contract search ended without a report.");
            return Map.of();
        }
        Properties props = new Properties();
        if (Files.size(file) > 262144) return Map.of("problem", "Contract report too large.");
        try (var in = Files.newInputStream(file)) {
            props.load(in);
        } catch (IllegalArgumentException e) {
            return Map.of("problem", "Invalid contract report.");
        }
        Map<String, Object> data = new TreeMap<>();
        Map<String, String> inputs = new TreeMap<>();
        for (String key : props.stringPropertyNames()) {
            String value = props.getProperty(key);
            if (key.startsWith("input.")) inputs.put(key.substring(6), value);
            else if (!key.startsWith("arg.")) {
                switch (key) {
                    case "seed", "sample", "attempts", "budget", "checked", "rejected", "omitted" -> {
                        try {
                            data.put(key, Long.parseLong(value));
                        } catch (NumberFormatException e) {
                            return Map.of("problem", "Invalid contract count.");
                        }
                    }
                    default -> data.put(key, value);
                }
            }
        }
        if (!inputs.isEmpty()) data.put("inputs", inputs);
        if (target != null && data.containsKey("smallest") && exit != 0) {
            Path save = target.request.save;
            Path location = save != null ? save : root.resolve("tests/example.spr");
            List<String> args = new ArrayList<>();
            for (int i = 0; i < compilation.main.findFunction(target.name).params.size(); i++)
                args.add(props.getProperty("arg." + i));
            String regression = regression(location, compilation.main, target.name, args);
            Diagnostics diagnostics = new Diagnostics();
            new Compiler(diagnostics).setImportResolver(graph).setOverlays(Map.of(location, regression)).compile(location);
            if (diagnostics.hasErrors()) {
                data.put("exportError", diagnostics.all().get(0).format());
            } else {
                data.put("regression", regression);
            }
        }
        return data;
    }

    private static String typeName(Type t, String alias) {
        Type base = t.nonNull();
        String name = base instanceof ListType list ? "List[" + typeName(list.element, alias) + "]"
                : base instanceof EnumType || base instanceof ClassType ? alias + "." + base.display() : base.display();
        return t.isNullable() ? name + "?" : name;
    }

    // The saved test is a different module. Qualify enums and globals, leaving
    // strings, member names and parameter references exactly as written.
    private static String qualify(String source, Module module, String alias, List<String> parameters) {
        var lexer = new SprigLexer(CharStreams.fromString(source));
        StringBuilder out = new StringBuilder();
        int last = 0;
        var tokens = lexer.getAllTokens().stream().filter(t -> t.getChannel() == Token.DEFAULT_CHANNEL).toList();
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            boolean member = i > 0 && tokens.get(i - 1).getType() == SprigLexer.DOT;
            boolean fieldLabel = i + 1 < tokens.size() && tokens.get(i + 1).getType() == SprigLexer.ASSIGN;
            if (token.getType() == SprigLexer.IDENT && !member && !fieldLabel
                    && !parameters.contains(token.getText()) && (module.findType(token.getText()) instanceof Decl.EnumDecl
                        || module.findType(token.getText()) instanceof Decl.ClassDecl
                        || module.scope.topVars.containsKey(token.getText()))) {
                int offset = source.offsetByCodePoints(0, token.getStartIndex());
                out.append(source, last, offset).append(alias).append('.');
                last = offset;
            }
        }
        return out.append(source, last, source.length()).toString();
    }

    static String regression(Path file, Module module, String name, List<String> witnesses) {
        String path = file.getParent().relativize(module.path).toString().replace('\\', '/');
        if (!path.startsWith(".")) path = "./" + path;
        Decl.Func func = module.findFunction(name);
        List<String> args = func.params.stream().map(param -> param.name).toList();
        String alias = "subject";
        while (args.contains(alias)) alias += "_";
        StringBuilder text = new StringBuilder("import \"").append(path).append("\" as ").append(alias).append("\n\n");
        List<String> params = new ArrayList<>();
        List<String> values = new ArrayList<>();
        for (int i = 0; i < func.params.size(); i++) {
            Decl.Param param = func.params.get(i);
            params.add(param.name + ": " + typeName(param.type, alias));
            values.add(qualify(witnesses.get(i), module, alias, List.of()));
        }
        // Keep entry facts in scope for the call. Joining the guarantees
        // with short-circuiting and preserves facts such as result != null
        // without imposing any spelling on the inferred return type.
        text.append("func regression(").append(String.join(", ", params)).append(") -> Unit:\n");
        List<String> post = new ArrayList<>();
        List<String> visible = new ArrayList<>(args);
        if (func.resultSymbol != null) visible.add("result");
        for (Stmt.Contract clause : func.contracts()) {
            if (clause.post) post.add(qualify(clause.text, module, alias, visible));
            else text.append("    requires ").append(qualify(clause.text, module, alias, args)).append("\n");
        }
        text.append("    ");
        if (func.resultSymbol != null) text.append("let result = ");
        text.append(alias).append(".").append(name).append("(").append(String.join(", ", args)).append(")\n");
        if (!post.isEmpty()) {
            String test = post.size() == 1 ? post.get(0) : "(" + String.join(") and (", post) + ")";
            text.append("    assert(").append(test).append(")\n");
        }
        text.append("\nregression(").append(String.join(", ", values)).append(")\n");
        return text.toString();
    }

    static void printChanges(List<Map<String, Object>> changes) {
        for (var change : changes) {
            System.out.println("Changed contract for " + change.get("function"));
            System.out.println("  before " + change.get("before"));
            System.out.println("  after  " + change.get("after"));
        }
    }

    static void printReport(Map<String, Object> data) {
        if (data.containsKey("checked"))
            System.out.println("  " + data.get("checked") + " checked, " + data.get("rejected") + " rejected");
        if (data.containsKey("inputs"))
            System.out.println("  " + data.get("inputs") + (data.containsKey("result") ? " -> " + data.get("result") : ""));
        if (data.containsKey("smallest")) {
            System.out.println("  " + data.get("initial") + " -> " + data.get("smallest"));
            System.out.println("  Replay with --seed " + data.get("seed") + " --replay " + data.get("sample"));
            if (data.containsKey("saved")) System.out.println("  Saved " + data.get("saved"));
        }
        if (data.containsKey("exportError")) System.err.println("  " + data.get("exportError"));
    }
}
