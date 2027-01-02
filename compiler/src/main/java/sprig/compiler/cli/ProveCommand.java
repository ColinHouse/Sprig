package sprig.compiler.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import sprig.compiler.Compiler;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.JsonWriter;
import sprig.compiler.diag.Phase;
import sprig.compiler.jvm.JvmClasspath;
import sprig.compiler.project.DepError;
import sprig.compiler.project.DependencyResolver;
import sprig.compiler.project.MavenResolver;
import sprig.compiler.project.Project;
import sprig.compiler.project.Toml;
import sprig.compiler.proof.Prover;
import sprig.compiler.tooling.Catalog;
import sprig.compiler.types.ClassType;
import sprig.compiler.types.EnumType;
import sprig.compiler.types.Type;

/** Read typed source and check a pure model. Never execute the target or its imports. */
final class ProveCommand {
    private final Diagnostics diagnostics = new Diagnostics();
    private final List<Map<String, Object>> proofs = new ArrayList<>();
    private final List<Map<String, Object>> changes = new ArrayList<>();
    private final boolean json;
    private boolean offline;
    private boolean capture;
    private int timeout = Prover.TIMEOUT_MS;
    private String filter;
    private String against;
    private Path source;
    private Path save;
    private DependencyResolver.Result graph;
    private Project project;

    private ProveCommand(boolean json) { this.json = json; }

    static int run(String[] args) {
        ProveCommand command = new ProveCommand(Arrays.asList(args).contains("--json"));
        int code;
        try {
            command.parse(args);
            code = command.verify();
        } catch (ContractTests.Invalid | IllegalArgumentException e) {
            code = command.error(Codes.CLI_OPTION, e.getMessage());
        } catch (Toml.TomlException e) {
            code = command.error(Codes.PROJECT_MANIFEST, e.getMessage());
        } catch (DepError e) {
            code = command.error(e.code, e.getMessage());
        } catch (IOException e) {
            code = command.error(Codes.PROOF, e.getMessage());
        }
        return command.report(code);
    }

    private int error(String code, String message) {
        diagnostics.error(code, Phase.CLI, message, null, null);
        return 2;
    }

    private void parse(String[] args) throws ContractTests.Invalid {
        Set<String> flags = new HashSet<>();
        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("-") && !flags.add(arg)) throw new ContractTests.Invalid("Repeated option " + arg);
            switch (arg) {
                case "--json" -> {}
                case "--offline" -> offline = true;
                case "--certificate" -> capture = true;
                case "--filter", "--against", "--save", "--timeout-ms" -> {
                    if (++i == args.length || args[i].startsWith("-") || args[i].isBlank())
                        throw new ContractTests.Invalid("Missing value for " + arg);
                    switch (arg) {
                        case "--filter" -> filter = args[i];
                        case "--against" -> against = args[i];
                        case "--save" -> save = Path.of(args[i]).toAbsolutePath().normalize();
                        case "--timeout-ms" -> {
                            timeout = Integer.parseInt(args[i]);
                            if (timeout <= 0 || timeout > Prover.TIMEOUT_MS)
                                throw new ContractTests.Invalid("--timeout-ms must be 1 to " + Prover.TIMEOUT_MS);
                        }
                    }
                }
                default -> {
                    if (arg.startsWith("-") || source != null) throw new ContractTests.Invalid("Unexpected argument " + arg);
                    source = Path.of(arg).toAbsolutePath().normalize();
                }
            }
        }
        if (capture && !json) throw new ContractTests.Invalid("--certificate needs --json");
    }

    private int verify() throws IOException, ContractTests.Invalid {
        project = Project.discover(source == null ? Path.of("") : source);
        if (source == null && project != null && (project.bins.size() <= 1 || project.hasExplicitEntry))
            source = project.entryPath();
        if (source == null || !source.toString().endsWith(".spr") || !Files.isRegularFile(source))
            return error(Codes.CLI_OPTION, "Give prove one .spr file or use a project with an entry.");
        if (project != null) {
            graph = DependencyResolver.loadLocked(project, offline);
            JvmClasspath.configure(MavenResolver.load(graph.lock).stream().map(Path::toString).toList(), diagnostics);
            if (diagnostics.hasErrors()) return 2;
        }
        Module now = new Compiler(diagnostics).setImportResolver(graph).compile(source).main;
        if (diagnostics.hasErrors()) return 1;
        Module old = null;
        if (against != null) {
            if (against.endsWith(".spr")) old = ContractTests.parse(Path.of(against).toAbsolutePath().normalize(), null);
            else if (against.matches("[a-zA-Z0-9][a-zA-Z0-9_./-]*")) old = ContractTests.parse(source, against);
            else return error(Codes.CLI_OPTION, "Use a local Git ref or a .spr file with --against.");
        }
        Set<String> names = new LinkedHashSet<>();
        select(now, names);
        if (old != null) select(old, names);
        if (names.isEmpty()) return error(Codes.PROOF, "No public function with an executable contract"
                + (filter == null ? "." : " named '" + filter + "'."));
        if (save != null && (project == null || names.size() != 1 || !save.toString().endsWith(".spr")
                || !project.root.resolve("tests").equals(save.getParent()) || Files.isSymbolicLink(save.getParent())
                || Files.exists(save, LinkOption.NOFOLLOW_LINKS)))
            return error(Codes.CLI_OPTION, "For --save select one function and a new .spr path directly under tests/.");
        for (String name : names) {
            Decl.Func f = now.findFunction(name);
            Decl.Func prior = old == null ? null : old.findFunction(name);
            if (f == null || f.modulePrivate)
                return error(Codes.PROOF, "Baseline function '" + name + "' is missing or no longer public.");
            if (ContractTests.candidate(prior) && !sameSignature(old, prior, f))
                return error(Codes.PROOF, "Changed or unsupported signature for baseline function '" + name + "'.");
            if (!f.contracts().isEmpty()) check(now, f, null, null);
            if (old == null) continue;
            List<String> before = ContractTests.candidate(prior) ? ContractTests.rules(prior) : List.of();
            List<String> after = ContractTests.rules(f);
            if (before.equals(after)) continue;
            changes.add(ContractTests.change(name, before, after));
            if (!before.isEmpty()) {
                // Substitute only old contracts. The implementation and type environment stay current.
                Diagnostics previous = new Diagnostics();
                Module checked = new Compiler(previous).setImportResolver(graph).compile(source, prior).main;
                if (previous.hasErrors()) return error(Codes.PROOF, "Cannot apply " + against + " to '" + name
                        + "': " + previous.errors().getFirst().message);
                String label = against.endsWith(".spr") ? against : against + ":" + source.getFileName();
                check(checked, checked.findFunction(name), label, f);
            }
        }
        return diagnostics.hasErrors() ? 1 : 0;
    }

    // Equal spelling of parameter types is insufficient: deleting an enum
    // case or a field would quietly quantify over a different set of callers.
    private static boolean sameSignature(Module old, Decl.Func before, Decl.Func after) {
        if (!ContractTests.compatible(before, after) || after.isGeneric()
                || before.rethrows || !before.throwsRefs.isEmpty()) return false;
        for (int i = 0; i < after.params.size(); i++) {
            var param = after.params.get(i);
            if (before.params.get(i).defaultExpr != null || param.defaultExpr != null) return false;
            if (param.type instanceof ClassType c) {
                if (!(old.findType(c.decl.name) instanceof Decl.ClassDecl previous)
                        || previous.modulePrivate || previous.isGeneric()
                        || previous.fields.size() != c.decl.fields.size()) return false;
                for (int j = 0; j < previous.fields.size(); j++) {
                    Decl.Field a = previous.fields.get(j);
                    Decl.Field b = c.decl.fields.get(j);
                    if (!a.name.equals(b.name) || a.mutable || a.modulePrivate
                            || !a.typeRef.display().equals(b.typeRef.display()) || !sameEnum(old, b.type)) return false;
                }
            } else if (!sameEnum(old, param.type)) return false;
        }
        return sameEnum(old, after.returnType);
    }

    private static boolean sameEnum(Module old, Type type) {
        return !(type instanceof EnumType e) || old.findType(e.decl.name) instanceof Decl.EnumDecl before
                && !before.modulePrivate && before.cases.equals(e.decl.cases);
    }

    private void select(Module module, Set<String> names) {
        for (Decl decl : module.decls)
            if (ContractTests.candidate(decl) && (filter == null || decl.name.equals(filter))) names.add(decl.name);
    }

    private void check(Module module, Decl.Func function, String baseline, Decl.Func current) throws IOException {
        String file = source.getFileName().toString();
        Prover.Result result = Prover.check(function, file, baseline, current, timeout, capture);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("function", function.name);
        if (baseline != null) row.put("baseline", against);
        row.put("rules", ContractTests.rules(function));
        if (current != null) row.put("currentRequires", current.contracts().stream()
                .filter(c -> !c.post).map(c -> c.text).toList());
        row.put("status", result.status());
        row.put("reason", result.reason());
        row.put("location", result.file() + ":" + result.span().display());
        row.put("checks", result.checks());
        row.put("returns", result.returns());
        if (capture) {
            row.put("columns", result.columns());
            row.put("certificate", result.certificate());
        }
        proofs.add(row);
        if (result.status().equals("proved")) return;
        String uri = result.file().equals(file) ? module.uri : against.endsWith(".spr")
                ? Path.of(against).toAbsolutePath().normalize().toUri().toString() : null;
        diagnostics.add(Diagnostic.error(Codes.PROOF, Phase.CLI, function.name + " " + result.status() + ": "
                + result.reason(), uri, result.span()));
        if (result.status().equals("counterexample")) {
            row.put("inputs", result.inputs());
            if (save != null) save(module, function.name, result.inputs(), row);
        }
    }

    private void save(Module module, String name, Map<String, String> inputs, Map<String, Object> row) throws IOException {
        String program = ContractTests.regression(save, module, name, List.copyOf(inputs.values()));
        Diagnostics check = new Diagnostics();
        new Compiler(check).setImportResolver(graph).setOverlays(Map.of(save, program)).compile(save);
        if (check.hasErrors()) {
            diagnostics.error(Codes.PROOF, Phase.CLI, "Cannot export witness: " + check.errors().getFirst().message,
                    null, null);
            return;
        }
        Files.createDirectories(save.getParent());
        Files.writeString(save, program, StandardOpenOption.CREATE_NEW);
        row.put("saved", project.root.relativize(save).toString().replace('\\', '/'));
        save = null;
    }

    private int report(int code) {
        if (json) {
            var details = new LinkedHashMap<String, Object>();
            details.put("compilerVersion", Catalog.COMPILER_VERSION);
            details.put("model", Prover.MODEL);
            details.put("scope", "model");
            details.put("assumptions", List.of("typed Sprig declarations and their translation to complete paths",
                    "well-typed inputs after initialization", "checked signed 64-bit Int operations"));
            details.put("timeoutMs", timeout);
            if (against != null) {
                details.put("against", against);
                details.put("contractChanges", changes);
            }
            details.put("proofs", proofs);
            System.out.print(JsonWriter.result(diagnostics.all(), null, "prove", code, null, details));
        } else {
            if (against != null) {
                System.out.println("Comparing with " + against);
                ContractTests.printChanges(changes);
            }
            for (var row : proofs) {
                String label = row.containsKey("baseline") ? " [" + against + "]" : "";
                System.out.println(row.get("status") + " " + row.get("function") + label + " ("
                        + row.get("location") + ", " + row.get("checks") + " model checks)");
                if (row.containsKey("inputs")) System.out.println("  " + row.get("inputs"));
                if (row.containsKey("saved")) System.out.println("  Replay with sprig test " + row.get("saved"));
            }
            for (Diagnostic diagnostic : diagnostics.all()) System.err.println(diagnostic.format());
        }
        return code;
    }
}
