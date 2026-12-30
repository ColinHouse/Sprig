package sprig.compiler.sem;

import java.util.LinkedHashMap;
import java.util.Map;
import sprig.compiler.ast.Module;

/** Module-level names: types, functions, top-level variables and import aliases. */
public final class ModuleScope {
    public final Module module;
    public final Map<String, Symbol> types = new LinkedHashMap<>();
    public final Map<String, Symbol> functions = new LinkedHashMap<>();
    public final Map<String, Symbol> topVars = new LinkedHashMap<>();
    public final Map<String, Symbol> importAliases = new LinkedHashMap<>();

    private final java.util.Set<String> usedImports = new java.util.HashSet<>();

    /** A resolved use, as distinct from a dictionary probe for e.g. duplicate names. */
    public Symbol useImport(String name) {
        Symbol symbol = importAliases.get(name);
        if (symbol != null) usedImports.add(name);
        return symbol;
    }

    boolean usedImport(String name) { return usedImports.contains(name); }

    public ModuleScope(Module module) {
        this.module = module;
    }
}
