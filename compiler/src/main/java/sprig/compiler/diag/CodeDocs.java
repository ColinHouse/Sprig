package sprig.compiler.diag;

import java.util.LinkedHashMap;
import java.util.Map;

/** Short explanations for every stable diagnostic code ({@code sprig explain}). */
public final class CodeDocs {
    private static final Map<String, String> DOCS = Map.ofEntries(
            Map.entry(Codes.CLI_OPTION, "A CLI command is missing a required argument or has an unknown option."),
            Map.entry(Codes.API_TARGET, "The requested Sprig module or project API target cannot be resolved."),
            Map.entry(Codes.WRAP_CHECK, "Generated Java-to-Sprig wrapper source failed Sprig checking or formatting."),
            Map.entry(Codes.API_MEMBER, "The requested --member does not exist on the inspected Sprig declaration."),
            Map.entry(Codes.LEX_TAB, "Tabs are forbidden; Sprig indentation uses spaces only."),
            Map.entry(Codes.LEX_INDENT_FIRST, "The first code line of a file must start at column 1."),
            Map.entry(Codes.LEX_INDENT_INCONSISTENT, "A dedent must return to a previous indentation level."),
            Map.entry(Codes.LEX_UNCLOSED, "A '(' '[' or '{' was opened and never closed."),
            Map.entry(Codes.LEX_UNMATCHED, "A closing delimiter has no matching opener."),
            Map.entry(Codes.LEX_CHAR, "The input contains a character outside the Sprig lexer."),
            Map.entry(Codes.LEX_STRING, "A string literal or text block has an invalid delimiter or escape."),
            Map.entry(Codes.SYNTAX_ERROR, "The token sequence does not match the Sprig grammar."),
            Map.entry(Codes.NAME_UNRESOLVED, "A name has no declaration in the current scope chain."),
            Map.entry(Codes.NAME_DUPLICATE, "Two declarations share one name in one namespace."),
            Map.entry(Codes.NAME_DUPLICATE_MEMBER, "A class/variant declares the same member twice."),
            Map.entry(Codes.NAME_FIELD_SHADOW, "A parameter/local cannot shadow a current-class field."),
            Map.entry(Codes.NAME_LET_ASSIGN, "let bindings and let fields cannot be reassigned."),
            Map.entry(Codes.NAME_FORWARD_REFERENCE, "Top-level code uses a top-level binding before its declaration runs."),
            Map.entry(Codes.NAME_NOT_A_VALUE, "A type or module name was used as a value."),
            Map.entry(Codes.NAME_IMPORT, "An imported file or class cannot be resolved."),
            Map.entry(Codes.NAME_PRIVATE, "The name belongs to another module. Use its public function or factory to access it."),
            Map.entry(Codes.NAME_UNUSED_IMPORT, "The imported name is unused in this module."),
            Map.entry(Codes.NAME_IMPORT_CYCLE, "Sprig modules form an import cycle."),
            Map.entry(Codes.TYPE_MISMATCH, "Expected and actual types are not compatible."),
            Map.entry(Codes.TYPE_NULL, "null is only assignable to an explicit nullable type T?."),
            Map.entry(Codes.TYPE_NULLABLE, "A possibly-null value is used where non-null is required; check for null first."),
            Map.entry(Codes.TYPE_CONDITION, "Conditions must be Bool; Sprig has no truthiness."),
            Map.entry(Codes.TYPE_OPERAND, "Operator or method is not defined for this operand type."),
            Map.entry(Codes.TYPE_RETURN, "Returned value does not match the declared return type."),
            Map.entry(Codes.TYPE_ASSIGN, "Assignment value does not match the target type."),
            Map.entry(Codes.TYPE_INFER, "The type cannot be inferred without an annotation."),
            Map.entry(Codes.TYPE_NOT_CALLABLE, "The callee is not callable, or a Java or built-in method, print or a generic function was used as a value where it cannot be one."),
            Map.entry(Codes.TYPE_UNIT, "Unit is only valid as a function/method result; it cannot be used as a field, parameter, collection element, or ordinary value."),
            Map.entry(Codes.TYPE_FUNCTION_ARITY, "Function types and lambdas support zero to eight parameters."),
            Map.entry(Codes.TYPE_LAMBDA_PARAMETER, "A lambda parameter needs an annotation when its context does not determine the type."),
            Map.entry(Codes.TYPE_CAPTURE, "A lambda captures a var local; copy it into a let binding first."),
            Map.entry(Codes.TYPE_CALLABLE_THROWS, "A function value's throws clause does not fit where it is used; only fn(...) -> R throws Error exists, and it is not accepted where a function type without throws is expected."),
            Map.entry(Codes.GENERIC_ARITY, "A generic declaration was used with the wrong number of type arguments (supply every parameter in declaration order)."),
            Map.entry(Codes.GENERIC_ARGS_REQUIRED, "A generic call or constructor needs written [Type] arguments: its arguments do not say what a type parameter is, or two of them disagree."),
            Map.entry(Codes.GENERIC_NULLABLE, "Supply a non-nullable type argument for a Java class or method, or for a Sprig parameter used with '?'."),
            Map.entry(Codes.GENERIC_CONSTRAINT, "A requires clause names an unknown capability, or a contract or class in place of one (a contract is a type, never a bound), or is misplaced, or a type argument is not Comparable where the callee requires it"),
            Map.entry(Codes.PROJECT_MANIFEST, "sprig.toml is missing, malformed, or lacks a required field."),
            Map.entry(Codes.PROJECT_ENTRY, "The requested project entry point does not exist or the named --bin is unknown."),
            Map.entry(Codes.PROJECT_UNSUPPORTED, "The project or a dependency needs project features or a language version this compiler does not support."),
            Map.entry(Codes.PROJECT_LOCK_MISSING, "This project has no sprig.lock; run sprig resolve."),
            Map.entry(Codes.PROJECT_LOCK_STALE, "The compiler identity, sprig.toml or a dependency manifest differs from sprig.lock; run sprig resolve."),
            Map.entry(Codes.PROJECT_LOCK_SCHEMA, "The lockfile schema version is not supported by this compiler."),
            Map.entry(Codes.PROJECT_NOT_EXPORTED, "A module was imported from a dependency that does not export it."),
            Map.entry(Codes.DEP_CYCLE, "Sprig project dependencies form a cycle."),
            Map.entry(Codes.DEP_NOT_FOUND, "A declared Sprig dependency or module cannot be found."),
            Map.entry(Codes.DEP_GIT, "A Git dependency operation failed (missing git, remote, ref, or revision)."),
            Map.entry(Codes.DEP_OFFLINE, "A required dependency resource is missing from the cache in offline mode."),
            Map.entry(Codes.DEP_REGISTRY, "A package registry could not be read, or does not list the requested package or version."),
            Map.entry(Codes.DEP_CHECKSUM, "A locked dependency's bytes differ from its SHA-256; do not use the corrupted cache entry."),
            Map.entry(Codes.DEP_MAVEN, "A JVM (Maven) dependency operation failed."),
            Map.entry(Codes.NUM_RANGE, "A numeric literal is outside the target range or underflows to zero."),
            Map.entry(Codes.NUM_CONVERSION, "Numeric conversion may lose precision or range; use an explicit exact or lossy method."),
            Map.entry(Codes.NUM_DIVISION, "Integer / is rejected; use divTrunc for deliberate truncation or explicit Float/Decimal arithmetic."),
            Map.entry(Codes.NUM_MIXED, "Mixed binary/decimal or integer/floating arithmetic requires an explicit conversion."),
            Map.entry(Codes.COLLECTION_IMMUTABLE, "List/Map are read-only; convert with toMutableList()/toMutableMap()."),
            Map.entry(Codes.CALL_NAMED_REQUIRED, "Sprig class and variant constructors require named arguments."),
            Map.entry(Codes.CALL_POSITIONAL_REQUIRED, "Functions and JVM calls require positional arguments."),
            Map.entry(Codes.CALL_DEFAULT, "Only trailing parameters of a named function or method can have defaults."),
            Map.entry(Codes.CALL_ARITY, "Wrong number of arguments."),
            Map.entry(Codes.CALL_UNKNOWN_FIELD, "Named argument does not match any field."),
            Map.entry(Codes.CALL_MISSING_FIELD, "A required field was not provided."),
            Map.entry(Codes.CALL_DUPLICATE_FIELD, "The same named field was provided twice."),
            Map.entry(Codes.MODULE_EXPORT, "Declaration export needs a unique name referring to a public Sprig module declaration."),
            Map.entry(Codes.MODULE_EXPORT_ORDER, "Imports precede exports, which precede local declarations and statements."),
            Map.entry(Codes.MATCH_RESULT, "Expression match branches must be assignable to the contextual or first inferred non-null result type."),
            Map.entry(Codes.MATCH_INFERENCE, "All-null or unresolved expression match results require an explicit annotation."),
            Map.entry(Codes.MATCH_NONEXHAUSTIVE, "Every enum/variant case must have a match branch; there is no default."),
            Map.entry(Codes.MATCH_DUPLICATE, "A match branch repeats a case."),
            Map.entry(Codes.MATCH_WRONG_TYPE, "A match branch belongs to a different enum/variant."),
            Map.entry(Codes.MATCH_ENUM_BINDER, "Payloadless enum cases cannot bind 'as name'."),
            Map.entry(Codes.MATCH_SHARED_BINDER, "A match branch that names several cases cannot bind 'as name'."),
            Map.entry(Codes.MATCH_SCRUTINEE, "match requires a non-nullable enum or variant value."),
            Map.entry(Codes.MATCH_UNKNOWN_CASE, "The case name does not exist on the matched type."),
            Map.entry(Codes.FLOW_MISSING_RETURN, "A non-Unit function must return on every path."),
            Map.entry(Codes.FLOW_UNREACHABLE, "Statement follows a statement that always exits."),
            Map.entry(Codes.FLOW_BREAK, "break is only valid inside a loop."),
            Map.entry(Codes.FLOW_CONTINUE, "continue is only valid inside a loop."),
            Map.entry(Codes.FLOW_THROWS, "A recoverable error must be declared with throws or caught."),
            Map.entry(Codes.FLOW_RETHROWS, "rethrows needs a parameter whose function type declares throws Error; a function that also throws on its own declares throws Error instead."),
            Map.entry(Codes.FLOW_CATCH_NEVER_THROWN, "A catch names a checked Java exception that nothing in its try block can throw."),
            Map.entry(Codes.FLOW_THROWS_UNUSED, "A function declares a checked Java exception that its body can never throw."),
            Map.entry(Codes.CONFORM_DATA, "A Data class needs public let fields of data types. A copy or a structural key needs data type arguments too."),
            Map.entry(Codes.CONFORM_SOURCE, "Declare conformance in the module of a concrete Sprig class. A generic class can conform only to Data."),
            Map.entry(Codes.CONFORM_TARGET, "The conform target must be an imported public, non-generic, non-sealed Java interface, or with parentheses a public, non-final, non-generic Java class whose constructor the named fields select."),
            Map.entry(Codes.CLASS_ABSTRACT, "A contract class (a class whose methods have no body) declares fields, mixes methods with and without a body, is generic, or is constructed; a contract is implemented by classes that conform to it"),
            Map.entry(Codes.CONFORM_MEMBER, "A class method does not exactly match the Java method it witnesses or overrides, or a required abstract method is missing."),
            Map.entry(Codes.CONFORM_OVERLOAD, "The Java interface requires overloaded abstract methods, which Sprig classes cannot represent."),
            Map.entry(Codes.CONFORM_EFFECTS, "A witness method declares checked exceptions the Java interface method does not permit."),
            Map.entry(Codes.CONFORM_PARENT, "The parent view of a class that extends a Java class only calls inherited methods; it is not a value, has no fields and cannot reach abstract methods."),
            Map.entry(Codes.JVM_CLASS, "The imported Java class could not be loaded, or it lives in the unnamed package."),
            Map.entry(Codes.JVM_CLASSPATH, "A --classpath entry is missing, empty, or not a JAR/directory."),
            Map.entry(Codes.JVM_DEPRECATED, "Warning, not an error: a Java constructor, method or field annotated @Deprecated is called, accessed or overridden, or a deprecated class is imported."),
            Map.entry(Codes.JVM_MEMBER, "No Java method/constructor/field matches this call."),
            Map.entry(Codes.JVM_AMBIGUOUS, "The Java overload is ambiguous for these argument types."),
            Map.entry(Codes.JVM_COMPILE, "The generated Java source did not compile; may be a compiler bug."),
            Map.entry(Codes.JVM_INTERNAL, "Internal compiler or tooling failure."),
            Map.entry(Codes.RUNTIME_ERROR, "Uncaught Sprig Error value at runtime; the message carries the Error value."),
            Map.entry(Codes.RUNTIME_EXCEPTION,
                    "Uncaught JVM exception at runtime, wrapped with a Sprig source range; run --stacktrace for the JVM stack."),
            Map.entry(Codes.BUNDLE_TOOLS, "sprig build --bundle needs jdeps and jlink from a full JDK; the Java installation in use has none (a JRE)."),
            Map.entry(Codes.BUNDLE_JDEPS, "jdeps could not analyze the bundle's JARs to find the Java modules the program needs."),
            Map.entry(Codes.BUNDLE_LAYOUT, "The Java installation or the classpath has a layout the bundle cannot use: no packaged modules and no linkable runtime for jlink, a jlink failure, a previous bundle that cannot be removed, or a classpath entry that does not exist."),
            Map.entry(Codes.PROGRAM_EXIT, "The program ended with a non-zero exit status, or a sprig test program ran past 30 seconds."));

    private CodeDocs() {
    }

    public static String describe(String code) {
        return DOCS.getOrDefault(code, "Unknown diagnostic code " + code + "; run sprig codes.");
    }

    /** All codes in stable code order (used by {@code sprig codes}). */
    public static Map<String, String> all() {
        Map<String, String> sorted = new LinkedHashMap<>();
        DOCS.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
        return sorted;
    }
}
