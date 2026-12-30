package sprig.compiler.sem;

import java.util.HashSet;
import java.util.Set;
import sprig.compiler.Compilation;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.Phase;
import sprig.compiler.diag.Span;

/** Editor and check-only lint. Removing an import must not remove initialization. */
public final class UnusedImports {
    private UnusedImports() {}

    public static void report(Compilation compilation, Diagnostics diagnostics) {
        if (compilation == null || compilation.stage != Compilation.Stage.CHECKED || diagnostics.hasErrors()) return;
        Module main = compilation.main;
        if (main == null || main.source == null || main.imports.isEmpty()) return;
        Set<Module> initializes = new HashSet<>();
        for (Module module : compilation.modules) {
            if (!module.topStatements.isEmpty() || module.importedModules.values().stream().anyMatch(initializes::contains))
                initializes.add(module);
        }
        String[] lines = main.source.split("\r?\n", -1);
        for (Decl.Import imp : main.imports) {
            String name = ImportNames.aliasFor(imp);
            if (name == null || main.scope.usedImport(name) || initializes.contains(main.importedModules.get(name))) continue;
            Span span = imp.span;
            int line = span.startLine;
            if (line >= lines.length) continue;
            // Leave a trailing comment in place rather than deleting the author's notes.
            String text = lines[line];
            int count = text.codePointCount(0, text.length());
            int end = Math.min(span.endColumn, count);
            boolean comment = text.substring(text.offsetByCodePoints(0, end)).stripLeading().startsWith("#");
            Span remove = comment ? new Span(line, 0, line, end, -1, -1)
                    : line + 1 < lines.length ? new Span(line, 0, line + 1, 0, -1, -1)
                    : new Span(line, 0, line, count, -1, -1);
            diagnostics.add(new Diagnostic(Codes.NAME_UNUSED_IMPORT, Phase.NAME, Diagnostic.Severity.WARNING,
                    "Unused import '" + name + "'", main.uri, span)
                    .withEdit(remove, "", "Remove unused import '" + name + "'"));
        }
    }
}
