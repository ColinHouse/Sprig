package sprig.compiler.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import sprig.compiler.Compiler;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.JsonWriter;
import sprig.compiler.diag.Phase;
import sprig.compiler.front.SourceFormatter;
import sprig.compiler.tooling.JsonReader;

/** Write ordinary checked source. Input modules are compiled, never executed. */
final class CodecCommand {
    private CodecCommand() {}

    static int run(String[] args) {
        String command = args[0];
        boolean infer = command.equals("from-json");
        boolean json = List.of(args).contains("--json");
        boolean force = false;
        List<String> inputs = new ArrayList<>();
        String name = null;
        Path output = null;
        Diagnostics diagnostics = new Diagnostics();
        Map<String, Object> details = new LinkedHashMap<>();
        try {
            for (int i = 1; i < args.length; i++) {
                String arg = args[i];
                if (arg.equals("--force")) force = true;
                else if (arg.equals("--json")) continue;
                else if (arg.equals("--name") && infer && name == null && i + 1 < args.length) name = args[++i];
                else if (arg.equals("--out") && output == null && i + 1 < args.length) {
                    output = Path.of(args[++i]).toAbsolutePath().normalize();
                } else if (arg.equals("-") && infer && !inputs.contains("-")) inputs.add(arg);
                else if (arg.startsWith("-")) throw new IllegalArgumentException("Invalid or repeated option: " + arg);
                else inputs.add(arg);
            }
            if (output == null || !output.toString().endsWith(".spr") || inputs.isEmpty()
                    || (infer ? name == null : inputs.size() != 1)) {
                throw new IllegalArgumentException(infer
                        ? "Usage: sprig from-json <sample.json|->... --name Type --out file.spr [--force] [--json]"
                        : "Usage: sprig codec <module.spr> --out file.spr [--force] [--json]");
            }
            if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
                if (!force) throw new IllegalArgumentException(output + " already exists. Use --force to replace it.");
                if (!Files.isRegularFile(output, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalArgumentException("Cannot replace a symlink or non-file: " + output);
                }
                for (String input : inputs) {
                    if (!input.equals("-") && Files.isSameFile(Path.of(input), output)) {
                        throw new IllegalArgumentException("Input and output must be different files");
                    }
                }
            }
            String source = null;
            if (infer) {
                List<Object> samples = new ArrayList<>();
                for (String input : inputs) {
                    String text = input.equals("-") ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8)
                            : Files.readString(Path.of(input));
                    try {
                        samples.add(JsonReader.parse(text));
                    } catch (JsonReader.ParseException e) {
                        throw new IllegalArgumentException(input + ": " + e.getMessage());
                    }
                }
                JsonSamples generator = new JsonSamples();
                source = generator.generate(name, samples);
                details.put("unresolved", generator.unresolved());
                if (!json) for (String path : generator.unresolved()) {
                    System.err.println("Kept json.Value for " + sprig.compiler.tooling.ToolJson.encode(path));
                }
            } else {
                Path input = Path.of(inputs.getFirst()).toAbsolutePath().normalize();
                var compilation = new Compiler(diagnostics).compile(input);
                if (!diagnostics.hasErrors()) {
                    String relative = output.getParent().relativize(input).toString().replace(input.getFileSystem().getSeparator(), "/");
                    CodecSource generator = new CodecSource(relative.startsWith(".") ? relative : "./" + relative);
                    generator.declarations(compilation.main);
                    source = generator.render();
                }
            }
            if (source != null) writeChecked(output, source, force, diagnostics);
            if (!diagnostics.hasErrors()) details.put("outputPath", output.toString());
        } catch (IllegalArgumentException | IOException e) {
            diagnostics.add(Diagnostic.error(Codes.CLI_OPTION, Phase.CLI, e.getMessage(), null, null));
        }
        int result = diagnostics.hasErrors() ? 1 : 0;
        if (json) System.out.print(JsonWriter.result(diagnostics.all(), null, command, result, null, details));
        else {
            for (Diagnostic d : diagnostics.all()) System.err.println(d.format());
            if (result == 0) System.out.println("Wrote " + output);
        }
        return result;
    }

    private static void writeChecked(Path output, String source, boolean force, Diagnostics diagnostics) throws IOException {
        String formatted = SourceFormatter.format(output, source, diagnostics);
        if (diagnostics.hasErrors() || formatted == null) {
            throw new IllegalArgumentException("Generated source could not be formatted. No file was written.");
        }
        Files.createDirectories(output.getParent());
        Path temp = Files.createTempFile(output.getParent(), ".sprig-codec-", ".spr");
        try {
            Files.writeString(temp, formatted);
            new Compiler(diagnostics).compile(temp);
            if (diagnostics.hasErrors()) return;
            if (force) PackageCommand.moveReplace(temp, output);
            else Files.move(temp, output);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
