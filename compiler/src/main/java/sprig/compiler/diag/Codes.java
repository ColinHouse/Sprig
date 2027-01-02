package sprig.compiler.diag;

/** Stable diagnostic codes. Never renumber or reuse a code for a new meaning. */
public final class Codes {
    private Codes() {
    }

    // CLI
    public static final String CLI_OPTION = "SPR-CLI-OPTION";
    public static final String API_TARGET = "SPR-API-TARGET";
    public static final String API_MEMBER = "SPR-API-MEMBER";
    public static final String WRAP_CHECK = "SPR-WRAP-CHECK";

    // LEX
    public static final String LEX_TAB = "SPR-LEX-TAB";
    public static final String LEX_INDENT_FIRST = "SPR-LEX-INDENT-FIRST";
    public static final String LEX_INDENT_INCONSISTENT = "SPR-LEX-INDENT-INCONSISTENT";
    public static final String LEX_UNCLOSED = "SPR-LEX-UNCLOSED";
    public static final String LEX_UNMATCHED = "SPR-LEX-UNMATCHED";
    public static final String LEX_CHAR = "SPR-LEX-CHAR";
    public static final String LEX_STRING = "SPR-LEX-STRING";

    // SYNTAX
    public static final String SYNTAX_ERROR = "SPR-SYNTAX-ERROR";

    // NAME
    public static final String NAME_UNRESOLVED = "SPR-NAME-UNRESOLVED";
    public static final String NAME_DUPLICATE = "SPR-NAME-DUPLICATE";
    public static final String NAME_DUPLICATE_MEMBER = "SPR-NAME-DUPLICATE-MEMBER";
    public static final String NAME_FIELD_SHADOW = "SPR-NAME-FIELD-SHADOW";
    public static final String NAME_LET_ASSIGN = "SPR-NAME-LET-ASSIGN";
    public static final String NAME_FORWARD_REFERENCE = "SPR-NAME-FORWARD-REFERENCE";
    public static final String NAME_NOT_A_VALUE = "SPR-NAME-NOT-A-VALUE";
    public static final String NAME_IMPORT = "SPR-NAME-IMPORT";
    public static final String NAME_PRIVATE = "SPR-NAME-PRIVATE";
    public static final String NAME_UNUSED_IMPORT = "SPR-NAME-UNUSED-IMPORT";
    public static final String NAME_IMPORT_CYCLE = "SPR-NAME-IMPORT-CYCLE";

    // TYPE
    public static final String TYPE_MISMATCH = "SPR-TYPE-MISMATCH";
    public static final String TYPE_NULL = "SPR-TYPE-NULL";
    public static final String TYPE_NULLABLE = "SPR-TYPE-NULLABLE";
    public static final String TYPE_CONDITION = "SPR-TYPE-CONDITION";
    public static final String TYPE_OPERAND = "SPR-TYPE-OPERAND";
    public static final String TYPE_RETURN = "SPR-TYPE-RETURN";
    public static final String TYPE_ASSIGN = "SPR-TYPE-ASSIGN";
    public static final String TYPE_INFER = "SPR-TYPE-INFER";
    public static final String TYPE_NOT_CALLABLE = "SPR-TYPE-NOT-CALLABLE";
    public static final String TYPE_UNIT = "SPR-TYPE-UNIT";
    public static final String TYPE_LAMBDA_PARAMETER = "SPR-TYPE-LAMBDA-PARAMETER";
    public static final String TYPE_FUNCTION_ARITY = "SPR-TYPE-FUNCTION-ARITY";
    public static final String TYPE_CAPTURE = "SPR-TYPE-CAPTURE";
    public static final String TYPE_CALLABLE_THROWS = "SPR-TYPE-CALLABLE-THROWS";
    public static final String NUM_RANGE = "SPR-NUM-RANGE";
    public static final String NUM_CONVERSION = "SPR-NUM-CONVERSION";
    public static final String NUM_DIVISION = "SPR-NUM-DIVISION";
    public static final String NUM_MIXED = "SPR-NUM-MIXED";
    public static final String COLLECTION_IMMUTABLE = "SPR-COLLECTION-IMMUTABLE";

    // GENERICS (v0.8)
    public static final String GENERIC_ARITY = "SPR-TYPE-GENERIC-ARITY";
    public static final String GENERIC_ARGS_REQUIRED = "SPR-TYPE-GENERIC-ARGS-REQUIRED";
    public static final String GENERIC_NULLABLE = "SPR-TYPE-GENERIC-NULLABLE";
    public static final String CONTRACT_CLAUSE = "SPR-CONTRACT-CLAUSE";
    public static final String RUNTIME_CONTRACT = "SPR-RUNTIME-CONTRACT";
    public static final String PROOF = "SPR-PROOF";
    public static final String TEST_CONTRACT = "SPR-TEST-CONTRACT";
    public static final String GENERIC_CONSTRAINT = "SPR-GENERIC-CONSTRAINT";

    // PROJECT (v0.8)
    public static final String PROJECT_MANIFEST = "SPR-PROJECT-MANIFEST";
    public static final String PROJECT_ENTRY = "SPR-PROJECT-ENTRY";
    public static final String PROJECT_UNSUPPORTED = "SPR-PROJECT-UNSUPPORTED";
    public static final String PROJECT_LOCK_MISSING = "SPR-PROJECT-LOCK-MISSING";
    public static final String PROJECT_LOCK_STALE = "SPR-PROJECT-LOCK-STALE";
    public static final String PROJECT_LOCK_SCHEMA = "SPR-PROJECT-LOCK-SCHEMA";
    public static final String PROJECT_NOT_EXPORTED = "SPR-PROJECT-NOT-EXPORTED";
    public static final String DEP_CYCLE = "SPR-DEP-CYCLE";
    public static final String DEP_NOT_FOUND = "SPR-DEP-NOT-FOUND";
    public static final String DEP_GIT = "SPR-DEP-GIT";
    public static final String DEP_OFFLINE = "SPR-DEP-OFFLINE";
    public static final String DEP_REGISTRY = "SPR-DEP-REGISTRY";
    public static final String DEP_CHECKSUM = "SPR-DEP-CHECKSUM";
    public static final String DEP_MAVEN = "SPR-DEP-MAVEN";

    // CALL
    public static final String CALL_NAMED_REQUIRED = "SPR-CALL-NAMED-REQUIRED";
    public static final String CALL_POSITIONAL_REQUIRED = "SPR-CALL-POSITIONAL-REQUIRED";
    public static final String CALL_DEFAULT = "SPR-CALL-DEFAULT";
    public static final String CALL_ARITY = "SPR-CALL-ARITY";
    public static final String CALL_UNKNOWN_FIELD = "SPR-CALL-UNKNOWN-FIELD";
    public static final String CALL_MISSING_FIELD = "SPR-CALL-MISSING-FIELD";
    public static final String CALL_DUPLICATE_FIELD = "SPR-CALL-DUPLICATE-FIELD";

    // MATCH
    public static final String MODULE_EXPORT = "SPR-MODULE-EXPORT";
    public static final String MODULE_EXPORT_ORDER = "SPR-MODULE-EXPORT-ORDER";
    public static final String MATCH_RESULT = "SPR-MATCH-RESULT";
    public static final String MATCH_INFERENCE = "SPR-MATCH-INFERENCE";
    public static final String MATCH_NONEXHAUSTIVE = "SPR-MATCH-NONEXHAUSTIVE";
    public static final String MATCH_DUPLICATE = "SPR-MATCH-DUPLICATE";
    public static final String MATCH_WRONG_TYPE = "SPR-MATCH-WRONG-TYPE";
    public static final String MATCH_ENUM_BINDER = "SPR-MATCH-ENUM-BINDER";
    public static final String MATCH_SHARED_BINDER = "SPR-MATCH-SHARED-BINDER";
    public static final String MATCH_SCRUTINEE = "SPR-MATCH-SCRUTINEE";
    public static final String MATCH_UNKNOWN_CASE = "SPR-MATCH-UNKNOWN-CASE";

    // FLOW
    public static final String FLOW_MISSING_RETURN = "SPR-FLOW-MISSING-RETURN";
    public static final String FLOW_UNREACHABLE = "SPR-FLOW-UNREACHABLE";
    public static final String FLOW_BREAK = "SPR-FLOW-BREAK";
    public static final String FLOW_CONTINUE = "SPR-FLOW-CONTINUE";
    public static final String FLOW_THROWS = "SPR-FLOW-THROWS";
    public static final String FLOW_RETHROWS = "SPR-FLOW-RETHROWS";
    public static final String FLOW_CATCH_NEVER_THROWN = "SPR-FLOW-CATCH-NEVER-THROWN";
    public static final String FLOW_THROWS_UNUSED = "SPR-FLOW-THROWS-UNUSED";

    // CLASS (contract classes)
    public static final String CLASS_ABSTRACT = "SPR-CLASS-ABSTRACT";

    // CONFORM (foreign JVM nominal contract)
    public static final String CONFORM_DATA = "SPR-CONFORM-DATA";
    public static final String CONFORM_SOURCE = "SPR-CONFORM-SOURCE";
    public static final String CONFORM_TARGET = "SPR-CONFORM-TARGET";
    public static final String CONFORM_MEMBER = "SPR-CONFORM-MEMBER";
    public static final String CONFORM_OVERLOAD = "SPR-CONFORM-OVERLOAD";
    public static final String CONFORM_EFFECTS = "SPR-CONFORM-EFFECTS";
    public static final String CONFORM_PARENT = "SPR-CONFORM-PARENT";

    // JVM
    public static final String JVM_CLASS = "SPR-JVM-CLASS";
    public static final String JVM_CLASSPATH = "SPR-JVM-CLASSPATH";
    public static final String JVM_DEPRECATED = "SPR-JVM-DEPRECATED";
    public static final String JVM_MEMBER = "SPR-JVM-MEMBER";
    public static final String JVM_AMBIGUOUS = "SPR-JVM-AMBIGUOUS";
    public static final String JVM_COMPILE = "SPR-JVM-COMPILE";
    public static final String JVM_INTERNAL = "SPR-JVM-INTERNAL";

    // BUNDLE (sprig build --bundle)
    public static final String BUNDLE_TOOLS = "SPR-BUNDLE-TOOLS";
    public static final String BUNDLE_JDEPS = "SPR-BUNDLE-JDEPS";
    public static final String BUNDLE_LAYOUT = "SPR-BUNDLE-LAYOUT";

    // RUNTIME
    public static final String RUNTIME_ERROR = "SPR-RUNTIME-ERROR";
    public static final String RUNTIME_EXCEPTION = "SPR-RUNTIME-EXCEPTION";
    public static final String PROGRAM_EXIT = "SPR-PROGRAM-EXIT";
}
