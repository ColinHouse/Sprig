package sprig.compiler.ast;

import java.util.List;
import sprig.compiler.diag.Span;
import sprig.compiler.sem.Symbol;
import sprig.compiler.types.Type;

/** Top-level declarations. */
public abstract class Decl extends Node {
    public final String name;
    public Symbol symbol;
    /** Visible only to the declaring Sprig module. */
    public boolean modulePrivate;
    /** The declared name's identifier token; editor tooling navigates to it. */
    public Span nameSpan;
    /**
     * v0.8 generic parameter names declared by an enclosing
     * {@code generic T:} block. Empty for ordinary declarations. The list is
     * supports one or more ordered parameters.
     */
    public final List<String> typeParams = new java.util.ArrayList<>();

    protected Decl(String name) {
        this.name = name;
    }

    public boolean isGeneric() {
        return !typeParams.isEmpty();
    }

    public static final class Param {
        public final String name;
        public final TypeRef typeRef;
        public Symbol symbol;
        public Type type;
        public Span nameSpan;
        // Synthetic parameters for bound methods have no typeRef but already have a type.
        public boolean contextual;

        public Expr defaultExpr;

        public Param(String name, TypeRef typeRef) {
            this.name = name;
            this.typeRef = typeRef;
        }
    }

    public static final class Func extends Decl {
        public final List<Param> params;

        /** Shared only by this function's postconditions, never by the body. */
        public Symbol resultSymbol;

        public List<Stmt.Contract> contracts() {
            return body.stream().filter(Stmt.Contract.class::isInstance).map(Stmt.Contract.class::cast).toList();
        }

        public int requiredArity() {
            int count = params.size();
            while (count > 0 && params.get(count - 1).defaultExpr != null) count--;
            return count;
        }

        public boolean acceptsArity(int count) {
            return count >= requiredArity() && count <= params.size();
        }

        public final TypeRef returnTypeRef;
        public final List<TypeRef> throwsRefs;
        public final List<Stmt> body;
        public Type returnType;
        public final List<Type> throwsTypes = new java.util.ArrayList<>();
        /**
         * Declared {@code rethrows}: the function throws exactly what its
         * callable parameters with a {@code throws} clause throw, and nothing
         * of its own.
         */
        public boolean rethrows;
        public boolean local; // named function declared in a block
        public ClassDecl owner; // non-null for methods
        /** Declared without a body: a requirement of a contract class. */
        public boolean abstractMethod;
        /** True when this method witnesses a declared foreign conformance. */
        public boolean foreignBoundary;
        /**
         * Lexical generic parameters visible while checking this function:
         * its own {@code generic T:} parameters, or its class's parameters for
         * a method. Filled by the name resolver.
         */
        public final java.util.Map<String, Type> typeParamTypes = new java.util.LinkedHashMap<>();
        /**
         * v0.8 capability set established by {@code requires X: Equatable}
         * clauses in this function's body. Equality on those parameters is
         * checked with value equality in generated Java.
         */
        public final java.util.Set<String> equatableParams = new java.util.LinkedHashSet<>();
        /**
         * Parameters granted ordering by {@code requires X: Comparable}: the
         * operators {@code < <= > >=} and {@code sort()} on their values.
         */
        public final java.util.Set<String> comparableParams = new java.util.LinkedHashSet<>();

        public Func(String name, List<Param> params, TypeRef returnTypeRef,
                    List<TypeRef> throwsRefs, List<Stmt> body) {
            super(name);
            this.params = List.copyOf(params);
            this.returnTypeRef = returnTypeRef;
            this.throwsRefs = List.copyOf(throwsRefs);
            this.body = List.copyOf(body);
        }

        public boolean isMethod() {
            return owner != null;
        }
    }

    public static final class Field extends Decl {
        public final boolean mutable;
        public final TypeRef typeRef;
        public final Expr defaultExpr; // may be null
        public Type type;
        public ClassDecl owner;
        /** Unhandled exceptions evaluated only when a caller omits this field. */
        public final List<Type> defaultThrowsTypes = new java.util.ArrayList<>();

        public Field(String name, boolean mutable, TypeRef typeRef, Expr defaultExpr) {
            super(name);
            this.mutable = mutable;
            this.typeRef = typeRef;
            this.defaultExpr = defaultExpr;
        }
    }

    public static final class ClassDecl extends Decl {
        public final List<Field> fields;
        public final List<Func> methods;
        public final java.util.Map<String, Type> typeParamTypes = new java.util.LinkedHashMap<>();
        /**
         * A contract: every method has no body and there are no fields. It is
         * generated as a Java interface, cannot be constructed, and classes
         * conform to it with {@code conform C to Contract}.
         */
        public boolean contract;
        public boolean privateConstructor() {
            return fields.stream().anyMatch(field -> field.modulePrivate);
        }
        /** An explicit, local conform declaration enables structural equality. */
        public Conform data;
        /** Verified Sprig contracts this class conforms to; emitted in its interface list. */
        public final java.util.Set<ClassDecl> conformedContracts = new java.util.LinkedHashSet<>();
        /** Verified foreign JVM interfaces emitted in this class's interface list. */
        public final java.util.Set<Class<?>> conformedInterfaces = new java.util.LinkedHashSet<>();
        /** Verified Java superclass from {@code conform C to J(...)}, or null. */
        public Class<?> superclass;
        /** The superclass constructor the named fields select. */
        public java.lang.reflect.Constructor<?> superConstructor;
        /** Fields passed to {@link #superConstructor}, in its parameter order. */
        public final List<Field> superArguments = new java.util.ArrayList<>();
        /**
         * The parent view declared by {@code conform C to J(...) as NAME}: the
         * name methods use to call the inherited implementation. Filled by the
         * name resolver before bodies are resolved, verified by the conformance
         * checker.
         */
        public String parentAlias;
        /** Symbol of {@link #parentAlias}; its kind is PARENT_VIEW. */
        public sprig.compiler.sem.Symbol parentSymbol;

        public ClassDecl(String name, List<Field> fields, List<Func> methods) {
            super(name);
            this.fields = List.copyOf(fields);
            this.methods = List.copyOf(methods);
            for (Field field : this.fields) {
                field.owner = this;
            }
            for (Func method : this.methods) {
                method.owner = this;
            }
        }
    }

    /**
     * A {@code conform C to J} declaration. It defines no methods and performs
     * no adaptation: the checker verifies that the existing class methods
     * satisfy every supported abstract instance requirement of the imported
     * Java interface, records a foreign assignability edge, and the generator
     * emits the interface in the class's JVM interface list.
     */
    public static final class Conform extends Decl {
        public final String sourceName;
        public final String targetAlias;
        /**
         * Written parentheses: the target is a Java class and these fields go
         * to its constructor, in order. Null for an interface conform; an empty
         * list for {@code conform C to J()}.
         */
        public final List<String> superArguments;
        public final List<Span> superArgumentSpans = new java.util.ArrayList<>();
        /** The parent view name from {@code as NAME}, or null. */
        public final String parentAlias;
        public Span parentAliasSpan;
        /** Module alias before the target name ({@code conform C to shapes.Drawable}), or null. */
        public String targetModuleAlias;
        public Span targetNameSpan;
        public ClassDecl source;
        public Class<?> target;
        /** A Sprig contract class as the target; then {@link #target} is null. */
        public ClassDecl contractTarget;

        public boolean dataTarget() {
            return targetModuleAlias == null && targetAlias.equals("Data");
        }

        public Conform(String sourceName, String targetAlias, List<String> superArguments, String parentAlias) {
            super(sourceName + " to " + targetAlias);
            this.sourceName = sourceName;
            this.targetAlias = targetAlias;
            this.superArguments = superArguments == null ? null : List.copyOf(superArguments);
            this.parentAlias = parentAlias;
        }

        /** Whether the declaration names a Java class (parentheses written). */
        public boolean classTarget() {
            return superArguments != null;
        }
    }

    public static final class EnumDecl extends Decl {
        public final List<String> cases;
        /** Identifier spans of {@link #cases}, in the same order. */
        public final List<Span> caseSpans = new java.util.ArrayList<>();

        public EnumDecl(String name, List<String> cases) {
            super(name);
            this.cases = List.copyOf(cases);
        }
    }

    public static final class VariantDecl extends Decl {
        public final List<VariantCase> cases;
        public final java.util.Map<String, Type> typeParamTypes = new java.util.LinkedHashMap<>();

        public VariantDecl(String name, List<VariantCase> cases) {
            super(name);
            this.cases = List.copyOf(cases);
            for (VariantCase variantCase : this.cases) {
                variantCase.owner = this;
            }
        }
    }

    public static final class VariantCase extends Node {
        public final String name;
        public final List<Field> fields;
        public VariantDecl owner;
        public Span nameSpan;

        public VariantCase(String name, List<Field> fields) {
            this.name = name;
            this.fields = List.copyOf(fields);
            for (Field field : this.fields) {
                field.owner = null;
            }
        }

        public boolean payloadless() {
            return fields.isEmpty();
        }
    }

    public static final class Import extends Node {
        public final String pathOrClass; // "./lib.spr" or java.time.LocalDate
        public final boolean fileImport;
        public final String alias;       // may be null -> derived
        /** The quoted path or the Java class name. */
        public Span targetSpan;
        /** The identifier after {@code as}; null without an explicit alias. */
        public Span aliasSpan;

        public Import(String pathOrClass, boolean fileImport, String alias) {
            this.pathOrClass = pathOrClass;
            this.fileImport = fileImport;
            this.alias = alias;
        }
    }
}
