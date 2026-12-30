package sprig.compiler.sem;

import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.diag.Span;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Phase;
import sprig.compiler.types.Type;

/** A resolved name. */
public final class Symbol {
    public enum Kind {
        LOCAL, PARAM, FIELD, METHOD, FUNCTION, CLASS, ENUM, VARIANT, VARIANT_CASE,
        ENUM_CASE, TOP_VAR, MODULE, JAVA_TYPE, BUILTIN_TYPE,
        /** The parent view of a class that extends a Java class: only callable, never a value. */
        PARENT_VIEW
    }

    public final Kind kind;
    public final String name;
    public Type type;
    public Decl decl;
    public Decl.ClassDecl owner;
    public boolean mutable;
    public Decl.Func lexicalFunction; // declaring body of a local binding
    public boolean privateBinding;

    public boolean modulePrivate() {
        return privateBinding || decl != null && decl.modulePrivate;
    }

    public boolean hiddenFrom(Module caller) {
        return modulePrivate() && caller != module;
    }

    public Diagnostic privateAccess(Module caller, Span use, String label) {
        return Diagnostic.error(Codes.NAME_PRIVATE, Phase.NAME,
                label + " is private to " + module.path.getFileName(), caller.uri, use)
                .withHint("Use a public function from " + module.path.getFileName() + ". Inspect it with sprig api.");
    }

    public boolean multiCatch;
    public Module module;
    public Span span;
    public Class<?> javaClass;

    public Symbol(Kind kind, String name, Type type) {
        this.kind = kind;
        this.name = name;
        this.type = type;
    }

    public boolean isType() {
        return kind == Kind.CLASS || kind == Kind.ENUM || kind == Kind.VARIANT
                || kind == Kind.JAVA_TYPE || kind == Kind.BUILTIN_TYPE;
    }

    @Override
    public String toString() {
        return kind + ":" + name;
    }
}
