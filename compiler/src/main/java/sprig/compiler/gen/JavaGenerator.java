package sprig.compiler.gen;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import sprig.compiler.jvm.JvmMetadata;
import sprig.compiler.Compilation;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Expr;
import sprig.compiler.ast.Module;
import sprig.compiler.ast.Stmt;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Phase;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.Span;
import sprig.compiler.sem.ResolvedCall;
import sprig.compiler.sem.ResolvedField;
import sprig.compiler.sem.Symbol;
import sprig.compiler.sem.Semantics;
import sprig.compiler.types.ClassType;
import sprig.compiler.types.EnumType;
import sprig.compiler.types.FunctionType;
import sprig.compiler.types.JavaType;
import sprig.compiler.types.ListType;
import sprig.compiler.types.MapType;
import sprig.compiler.types.NativeType;
import sprig.compiler.types.NullableType;
import sprig.compiler.types.Type;
import sprig.compiler.types.Substitution;
import sprig.compiler.types.TypeParameterType;
import sprig.compiler.types.VariantCaseType;
import sprig.compiler.types.VariantType;

/**
 * Java source generation over the checked AST. All semantic decisions were made
 * by name resolution + type checking; this phase only lowers to Java.
 */
public final class JavaGenerator {
    static final Set<String> JAVA_RESERVED = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
            "volatile", "while", "true", "false", "null", "_",
            // Restricted identifiers: legal for some Java declarations but not as
            // type names (record, var, yield, sealed, permits), so never emitted.
            "record", "var", "yield", "sealed", "permits");

    /**
     * Members every generated class inherits from java.lang.Object or receives
     * as generated value methods. A Sprig method with one of these names is
     * renamed instead of (illegally) overriding or clashing with them.
     */
    private static final Set<String> OBJECT_MEMBER_NAMES = Set.of(
            "clone", "equals", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait");

    /** Package roots that generated code always spells as fully qualified names. */
    private static final Set<String> BUILTIN_PACKAGE_ROOTS = Set.of("java", "javax", "sprig");

    public static final class Output {
        public final Map<String, String> sources = new LinkedHashMap<>();
        public final Map<String, Map<Integer, Span>> lineMaps = new LinkedHashMap<>();
        public final Map<String, String> uris = new LinkedHashMap<>();
        public String mainClass;
    }

    private final Compilation compilation;
    private final Diagnostics diagnostics;
    private final Packages packages;
    /** The package of the generated classes, and its directory below the source root. */
    private final String pkg;
    private final String pkgDir;
    /** The package generated code finds the runtime in. */
    private final String runtime;
    private final Output output = new Output();
    // A Java variable or member type named like a package root obscures that
    // package (JLS 6.4.2), breaking every fully qualified name below it.
    private final Set<String> reservedRoots;
    private final Set<String> referencedRoots = new java.util.HashSet<>();
    private final Set<String> emittedNames = new java.util.HashSet<>();
    // Top-level bindings that functions, lambdas or field defaults may reach
    // before their initializer runs; those uses are checked at runtime.
    private final Set<Symbol> guardedBindings = new java.util.HashSet<>();
    /** What initializes(module) found, by module. */
    private final Map<Module, Boolean> moduleInitializes = new IdentityHashMap<>();
    private boolean emittingModuleInit;
    private int fieldDefaultDepth;
    private final Map<Decl, String> typeNames = new IdentityHashMap<>();
    private final Map<Module, String> moduleClassNames = new IdentityHashMap<>();
    private final Map<Symbol, String> localNames = new HashMap<>();
    /** Local String variables kept as a sprig.runtime.TextAccumulator; see markTextAccumulators. */
    private final Set<Symbol> textAccumulators = new java.util.HashSet<>();
    private final Map<String, Integer> localNameCounts = new HashMap<>();
    private int tempCounter;
    private int lambdaDepth;
    private Module currentModule;
    private Decl.ClassDecl currentClassDecl;
    private Type currentReturnType;
    private boolean testing;
    private Decl.Func probe;

    /** Only sprig test can generate a reporter that observes input values. */
    public JavaGenerator forTest(Decl.Func target) {
        testing = true;
        probe = target;
        return this;
    }

    public JavaGenerator(Compilation compilation, Diagnostics diagnostics, Packages packages) {
        this(compilation, diagnostics, packages, BUILTIN_PACKAGE_ROOTS);
    }

    private JavaGenerator(Compilation compilation, Diagnostics diagnostics, Packages packages,
                          Set<String> reservedRoots) {
        this.compilation = compilation;
        this.diagnostics = diagnostics;
        this.packages = packages;
        this.pkg = packages.generated();
        this.pkgDir = packages.generatedDirectory();
        this.runtime = packages.runtime();
        this.reservedRoots = reservedRoots;
    }

    public Output generate() {
        assignModuleNames();
        assignTypeNames();
        for (Module module : compilation.modules) {
            currentModule = module;
            generateModule(module);
            for (Decl decl : module.decls) {
                if (decl instanceof Decl.ClassDecl classDecl) {
                    generateClass(decl, classDecl);
                } else if (decl instanceof Decl.VariantDecl variantDecl) {
                    generateVariant(variantDecl);
                } else if (decl instanceof Decl.EnumDecl enumDecl) {
                    generateEnum(enumDecl);
                }
            }
        }
        if (compilation.main != null) {
            output.mainClass = pkg + "." + moduleClassNames.get(compilation.main);
        }
        // JVM package roots are only known once their fully qualified names have
        // been emitted. If a user identifier was emitted with the same spelling,
        // generate again with those roots reserved; the second pass emits the
        // same JVM names, so it cannot discover new collisions.
        Set<String> collisions = new java.util.HashSet<>(referencedRoots);
        collisions.retainAll(emittedNames);
        if (!collisions.isEmpty()) {
            Set<String> roots = new java.util.HashSet<>(reservedRoots);
            roots.addAll(referencedRoots);
            JavaGenerator retry = new JavaGenerator(compilation, diagnostics, packages, Set.copyOf(roots));
            if (testing) retry.forTest(probe);
            return retry.generate();
        }
        return output;
    }

    // ------------------------------------------------------------------
    // Naming
    // ------------------------------------------------------------------

    private void assignTypeNames() {
        // All emitted classes share one Java package, including module holders
        // and the binary names of nested variant cases.
        Set<String> usedNames = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        usedNames.addAll(moduleClassNames.values());
        Map<String, List<Decl>> byName = new LinkedHashMap<>();
        for (Module module : compilation.modules) {
            for (Decl decl : module.decls) {
                if (!(decl instanceof Decl.Func)) {
                    byName.computeIfAbsent(decl.name, k -> new ArrayList<>()).add(decl);
                }
            }
        }
        for (Map.Entry<String, List<Decl>> entry : byName.entrySet()) {
            List<Decl> decls = entry.getValue();
            for (Decl decl : decls) {
                String base = decls.size() == 1 ? "$" + entry.getKey()
                        : "$" + sanitize(findModule(decl).name) + "_" + entry.getKey();
                String name = base;
                int suffix = 2;
                while (!typeNameAvailable(name, decl, usedNames)) {
                    name = base + "$" + suffix++;
                }
                usedNames.add(name);
                if (decl instanceof Decl.VariantDecl variant) {
                    for (Decl.VariantCase variantCase : variant.cases) {
                        usedNames.add(name + "$" + mangle(variantCase.name));
                    }
                }
                typeNames.put(decl, pkg + "." + name);
            }
        }
    }

    private boolean typeNameAvailable(String name, Decl decl, Set<String> usedNames) {
        if (usedNames.contains(name)) {
            return false;
        }
        if (decl instanceof Decl.VariantDecl variant) {
            for (Decl.VariantCase variantCase : variant.cases) {
                if (usedNames.contains(name + "$" + mangle(variantCase.name))) {
                    return false;
                }
            }
        }
        return true;
    }

    private Module findModule(Decl decl) {
        for (Module module : compilation.modules) {
            if (module.decls.contains(decl)) {
                return module;
            }
        }
        return compilation.modules.get(0);
    }

    private void assignModuleNames() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Set<String> usedNames = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Module module : compilation.modules) {
            String base = "$M_" + sanitize(module.name);
            int count = counts.getOrDefault(base, 0) + 1;
            String name = count == 1 ? base : base + "$" + count;
            while (!usedNames.add(name)) {
                name = base + "$" + ++count;
            }
            counts.put(base, count);
            moduleClassNames.put(module, name);
        }
    }

    private String moduleClassName(Module module) {
        return pkg + "." + moduleClassNames.get(module);
    }

    private static String sanitize(String name) {
        StringBuilder sb = new StringBuilder();
        for (char c : name.toCharArray()) {
            sb.append(Character.isJavaIdentifierPart(c) ? c : '_');
        }
        return sb.isEmpty() ? "anon" : sb.toString();
    }

    private String mangle(String name) {
        if (JAVA_RESERVED.contains(name) || reservedRoots.contains(name)) {
            return name + "$";
        }
        emittedNames.add(name);
        return name;
    }

    /**
     * Sprig method names that java.lang.Object or the generated value methods
     * already own are renamed. Foreign conformance methods keep their name: it
     * is the Java interface method they implement.
     */
    private String methodName(Decl.Func func) {
        if (func.foreignBoundary) return func.name;
        if (OBJECT_MEMBER_NAMES.contains(func.name)) {
            return func.name + "$";
        }
        return mangle(func.name);
    }

    /** Text for a generated // comment: no line breaks and no Java Unicode escapes. */
    private static String commentText(Object text) {
        return String.valueOf(text).replace("\\", "\\\\").replace('\n', ' ').replace('\r', ' ');
    }

    private String localName(Symbol symbol) {
        return localNames.computeIfAbsent(symbol, s -> {
            String base = mangle(s.name);
            int count = localNameCounts.merge(base, 1, Integer::sum);
            return count == 1 ? base : base + "$" + count;
        });
    }

    private String freshTemp(String base) {
        return "$" + base + (tempCounter++);
    }

    private void resetLocals() {
        localNames.clear();
        localNameCounts.clear();
        tempCounter = 0;
    }

    private String fnName(Decl.Func func) {
        return "fn$" + func.name;
    }

    // ------------------------------------------------------------------
    // Type mapping
    // ------------------------------------------------------------------

    private String javaType(Type type) {
        if (type == null || type == NativeType.ERROR || type == NativeType.NULL) {
            return "java.lang.Object";
        }
        // v0.8 generics are erased and boxed: a type parameter is Object in
        // generated Java, and casts/unboxing are inserted at use sites.
        if (type instanceof TypeParameterType) {
            return "java.lang.Object";
        }
        if (type == NativeType.INT) {
            return "long";
        }
        if (type == NativeType.INT32) {
            return "int";
        }
        if (type == NativeType.FLOAT) {
            return "double";
        }
        if (type == NativeType.FLOAT32) {
            return "float";
        }
        if (type == NativeType.DECIMAL) {
            return runtime + ".SprigDecimal";
        }
        if (type == NativeType.BYTES) return runtime + ".SprigBytes";
        if (type == NativeType.BIGINT) {
            return runtime + ".SprigBigInt";
        }
        if (type == NativeType.BOOL) {
            return "boolean";
        }
        if (type == NativeType.STRING) {
            return "java.lang.String";
        }
        if (type == NativeType.UNIT) {
            return "void";
        }
        if (type instanceof NullableType nullable) {
            return boxedJavaType(nullable.inner);
        }
        // A type whose arguments still contain a type parameter cannot be
        // emitted as a parameterized Java type: T erases to Object, and
        // SprigList<Object> is not SprigList<String>. Erase the whole shape to
        // its raw runtime class and cast at the substituted boundary.
        if (containsTypeParameter(type)) {
            if (type instanceof ListType list) {
                return list.mutable ? runtime + ".SprigMutableList" : runtime + ".SprigList";
            }
            if (type instanceof MapType map) {
                return map.mutable ? runtime + ".SprigMutableMap" : runtime + ".SprigMap";
            }
            if (type instanceof FunctionType function) {
                return runtime + ".Fn" + function.params.size();
            }
        }
        if (type instanceof ListType list) {
            String raw = list.mutable ? runtime + ".SprigMutableList" : runtime + ".SprigList";
            return raw + "<" + boxedJavaType(list.element) + ">";
        }
        if (type instanceof MapType map) {
            String raw = map.mutable ? runtime + ".SprigMutableMap" : runtime + ".SprigMap";
            return raw + "<" + boxedJavaType(map.key) + ", " + boxedJavaType(map.value) + ">";
        }
        if (type instanceof ClassType classType) {
            return typeNames.get(classType.decl);
        }
        if (type instanceof EnumType enumType) {
            return typeNames.get(enumType.decl);
        }
        if (type instanceof VariantType variantType) {
            return typeNames.get(variantType.decl);
        }
        if (type instanceof VariantCaseType caseType) {
            return typeNames.get(caseType.variant) + "." + mangle(caseType.variantCase.name);
        }
        if (type instanceof JavaType javaType) {
            if (javaType.args.isEmpty() || containsTypeParameter(javaType)) {
                return sourceName(javaType.clazz);
            }
            StringBuilder parameterized = new StringBuilder(sourceName(javaType.clazz)).append('<');
            for (int i = 0; i < javaType.args.size(); i++) {
                if (i > 0) {
                    parameterized.append(", ");
                }
                parameterized.append(boxedJavaType(javaType.args.get(i)));
            }
            return parameterized.append('>').toString();
        }
        if (type instanceof FunctionType functionType) {
            StringBuilder sb = new StringBuilder(runtime + ".Fn").append(functionType.params.size()).append('<');
            for (Type param : functionType.params) {
                sb.append(boxedJavaType(param)).append(", ");
            }
            if (functionType.result == NativeType.UNIT) {
                sb.append("java.lang.Void");
            } else {
                sb.append(boxedJavaType(functionType.result));
            }
            return sb.append('>').toString();
        }
        return "java.lang.Object";
    }

    private String boxedJavaType(Type type) {
        if (type == null) {
            return "java.lang.Object";
        }
        if (type == NativeType.INT) {
            return "java.lang.Long";
        }
        if (type == NativeType.INT32) {
            return "java.lang.Integer";
        }
        if (type == NativeType.FLOAT) {
            return "java.lang.Double";
        }
        if (type == NativeType.FLOAT32) {
            return "java.lang.Float";
        }
        if (type == NativeType.DECIMAL) {
            return runtime + ".SprigDecimal";
        }
        if (type == NativeType.BYTES) return runtime + ".SprigBytes";
        if (type == NativeType.BIGINT) {
            return runtime + ".SprigBigInt";
        }
        if (type == NativeType.BOOL) {
            return "java.lang.Boolean";
        }
        if (type == NativeType.STRING) {
            return "java.lang.String";
        }
        if (type == NativeType.UNIT || type == NativeType.ERROR || type == NativeType.NULL) {
            return "java.lang.Object";
        }
        if (type instanceof sprig.compiler.types.JavaWildcardType wildcard) {
            // Only ever a type argument: List<? extends Number> stays itself.
            if (wildcard.lower != null) {
                return "? super " + boxedJavaType(wildcard.lower);
            }
            return wildcard.upper != null ? "? extends " + boxedJavaType(wildcard.upper) : "?";
        }
        return javaType(type);
    }

    private String sourceName(Class<?> clazz) {
        if (clazz.isArray()) {
            return sourceName(clazz.getComponentType()) + "[]";
        }
        String canonical = clazz.getCanonicalName();
        // A runtime class that Sprig source imports is, like the generated code's
        // own references, the one of this compilation's runtime package.
        String name = packages.runtimeName(canonical != null ? canonical : clazz.getName().replace('$', '.'));
        int dot = name.indexOf('.');
        if (dot > 0) {
            referencedRoots.add(name.substring(0, dot));
        }
        return name;
    }

    // ------------------------------------------------------------------
    // Types
    // ------------------------------------------------------------------

    private void generateEnum(Decl.EnumDecl decl) {
        JavaWriter w = writer(decl.span);
        w.line("package " + pkg + ";");
        w.blank();
        w.line("// Sprig enum " + commentText(currentModule.name) + ":" + decl.span.display());
        w.map(decl.span);
        String enumName = simpleName(typeNames.get(decl));
        boolean renamed = decl.cases.stream().anyMatch(name -> !mangle(name).equals(name));
        if (!renamed) {
            w.line(visibility(decl) + "enum " + enumName + " { " + String.join(", ", decl.cases) + " }");
        } else {
            // A case spelled like a Java keyword gets a legal constant name; the
            // constant still prints with its Sprig spelling.
            w.open(visibility(decl) + "enum " + enumName);
            List<String> constants = new ArrayList<>();
            for (String name : decl.cases) {
                constants.add(mangle(name) + "(\"" + name + "\")");
            }
            w.line(String.join(", ", constants) + ";");
            w.blank();
            w.line("private final java.lang.String $sprigName;");
            w.blank();
            w.line(enumName + "(java.lang.String $sprigName) { this.$sprigName = $sprigName; }");
            w.blank();
            w.line("@Override public java.lang.String toString() { return $sprigName; }");
            w.close();
        }
        emitFile(pkgDir + "/" + simpleName(typeNames.get(decl)) + ".java", w);
    }

    private void generateVariant(Decl.VariantDecl decl) {
        JavaWriter w = writer(decl.span);
        w.line("package " + pkg + ";");
        w.blank();
        w.line("// Sprig variant " + commentText(currentModule.name) + ":" + decl.span.display());
        w.map(decl.span);
        // Nested final case classes are the implicitly permitted subclasses, so
        // Java code cannot add cases that exhaustive Sprig matches never saw.
        w.open(visibility(decl) + "sealed interface " + simpleName(typeNames.get(decl))
                + " extends " + runtime + ".DataValues.Structural");
        for (Decl.VariantCase variantCase : decl.cases) {
            generateVariantCase(w, decl, variantCase);
        }
        w.close();
        String file = pkgDir + "/" + simpleName(typeNames.get(decl)) + ".java";
        emitFile(file, w);
    }

    private void generateVariantCase(JavaWriter w, Decl.VariantDecl variant, Decl.VariantCase variantCase) {
        String className = mangle(variantCase.name);
        w.blank();
        w.line("// Sprig case " + variant.name + "." + variantCase.name);
        w.map(variantCase.span);
        w.open("final class " + className + " implements " + simpleName(typeNames.get(variant)));
        for (Decl.Field field : variantCase.fields) {
            w.line("public final " + javaType(field.type) + " " + mangle(field.name) + ";");
        }
        StringBuilder ctor = new StringBuilder("public " + className + "(");
        for (int i = 0; i < variantCase.fields.size(); i++) {
            if (i > 0) {
                ctor.append(", ");
            }
            Decl.Field field = variantCase.fields.get(i);
            ctor.append(javaType(field.type)).append(' ').append(mangle(field.name));
        }
        ctor.append(") {");
        w.line(ctor.toString());
        for (Decl.Field field : variantCase.fields) {
            w.line("    this." + mangle(field.name) + " = " + snapshot(mangle(field.name), field.type) + ";");
        }
        w.line("}");
        emitVariantCaseObjectMethods(w, variant, variantCase);
        w.close();
    }

    private void emitVariantCaseObjectMethods(JavaWriter w, Decl.VariantDecl variant, Decl.VariantCase variantCase) {
        w.blank();
        w.open("@Override public java.lang.String toString()");
        boolean variantGuard = variantCase.fields.stream().anyMatch(field -> mayLeadBack(field.type));
        if (variantGuard) {
            openTextGuard(w, variantCase.name);
        }
        StringBuilder text = new StringBuilder("return \"").append(variantCase.name);
        if (!variantCase.fields.isEmpty()) {
            text.append('(');
            for (int i = 0; i < variantCase.fields.size(); i++) {
                if (i > 0) {
                    text.append(", ");
                }
                text.append(variantCase.fields.get(i).name).append("=\" + " + runtime + ".SprigRuntime.str(")
                    .append(mangle(variantCase.fields.get(i).name)).append(") + \"");
            }
            text.append(')');
        }
        text.append("\";");
        w.line(text.toString());
        if (variantGuard) {
            closeTextGuard(w);
        }
        w.close();
        emitValueEquality(w, mangle(variantCase.name), variantCase.fields);
    }

    private void emitValueEquality(JavaWriter w, String className, List<Decl.Field> fields) {
        w.blank();
        w.open("@Override public boolean equals(java.lang.Object other)");
        w.line("if (this == other) return true;");
        w.line("if (!(other instanceof " + className + ")) return false;");
        w.line(className + " that = (" + className + ") other;");
        List<String> comparisons = new ArrayList<>();
        for (Decl.Field field : fields) {
            String name = mangle(field.name);
            comparisons.add(isPrimitive(field.type)
                    ? "this." + name + " == that." + name
                    : runtime + ".SprigRuntime.equalsValue(this." + name + ", that." + name + ")");
        }
        w.line("return " + (fields.isEmpty() ? "true" : String.join(" && ", comparisons)) + ";");
        w.close();

        // Reuse the exact same comparisons. Successful equality never allocates
        // a difference, boxes a primitive field or asks for a field name.
        w.blank();
        String difference = runtime + ".DataValues.Difference";
        w.open("@Override public " + difference + " $difference(java.lang.Object other)");
        w.line("if (!(other instanceof " + className + " that)) return null;");
        for (int i = 0; i < fields.size(); i++) {
            Decl.Field field = fields.get(i);
            String name = mangle(field.name);
            w.line("if (!(" + comparisons.get(i) + ")) return new " + difference
                    + "(\"" + field.name + "\", this." + name + ", that." + name + ");");
        }
        w.line("return null;");
        w.close();
        w.blank();
        w.open("@Override public int hashCode()");
        StringBuilder hash = new StringBuilder("return java.util.Objects.hash(");
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                hash.append(", ");
            }
            hash.append(runtime + ".SprigRuntime.hashValue(this.")
                    .append(mangle(fields.get(i).name)).append(")");
        }
        w.line(hash.append(");").toString());
        w.close();
    }

    private static boolean isPrimitive(Type type) {
        return type == NativeType.INT || type == NativeType.FLOAT || type == NativeType.BOOL;
    }

    private void emitContractBridge(JavaWriter w, Decl.Func method, Decl.Func required) {
        String escaped = methodName(required);
        if (escaped.equals(method.name)) return;
        List<String> params = new ArrayList<>();
        List<String> args = new ArrayList<>();
        for (int i = 0; i < method.params.size(); i++) {
            params.add(javaType(method.params.get(i).type) + " $p" + i);
            args.add("$p" + i);
        }
        boolean unit = method.returnType == NativeType.UNIT;
        String result = unit ? "void" : javaType(method.returnType);
        List<String> thrown = method.throwsTypes.stream().filter(Semantics::isJvmChecked).map(this::javaType).toList();
        String effects = thrown.isEmpty() ? "" : " throws " + String.join(", ", thrown);
        w.open("@Override public " + result + " " + escaped + "(" + String.join(", ", params) + ")" + effects);
        w.line((unit ? "" : "return ") + "this." + method.name + "(" + String.join(", ", args) + ");");
        w.close();
    }

    /** A contract class is a Java interface: one abstract method per bodiless Sprig method. */
    private void generateContract(Decl decl, Decl.ClassDecl classDecl) {
        JavaWriter w = writer(classDecl.span);
        w.line("package " + pkg + ";");
        w.blank();
        w.line("// Sprig contract " + commentText(currentModule.name) + ":" + classDecl.span.display());
        w.map(classDecl.span);
        w.open(visibility(decl) + "interface " + simpleName(typeNames.get(decl)));
        for (Decl.Func method : classDecl.methods) {
            resetLocals();
            currentClassDecl = classDecl;
            w.map(method.span);
            StringBuilder sig = new StringBuilder();
            sig.append(method.returnType == NativeType.UNIT ? "void" : javaType(method.returnType));
            sig.append(' ').append(methodName(method)).append('(');
            for (int i = 0; i < method.params.size(); i++) {
                if (i > 0) {
                    sig.append(", ");
                }
                Decl.Param param = method.params.get(i);
                sig.append(javaType(param.type)).append(' ').append(localName(param.symbol));
            }
            sig.append(')');
            List<String> throwsClauses = new ArrayList<>();
            for (Type thrown : method.throwsTypes) {
                if (Semantics.isJvmChecked(thrown)) {
                    throwsClauses.add(javaType(thrown));
                }
            }
            if (!throwsClauses.isEmpty()) {
                sig.append(" throws ").append(String.join(", ", throwsClauses));
            }
            w.line(sig.append(';').toString());
        }
        w.close();
        emitFile(pkgDir + "/" + simpleName(typeNames.get(decl)) + ".java", w);
    }

    private static String visibility(Decl decl) {
        return decl.modulePrivate ? "" : "public ";
    }

    private void generateClass(Decl decl, Decl.ClassDecl classDecl) {
        if (classDecl.contract) {
            generateContract(decl, classDecl);
            return;
        }
        JavaWriter w = writer(classDecl.span);
        w.line("package " + pkg + ";");
        w.blank();
        w.line("// Sprig class " + commentText(currentModule.name) + ":" + classDecl.span.display());
        w.map(classDecl.span);
        StringBuilder header = new StringBuilder(visibility(decl) + "final class ")
                .append(simpleName(typeNames.get(decl)));
        if (classDecl.superclass != null) {
            header.append(" extends ").append(sourceName(classDecl.superclass));
        }
        if (classDecl.data != null || !classDecl.conformedInterfaces.isEmpty() || !classDecl.conformedContracts.isEmpty()) {
            List<String> interfaces = new ArrayList<>();
            if (classDecl.data != null) interfaces.add(runtime + ".DataValues.Structural");
            for (Decl.ClassDecl contract : classDecl.conformedContracts) {
                interfaces.add(simpleName(typeNames.get(contract)));
            }
            for (Class<?> iface : classDecl.conformedInterfaces) {
                interfaces.add(sourceName(iface));
            }
            header.append(" implements ").append(String.join(", ", interfaces));
        }
        w.open(header.toString());
        for (Decl.Field field : classDecl.fields) {
            w.map(field.span);
            String prefix = (field.modulePrivate ? "" : "public ") + (field.mutable ? "" : "final ");
            w.line(prefix + javaType(field.type) + " " + mangle(field.name) + ";");
        }
        emitConstructor(w, classDecl);
        if (classDecl.data != null) {
            emitValueEquality(w, simpleName(typeNames.get(classDecl)), classDecl.fields);
        }
        for (Decl.Func method : classDecl.methods) {
            w.blank();
            emitFunction(w, method, classDecl);
            if (method.foreignBoundary) {
                // A Java override keeps its name. A Sprig contract can require
                // a distinct, escaped spelling of the same method.
                classDecl.conformedContracts.stream().flatMap(contract -> contract.methods.stream())
                        .filter(required -> required.name.equals(method.name))
                        .findFirst().ifPresent(required -> emitContractBridge(w, method, required));
            }
        }
        if (classDecl.superclass == null && classDecl.methods.stream().noneMatch(method ->
                method.foreignBoundary && method.name.equals("toString") && method.params.isEmpty())) {
            // A class that extends a Java class keeps the inherited toString
            // (or the Sprig override of it); a plain class prints its fields.
            w.blank();
            w.open("@Override public java.lang.String toString()");
            List<Decl.Field> visible = classDecl.fields.stream().filter(f -> !f.modulePrivate).toList();
            boolean classGuard = visible.stream().anyMatch(field -> mayLeadBack(field.type));
            if (classGuard) {
                openTextGuard(w, classDecl.name);
            }
            StringBuilder text = new StringBuilder("return \"").append(classDecl.name);
            if (!visible.isEmpty()) {
                text.append('(');
                for (int i = 0; i < visible.size(); i++) {
                    if (i > 0) {
                        text.append(", ");
                    }
                    text.append(visible.get(i).name).append("=\" + " + runtime + ".SprigRuntime.str(")
                        .append(mangle(visible.get(i).name)).append(") + \"");
                }
                text.append(')');
            }
            text.append("\";");
            w.line(text.toString());
            if (classGuard) {
                closeTextGuard(w);
            }
            w.close();
        }
        w.close();
        String file = pkgDir + "/" + simpleName(typeNames.get(decl)) + ".java";
        emitFile(file, w);
    }

    /**
     * Whether the text of a value of this type can contain the object that
     * holds it. Numbers, text, booleans and enum cases have no parts; anything
     * else (an object, a variant, a list, a map, a Java value) may lead back.
     */
    private static boolean mayLeadBack(Type type) {
        Type base = type instanceof NullableType nullable ? nullable.inner : type;
        return !(base == NativeType.INT || base == NativeType.INT32 || base == NativeType.FLOAT
                || base == NativeType.FLOAT32 || base == NativeType.BOOL || base == NativeType.STRING
                || base == NativeType.DECIMAL || base == NativeType.BIGINT || base == NativeType.BYTES
                || base instanceof EnumType);
    }

    /**
     * The text of an object that is already being written is its name with
     * (...): without that, printing a structure with a back pointer never ends.
     */
    private void openTextGuard(JavaWriter w, String name) {
        w.line("if (!" + runtime + ".SprigRuntime.beginText(this)) return \"" + name + "(...)\";");
        w.open("try");
    }

    private void closeTextGuard(JavaWriter w) {
        w.close();
        w.open("finally");
        w.line(runtime + ".SprigRuntime.endText(this);");
        w.close();
    }

    private void emitConstructor(JavaWriter w, Decl.ClassDecl classDecl) {
        StringBuilder ctor = new StringBuilder(classDecl.privateConstructor() ? "" : "public ")
                .append(simpleName(typeNames.get(classDecl))).append('(');
        for (int i = 0; i < classDecl.fields.size(); i++) {
            if (i > 0) {
                ctor.append(", ");
            }
            Decl.Field field = classDecl.fields.get(i);
            ctor.append(javaType(field.type)).append(' ').append(mangle(field.name));
        }
        ctor.append(") {");
        w.blank();
        w.line("// Named constructor lowered to positional parameters; omitted fields");
        w.line("// receive their default expression at the call site, in declaration order.");
        w.line(ctor.toString());
        if (classDecl.superclass != null) {
            // The Java superclass constructor runs first, on the constructor
            // parameters of the named fields; no field of this class exists yet.
            List<String> superArguments = new ArrayList<>();
            for (Decl.Field field : classDecl.superArguments) {
                superArguments.add(mangle(field.name));
            }
            w.line("    super(" + String.join(", ", superArguments) + ");");
        }
        if (!classDecl.methods.isEmpty() && initializes(currentModule)) {
            // Java code can make the object itself; its methods are Sprig code that
            // reads the module's bindings. A class without methods runs none.
            w.line("    " + moduleClassName(currentModule) + ".$ensureInit();");
        }
        for (Decl.Field field : classDecl.fields) {
            String value = mangle(field.name);
            if (classDecl.data != null) value = snapshot(value, field.type);
            w.line("    this." + mangle(field.name) + " = " + value + ";");
        }
        w.line("}");
    }

    // ------------------------------------------------------------------
    // Module class and functions
    // ------------------------------------------------------------------

    private void generateModule(Module module) {
        JavaWriter w = writer(null);
        w.line("package " + pkg + ";");
        w.blank();
        w.line("// Sprig module " + commentText(module.name) + " (" + commentText(module.path.getFileName()) + ")");
        w.map(null);
        w.open("public final class " + moduleClassNames.get(module));
        w.line("private " + moduleClassNames.get(module) + "() {");
        w.line("}");
        if (initializes(module)) {
            w.line("private static final " + runtime + ".ModuleStart $start = new "
                    + runtime + ".ModuleStart(" + quote(module.name) + ");");
        } else {
            w.line("private static boolean $initialized;");
        }
        collectGuardedBindings(module);
        for (Stmt stmt : module.topStatements) {
            if (stmt instanceof Stmt.VarDecl varDecl) {
                w.blank();
                w.map(varDecl.span);
                w.line((varDecl.modulePrivate ? "static " : "public static ") + javaType(varDecl.symbol.type) + " " + mangle(varDecl.name) + ";");
                if (guardedBindings.contains(varDecl.symbol)) {
                    w.line("static volatile boolean " + readyFlagName(varDecl.symbol) + ";");
                }
            }
        }
        for (Decl decl : module.decls) {
            if (decl instanceof Decl.Func func) {
                w.blank();
                emitFunction(w, func, null);
            }
        }
        w.blank();
        w.line("// Top-level statements run once, in source order; imports first.");
        w.map(module.topStatements.isEmpty() ? null : module.topStatements.get(0).span);
        w.open("public static void $init() throws java.lang.Exception");
        if (initializes(module)) {
            w.line("$start.run(" + moduleClassNames.get(module) + "::$run);");
            w.close();
            w.blank();
            w.line("// What $init() runs: the statements of the imports, then this module's.");
            w.map(module.topStatements.isEmpty() ? null : module.topStatements.get(0).span);
            w.open("private static void $run() throws java.lang.Exception");
        } else {
            w.line("if ($initialized) {");
            w.line("    return;");
            w.line("}");
            w.line("$initialized = true;");
        }
        for (Module dependency : fileImports(module)) {
            w.line(moduleClassName(dependency) + ".$init();");
        }
        resetLocals();
        markTextAccumulators(module.topStatements, 0, new HashMap<>());
        emittingModuleInit = true;
        for (Stmt stmt : module.topStatements) {
            if (stmt instanceof Stmt.VarDecl varDecl) {
                w.map(varDecl.span);
                w.line(mangle(varDecl.name) + " = " + convertedExpression(varDecl.init, varDecl.symbol.type) + ";");
                if (guardedBindings.contains(varDecl.symbol)) {
                    w.line(readyFlagName(varDecl.symbol) + " = true;");
                }
            } else {
                emitStmt(w, stmt);
            }
        }
        emittingModuleInit = false;
        w.close();
        if (initializes(module)) {
            emitEntryCheck(w, module);
        }
        w.blank();
        w.line("// Checked JVM exceptions at top level surface as runtime failures.");
        w.open("public static void sprigMain() throws java.lang.Exception");
        w.line("$init();");
        w.close();
        w.blank();
        w.open("public static void main(java.lang.String[] args)");
        w.open("try");
        w.line(runtime + ".host.HostSystem.setArguments(args);");
        w.line("sprigMain();");
        if (module == compilation.main && probe != null) w.line("$probe();");
        w.line(runtime + ".SprigRuntime.endProgram();");
        w.close();
        w.open("catch (java.lang.Throwable failure)");
        if (testing && module == compilation.main) {
            w.open("if (failure instanceof " + runtime + ".ContractViolation $violation)");
            w.line(runtime + ".test.ContractReport.write($violation.details);");
            w.close();
        }
        w.line(runtime + ".SprigRuntime.reportRuntimeFailure(failure);");
        w.line("java.lang.System.exit(1);");
        w.close();
        w.close();
        if (module == compilation.main && probe != null) emitProbe(w, probe);
        w.close();
        String file = pkgDir + "/" + moduleClassNames.get(module) + ".java";
        emitFile(file, w);
    }

    /** The Sprig modules a module imports, in import order: $init() starts them in this order. */
    private static List<Module> fileImports(Module module) {
        List<Module> imported = new ArrayList<>();
        for (Decl.Import imp : module.imports) {
            if (!imp.fileImport) {
                continue;
            }
            Module dependency = module.importedModules.get(sprig.compiler.sem.ImportNames.aliasFor(imp));
            if (dependency != null) {
                imported.add(dependency);
            }
        }
        return imported;
    }

    /**
     * Whether $init() of a module does anything: the module has a top-level
     * statement, or imports a module that has. Only such a module has an entry
     * check, so a module of declarations alone is generated without one.
     */
    private boolean initializes(Module module) {
        Boolean known = moduleInitializes.get(module);
        if (known != null) {
            return known;
        }
        // Import cycles are rejected before generation; this entry only ends a recursion.
        moduleInitializes.put(module, false);
        boolean result = !module.topStatements.isEmpty();
        for (Module dependency : fileImports(module)) {
            result = result || initializes(dependency);
        }
        moduleInitializes.put(module, result);
        return result;
    }

    /**
     * The check at the start of every function of a module and of every
     * constructor of its classes with methods. A program started through main
     * has run $init() before any of them; Java code that calls a function or
     * makes an object directly, as a host framework's entry point does, has
     * not, and would find every top-level binding at its Java default.
     */
    private void emitEntryCheck(JavaWriter w, Module module) {
        w.blank();
        w.line("// Every function of this module, and every constructor of a class of it that has");
        w.line("// methods, begins here. Java code may call them without having run $init(): the");
        w.line("// top-level statements then run first, as they do when the module is imported.");
        w.open("static void $ensureInit()");
        w.open("if (!$Started.BEFORE_FIRST_ENTRY && !$start.ready())");
        w.line("$initOnEntry();");
        w.close();
        w.close();
        w.blank();
        // Only fold the check once every thread would see the published values.
        // Even a generated main can have independent callers while it runs.
        w.open("private static final class $Started");
        w.line("static final boolean BEFORE_FIRST_ENTRY = $start.ready();");
        w.close();
        w.blank();
        w.line("// What the statements throw reaches the caller: an unchecked failure as it is, a");
        w.line("// checked exception, which the function entered does not declare, as a cause.");
        w.open("private static void $initOnEntry()");
        w.open("try");
        w.line("$init();");
        w.close();
        w.open("catch (java.lang.RuntimeException | java.lang.Error failure)");
        w.line("throw failure;");
        w.close();
        w.open("catch (java.lang.Exception failure)");
        w.line("throw new java.lang.IllegalStateException("
                + quote("Sprig module '" + module.name + "' failed to initialize: ") + " + failure, failure);");
        w.close();
        w.close();
    }

    /**
     * A binding needs a runtime guard when code may run before its initializer:
     * any earlier top-level statement, or its own initializer, that is not a
     * plain literal computation. Constant prologues stay guard-free.
     */
    private void collectGuardedBindings(Module module) {
        boolean codeMayRun = false;
        for (Stmt stmt : module.topStatements) {
            if (!(stmt instanceof Stmt.VarDecl varDecl) || !inert(varDecl.init)) {
                codeMayRun = true;
            }
            if (codeMayRun && stmt instanceof Stmt.VarDecl varDecl && varDecl.symbol != null) {
                guardedBindings.add(varDecl.symbol);
            }
        }
    }

    /** Expressions that cannot call Sprig code: literals, names and operators over them. */
    private static boolean inert(Expr expr) {
        if (expr instanceof Expr.IntLit || expr instanceof Expr.FloatLit || expr instanceof Expr.StringLit
                || expr instanceof Expr.BoolLit || expr instanceof Expr.NullLit || expr instanceof Expr.Name) {
            return true;
        }
        if (expr instanceof Expr.Unary unary) {
            return inert(unary.operand);
        }
        if (expr instanceof Expr.Binary binary) {
            return inert(binary.left) && inert(binary.right);
        }
        if (expr instanceof Expr.ListLit list) {
            return list.items.stream().allMatch(JavaGenerator::inert);
        }
        if (expr instanceof Expr.If ifExpr) {
            return ifExpr.conditions.stream().allMatch(JavaGenerator::inert)
                    && ifExpr.values.stream().allMatch(JavaGenerator::inert)
                    && ifExpr.elseValue != null && inert(ifExpr.elseValue);
        }
        // Variant payloads and enum cases are plain data: constructing or naming
        // them runs no Sprig code (class constructors may run field defaults).
        if (expr instanceof Expr.Call call && call.resolved != null
                && call.resolved.kind == ResolvedCall.Kind.VARIANT_CTOR) {
            return call.args.stream().allMatch(arg -> inert(arg.value));
        }
        if (expr instanceof Expr.FieldAccess access && access.resolved != null
                && (access.resolved.kind == ResolvedField.Kind.ENUM_CASE
                        || access.resolved.kind == ResolvedField.Kind.VARIANT_CASE_VALUE)) {
            return true;
        }
        return false;
    }

    private String readyFlagName(Symbol symbol) {
        return "$ready$" + mangle(symbol.name);
    }

    /** Straight-line module initialization runs in source order; everything else may run early. */
    private boolean needsInitGuard(Symbol symbol) {
        return guardedBindings.contains(symbol)
                && (!emittingModuleInit || lambdaDepth > 0 || fieldDefaultDepth > 0);
    }

    private String topVarRead(Symbol symbol) {
        String field = moduleClassName(symbol.module) + "." + mangle(symbol.name);
        if (!needsInitGuard(symbol)) {
            return field;
        }
        return runtime + ".SprigRuntime.initialized(" + moduleClassName(symbol.module) + "."
                + readyFlagName(symbol) + ", \"" + symbol.name + "\", " + field + ")";
    }

    private String thisRef() {
        if (lambdaDepth > 0 && currentClassDecl != null) {
            return typeNames.get(currentClassDecl) + ".this";
        }
        return "this";
    }

    // Generic code is erased. Keep Java's ordinary entry points and pass only
    // the read-only collection shape of each slot between generated methods.
    // In wrap[T](x: T) -> Box[T], a runtime MutableList might be either
    // T=List[Int] (take a snapshot) or T=MutableList[Int] (preserve aliasing).
    private Decl shapeOwner;

    private static Decl genericOwner(Decl.Func func) {
        if (func.isGeneric()) return func;
        return func.owner != null && func.owner.isGeneric() ? func.owner : null;
    }

    private static String parameters(String first, String rest) {
        if (first.isEmpty()) return rest;
        return rest.isEmpty() ? first : first + ", " + rest;
    }

    private String shapedCall(String name, Expr.Call call, String args) {
        Decl owner = genericOwner(call.resolved.methodDecl);
        if (owner == null) return name + "(" + args + ")";
        List<String> shapes = new ArrayList<>();
        for (String parameter : owner.typeParams) {
            Type type = call.resolved.substitution.get(new TypeParameterType(owner, parameter));
            shapes.add(shape(type));
        }
        return name + "$data(" + parameters(String.join(", ", shapes), args) + ")";
    }

    private String shapes(boolean declaration, boolean erased) {
        if (shapeOwner == null) return "";
        List<String> shapes = new ArrayList<>();
        for (int i = 0; i < shapeOwner.typeParams.size(); i++) {
            shapes.add(erased ? "\".\"" : (declaration ? "java.lang.String " : "") + "$shape$" + i);
        }
        return String.join(", ", shapes);
    }

    private void openFunction(JavaWriter w, Decl.Func func, Decl.ClassDecl owner, int arity) {
        if (shapeOwner != null) {
            w.open(signature(func, owner, arity, false));
            String name = owner == null ? fnName(func) : methodName(func);
            List<String> args = new ArrayList<>();
            for (int i = 0; i < arity; i++) args.add(localName(func.params.get(i).symbol));
            w.line((func.returnType == NativeType.UNIT ? "" : "return ") + name + "$data("
                    + parameters(shapes(false, true), String.join(", ", args)) + ");");
            w.close();
        }
        w.open(signature(func, owner, arity, shapeOwner != null));
    }

    private String signature(Decl.Func func, Decl.ClassDecl owner, int arity, boolean shaped) {
        return signature(func, owner, arity, shaped, false);
    }

    private String signature(Decl.Func func, Decl.ClassDecl owner, int arity, boolean shaped, boolean body) {
        StringBuilder sig = new StringBuilder();
        if (body) sig.append("private ");
        else if (!func.modulePrivate) sig.append("public ");
        if (owner == null && !func.local) sig.append("static ");
        sig.append(func.returnType == NativeType.UNIT ? "void" : javaType(func.returnType));
        sig.append(body ? " $body$" : " ").append(owner == null ? fnName(func) : methodName(func))
                .append(shaped ? "$data(" : "(");
        if (shaped) sig.append(shapes(true, false)).append(arity > 0 ? ", " : "");
        for (int i = 0; i < arity; i++) {
            if (i > 0) {
                sig.append(", ");
            }
            Decl.Param param = func.params.get(i);
            sig.append(javaType(param.type)).append(' ').append(localName(param.symbol));
        }
        sig.append(')');
        List<String> throwsClauses = new ArrayList<>();
        for (Type thrown : func.throwsTypes) {
            if (Semantics.isJvmChecked(thrown)) {
                throwsClauses.add(javaType(thrown));
            }
        }
        if (!throwsClauses.isEmpty()) {
            sig.append(" throws ").append(String.join(", ", throwsClauses));
        }
        return sig.toString();
    }

    private void emitFunction(JavaWriter w, Decl.Func func, Decl.ClassDecl owner) {
        resetLocals();
        markTextAccumulators(func.body, 0, new HashMap<>());
        currentClassDecl = owner;
        currentReturnType = func.returnType;
        shapeOwner = genericOwner(func);
        lambdaDepth = 0;
        w.map(func.span);
        w.line("// Sprig " + commentText(currentModule.path.getFileName()) + ":" + func.span.display()
                + (owner == null ? " func " + func.name : " method " + owner.name + "." + func.name));
        for (int arity = func.requiredArity(); arity < func.params.size(); arity++) {
            // Each overload evaluates just the next omitted expression, once and
            // in declaration order. Java callers use exactly the same entry points.
            Decl.Param next = func.params.get(arity);
            w.map(next.defaultExpr.span);
            openFunction(w, func, owner, arity);
            if (owner == null && initializes(currentModule)) w.line("$ensureInit();");
            List<String> args = new ArrayList<>();
            for (int i = 0; i < arity; i++) args.add(localName(func.params.get(i).symbol));
            args.add(convertedExpression(next.defaultExpr, next.type));
            String call = (owner == null ? fnName(func) : methodName(func)) + (shapeOwner == null ? "(" : "$data(")
                    + parameters(shapes(false, false), String.join(", ", args)) + ");";
            w.line((func.returnType == NativeType.UNIT ? "" : "return ") + call);
            w.close();
        }
        if (func.foreignBoundary) {
            w.line("@Override"); // javac confirms the witness really overrides the Java method
        }
        w.map(func.span);
        openFunction(w, func, owner, func.params.size());
        if (owner == null && initializes(currentModule)) {
            w.line("$ensureInit();");
        }
        if (func.foreignBoundary) {
            // Foreign conformance methods are a checked JVM boundary: a Java
            // caller can pass null, so non-null reference parameters are
            // guarded before any Sprig code observes them.
            for (Decl.Param param : func.params) {
                Type type = param.type;
                if (type == null || type.isNullable() || !Semantics.isReference(type)) {
                    continue;
                }
                w.line("java.util.Objects.requireNonNull(" + localName(param.symbol) + ", "
                        + "\"foreign boundary: parameter '" + param.name + "' must be non-null\");");
            }
        }
        emitBody(w, func, owner);
        shapeOwner = null;
        w.close();
    }

    // ------------------------------------------------------------------
    // Statements
    // ------------------------------------------------------------------

    // Let javac capture final locals for us. Direct calls still have named,
    // statically typed methods, including their checked throws and full arity.
    private final Set<Decl.Func> activeLocalFunctions = new java.util.HashSet<>();

    private String localClass(Decl.Func func) {
        return "$local$" + localName(func.symbol);
    }

    private void emitLocalFunction(JavaWriter w, Decl.Func func) {
        String type = localClass(func);
        Type outerReturn = currentReturnType;
        currentReturnType = func.returnType;
        lambdaDepth++;
        activeLocalFunctions.add(func);
        markTextAccumulators(func.body, 0, new HashMap<>());
        w.map(func.span);
        w.open("final class " + type);
        for (int arity = func.requiredArity(); arity < func.params.size(); arity++) {
            Decl.Param next = func.params.get(arity);
            w.map(next.defaultExpr.span);
            w.open(signature(func, null, arity, false));
            List<String> args = new ArrayList<>();
            for (int i = 0; i < arity; i++) args.add(localName(func.params.get(i).symbol));
            args.add(convertedExpression(next.defaultExpr, next.type));
            w.line((func.returnType == NativeType.UNIT ? "" : "return ")
                    + fnName(func) + "(" + String.join(", ", args) + ");");
            w.close();
        }
        w.map(func.span);
        w.open(signature(func, null, func.params.size(), false));
        emitBody(w, func, null);
        w.close();
        w.close();
        w.line("final " + type + " " + localName(func.symbol) + " = new " + type + "();");
        activeLocalFunctions.remove(func);
        lambdaDepth--;
        currentReturnType = outerReturn;
    }

    /** A test-only call site. Its arguments have the same types as an ordinary call. */
    private void emitProbe(JavaWriter w, Decl.Func func) {
        resetLocals();
        List<String> domains = new ArrayList<>();
        for (Decl.Param p : func.params) {
            String domain = domain(p.type, 0);
            if (domain == null) {
                diagnostics.add(Diagnostic.error(Codes.TEST_CONTRACT, Phase.TYPE,
                        "Cannot generate " + p.type.display() + " for '" + p.name + "' in " + func.name,
                        currentModule.uri, p.nameSpan).withHint("Supply explicit inputs in a project test."));
                return;
            }
            domains.add(domain);
        }
        w.open("private static void $probe() throws java.lang.Exception");
        w.open(runtime + ".test.ContractProbe.run(" + quote(func.name) + ", new " + runtime
                + ".test.Samples[]{" + String.join(", ", domains) + "}, $inputs ->");
        List<String> args = new ArrayList<>();
        for (Decl.Param p : func.params) {
            String type = javaType(p.type);
            String name = localName(p.symbol);
            w.line(type + " " + name + " = (" + type + ") $inputs[" + args.size() + "];");
            args.add(name);
        }
        // Reject only inputs outside this function's domain. A violation in a
        // downstream call (including a recursive call) is a real failure.
        for (Stmt.Contract clause : func.contracts()) {
            if (clause.post) continue;
            w.map(clause.span);
            w.line("if (!(" + emitExpr(clause.condition) + ")) return false;");
        }
        w.map(func.span);
        w.line(fnName(func) + "(" + String.join(", ", args) + ");");
        w.line("return true;");
        w.dedent();
        w.line("});");
        w.close();
    }

    private String domain(Type type, int depth) {
        String factory = runtime + ".test.Samples.";
        String base = switch (type.nonNull()) {
            case NativeType t when t == NativeType.INT || t == NativeType.INT32 ->
                    factory + "integer(" + (t == NativeType.INT32) + ")";
            case NativeType t when t == NativeType.BOOL -> factory + "bool()";
            case NativeType t when t == NativeType.STRING -> factory + "text()";
            case EnumType e when currentModule.decls.contains(e.decl) && !e.decl.modulePrivate ->
                    factory + "choices(" + javaType(e) + ".values(), new String[]{"
                            + String.join(", ", e.decl.cases.stream()
                            .map(c -> quote(e.decl.name + "." + c)).toList()) + "})";
            case ListType list when !list.mutable && depth < 2 -> {
                String child = domain(list.element, depth + 1);
                yield child == null ? null : factory + "lists(" + child + ")";
            }
            default -> null;
        };
        return base != null && type.isNullable() ? factory + "nullable(" + base + ")" : base;
    }

    // Invoke the body once, so Java completes every finally before we observe
    // the value. A throw (including one from finally) bypasses postconditions.
    // Local functions capture the surrounding shapes rather than taking them.
    private void emitBody(JavaWriter w, Decl.Func func, Decl.ClassDecl owner) {
        List<Stmt.Contract> clauses = func.contracts();
        for (Stmt.Contract clause : clauses) {
            if (!clause.post) emitClause(w, func, clause);
        }
        if (clauses.stream().anyMatch(c -> c.post)) {
            boolean shaped = shapeOwner != null && !func.local;
            String method = owner == null ? fnName(func) : methodName(func);
            String args = String.join(", ", func.params.stream().map(p -> localName(p.symbol)).toList());
            String call = "$body$" + method + (shaped ? "$data(" : "(")
                    + (shaped ? parameters(shapes(false, false), args) : args) + ");";
            String result = func.resultSymbol == null ? null : localName(func.resultSymbol);
            w.map(func.span);
            w.line(result == null ? call : "final " + javaType(func.returnType) + " " + result + " = " + call);
            for (Stmt.Contract clause : clauses) {
                if (clause.post) emitClause(w, func, clause);
            }
            if (result != null) w.line("return " + result + ";");
            w.close();
            w.open(signature(func, owner, func.params.size(), shaped, true));
        }
        for (Stmt child : func.body) emitStmt(w, child);
    }

    private void emitClause(JavaWriter w, Decl.Func func, Stmt.Contract clause) {
        String name = func.owner == null ? func.name : func.owner.name + "." + func.name;
        String source = clause.sourceName != null ? clause.sourceName : currentModule.path.getFileName().toString();
        String where = source + ":" + clause.span.display();
        w.map(clause.span);
        w.open("if (!(" + emitExpr(clause.condition) + "))");
        w.map(clause.span);
        String failure = "new " + runtime + ".ContractViolation(" + quote(name) + ", "
                + quote(clause.keyword()) + ", " + quote(clause.displayText()) + ", " + quote(where) + ")";
        if (testing) {
            boolean result = clause.post && func.resultSymbol != null;
            String names = String.join(", ", func.params.stream().map(p -> quote(p.name)).toList());
            String args = String.join(", ", func.params.stream().map(p -> localName(p.symbol)).toList());
            failure = runtime + ".test.ContractReport.describe(" + failure + ", new String[]{" + names
                    + "}, new Object[]{" + args + "}, " + result + ", "
                    + (result ? localName(func.resultSymbol) : "null") + ")";
        }
        w.line("throw " + failure + ";");
        w.close();
    }

    private void emitStmt(JavaWriter w, Stmt stmt) {
        if (stmt instanceof Stmt.LocalFunction local) {
            emitLocalFunction(w, local.function);
        } else if (stmt instanceof Stmt.VarDecl varDecl) {
            w.map(varDecl.span);
            if (textAccumulators.contains(varDecl.symbol)) {
                w.line("final " + runtime + ".TextAccumulator " + localName(varDecl.symbol)
                        + " = new " + runtime + ".TextAccumulator("
                        + convertedExpression(varDecl.init, varDecl.symbol.type) + ");");
            } else {
                w.line(javaType(varDecl.symbol.type) + " " + localName(varDecl.symbol) + " = "
                        + convertedExpression(varDecl.init, varDecl.symbol.type) + ";");
            }
        } else if (stmt instanceof Stmt.Assign assign) {
            emitAssign(w, assign);
        } else if (stmt instanceof Stmt.ExprStmt exprStmt) {
            w.map(stmt.span);
            String expression = emitExpr(exprStmt.expr);
            if (exprStmt.expr.type != NativeType.UNIT) {
                // Casts/unboxing are value expressions, not legal Java statement
                // expressions. Preserve evaluation once in an inferred throwaway local; a JVM return type may be
                // inaccessible by name (e.g. a JDK covariant bridge).
                expression = (exprStmt.expr.type == NativeType.NULL ? "java.lang.Object" : "var")
                        + " " + freshTemp("discard") + " = " + expression;
            }
            w.line(expression + ";");
        } else if (stmt instanceof Stmt.Return ret) {
            w.map(stmt.span);
            if (ret.value == null) {
                w.line("return;");
            } else {
                w.line("return " + convertedExpression(ret.value, currentReturnType) + ";");
            }
        } else if (stmt instanceof Stmt.Throw thr) {
            w.map(stmt.span);
            w.line("throw " + emitExpr(thr.value) + ";");
        } else if (stmt instanceof Stmt.IfStmt ifStmt) {
            emitIf(w, ifStmt);
        } else if (stmt instanceof Stmt.WhileStmt whileStmt) {
            w.map(whileStmt.span);
            w.open("while (" + emitExpr(whileStmt.cond) + ")");
            for (Stmt child : whileStmt.body) {
                emitStmt(w, child);
            }
            w.close();
        } else if (stmt instanceof Stmt.ForStmt forStmt) {
            emitFor(w, forStmt);
        } else if (stmt instanceof Stmt.Try tryStmt) {
            emitTry(w, tryStmt);
        } else if (stmt instanceof Stmt.Match match) {
            emitMatch(w, match);
        } else if (stmt instanceof Stmt.Break) {
            w.map(stmt.span);
            w.line("break;");
        } else if (stmt instanceof Stmt.Continue) {
            w.map(stmt.span);
            w.line("continue;");
        } else if (stmt instanceof Stmt.Pass) {
            w.map(stmt.span);
            w.line("// pass");
        }
    }

    private void emitAssign(JavaWriter w, Stmt.Assign assign) {
        w.map(assign.span);
        Expr target = assign.target;
        if (target instanceof Expr.Name name && textAccumulators.contains(name.symbol)) {
            emitAccumulatorAssign(w, name.symbol, assign);
            return;
        }
        if (target instanceof Expr.Name name) {
            String lhs = name.symbol.kind == Symbol.Kind.FIELD
                    ? thisRef() + "." + mangle(name.symbol.name) : localName(name.symbol);
            if (name.symbol.kind == Symbol.Kind.TOP_VAR) {
                lhs = moduleClassName(name.symbol.module) + "." + mangle(name.symbol.name);
                if (needsInitGuard(name.symbol)) {
                    w.line(runtime + ".SprigRuntime.requireInitialized(" + moduleClassName(name.symbol.module)
                            + "." + readyFlagName(name.symbol) + ", \"" + name.symbol.name + "\");");
                }
            }
            w.line(lhs + " = " + assignmentValue(name.type, lhs, assign) + ";");
            return;
        }
        if (target instanceof Expr.FieldAccess access) {
            ResolvedField field = access.resolved;
            String receiver;
            if (field.kind == ResolvedField.Kind.MODULE_VAR) {
                receiver = moduleClassName(field.module);
            } else if (field.kind == ResolvedField.Kind.CLASS_FIELD) {
                receiver = emitExpr(access.receiver);
            } else if (field.kind == ResolvedField.Kind.JAVA_FIELD) {
                receiver = field.jvm.isStatic() ? sourceName(field.jvm.owner)
                        : emitExpr(access.receiver);
            } else {
                receiver = emitExpr(access.receiver);
            }
            if (!assign.op.equals("=") && field.kind != ResolvedField.Kind.MODULE_VAR
                    && !(field.kind == ResolvedField.Kind.JAVA_FIELD && field.jvm.isStatic())) {
                String temp = freshTemp("receiver");
                w.line("var " + temp + " = " + receiver + ";");
                receiver = temp;
            }
            String lhs = receiver + "." + (field.kind == ResolvedField.Kind.JAVA_FIELD
                    ? field.jvm.field.getName() : mangle(access.name));
            String oldValue = lhs;
            if (!assign.op.equals("=") && field.fieldDecl != null
                    && !field.substitution.isEmpty() && containsTypeParameter(field.fieldDecl.type)) {
                oldValue = unboxGeneric(oldValue, field.type);
            }
            if (field.kind == ResolvedField.Kind.JAVA_FIELD && assign.op.equals("=")
                    && (field.jvm.field.getType() == int.class || field.jvm.field.getType() == Integer.class)
                    && assign.value.type == NativeType.INT) {
                // An Int written to an int/Integer Java field: checked narrowing.
                w.line(lhs + " = " + runtime + ".NumericOps.toInt32Exact(" + emitExpr(assign.value) + ");");
                return;
            }
            w.line(lhs + " = " + assignmentValue(field.type, oldValue, assign) + ";");
            return;
        }
        Expr.Index index = (Expr.Index) target;
        String receiver = freshTemp("collection");
        String key = freshTemp("key");
        w.line("var " + receiver + " = " + emitExpr(index.receiver) + ";");
        Type receiverBase = index.receiver.type.nonNull();
        Type keyType = receiverBase instanceof MapType map ? map.key : NativeType.INT;
        // A literal null is a valid nullable map key. Java var cannot infer its type.
        String subscript = convertedExpression(index.index, keyType);
        w.line(javaType(keyType) + " " + key + " = " + captureKey(subscript, keyType, assign.value) + ";");
        if (!assign.op.equals("=") && receiverBase instanceof MapType) {
            // Compound assignment reads an existing value; a missing key is a
            // Sprig Error, not a Java unboxing failure.
            w.line("if (!" + receiver + ".containsKeyObject(" + key + ")) throw new " + runtime + ".SprigError("
                    + "\"compound assignment requires an existing map key\");");
        }
        String oldValue = receiver + ".get(" + key + ")";
        if (!assign.op.equals("=") && containsTypeParameter(index.receiver.type)) {
            // A collection typed with a type parameter is a raw Java type, so get()
            // is an Object; read it as the element's concrete type, as for a field.
            oldValue = unboxGeneric(oldValue, index.type);
        }
        w.line(receiver + ".set(" + key + ", " + assignmentValue(index.type, oldValue, assign) + ");");
    }

    /**
     * Marks the local String variables of a body that a loop appends to.
     *
     * <p>{@code text += part} as a concatenation copies the whole accumulated
     * text on every pass, so a loop that builds a text from n parts copies on
     * the order of n squared characters: 100,000 rows took minutes where a
     * builder takes milliseconds. Such a variable is declared as a
     * {@code sprig.runtime.TextAccumulator}, whose append copies only the new
     * part; reading it gives the same String the concatenation would.
     *
     * <p>The variable is a {@code var} local of type String with an append
     * ({@code text += part} or {@code text = text + part}) inside a loop that
     * starts after its declaration, so the append repeats during one lifetime of
     * the variable. Only locals qualify: nothing outside the function reaches
     * one, and a lambda cannot capture a local var, so no other code observes
     * the variable between two statements. A module-level var and a field are
     * shared state and stay plain Strings.
     *
     * @param declaredAt the loop depth at which each candidate was declared
     */
    private void markTextAccumulators(List<Stmt> body, int loopDepth, Map<Symbol, Integer> declaredAt) {
        for (Stmt stmt : body) {
            if (stmt instanceof Stmt.VarDecl varDecl) {
                Symbol symbol = varDecl.symbol;
                if (varDecl.mutable && symbol != null && symbol.kind == Symbol.Kind.LOCAL
                        && symbol.type == NativeType.STRING) {
                    declaredAt.put(symbol, loopDepth);
                }
            } else if (stmt instanceof Stmt.Assign assign) {
                if (assign.target instanceof Expr.Name name && appendedParts(assign, name.symbol) != null) {
                    Integer depth = declaredAt.get(name.symbol);
                    if (depth != null && loopDepth > depth) {
                        textAccumulators.add(name.symbol);
                    }
                }
            } else if (stmt instanceof Stmt.IfStmt ifStmt) {
                markTextAccumulators(ifStmt.thenBody, loopDepth, declaredAt);
                for (Stmt.IfStmt.Elif elif : ifStmt.elifs) {
                    markTextAccumulators(elif.body, loopDepth, declaredAt);
                }
                if (ifStmt.elseBody != null) {
                    markTextAccumulators(ifStmt.elseBody, loopDepth, declaredAt);
                }
            } else if (stmt instanceof Stmt.WhileStmt whileStmt) {
                markTextAccumulators(whileStmt.body, loopDepth + 1, declaredAt);
            } else if (stmt instanceof Stmt.ForStmt forStmt) {
                markTextAccumulators(forStmt.body, loopDepth + 1, declaredAt);
            } else if (stmt instanceof Stmt.Try tryStmt) {
                markTextAccumulators(tryStmt.body, loopDepth, declaredAt);
                for (Stmt.Try.CatchClause clause : tryStmt.catches) {
                    markTextAccumulators(clause.body, loopDepth, declaredAt);
                }
                if (tryStmt.finallyBody != null) {
                    markTextAccumulators(tryStmt.finallyBody, loopDepth, declaredAt);
                }
            } else if (stmt instanceof Stmt.Match match) {
                for (Stmt.Match.Branch branch : match.branches) {
                    markTextAccumulators(branch.body, loopDepth, declaredAt);
                }
            }
        }
    }

    /**
     * What an assignment appends to a String variable, in order: the value of
     * {@code text += value}, or a, b for {@code text = text + a + b}. Null when
     * the assignment is not an append. In a chain of concatenations that starts
     * with the variable, each operand joins as text by itself, so
     * {@code text = text + 1 + 2} appends "1" and "2", and a parenthesized
     * {@code text = text + (1 + 2)} is one operand that appends "3".
     */
    private static List<Expr> appendedParts(Stmt.Assign assign, Symbol symbol) {
        if (assign.op.equals("+=")) {
            return List.of(assign.value);
        }
        if (!assign.op.equals("=")) {
            return null;
        }
        java.util.ArrayDeque<Expr> parts = new java.util.ArrayDeque<>();
        Expr value = assign.value;
        while (value instanceof Expr.Binary binary && binary.op.equals("+")
                && binary.type == NativeType.STRING) {
            parts.addFirst(binary.right);
            value = binary.left;
        }
        if (parts.isEmpty() || !(value instanceof Expr.Name name) || name.symbol != symbol) {
            return null;
        }
        return List.copyOf(parts);
    }

    /**
     * The accumulator that {@code text == ""} or {@code "" != text} asks about, or
     * null for any other comparison. Like its length, its emptiness is answered
     * without taking the text out of the builder.
     */
    private Symbol comparedWithEmptyText(Expr.Binary binary) {
        Expr text = binary.left;
        Expr literal = binary.right;
        if (text instanceof Expr.StringLit) {
            text = binary.right;
            literal = binary.left;
        }
        return literal instanceof Expr.StringLit empty && empty.value.isEmpty()
                && text instanceof Expr.Name name && textAccumulators.contains(name.symbol)
                ? name.symbol : null;
    }

    /** An assignment to a variable that markTextAccumulators marked. */
    private void emitAccumulatorAssign(JavaWriter w, Symbol symbol, Stmt.Assign assign) {
        String variable = localName(symbol);
        List<Expr> parts = appendedParts(assign, symbol);
        if (parts == null) {
            w.line(variable + ".set(" + convertedExpression(assign.value, symbol.type) + ");");
        } else if (parts.size() == 1) {
            Expr part = parts.get(0);
            w.line(variable + ".append(" + joinOperand(part.type, emitExpr(part)) + ");");
        } else {
            // Every operand is evaluated before the first append: the concatenation
            // evaluates them all before it assigns, so an operand that throws
            // leaves the variable as it was.
            List<String> temps = new ArrayList<>();
            for (Expr part : parts) {
                String temp = freshTemp("part");
                w.line("var " + temp + " = " + joinOperand(part.type, emitExpr(part)) + ";");
                temps.add(temp);
            }
            for (String temp : temps) {
                w.line(variable + ".append(" + temp + ");");
            }
        }
    }

    private String assignmentValue(Type targetType, String oldValue, Stmt.Assign assign) {
        if (assign.op.equals("=")) return convertedExpression(assign.value, targetType);
        String value = emitExpr(assign.value);
        String op = assign.op.substring(0, 1);
        if (targetType == NativeType.STRING && op.equals("+")) {
            return "(" + oldValue + " + " + joinOperand(assign.value.type, value) + ")";
        }
        return numericOp(op, targetType, oldValue, value);
    }

    private void emitIf(JavaWriter w, Stmt.IfStmt ifStmt) {
        w.map(ifStmt.span);
        w.open("if (" + emitExpr(ifStmt.cond) + ")");
        for (Stmt child : ifStmt.thenBody) {
            emitStmt(w, child);
        }
        w.close();
        for (Stmt.IfStmt.Elif elif : ifStmt.elifs) {
            w.open("else if (" + emitExpr(elif.cond) + ")");
            for (Stmt child : elif.body) {
                emitStmt(w, child);
            }
            w.close();
        }
        if (ifStmt.elseBody != null) {
            w.open("else");
            for (Stmt child : ifStmt.elseBody) {
                emitStmt(w, child);
            }
            w.close();
        }
    }

    private void emitFor(JavaWriter w, Stmt.ForStmt forStmt) {
        w.map(forStmt.span);
        String var = localName(forStmt.symbol);
        if (forStmt.forKind == sprig.compiler.sem.ForKind.RANGE) {
            emitRangeFor(w, forStmt, var);
            return;
        }
        String iterable = "(" + emitExpr(forStmt.iterable) + ")";
        boolean erased = containsTypeParameter(forStmt.iterable.type);
        String values = forStmt.forKind == sprig.compiler.sem.ForKind.MAP_KEYS
                ? iterable + ".keys()" : iterable;
        if (erased) {
            values = "((java.lang.Iterable<" + boxedJavaType(forStmt.symbol.type)
                    + ">) (java.lang.Iterable<?>) (" + values + "))";
        }
        switch (forStmt.forKind) {
            case STRING -> w.open("for (java.lang.String " + var
                    + " : " + runtime + ".StringOps.codePoints(" + iterable + "))");
            case MAP_KEYS -> w.open("for (" + boxedJavaType(forStmt.symbol.type) + " " + var + " : "
                    + values + ")");
            default -> w.open("for (" + boxedJavaType(forStmt.symbol.type) + " " + var + " : " + values + ")");
        }
        for (Stmt child : forStmt.body) {
            emitStmt(w, child);
        }
        w.close();
    }

    /**
     * {@code for x in range(...)} counts instead of building the list: the bounds
     * are evaluated once, in source order, the runtime computes how many values the
     * list would hold (and rejects a zero step, as range does), and each iteration
     * binds a fresh x, so lambdas still capture one value per iteration.
     */
    private void emitRangeFor(JavaWriter w, Stmt.ForStmt forStmt, String var) {
        Expr.Call call = (Expr.Call) forStmt.iterable;
        List<Expr.Arg> args = call.args;
        String start = freshTemp("rangeStart");
        String end = freshTemp("rangeEnd");
        String step = freshTemp("rangeStep");
        String index = freshTemp("rangeIndex");
        String left = freshTemp("rangeLeft");
        w.line("long " + start + " = " + (args.size() == 1 ? "0L" : emitExpr(args.get(0).value)) + ";");
        w.line("long " + end + " = " + emitExpr(args.get(args.size() == 1 ? 0 : 1).value) + ";");
        w.line("long " + step + " = " + (args.size() == 3 ? emitExpr(args.get(2).value) : "1L") + ";");
        w.open("for (long " + index + " = " + start + ", " + left + " = " + runtime + ".SprigRuntime.rangeCount("
                + start + ", " + end + ", " + step + "); " + left + " != 0L; " + left + "--, "
                + index + " += " + step + ")");
        w.line("long " + var + " = " + index + ";");
        for (Stmt child : forStmt.body) {
            emitStmt(w, child);
        }
        w.close();
    }

    private void emitTry(JavaWriter w, Stmt.Try tryStmt) {
        w.map(tryStmt.span);
        w.open("try");
        for (Stmt child : tryStmt.body) {
            emitStmt(w, child);
        }
        w.close();
        for (Stmt.Try.CatchClause clause : tryStmt.catches) {
            String name = localName(clause.symbol);
            if (clause.alternatives.size() == 1) {
                w.open("catch (" + javaType(clause.caughtType) + " " + name + ")");
            } else {
                String alternatives = String.join(" | ", clause.alternatives.stream().map(this::javaType).toList());
                String error = freshTemp("caught");
                w.open("catch (" + alternatives + " " + error + ")");
                // Java's multi-catch can infer an intersection with extra members.
                // Bind the same static type the Sprig checker used for overloads.
                w.line("final " + javaType(clause.caughtType) + " " + name + " = " + error + ";");
            }
            for (Stmt child : clause.body) {
                emitStmt(w, child);
            }
            w.close();
        }
        if (tryStmt.finallyBody != null) {
            w.open("finally");
            for (Stmt child : tryStmt.finallyBody) {
                emitStmt(w, child);
            }
            w.close();
        }
    }

    private void emitMatch(JavaWriter w, Stmt.Match match) {
        w.map(match.span);
        String temp = freshTemp("m");
        w.line(javaType(match.scrutinee.type) + " " + temp + " = " + emitExpr(match.scrutinee) + ";");
        // When the scrutinee's static type is already the concrete variant case,
        // javac rejects a redundant `instanceof Case binder` pattern on older
        // JDKs. The checker guarantees exactly one reachable branch here, so
        // bind the scrutinee directly instead.
        boolean concreteScrutinee = match.scrutinee.type instanceof VariantCaseType
                && match.matchedType instanceof VariantCaseType;
        boolean unconditional = false;
        boolean first = true;
        for (Stmt.Match.Branch branch : match.branches) {
            String condition;
            if (concreteScrutinee) {
                condition = null;
                unconditional = true;
            } else {
                condition = matchCondition(match, branch, temp);
            }
            w.map(branch.caseTypeRef.span);
            if (first) {
                w.line(condition == null ? "{" : "if (" + condition + ") {");
            } else {
                w.dedent();
                w.line(condition == null ? "} else {" : "} else if (" + condition + ") {");
            }
            w.indent();
            if (condition == null && branch.binderSymbol != null) {
                w.line(javaType(branch.binderType) + " " + localName(branch.binderSymbol) + " = " + temp + ";");
            }
            for (Stmt child : branch.body) {
                emitStmt(w, child);
            }
            first = false;
        }
        w.dedent();
        if (unconditional) {
            w.line("}");
        } else {
            w.line("} else {");
            w.indent();
            w.line("throw new java.lang.IllegalStateException(\"exhaustive match failed at runtime\");");
            w.dedent();
            w.line("}");
        }
    }

    // ------------------------------------------------------------------
    // Expressions
    // ------------------------------------------------------------------

    /**
     * Code generation runs only for a program without errors, so an
     * expression the checker left with the error type, or a call it did not
     * resolve, means the checker failed to report a problem. Generating Java
     * for it would silently change the program; this stops the build instead.
     */
    private String unchecked(Expr expr) {
        diagnostics.add(sprig.compiler.diag.Diagnostic.error(sprig.compiler.diag.Codes.JVM_INTERNAL,
                sprig.compiler.diag.Phase.JVM,
                "Internal compiler error: code generation reached an expression the checker could not type "
                        + "and did not report; please report this program",
                currentModule == null ? null : currentModule.uri, expr.span));
        return "null";
    }

    private String emitExpr(Expr expr) {
        if (expr.rewritten != null) {
            return emitExpr(expr.rewritten);
        }
        if (expr.type == NativeType.ERROR) {
            return unchecked(expr);
        }
        if (expr instanceof Expr.IntLit intLit) {
            if (intLit.type == NativeType.INT32) return intLit.value.toString();
            if (intLit.type == NativeType.FLOAT32) return java.lang.Float.toString(intLit.value.floatValue()) + "f";
            if (intLit.type == NativeType.FLOAT) return java.lang.Double.toString(intLit.value.doubleValue());
            return intLit.value + "L";
        }
        if (expr instanceof Expr.FloatLit floatLit) {
            if (floatLit.type == NativeType.FLOAT32) {
                return java.lang.Float.toString(java.lang.Float.parseFloat(floatLit.sourceText)) + "f";
            }
            return Double.toString(floatLit.value);
        }
        if (expr instanceof Expr.StringLit stringLit) {
            return stringLiteral(stringLit.value);
        }
        if (expr instanceof Expr.BoolLit boolLit) {
            return boolLit.value ? "true" : "false";
        }
        if (expr instanceof Expr.NullLit) {
            return "null";
        }
        if (expr instanceof Expr.Name name) {
            return emitName(name);
        }
        if (expr instanceof Expr.FieldAccess access) {
            return emitFieldAccess(access);
        }
        if (expr instanceof Expr.Call call) {
            return emitCall(call);
        }
        if (expr instanceof Expr.Index index) {
            return emitIndex(index);
        }
        if (expr instanceof Expr.Subscript subscript) {
            return emitSubscript(subscript);
        }
        if (expr instanceof Expr.Unary unary) {
            return emitUnary(unary);
        }
        if (expr instanceof Expr.Binary binary) {
            return emitBinary(binary);
        }
        if (expr instanceof Expr.ListLit listLit) {
            return emitListLit(listLit);
        }
        if (expr instanceof Expr.MapLit mapLit) {
            return emitMapLit(mapLit);
        }
        if (expr instanceof Expr.Match match) return emitMatchExpression(match);
        if (expr instanceof Expr.If ifExpr) {
            return emitIfExpression(ifExpr);
        }
        if (expr instanceof Expr.Lambda lambda) {
            return emitLambda(lambda);
        }
        return "null";
    }

    /**
     * A Java conditional, nested for each elif. Java evaluates the condition and
     * then only the chosen operand, which is Sprig's order. Every branch is first
     * converted to the Java type of the Sprig result, so both operands always
     * have that one type: Java's rules for mixed operands, which promote numbers
     * and unbox a Long or Integer (throwing on null), never apply.
     */
    private String emitIfExpression(Expr.If expr) {
        String resultJava = javaType(expr.type);
        if (expr.conditions.size() > NESTED_CONDITIONAL_LIMIT) {
            return emitLongIfExpression(expr, resultJava);
        }
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < expr.conditions.size(); i++) {
            code.append("(").append(emitExpr(expr.conditions.get(i))).append(" ? ")
                    .append(ifBranchValue(expr.values.get(i), expr.type, resultJava)).append(" : ");
        }
        code.append(ifBranchValue(expr.elseValue, expr.type, resultJava));
        return code.append(")".repeat(expr.conditions.size())).toString();
    }

    /**
     * Conditions beyond this many are emitted as the flat form below: javac
     * parses a nested conditional recursively and overflows its stack at about
     * 1,500 levels, while a block of ifs has no depth.
     */
    private static final int NESTED_CONDITIONAL_LIMIT = 64;

    /**
     * The same if expression as a Java switch expression over one block, in
     * which each condition is an if statement that yields its branch's value:
     * flat for any number of branches, no closure, and the same evaluation
     * order and branch conversions as the nested conditional.
     */
    private String emitLongIfExpression(Expr.If expr, String resultJava) {
        StringBuilder code = new StringBuilder("((").append(resultJava).append(") (switch (0) { default -> { ");
        for (int i = 0; i < expr.conditions.size(); i++) {
            code.append("if (").append(emitExpr(expr.conditions.get(i))).append(") { yield ")
                    .append(ifBranchValue(expr.values.get(i), expr.type, resultJava)).append("; } ");
        }
        code.append("yield ").append(ifBranchValue(expr.elseValue, expr.type, resultJava)).append("; } }))");
        return code.toString();
    }

    private String ifBranchValue(Expr value, Type resultType, String resultJava) {
        return "((" + resultJava + ") (" + convertedExpression(value, resultType) + "))";
    }

    /**
     * A Java switch expression over one block, one if per branch. Every yield
     * is first converted to the Java type of the result, exactly as an if
     * expression's branches are: otherwise javac infers a primitive type when
     * one branch is primitive and another is boxed, and unboxes the boxed
     * branch, throwing on a null it should have yielded.
     */
    /**
     * The test that selects a match branch: its case, or any of the several
     * cases it names. Only a branch for one case binds the value, as a Java
     * type pattern.
     */
    private String matchCondition(Stmt.Match match, Stmt.Match.Branch branch, String temp) {
        StringBuilder condition = new StringBuilder(caseTest(match, temp, branch.caseName, branch.binderType));
        if (branch.binderSymbol != null) {
            condition.append(' ').append(localName(branch.binderSymbol));
        }
        for (Stmt.Match.Branch.Alternative alternative : branch.alternatives) {
            condition.append(" || ").append(caseTest(match, temp, alternative.caseName, alternative.caseType));
        }
        return condition.toString();
    }

    private String caseTest(Stmt.Match match, String temp, String caseName, Type caseType) {
        if (match.matchedType instanceof EnumType enumType) {
            return temp + " == " + typeNames.get(enumType.decl) + "." + mangle(caseName);
        }
        return temp + " instanceof " + javaType(caseType);
    }

    private String emitMatchExpression(Expr.Match expr) {
        Stmt.Match match = expr.cases;
        String resultJava = javaType(expr.type);
        String temp = freshTemp("matchExpr");
        StringBuilder code = new StringBuilder("((").append(resultJava).append(") (switch (0) { default -> { ")
            .append(javaType(match.scrutinee.type)).append(" ").append(temp).append(" = ").append(emitExpr(match.scrutinee)).append("; ");
        boolean concrete = match.matchedType instanceof VariantCaseType;
        for (var branch : match.branches) {
            if (concrete) code.append("{ ");
            else code.append("if (").append(matchCondition(match, branch, temp)).append(") { ");
            if (concrete && branch.binderSymbol != null) code.append(javaType(branch.binderType)).append(" ").append(localName(branch.binderSymbol)).append(" = ").append(temp).append("; ");
            Expr value = ((Stmt.ExprStmt)branch.body.get(0)).expr;
            code.append(yieldStatement(ifBranchValue(value, expr.type, resultJava), resultJava)).append("} ");
        }
        if (!concrete) code.append("throw new java.lang.IllegalStateException(\"exhaustive match failed at runtime\"); ");
        return code.append("} }))").toString();
    }

    /**
     * A yield of one branch value. javac 17 reads `yield (` followed by a comma
     * at the first level of parentheses, as in
     * `(SprigMutableMap.<String, Long>ofEntries(...)).keys()`, as a call of a
     * method named yield and rejects it (javac 26 accepts it), so a value that
     * starts with `(` is assigned to a local of the result's Java type first.
     * The long if expression needs no such step: each of its values is a cast
     * `((T) (...))`, whose commas are all nested deeper.
     */
    private String yieldStatement(String value, String javaType) {
        if (!value.startsWith("(")) {
            return "yield " + value + "; ";
        }
        String temp = freshTemp("yielded");
        return javaType + " " + temp + " = " + value + "; yield " + temp + "; ";
    }

    private String emitName(Expr.Name name) {
        Symbol symbol = name.symbol;
        if (symbol == null) {
            return "null";
        }
        return switch (symbol.kind) {
            case LOCAL, PARAM -> textAccumulators.contains(symbol)
                    ? localName(symbol) + ".get()" : localName(symbol);
            case FIELD -> thisRef() + "." + mangle(symbol.name);
            case TOP_VAR -> topVarRead(symbol);
            default -> "null";
        };
    }

    private String emitFieldAccess(Expr.FieldAccess access) {
        ResolvedField field = access.resolved;
        if (field == null) {
            return "null";
        }
        switch (field.kind) {
            case CLASS_FIELD, VARIANT_PAYLOAD: {
                String code = "(" + emitExpr(access.receiver) + ")." + mangle(access.name);
                if (field.fieldDecl != null && !field.substitution.isEmpty()
                        && containsTypeParameter(field.fieldDecl.type)) {
                    return unboxGeneric(code, field.type);
                }
                return code;
            }
            case ENUM_CASE:
                return typeNames.get(field.enumDecl) + "." + mangle(field.enumCaseName);
            case VARIANT_CASE_VALUE:
                if (field.payloadless) {
                    return "new " + javaType(field.type) + "()";
                }
                return "null";
            case MODULE_VAR:
                return moduleClassName(field.module) + "." + mangle(access.name);
            case MODULE_FUNCTION:
                return moduleClassName(field.module) + "." + fnName(field.methodDecl);
            case JAVA_FIELD:
                String javaField = field.jvm.isStatic()
                        ? sourceName(field.jvm.owner) + "." + field.jvm.name
                        : "(" + emitExpr(access.receiver) + ")." + field.jvm.name;
                return convertJvmResult(field.jvm.field.getType(), javaField);
            case ERROR_MESSAGE:
                return "(" + emitExpr(access.receiver) + ").getMessage()";
            case BUILTIN_METHOD:
                if (field.builtinId.equals("toString")) {
                    return runtime + ".SprigRuntime.str(" + emitExpr(access.receiver) + ")";
                }
                return "null";
            default:
                return "null";
        }
    }

    private String emitIndex(Expr.Index index) {
        return emitIndexOn(index.receiver, index.index);
    }

    private String emitSubscript(Expr.Subscript subscript) {
        Expr index = subscript.index != null ? subscript.index : subscript.resolvedIndex;
        if (index == null) {
            // A generic application has no standalone Java value; calls and
            // case accesses are emitted by their parents.
            return "null";
        }
        return emitIndexOn(subscript.base, index);
    }

    private String emitIndexOn(Expr receiverExpr, Expr indexExpr) {
        Type receiver = receiverExpr.type == null ? null : receiverExpr.type.nonNull();
        if (receiver == NativeType.STRING) {
            return runtime + ".StringOps.elementAt(" + emitExpr(receiverExpr)
                    + ", " + runtime + ".NumericOps.toInt32Exact(" + emitExpr(indexExpr) + "))";
        }
        Type keyType = receiver instanceof MapType map ? map.key : NativeType.INT;
        String code = "(" + emitExpr(receiverExpr) + ").get(" + convertedExpression(indexExpr, keyType) + ")";
        if (containsTypeParameter(receiver)) {
            Type element = receiver instanceof ListType list ? list.element
                    : receiver instanceof MapType map ? NullableType.of(map.value) : NativeType.ERROR;
            code = unboxGeneric(code, element);
        }
        return code;
    }

    private String emitUnary(Expr.Unary unary) {
        if (unary.op.equals("not")) {
            return "(!" + emitExpr(unary.operand) + ")";
        }
        if (unary.op.equals("-") && unary.operand instanceof Expr.IntLit literal) {
            if (unary.type == NativeType.INT && literal.value.equals(java.math.BigInteger.ONE.shiftLeft(63)))
                return "java.lang.Long.MIN_VALUE";
            if (unary.type == NativeType.INT32 && literal.value.equals(java.math.BigInteger.ONE.shiftLeft(31)))
                return "java.lang.Integer.MIN_VALUE";
        }
        if (unary.op.equals("-")) {
            if (unary.type == NativeType.INT) return runtime + ".NumericOps.neg(" + emitExpr(unary.operand) + ")";
            if (unary.type == NativeType.INT32) return runtime + ".NumericOps.neg32(" + emitExpr(unary.operand) + ")";
            if (unary.type == NativeType.DECIMAL) return emitExpr(unary.operand) + ".negate()";
            if (unary.type == NativeType.BIGINT) return emitExpr(unary.operand) + ".negate()";
        }
        return "(" + unary.op + emitExpr(unary.operand) + ")";
    }

    /**
     * One side of a string join. Java's own concatenation renders String,
     * Int, Int32, Float, Float32 and Bool exactly as {@code SprigRuntime.str}
     * does, so only other types go through it. Every {@code str} call inlines
     * the general formatter; in one long top-level block those copies used up
     * HotSpot's inlining budget and left a later hot loop's arithmetic as real
     * calls. The checker guarantees one side is a String, so Java concatenates.
     */
    private String joinOperand(Type type, String code) {
        if (type == NativeType.STRING || type == NativeType.INT || type == NativeType.INT32
                || type == NativeType.FLOAT || type == NativeType.FLOAT32 || type == NativeType.BOOL) {
            return code;
        }
        return runtime + ".SprigRuntime.str(" + code + ")";
    }

    private String emitBinary(Expr.Binary binary) {
        return emitBinary(binary, emitExpr(binary.left), emitExpr(binary.right), false);
    }

    private String emitBinary(Expr.Binary binary, String left, String right, boolean captured) {
        String op = binary.op;
        if (op.equals("and")) {
            return "(" + left + " && " + right + ")";
        }
        if (op.equals("or")) {
            return "(" + left + " || " + right + ")";
        }
        if (op.equals("in")) {
            Type rightType = binary.right.type == null ? null : binary.right.type.nonNull();
            Type expected = rightType instanceof MapType map ? map.key
                    : rightType instanceof ListType list ? list.element : NativeType.STRING;
            left = convert(left, binary.left.type, expected);
            // Runtime helpers keep Sprig's left-to-right operand evaluation;
            // `right.contains(left)` would evaluate the container first.
            if (rightType instanceof MapType) {
                return "(" + runtime + ".SprigRuntime.mapContainsKey(" + left + ", " + right + "))";
            }
            if (rightType instanceof ListType) {
                return "(" + runtime + ".SprigRuntime.listContains(" + left + ", " + right + "))";
            }
            return "(" + runtime + ".SprigRuntime.stringContains(" + left + ", " + right + "))";
        }
        if (op.equals("==") || op.equals("!=")) {
            boolean negate = op.equals("!=");
            if (binary.left instanceof Expr.NullLit || binary.right instanceof Expr.NullLit) {
                return wrapNegate(negate, "(" + left + " == " + right + ")");
            }
            if (binary.comparisonType != null) {
                String call = runtime + ".SprigRuntime.equalsValue("
                        + convert(left, binary.left.type, binary.comparisonType) + ", "
                        + convert(right, binary.right.type, binary.comparisonType) + ")";
                return wrapNegate(negate, call);
            }
            Type base = binary.left.type == null ? null : binary.left.type.nonNull();
            Symbol accumulator = captured ? null : comparedWithEmptyText(binary);
            if (accumulator != null) {
                return wrapNegate(negate, localName(accumulator) + ".isEmpty()");
            }
            if (binary.valueEquality && isStringType(binary.left.type) && isStringType(binary.right.type)) {
                // Two Strings compare with Objects.equals directly; equalsValue
                // would first test both sides for Double and Float. The operands
                // are evaluated once, left to right. Objects.equals also for two
                // non-null Strings: a Java result trusted as non-null through its
                // annotations may still be null, and == then stays false, as
                // before, instead of throwing.
                String call = "java.util.Objects.equals(" + left + ", " + right + ")";
                return wrapNegate(negate, "(" + call + ")");
            }
            if (binary.valueEquality) {
                String call = runtime + ".SprigRuntime.equalsValue(" + left + ", " + right + ")";
                return negate ? "(!" + call + ")" : call;
            }
            if (base instanceof EnumType) {
                return wrapNegate(negate, "(" + left + " == " + right + ")");
            }
            String comparison = "(" + primitiveOperand(binary.left, left) + " == "
                    + primitiveOperand(binary.right, right) + ")";
            return wrapNegate(negate, comparison);
        }
        if (op.equals("+") && (binary.type == NativeType.STRING)) {
            return "(" + joinOperand(binary.left.type, left) + " + " + joinOperand(binary.right.type, right) + ")";
        }
        if (binary.genericOrdering) {
            String helper = switch (op) {
                case "<" -> "lessThan";
                case "<=" -> "lessOrEqual";
                case ">" -> "greaterThan";
                default -> "greaterOrEqual";
            };
            return runtime + ".SprigRuntime." + helper + "(" + left + ", " + right + ")";
        }
        if ((op.equals("<") || op.equals("<=") || op.equals(">") || op.equals(">="))
                && binary.left.type == NativeType.STRING) {
            String call = left + ".compareTo(" + right + ")";
            return "(" + call + " " + op + " 0)";
        }
        if ((op.equals("<") || op.equals("<=") || op.equals(">") || op.equals(">="))
                && (binary.left.type == NativeType.DECIMAL || binary.left.type == NativeType.BIGINT)) {
            return "(" + left + ".compareTo(" + right + ") " + op + " 0)";
        }
        if (binary.type == NativeType.INT || binary.type == NativeType.INT32
                || binary.type == NativeType.DECIMAL || binary.type == NativeType.BIGINT) {
            return numericOp(op, binary.type, left, right);
        }
        return "(" + left + " " + op + " " + right + ")";
    }

    private String numericOp(String op, Type type, String left, String right) {
        if (type == NativeType.BIGINT) {
            String method = switch (op) {
                case "+" -> "add"; case "-" -> "subtract"; case "*" -> "multiply";
                case "%" -> "remainder"; default -> null;
            };
            if (method != null) return left + "." + method + "(" + right + ")";
        }
        if (type == NativeType.DECIMAL) {
            String method = switch (op) {
                case "+" -> "add"; case "-" -> "subtract"; case "*" -> "multiply";
                default -> null;
            };
            if (method != null) return left + "." + method + "(" + right + ")";
        }
        if (type == NativeType.INT || type == NativeType.INT32) {
            String method = switch (op) {
                case "+" -> "add"; case "-" -> "sub"; case "*" -> "mul";
                case "%" -> "rem"; default -> null;
            };
            if (method != null) return runtime + ".NumericOps." + method
                    + (type == NativeType.INT32 ? "32" : "") + "(" + left + ", " + right + ")";
        }
        return "(" + left + " " + op + " " + right + ")";
    }

    private static String wrapNegate(boolean negate, String expression) {
        return negate ? "(!" + expression + ")" : expression;
    }

    /** {@code String} or {@code String?}. */
    private static boolean isStringType(Type type) {
        return type != null && type.nonNull() == NativeType.STRING;
    }

    /**
     * An operand of == or != as a Java primitive. A number or a Bool reaches
     * Java as a primitive or as an object: a list element, the variable of a
     * for loop over a collection, a lambda parameter, a map lookup and a
     * narrowed nullable are java.lang.Long, Double or Boolean objects. Between
     * two objects Java's == asks whether they are the same object, which two
     * equal numbers above 127 are not. A literal and the result of an operator
     * are primitives already. For every other operand the cast changes nothing
     * in a primitive and takes the value out of an object.
     */
    private String primitiveOperand(Expr expr, String code) {
        Type base = expr.type == null ? null : expr.type.nonNull();
        String primitive = base == NativeType.INT ? "long" : base == NativeType.INT32 ? "int"
                : base == NativeType.FLOAT ? "double" : base == NativeType.FLOAT32 ? "float"
                : base == NativeType.BOOL ? "boolean" : null;
        if (primitive == null || expr instanceof Expr.IntLit || expr instanceof Expr.FloatLit
                || expr instanceof Expr.BoolLit || expr instanceof Expr.Unary || expr instanceof Expr.Binary) {
            return code;
        }
        return "((" + primitive + ") (" + code + "))";
    }

    private String emitListLit(Expr.ListLit lit) {
        StringBuilder sb = new StringBuilder();
        if (lit.mutable) {
            sb.append(runtime + ".SprigMutableList.<").append(boxedJavaType(lit.type == null
                    ? NativeType.ERROR : ((ListType) lit.type).element)).append(">ofItems(");
        } else {
            sb.append(runtime + ".SprigList.<").append(boxedJavaType(lit.type == null
                    ? NativeType.ERROR : ((ListType) lit.type).element)).append(">ofItems(");
        }
        for (int i = 0; i < lit.items.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Expr item = lit.items.get(i);
            if (item instanceof Expr.NullLit) {
                // A lone null would be the varargs array itself (ofItems(null)):
                // cast it to the element type so it is one null element.
                sb.append("((").append(boxedJavaType(((ListType) lit.type).element)).append(") null)");
            } else {
                sb.append(convertedExpression(item, ((ListType) lit.type).element));
            }
        }
        return sb.append(')').toString();
    }

    // set() and ofEntries() own their keys, including for Java callers.
    // Also capture a collection before any later argument can change it.
    // A final constant value cannot do that. Null here means more pairs follow.
    private String captureKey(String value, Type type, Expr lastValue) {
        if (lastValue instanceof Expr.IntLit || lastValue instanceof Expr.FloatLit
                || lastValue instanceof Expr.BoolLit || lastValue instanceof Expr.StringLit
                || lastValue instanceof Expr.NullLit) return value;
        Type base = type.nonNull();
        if (base instanceof ListType || base instanceof MapType || base instanceof TypeParameterType) {
            return runtime + ".DataValues.copyKey(" + value + ")";
        }
        return value;
    }

    private String emitMapLit(Expr.MapLit lit) {
        MapType mapType = lit.type instanceof MapType mt ? mt : null;
        String keyType = mapType == null ? "java.lang.Object" : boxedJavaType(mapType.key);
        String valueType = mapType == null ? "java.lang.Object" : boxedJavaType(mapType.value);
        StringBuilder sb = new StringBuilder();
        sb.append(lit.mutable ? runtime + ".SprigMutableMap" : runtime + ".SprigMap")
          .append(".<").append(keyType).append(", ").append(valueType).append(">ofEntries(");
        for (int i = 0; i < lit.keys.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            String key = convertedExpression(lit.keys.get(i), mapType.key);
            Expr value = lit.values.get(i);
            sb.append(captureKey(key, mapType.key, i + 1 == lit.keys.size() ? value : null)).append(", ")
                    .append(convertedExpression(value, mapType.value));
        }
        return sb.append(')').toString();
    }

    private String emitLambda(Expr.Lambda lambda) {
        FunctionType functionType = lambda.type instanceof FunctionType ft ? ft : null;
        lambdaDepth++;
        int arity = lambda.params.size();
        String raw = runtime + ".Fn" + arity;
        StringBuilder sb = new StringBuilder("new ").append(raw).append('<');
        for (Decl.Param param : lambda.params) {
            sb.append(boxedJavaType(param.type)).append(", ");
        }
        String resultJava = functionType == null || functionType.result == NativeType.UNIT
                ? "java.lang.Void" : boxedJavaType(functionType.result);
        sb.append(resultJava).append(">() {").append('\n');
        sb.append("    public ").append(resultJava).append(" apply(");
        for (int i = 0; i < lambda.params.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Decl.Param param = lambda.params.get(i);
            sb.append(boxedJavaType(param.type)).append(' ').append(localName(param.symbol));
        }
        sb.append(") {").append('\n');
        for (Decl.Param param : lambda.params) {
            if (!param.type.isNullable() && !(param.type instanceof TypeParameterType)) sb.append("        java.util.Objects.requireNonNull(")
                    .append(localName(param.symbol)).append(", \"non-null callable argument\");\n");
        }
        if (functionType != null && functionType.result != NativeType.UNIT) {
            sb.append("        return ").append(convertedExpression(lambda.body, functionType.result)).append(";\n");
        } else {
            sb.append("        ").append(emitExpr(lambda.body)).append(";\n");
            sb.append("        return null;\n");
        }
        sb.append("    }\n").append('}');
        lambdaDepth--;
        if (lambda.boundReceiver != null) {
            // A method reference evaluates its receiver once, here, and the
            // function value reads the bound copy.
            return runtime + ".SprigRuntime.bind(" + emitExpr(lambda.boundReceiver) + ", ("
                    + boxedJavaType(lambda.receiverSymbol.type) + " " + localName(lambda.receiverSymbol) + ") -> "
                    + sb + ")";
        }
        return sb.toString();
    }

    private String emitCall(Expr.Call call) {
        ResolvedCall resolved = call.resolved;
        if (resolved == null || resolved.returnType == NativeType.ERROR) {
            return unchecked(call);
        }
        switch (resolved.kind) {
            case FUNCTION:
            case MODULE_FUNCTION:
                return finishGenericCall(resolved,
                        fnCall(resolved.symbol.module, fnName(resolved.methodDecl), call));
            case METHOD: {
                Decl.Func func = resolved.methodDecl;
                String receiver = thisRef();
                if (call.callee instanceof Expr.FieldAccess access) {
                    receiver = "(" + emitExpr(access.receiver) + ")";
                }
                String args = resolved.substitution.isEmpty()
                        ? positionalArgs(call)
                        : positionalArgsFor(call, func.params);
                return finishGenericCall(resolved,
                        receiver + "." + shapedCall(methodName(func), call, args));
            }
            case CLASS_CTOR:
                return "new " + typeNames.get(resolved.classDecl) + "(" + ctorArgs(resolved, call) + ")";
            case VARIANT_CTOR: {
                StringBuilder sb = new StringBuilder("new ").append(javaType(resolved.returnType)).append('(');
                for (int i = 0; i < resolved.variantCase.fields.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    Decl.Field field = resolved.variantCase.fields.get(i);
                    Expr value = findNamedArg(call, field.name);
                    if (value == null) {
                        sb.append(field.name).append("$missing");
                    } else {
                        sb.append(constructorArgument(value, field, resolved, true));
                    }
                }
                return sb.append(')').toString();
            }
            case FUNCTION_VALUE: {
                String invocation = emitExpr(call.callee) + ".apply(" + positionalArgs(call) + ")";
                Type result = resolved.returnType;
                // Java-produced callbacks may violate the Sprig-owned non-null ABI.
                if (result != NativeType.UNIT && !result.isNullable()
                        && !(result instanceof TypeParameterType)) {
                    invocation = "java.util.Objects.requireNonNull(" + invocation
                            + ", \"non-null callable result\")";
                }
                // A callable type that mentions a type parameter is a raw FnN,
                // whose apply returns Object: restore the result type here.
                if (result != NativeType.UNIT && containsTypeParameter(resolved.functionType)
                        && !javaType(result).equals("java.lang.Object")) {
                    return unboxGeneric(invocation, result);
                }
                return invocation;
            }
            case BUILTIN:
                return emitBuiltinFunction(resolved.builtinId, call);
            case BUILTIN_METHOD:
                return emitBuiltinMethod(call, resolved);
            case JVM_METHOD:
                return emitJvmMethod(call, resolved);
            case JVM_CTOR: {
                String created = resolved.returnType instanceof JavaType javaType && !javaType.args.isEmpty()
                        ? javaType(javaType) : sourceName(resolved.jvm.owner);
                return "new " + created + "(" + jvmArguments(call, resolved.jvm) + ")";
            }
            default:
                return "null";
        }
    }

    private static Decl.Func callFuncFromField(Expr.Call call) {
        Expr.FieldAccess access = (Expr.FieldAccess) call.callee;
        return access.resolved.methodDecl;
    }

    private static Decl.Func resolvedMethod(Expr.Call call) {
        Expr.FieldAccess access = (Expr.FieldAccess) call.callee;
        return access.resolved.methodDecl;
    }

    private String fnCall(Module module, String name, Expr.Call call) {
        Decl.Func func = call.resolved.methodDecl;
        String receiver = !func.local ? moduleClassName(module)
                : activeLocalFunctions.contains(func) ? localClass(func) + ".this" : localName(func.symbol);
        return receiver + "." + shapedCall(name, call, positionalArgs(call));
    }

    // ------------------------------------------------------------------
    // v0.8 generics: erased and boxed
    // ------------------------------------------------------------------

    /** Unboxes a generic (Object-typed) call result back to the Sprig type. */
    private String finishGenericCall(ResolvedCall resolved, String code) {
        Decl.Func func = resolved.methodDecl;
        if (func != null && !resolved.substitution.isEmpty()
                && containsTypeParameter(func.returnType)) {
            return unboxGeneric(code, resolved.returnType);
        }
        return code;
    }

    private String positionalArgsFor(Expr.Call call, List<Decl.Param> params) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < call.args.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Expr value = call.args.get(i).value;
            Type declared = i < params.size() ? params.get(i).type : null;
            sb.append(genericArgument(value, declared, call.resolved.substitution));
        }
        return sb.toString();
    }

    /** Lower only the safe scalar widenings already approved by the checker.
     * Nullable adapters preserve null and evaluate their argument exactly once.
     */
    private String convertedExpression(Expr value, Type target) {
        return convert(emitExpr(value), value.type, target);
    }

    private String convert(String code, Type source, Type target) {
        if (source == null || target == null) return code;
        if (source.nonNull() == NativeType.INT32 && target.nonNull() == NativeType.INT) {
            return source.isNullable()
                    ? runtime + ".NumericOps.widenInt32Nullable(" + code + ")"
                    : "((long) (" + code + "))";
        }
        if (source.nonNull() == NativeType.FLOAT32 && target.nonNull() == NativeType.FLOAT) {
            return source.isNullable()
                    ? runtime + ".NumericOps.widenFloat32Nullable(" + code + ")"
                    : "((double) (" + code + "))";
        }
        return code;
    }

    /** Use the instantiated type before boxing into an erased generic slot. */
    private String genericArgument(Expr value, Type declared,
            Map<TypeParameterType, Type> substitution) {
        Type concrete = Substitution.apply(declared, substitution);
        String code = convertedExpression(value, concrete);
        if (declared == null || !containsTypeParameter(declared)
                || concrete == null || concrete.isNullable()) return code;
        Type base = concrete.nonNull();
        if (base == NativeType.INT) return "java.lang.Long.valueOf(" + code + ")";
        if (base == NativeType.INT32) return "java.lang.Integer.valueOf(" + code + ")";
        if (base == NativeType.FLOAT) return "java.lang.Double.valueOf(" + code + ")";
        if (base == NativeType.FLOAT32) return "java.lang.Float.valueOf(" + code + ")";
        if (base == NativeType.BOOL) return "java.lang.Boolean.valueOf(" + code + ")";
        return code;
    }

    private String unboxGeneric(String code, Type concrete) {
        if (concrete == null || concrete == NativeType.ERROR || concrete == NativeType.NULL) {
            return code;
        }
        Type base = concrete.nonNull();
        boolean nullable = concrete.isNullable();
        if (base == NativeType.INT) {
            return nullable ? "((java.lang.Long) " + code + ")"
                    : "((java.lang.Long) " + code + ").longValue()";
        }
        if (base == NativeType.INT32) {
            return nullable ? "((java.lang.Integer) " + code + ")"
                    : "((java.lang.Integer) " + code + ").intValue()";
        }
        if (base == NativeType.FLOAT) {
            return nullable ? "((java.lang.Double) " + code + ")"
                    : "((java.lang.Double) " + code + ").doubleValue()";
        }
        if (base == NativeType.FLOAT32) {
            return nullable ? "((java.lang.Float) " + code + ")"
                    : "((java.lang.Float) " + code + ").floatValue()";
        }
        if (base == NativeType.BOOL) {
            return nullable ? "((java.lang.Boolean) " + code + ")"
                    : "((java.lang.Boolean) " + code + ").booleanValue()";
        }
        if (base == NativeType.STRING) {
            return "((java.lang.String) " + code + ")";
        }
        if (base == NativeType.BIGINT) {
            return "((" + runtime + ".SprigBigInt) " + code + ")";
        }
        if (base == NativeType.DECIMAL) {
            return "((" + runtime + ".SprigDecimal) " + code + ")";
        }
        return "((" + javaType(concrete) + ") (" + code + "))";
    }

    private static boolean containsTypeParameter(Type type) {
        if (type == null) {
            return false;
        }
        if (type instanceof TypeParameterType) {
            return true;
        }
        if (type instanceof NullableType nullable) {
            return containsTypeParameter(nullable.inner);
        }
        if (type instanceof ListType list) {
            return containsTypeParameter(list.element);
        }
        if (type instanceof MapType map) {
            return containsTypeParameter(map.key) || containsTypeParameter(map.value);
        }
        if (type instanceof ClassType classType) {
            return classType.args.stream().anyMatch(JavaGenerator::containsTypeParameter);
        }
        if (type instanceof VariantType variantType) {
            return variantType.args.stream().anyMatch(JavaGenerator::containsTypeParameter);
        }
        if (type instanceof VariantCaseType caseType) {
            return caseType.variantArgs.stream().anyMatch(JavaGenerator::containsTypeParameter);
        }
        if (type instanceof FunctionType function) {
            return function.params.stream().anyMatch(JavaGenerator::containsTypeParameter)
                    || containsTypeParameter(function.result);
        }
        if (type instanceof JavaType javaType) {
            return javaType.args.stream().anyMatch(JavaGenerator::containsTypeParameter);
        }
        return false;
    }

    private static Expr findNamedArg(Expr.Call call, String fieldName) {
        for (Expr.Arg arg : call.args) {
            if (arg.name != null && arg.name.equals(fieldName)) {
                return arg.value;
            }
        }
        return null;
    }

    private String positionalArgs(Expr.Call call) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < call.args.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Type expected = null;
            if (call.resolved.methodDecl != null && i < call.resolved.methodDecl.params.size()) {
                expected = Substitution.apply(call.resolved.methodDecl.params.get(i).type,
                        call.resolved.substitution);
            } else if (call.resolved.functionType != null
                    && i < call.resolved.functionType.params.size()) {
                expected = call.resolved.functionType.params.get(i);
            }
            sb.append(convertedExpression(call.args.get(i).value, expected));
        }
        return sb.toString();
    }

    private String shape(Type type) {
        Type base = type == null ? null : type.nonNull();
        if (base instanceof TypeParameterType p && shapeOwner != null && p.owner == shapeOwner) {
            return "$shape$" + shapeOwner.typeParams.indexOf(p.name);
        }
        if (base instanceof ListType list && !list.mutable) return "\"L\" + " + shape(list.element);
        if (base instanceof MapType map && !map.mutable) return "\"M\" + " + shape(map.key) + " + " + shape(map.value);
        return "\".\"";
    }

    private String snapshot(String value, Type type) {
        String shape = shape(type);
        if (shape.equals("\".\"")) return value;
        return runtime + ".DataValues.<" + javaType(type) + ">snapshot(" + value + ", " + shape + ")";
    }

    private String constructorArgument(Expr value, Decl.Field field, ResolvedCall call, boolean structural) {
        String code = genericArgument(value, field.type, call.substitution);
        // The erased constructor knows the declared shape only. Freeze
        // collections substituted for a type parameter at the typed call.
        if (!structural || !containsTypeParameter(field.type)) return code;
        return snapshot(code, Substitution.apply(field.type, call.substitution));
    }

    private String ctorArgs(ResolvedCall resolved, Expr.Call call) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Decl.Field field : resolved.classDecl.fields) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            Expr value = findNamedArg(call, field.name);
            if (value != null) {
                sb.append(constructorArgument(value, field, resolved, resolved.classDecl.data != null));
            } else if (field.defaultExpr != null) {
                // Defaults are evaluated at the construction site, which may run
                // before a top-level binding the default reads.
                fieldDefaultDepth++;
                sb.append(constructorArgument(field.defaultExpr, field, resolved, resolved.classDecl.data != null));
                fieldDefaultDepth--;
            } else {
                sb.append(field.name).append("$missing");
            }
        }
        return sb.toString();
    }

    private String namedArg(Expr.Call call, String fieldName, Expr fallback) {
        for (Expr.Arg arg : call.args) {
            if (arg.name != null && arg.name.equals(fieldName)) {
                return emitExpr(arg.value);
            }
        }
        if (fallback != null) {
            return emitExpr(fallback);
        }
        return fieldName + "$missing";
    }

    private String emitBuiltinFunction(String id, Expr.Call call) {
        return switch (id) {
            case "print" -> runtime + ".SprigRuntime.print(" + emitExpr(call.args.get(0).value) + ")";
            case "range" -> {
                StringBuilder sb = new StringBuilder(runtime + ".SprigRuntime.range(");
                for (int i = 0; i < call.args.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(emitExpr(call.args.get(i).value));
                }
                yield sb.append(')').toString();
            }
            case "assert" -> emitAssertion(call);
            default -> "null";
        };
    }

    /** A switch expression gives the two operands locals, even inside an
     * expression lambda. The comparison finishes before the optional message
     * runs. Only a failed assertion allocates a record or renders a value. */
    private String emitAssertion(Expr.Call call) {
        Expr condition = call.args.get(0).value;
        String check = runtime + ".SprigRuntime";
        String failure = "new " + check + ".AssertionFailure(" + assertionText(condition);
        String result;
        if (condition instanceof Expr.Binary b && Set.of("==", "!=", "<", "<=", ">", ">=", "in").contains(b.op)) {
            StringBuilder block = new StringBuilder("switch (0) { default -> { ");
            String left = captureOperand(block, b.left);
            String right = captureOperand(block, b.right);
            String comparison = emitBinary(b, left, right, true);
            result = block + "yield " + comparison + " ? null : " + failure
                    + operandDetails(b.left, left) + operandDetails(b.right, right) + "); } }";
        } else {
            result = "(" + emitExpr(condition) + ") ? null : " + failure + ", null, null, null, null)";
        }
        String message = call.args.size() == 2 ? emitExpr(call.args.get(1).value) : "null";
        return check + ".checkAssertion(" + result + ", " + message + ")";
    }

    private String captureOperand(StringBuilder block, Expr expr) {
        if (expr instanceof Expr.NullLit) return "null";
        String name = freshTemp("operand");
        block.append("var ").append(name).append(" = ").append(emitExpr(expr)).append("; ");
        return name;
    }

    private String operandDetails(Expr expr, String name) {
        if (expr instanceof Expr.NullLit || expr instanceof Expr.IntLit || expr instanceof Expr.FloatLit
                || expr instanceof Expr.StringLit || expr instanceof Expr.BoolLit
                || expr instanceof Expr.Unary unary && (unary.operand instanceof Expr.IntLit
                        || unary.operand instanceof Expr.FloatLit)) return ", null, null";
        return ", " + assertionText(expr) + ", " + name;
    }

    private String assertionText(Expr expr) {
        Span span = expr.span;
        String text = currentModule.source;
        if (text == null || span == null || span.startOffset < 0) return "null";
        int start = text.offsetByCodePoints(0, span.startOffset);
        int length = span.endOffset - span.startOffset;
        // Bound a single generated string constant even for generated input.
        int end = text.offsetByCodePoints(start, Math.min(length, 4096));
        return quote(text.substring(start, end) + (length > 4096 ? "..." : ""));
    }

    private String emitCopy(Expr.Call call, Expr.FieldAccess access, ClassType owner) {
        // Evaluate once, in written order. The constructor receives every
        // field, including omitted ones, so default expressions never rerun.
        String original = freshTemp("original");
        String type = javaType(owner);
        StringBuilder code = new StringBuilder("(switch (0) { default -> { ")
                .append(type).append(" ").append(original).append(" = ").append(emitExpr(access.receiver)).append("; ");
        Map<TypeParameterType, Type> substitution = Substitution.forClass(owner);
        Map<String, String> fields = new HashMap<>();
        for (Expr.Arg arg : call.args) {
            Decl.Field field = owner.decl.fields.stream().filter(f -> f.name.equals(arg.name)).findFirst().orElseThrow();
            String name = freshTemp("replacement");
            fields.put(field.name, name);
            String value = genericArgument(arg.value, field.type, substitution);
            if (containsTypeParameter(field.type)) value = snapshot(value, Substitution.apply(field.type, substitution));
            code.append(javaType(field.type)).append(" ").append(name).append(" = ").append(value).append("; ");
        }
        code.append("yield new ").append(type).append("(");
        List<String> args = new ArrayList<>();
        for (Decl.Field field : owner.decl.fields) {
            args.add(fields.getOrDefault(field.name, original + "." + mangle(field.name)));
        }
        return code.append(String.join(", ", args)).append("); } })").toString();
    }

    private String emitBuiltinMethod(Expr.Call call, ResolvedCall resolved) {
        String id = resolved.builtinId;
        Expr.FieldAccess access = (Expr.FieldAccess) call.callee;
        if (id.equals("Data.with")) return emitCopy(call, access, (ClassType) resolved.receiverType);
        if ((id.equals("String.length") || id.equals("String.isEmpty"))
                && access.receiver instanceof Expr.Name name && textAccumulators.contains(name.symbol)) {
            // The accumulator answers these from its builder. A loop that asks "is
            // this the first part?" before each append would otherwise take the
            // whole text out of the builder on every pass.
            return localName(name.symbol) + (id.equals("String.length") ? ".length()" : ".isEmpty()");
        }
        String recv = "(" + emitExpr(access.receiver) + ")";
        List<Expr> args = new ArrayList<>();
        for (Expr.Arg arg : call.args) {
            args.add(arg.value);
        }
        String a0 = args.isEmpty() ? null : emitExpr(args.get(0));
        String a1 = args.size() < 2 ? null : emitExpr(args.get(1));
        // Sprig builtins have fixed result widths. Do not let Java choose an
        // int/float overload from narrower, safely assignable actual arguments.
        if (id.equals("Int.min") || id.equals("Int.max")) {
            a0 = convertedExpression(args.get(0), NativeType.INT);
            a1 = convertedExpression(args.get(1), NativeType.INT);
        } else if (id.equals("Float.abs")) {
            a0 = convertedExpression(args.get(0), NativeType.FLOAT);
        }
        Type receiver = access.receiver.type == null ? null : access.receiver.type.nonNull();
        if (receiver instanceof ListType list) {
            if (Set.of("List.contains", "List.indexOf", "MutableList.append",
                    "MutableList.remove", "MutableList.contains").contains(id)) {
                a0 = convertedExpression(args.get(0), list.element);
            } else if (id.equals("MutableList.set") || id.equals("MutableList.insert")) {
                a1 = convertedExpression(args.get(1), list.element);
            }
        } else if (receiver instanceof MapType map) {
            if (Set.of("Map.get", "Map.containsKey", "MutableMap.set", "MutableMap.remove").contains(id)) {
                a0 = convertedExpression(args.get(0), map.key);
            }
            if (id.equals("MutableMap.set")) {
                a0 = captureKey(a0, map.key, args.get(1));
                a1 = convertedExpression(args.get(1), map.value);
            }
        }
        String code = switch (id) {
            case "toString" -> runtime + ".SprigRuntime.str(" + recv + ")";
            case "Int.toString" -> "java.lang.Long.toString(" + recv + ")";
            case "Int.toFloatExact" -> runtime + ".NumericOps.toFloatExact(" + recv + ")";
            case "Int.toFloatLossy" -> "((double) " + recv + ")";
            case "Int.toInt32Exact" -> runtime + ".NumericOps.toInt32Exact(" + recv + ")";
            case "Int.toDecimal", "Int32.toDecimal" -> runtime + ".SprigDecimal.fromInt(" + recv + ")";
            case "Int.divTrunc" -> runtime + ".NumericOps.divTrunc(" + recv + ", " + a0 + ")";
            case "Int.compareTo" -> "java.lang.Long.compare(" + recv + ", " + a0 + ")";
            case "Int32.compareTo" -> "java.lang.Integer.compare(" + recv + ", " + a0 + ")";
            case "Float.compareTo" -> "java.lang.Double.compare(" + recv + ", " + a0 + ")";
            case "Float32.compareTo" -> "java.lang.Float.compare(" + recv + ", " + a0 + ")";
            case "Decimal.compareTo", "BigInt.compareTo" -> "java.lang.Integer.signum(" + recv + ".compareTo(" + a0 + "))";
            case "String.lastIndexOf" -> runtime + ".StringOps.lastIndexOf(" + recv + ", " + a0 + ")";
            case "Int32.divTrunc" -> runtime + ".NumericOps.divTrunc32(" + recv + ", " + a0 + ")";
            case "Int32.toInt" -> "((long) " + recv + ")";
            case "Int32.toFloat" -> "((double) " + recv + ")";
            case "Int32.toString" -> "java.lang.Integer.toString(" + recv + ")";
            case "Int.abs" -> runtime + ".NumericOps.abs(" + a0 + ")";
            case "Int.min" -> "java.lang.Math.min(" + a0 + ", " + a1 + ")";
            case "Int.max" -> "java.lang.Math.max(" + a0 + ", " + a1 + ")";
            case "Float.toString" -> "java.lang.Double.toString(" + recv + ")";
            case "Float.isNaN" -> "java.lang.Double.isNaN(" + recv + ")";
            case "Float.toIntExact" -> runtime + ".NumericOps.floatToIntExact(" + recv + ")";
            case "Float.toIntTrunc" -> runtime + ".NumericOps.floatToIntTrunc(" + recv + ")";
            case "Float.toFloat32Exact" -> runtime + ".NumericOps.toFloat32Exact(" + recv + ")";
            // Two casts: Java does not narrow a java.lang.Double, as a list element is, in one.
            case "Float.toFloat32Lossy" -> "((float) (double) " + recv + ")";
            case "Float.isInfinite" -> "java.lang.Double.isInfinite(" + recv + ")";
            case "Float.isFinite" -> "java.lang.Double.isFinite(" + recv + ")";
            case "Float.approxEqual" -> runtime + ".NumericOps.approxEqual(" + recv + ", " + a0 + ", " + a1 + ")";
            case "Float.sqrt" -> "java.lang.StrictMath.sqrt(" + a0 + ")";
            case "Float.abs" -> "java.lang.StrictMath.abs(" + a0 + ")";
            case "Float.floor" -> "java.lang.StrictMath.floor(" + a0 + ")";
            case "Float.ceil" -> "java.lang.StrictMath.ceil(" + a0 + ")";
            case "Float32.toFloat" -> "((double) " + recv + ")";
            case "Float32.toString" -> "java.lang.Float.toString(" + recv + ")";
            case "Float32.isNaN" -> "java.lang.Float.isNaN(" + recv + ")";
            case "Float32.isInfinite" -> "java.lang.Float.isInfinite(" + recv + ")";
            case "Float32.isFinite" -> "java.lang.Float.isFinite(" + recv + ")";
            case "Decimal.parse" -> runtime + ".SprigDecimal.parse(" + a0 + ")";
            case "Decimal.parseOrNull" -> runtime + ".SprigDecimal.parseOrNull(" + a0 + ")";
            case "Decimal.fromJava" -> runtime + ".SprigDecimal.fromJava(" + a0 + ")";
            case "Decimal.divide" -> recv + ".divide(" + a0 + ", " + a1 + ", " + emitExpr(args.get(2)) + ")";
            case "Decimal.toString" -> recv + ".toString()";
            case "Decimal.toIntExact" -> recv + ".toIntExact()";
            case "Decimal.toFloatExact" -> recv + ".toFloatExact()";
            case "Decimal.toFloatLossy" -> recv + ".toFloatLossy()";
            case "Decimal.toJava" -> recv + ".toJava()";
            case "BigInt.parse" -> runtime + ".SprigBigInt.parse(" + a0 + ")";
            case "BigInt.parseOrNull" -> runtime + ".SprigBigInt.parseOrNull(" + a0 + ")";
            case "BigInt.fromInt" -> runtime + ".SprigBigInt.fromInt(" + a0 + ")";
            case "BigInt.fromJava" -> runtime + ".SprigBigInt.fromJava(" + a0 + ")";
            case "BigInt.divTrunc" -> recv + ".divTrunc(" + a0 + ")";
            case "BigInt.toString" -> recv + ".toString()";
            case "BigInt.toIntExact" -> recv + ".toIntExact()";
            case "BigInt.toFloatExact" -> recv + ".toFloatExact()";
            case "BigInt.toFloatLossy" -> recv + ".toFloatLossy()";
            case "BigInt.toDecimal" -> recv + ".toDecimal()";
            case "BigInt.toJava" -> recv + ".toJava()";
            case "Bool.toString" -> "java.lang.Boolean.toString(" + recv + ")";
            case "Bytes.fromJava" -> runtime + ".SprigBytes.fromJava(" + a0 + ")";
            case "Bytes.toJava" -> recv + ".toJava()";
            case "Bytes.length" -> recv + ".length()";
            case "Bytes.byte_at" -> recv + ".byteAt(" + a0 + ")";
            case "Bytes.slice" -> recv + ".slice(" + a0 + ", " + a1 + ")";
            case "Bytes.toString" -> recv + ".toString()";
            case "String.length" -> runtime + ".StringOps.length(" + recv + ")";
            case "String.isEmpty" -> recv + ".isEmpty()";
            case "String.charAt" -> runtime + ".StringOps.elementAt(" + recv
                    + ", " + runtime + ".NumericOps.toInt32Exact(" + a0 + "))";
            case "String.codeAt" -> runtime + ".StringOps.codePointAt(" + recv
                    + ", " + runtime + ".NumericOps.toInt32Exact(" + a0 + "))";
            case "String.substring" -> a1 == null
                    ? runtime + ".StringOps.substring(" + recv
                        + ", " + runtime + ".NumericOps.toInt32Exact(" + a0 + "))"
                    : runtime + ".StringOps.substring(" + recv
                        + ", " + runtime + ".NumericOps.toInt32Exact(" + a0
                        + "), " + runtime + ".NumericOps.toInt32Exact(" + a1 + "))";
            case "String.indexOf" -> runtime + ".StringOps.indexOf(" + recv + ", " + a0 + ")";
            case "String.contains" -> runtime + ".StringOps.contains(" + recv + ", " + a0 + ")";
            case "String.startsWith" -> runtime + ".StringOps.startsWith(" + recv + ", " + a0 + ")";
            case "String.endsWith" -> runtime + ".StringOps.endsWith(" + recv + ", " + a0 + ")";
            case "String.compareTo" -> "java.lang.Integer.signum(" + recv + ".compareTo(" + a0 + "))";
            case "String.toUpperCase" -> recv + ".toUpperCase()";
            case "String.toLowerCase" -> recv + ".toLowerCase()";
            case "String.trim" -> recv + ".trim()";
            case "String.split" -> runtime + ".SprigRuntime.stringSplit(" + recv + ", " + a0 + ")";
            case "String.replace" -> runtime + ".StringOps.replace(" + recv + ", " + a0 + ", " + a1 + ")";
            case "String.repeat" -> recv + ".repeat(" + runtime + ".NumericOps.toInt32Exact(" + a0 + "))";
            case "String.toInt" -> runtime + ".SprigRuntime.parseInt(" + recv + ")";
            case "String.toIntOrNull" -> runtime + ".SprigRuntime.parseIntOrNull(" + recv + ")";
            case "String.toFloat" -> runtime + ".SprigRuntime.parseFloat(" + recv + ")";
            case "String.toFloatOrNull" -> runtime + ".SprigRuntime.parseFloatOrNull(" + recv + ")";
            case "String.toString" -> recv;
            case "String.join" -> runtime + ".SprigRuntime.stringJoin(" + a0 + ", " + a1 + ")";
            case "String.fromCode" -> "new java.lang.String(java.lang.Character.toChars(" + runtime + ".NumericOps.toInt32Exact(" + a0 + ")))";
            case "List.size", "Map.size" -> recv + ".size()";
            case "List.isEmpty", "Map.isEmpty" -> recv + ".isEmpty()";
            case "List.get" -> recv + ".get(" + a0 + ")";
            case "List.contains", "MutableList.contains" -> recv + ".contains(" + a0 + ")";
            case "List.indexOf" -> recv + ".indexOf(" + a0 + ")";
            case "List.toMutableList" -> recv + ".toMutableList()";
            case "List.toList" -> recv + ".toList()";
            case "List.map" -> recv + ".map(" + a0 + ")";
            case "List.filter" -> recv + ".filter(" + a0 + ")";
            case "List.forEach" -> recv + ".forEachItem(" + a0 + ")";
            case "MutableList.append" -> recv + ".append(" + a0 + ")";
            case "MutableList.set" -> recv + ".set(" + a0 + ", " + a1 + ")";
            case "MutableList.insert" -> recv + ".insert(" + a0 + ", " + a1 + ")";
            case "MutableList.removeAt" -> recv + ".removeAt(" + a0 + ")";
            case "MutableList.remove" -> recv + ".remove(" + a0 + ")";
            case "MutableList.clear" -> recv + ".clear()";
            case "MutableList.sort" -> recv + ".sortInPlace()";
            case "Map.get" -> recv + ".get(" + a0 + ")";
            case "Map.containsKey" -> recv + ".containsKey(" + a0 + ")";
            case "Map.keys" -> recv + ".keys()";
            case "Map.values" -> recv + ".values()";
            case "Map.toMutableMap" -> recv + ".toMutableMap()";
            case "Map.toMap" -> recv + ".toMap()";
            case "MutableMap.set" -> recv + ".set(" + a0 + ", " + a1 + ")";
            case "MutableMap.remove" -> recv + ".remove(" + a0 + ")";
            case "MutableMap.clear" -> recv + ".clear()";
            default -> "null";
        };
        if (containsTypeParameter(access.receiver.type)
                && (id.equals("List.get") || id.equals("Map.get")
                    || id.equals("MutableList.removeAt") || id.equals("MutableMap.remove")
                    || resolved.returnType instanceof ListType || resolved.returnType instanceof MapType)) {
            code = unboxGeneric(code, resolved.returnType);
        }
        return code;
    }

    private String emitJvmMethod(Expr.Call call, ResolvedCall resolved) {
        Expr callee = call.callee instanceof Expr.Subscript subscript ? subscript.base : call.callee;
        boolean receiverIsClass = callee instanceof Expr.FieldAccess access
                && access.receiver instanceof Expr.Name name
                && name.symbol != null && name.symbol.kind == Symbol.Kind.JAVA_TYPE;
        StringBuilder sb = new StringBuilder();
        if (resolved.jvm.superCall) {
            // The parent view: the inherited implementation on this object. The
            // qualified form also works from the anonymous Fn classes lambdas use.
            sb.append(typeNames.get(currentClassDecl)).append(".super");
        } else if (receiverIsClass) {
            sb.append(sourceName(resolved.jvm.owner));
        } else {
            sb.append(emitExpr(((Expr.FieldAccess) callee).receiver));
        }
        sb.append('.').append(resolved.jvm.name).append('(').append(jvmArguments(call, resolved.jvm));
        Class<?> rawReturn = ((java.lang.reflect.Method) resolved.jvm.executable).getReturnType();
        return convertJvmResult(rawReturn, boundJvmResult(rawReturn, resolved.returnType,
                sb.append(')').toString()));
    }

    /**
     * A concrete generic boundary can erase to {@code Object} at the JVM level
     * (e.g. {@code Box[String].get()} or an inherited {@code T get()}); insert
     * the statically justified cast when the raw result class cannot carry the
     * mapped Sprig type.
     */
    private String boundJvmResult(Class<?> rawReturn, Type mapped, String code) {
        if (mapped == null || mapped == NativeType.ERROR || mapped == NativeType.NULL
                || mapped == NativeType.UNIT || rawReturn == void.class) {
            return code;
        }
        // Primitive returns already carry the exact Java value type, and
        // convertJvmResult adapts the boxed char/Short/Byte shapes.
        if (rawReturn.isPrimitive() || rawReturn == Character.class
                || rawReturn == Short.class || rawReturn == Byte.class) {
            return code;
        }
        Class<?> mappedRaw = sprig.compiler.sem.JavaTypes.boxedFor(mapped);
        if (mappedRaw == null || mappedRaw == rawReturn) {
            return code;
        }
        if (mapped instanceof JavaType javaType && javaType.clazz == rawReturn) {
            return code;
        }
        return unboxGeneric(code, mapped);
    }

    private String convertJvmResult(Class<?> javaType, String code) {
        if (javaType == char.class) return "java.lang.String.valueOf(" + code + ")";
        if (javaType == Character.class) return runtime + ".SprigRuntime.fromJavaCharacter(" + code + ")";
        if (javaType == Short.class) return runtime + ".SprigRuntime.fromJavaShort(" + code + ")";
        if (javaType == Byte.class) return runtime + ".SprigRuntime.fromJavaByte(" + code + ")";
        return code;
    }

    /**
     * Source-level parameter class for a JVM member. Bound generic calls box
     * arguments to the mapped formal (Int32 binds to int/Integer), so an
     * erased Object parameter still receives the right wrapper.
     */
    private static Class<?> jvmParameter(sprig.compiler.sem.JvmMember member, int index) {
        Class<?> raw = member.executable.getParameterTypes()[index];
        if (member.bindings.isEmpty()) {
            return raw;
        }
        Type mapped = sprig.compiler.sem.JavaTypes.mapFormal(
                JvmMetadata.genericParameterTypes(member.executable)[index], raw, member.bindings);
        Class<?> preferred = sprig.compiler.sem.JavaTypes.preferredRaw(mapped);
        return preferred != null ? preferred : raw;
    }

    /**
     * The argument list of a Java call: one converted expression per fixed
     * parameter, an adapter for a Sprig function value handed to a
     * functional-interface formal, and the trailing arguments of an expanded
     * varargs call packed into a new array of the element class.
     */
    private String jvmArguments(Expr.Call call, sprig.compiler.sem.JvmMember member) {
        Class<?>[] params = member.executable.getParameterTypes();
        int fixed = member.varargsExpanded ? params.length - 1 : call.args.size();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(fixed, call.args.size()); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(jvmArgument(call.args.get(i).value, member, i));
        }
        if (member.varargsExpanded) {
            Class<?> element = params[params.length - 1].getComponentType();
            if (fixed > 0) {
                sb.append(", ");
            }
            sb.append("new ").append(sourceName(element)).append("[] {");
            for (int i = fixed; i < call.args.size(); i++) {
                if (i > fixed) {
                    sb.append(", ");
                }
                sb.append(convertJvmArg(call.args.get(i).value, member, element));
            }
            sb.append('}');
        }
        return sb.toString();
    }

    private String jvmArgument(Expr arg, sprig.compiler.sem.JvmMember member, int index) {
        Class<?>[] params = member.executable.getParameterTypes();
        Class<?> functional = index < params.length
                ? sprig.compiler.sem.JavaTypes.boundFormalClass(
                        JvmMetadata.genericParameterTypes(member.executable)[index], params[index], member.bindings)
                : null;
        if (functional != null && arg.type != null && arg.type.nonNull() instanceof FunctionType
                && sprig.compiler.sem.JavaTypes.functionalMethod(functional) != null) {
            return javaCallableAdapter(arg, member, index);
        }
        Class<?> param = index < params.length ? jvmParameter(member, index) : Object.class;
        return convertJvmArg(arg, member, param);
    }

    /**
     * A Java lambda with explicitly typed parameters that calls the Sprig Fn
     * object, so javac targets the functional-interface formal and no new
     * runtime class is needed. The Fn's own boundary guards still apply to a
     * null argument coming from Java.
     */
    private String javaCallableAdapter(Expr arg, sprig.compiler.sem.JvmMember member, int index) {
        Class<?> raw = member.executable.getParameterTypes()[index];
        java.lang.reflect.Type generic = JvmMetadata.genericParameterTypes(member.executable)[index];
        // A formal erased to Object but bound through the receiver is its bound
        // interface here, as scoreBoundFormal already judged it.
        generic = sprig.compiler.sem.JavaTypes.boundFormalType(generic, member.bindings);
        raw = sprig.compiler.sem.JavaTypes.boundFormalClass(
                JvmMetadata.genericParameterTypes(member.executable)[index],
                member.executable.getParameterTypes()[index], member.bindings);
        java.lang.reflect.Method sam = sprig.compiler.sem.JavaTypes.functionalMethod(raw);
        Map<java.lang.reflect.TypeVariable<?>, Type> local =
                sprig.compiler.sem.JavaTypes.functionalBindings(generic, raw, member.bindings);
        if (local == null) {
            local = Map.of();
        }
        java.lang.reflect.Type[] samParams = sam.getGenericParameterTypes();
        StringBuilder params = new StringBuilder("(");
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < samParams.length; i++) {
            if (i > 0) {
                params.append(", ");
                names.append(", ");
            }
            String name = freshTemp("arg");
            params.append(javaSourceType(samParams[i], local)).append(" ").append(name);
            names.append(name);
        }
        params.append(')');
        // The argument is evaluated once at the call, even if Java never calls the adapter.
        String callback = freshTemp("callback");
        String invoke = callback + ".apply(" + names + ")";
        FunctionType expected = sprig.compiler.sem.JavaTypes.javaCallable(generic, raw, member.bindings);
        if (expected != null && arg.type != null && arg.type.nonNull() instanceof FunctionType actual
                && sprig.compiler.sem.TypeChecker.narrowsToInt32(expected.result, actual.result)) {
            // A Sprig callback returning Int for an int/Integer slot: checked narrowing.
            invoke = runtime + ".NumericOps.toInt32Exact(" + invoke + ")";
        }
        String body = sam.getReturnType() == void.class ? "{ " + invoke + "; }" : "{ return " + invoke + "; }";
        String context = freshTemp("context");
        return runtime + ".ModuleStart.<" + boxedJavaType(arg.type.nonNull()) + ", "
                + javaSourceType(generic, member.bindings) + ">adapt(" + emitExpr(arg) + ", (" + callback + ", "
                + context + ") -> " + params + " -> { try (var " + freshTemp("scope") + " = "
                + context + ".enter()) " + body + " })";
    }

    /** Java source spelling of a reflected type with the given variable bindings. */
    private String javaSourceType(java.lang.reflect.Type type, Map<java.lang.reflect.TypeVariable<?>, Type> bindings) {
        if (type instanceof Class<?> clazz) {
            return sourceName(clazz);
        }
        if (type instanceof java.lang.reflect.TypeVariable<?> variable) {
            Type bound = bindings.get(variable);
            if (bound instanceof sprig.compiler.types.JavaWildcardType wildcard) {
                // A lambda parameter for T on a List<? extends Number> receiver
                // is spelled as the bound; a wildcard is no standalone type.
                return boxedJavaType(wildcard.readAs());
            }
            return bound == null ? "java.lang.Object" : boxedJavaType(bound);
        }
        if (type instanceof java.lang.reflect.ParameterizedType applied
                && applied.getRawType() instanceof Class<?> rawClass) {
            StringBuilder sb = new StringBuilder(sourceName(rawClass)).append('<');
            java.lang.reflect.Type[] arguments = applied.getActualTypeArguments();
            for (int i = 0; i < arguments.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(javaSourceType(arguments[i], bindings));
            }
            return sb.append('>').toString();
        }
        if (type instanceof java.lang.reflect.WildcardType wildcard) {
            if (wildcard.getLowerBounds().length == 1) {
                return "? super " + javaSourceType(wildcard.getLowerBounds()[0], bindings);
            }
            java.lang.reflect.Type[] upper = wildcard.getUpperBounds();
            return upper.length == 1 && upper[0] != Object.class
                    ? "? extends " + javaSourceType(upper[0], bindings) : "?";
        }
        if (type instanceof java.lang.reflect.GenericArrayType array) {
            return javaSourceType(array.getGenericComponentType(), bindings) + "[]";
        }
        return "java.lang.Object";
    }

    private String convertJvmArg(Expr arg, sprig.compiler.sem.JvmMember member, Class<?> param) {
        String code = emitExpr(arg);
        Type type = arg.type;
        Type base = type == null ? null : type.nonNull();
        if (arg instanceof Expr.IntLit literal && (param == int.class || param == Integer.class)
                && literal.value.bitLength() < 32) return "((int) " + code + ")";
        if (arg instanceof Expr.IntLit && (param == short.class || param == Short.class)) return "((short) " + code + ")";
        if (arg instanceof Expr.IntLit && (param == byte.class || param == Byte.class)) return "((byte) " + code + ")";
        if (arg instanceof Expr.FloatLit && (param == float.class || param == Float.class)) return "((float) " + code + ")";
        if ((param == int.class || param == Integer.class) && base == NativeType.INT) {
            // Checked narrowing: fails at run time outside the Int32 range.
            return runtime + ".NumericOps.toInt32Exact(" + code + ")";
        }
        if (param == Long.class && base == NativeType.INT32) return "((long) " + code + ")";
        if (param == Double.class && base == NativeType.FLOAT32) return "((double) " + code + ")";
        if ((param == char.class || param == Character.class) && base == NativeType.STRING) {
            return code + ".charAt(0)";
        }
        if ((param == long.class || param == Long.class) && base == NativeType.INT) {
            return code;
        }
        if ((param == double.class || param == Double.class) && base == NativeType.FLOAT) {
            return code;
        }
        return code;
    }

    /**
     * A class-file constant holds at most 65,535 bytes of modified UTF-8. Longer
     * literals are emitted as chunks joined at runtime; String.join keeps javac
     * from folding them back into one constant, as it would with '+'.
     */
    private static String stringLiteral(String text) {
        final int chunk = 20_000; // at most 3 bytes per char: 60,000 bytes
        if (text.length() <= chunk) {
            return quote(text);
        }
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + chunk, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            parts.add(quote(text.substring(start, end)));
            start = end;
        }
        return "java.lang.String.join(\"\", " + String.join(", ", parts) + ")";
    }

    private static String quote(String text) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private void emitFile(String file, JavaWriter w) {
        output.sources.put(file, w.source());
        output.lineMaps.put(file, w.lineMap());
        output.uris.put(file, currentModule.path.toUri().toString());
    }

    private JavaWriter writer(Span span) {
        return new JavaWriter(currentModule.path.toUri().toString());
    }

    private static String simpleName(String qualified) {
        int dot = qualified.lastIndexOf('.');
        return dot >= 0 ? qualified.substring(dot + 1) : qualified;
    }
}
