// Sprig v0.7 syntax grammar. ANTLR4 + separate Java layout token source.
// This grammar recognizes syntax, NOT static types, nullability, exhaustiveness,
// read-only collection rules, constructor call categories or JVM API validity.
parser grammar SprigParser;
options { tokenVocab=SprigLexer; }

// Imports have one canonical location: at the start of a module.
program
    : NEWLINE* ((importStatement | exportStatement) NEWLINE NEWLINE*)*
      (NEWLINE | exportStatement NEWLINE | moduleDeclaration | privateBinding
      | conformDefinition NEWLINE | statement)* EOF
    ;

moduleDeclaration: PRIV? (genericDefinition | classDefinition | enumDefinition | variantDefinition | functionDefinition);
privateBinding: PRIV variableDeclaration statementEnd;

// Declares a foreign JVM nominal contract: the Sprig class already specified
// by the left name satisfies the imported Java interface named on the right.
// 'to' stays a contextual word so existing identifiers named to keep working.
// The target is an imported Java type, Error, a contract class of this module,
// or alias.Contract from an imported Sprig module.
conformDefinition: CONFORM IDENT toClause IDENT (DOT IDENT)? superArguments? (AS IDENT)?;
toClause: {"to".equals(_input.LT(1).getText())}? IDENT;
// Fields handed to the Java superclass constructor; names only, no expressions.
superArguments: LPAREN (IDENT (COMMA IDENT)*)? RPAREN;

// v0.8: block-scoped generic parameters around exactly one declaration.
// Parameters are only visible inside this block and never leak. There is no
// arbitrary limit on their number.
genericDefinition: GENERIC typeParameterList COLON genericSuite;
typeParameterList: IDENT (COMMA IDENT)*;
genericSuite
    : NEWLINE INDENT genericBody DEDENT
    ;
genericBody: classDefinition | variantDefinition | functionDefinition;

importStatement: IMPORT (qualifiedName | STRING) (AS IDENT)?;
// Contextual keyword: existing variables/parameters/fields named export remain legal.
exportStatement: {"export".equals(_input.LT(1).getText())}? IDENT IDENT DOT IDENT;
qualifiedName: IDENT (DOT IDENT)*;

// A class is a block of fields and methods, or, for a record of immutable
// fields only, one line: class Pair(first: Int, second: Int). Both forms
// build the same class; var fields, defaults and methods need the block.
classDefinition
    : CLASS IDENT COLON classSuite
    | CLASS IDENT LPAREN inlineFields RPAREN NEWLINE
    ;
inlineFields: inlineField (COMMA inlineField)* COMMA?;
inlineField: IDENT COLON typeRef;
classSuite
    : NEWLINE INDENT (NEWLINE | fieldDeclaration statementEnd | classMethod | PASS NEWLINE)+ DEDENT
    ;
classMethod: PRIV? functionDefinition;
fieldDeclaration: PRIV? (VAR | LET) IDENT COLON typeRef (ASSIGN expression)?;

enumDefinition: ENUM IDENT COLON enumSuite;
enumSuite: NEWLINE INDENT (NEWLINE | IDENT NEWLINE)+ DEDENT;

// A sealed sum type: each variant case has immutable named fields.
// The semantic checker verifies unique cases, recursive type references,
// constructor field types, and exhaustive match coverage.
variantDefinition: VARIANT IDENT COLON variantSuite;
variantSuite: NEWLINE INDENT (NEWLINE | variantCase)+ DEDENT;
// v0.8 adds the expanded payload form for generic variants:
//     Some:
//         value: T
// The compact form Some(value: T) remains the canonical v0.7 style.
variantCase
    : IDENT (LPAREN variantFields RPAREN)? NEWLINE
    | IDENT COLON NEWLINE (INDENT (NEWLINE | variantField NEWLINE)+ DEDENT)?
    ;
variantFields: variantField (COMMA variantField)* COMMA?;
variantField: IDENT COLON typeRef;

// A function has a body after ':'. Inside a class, a method may end at the
// line break instead: a class whose methods all have no body is a contract
// (an interface) that other classes conform to; the AST builder rejects a
// bodiless function anywhere else.
functionDefinition
    : FUNC IDENT LPAREN parameters? RPAREN ARROW returnTypeRef
      (THROWS typeRef (COMMA typeRef)* | RETHROWS)? (COLON suite | NEWLINE)
    ;
parameters: parameter (COMMA parameter)* COMMA?;
parameter: IDENT COLON typeRef (ASSIGN expression)?;

// Named functions/methods have explicit parameter and return types.
// Local bindings can infer their type from their initializer.
typeRef
    : qualifiedName (LBRACK typeRef (COMMA typeRef)* RBRACK)? QUESTION?
    | functionType
    | LPAREN functionType RPAREN QUESTION?
    ;
// A function type's own throws clause binds to the nearest fn.
functionType: FN LPAREN (typeRef (COMMA typeRef)*)? RPAREN ARROW typeRef (THROWS typeRef)?;
// In a declaration's return position an unparenthesized function type takes no
// clause of its own, so `-> fn(Int) -> Int throws Error:` still declares that the
// function throws; a returned callable with a clause is written in parentheses.
returnTypeRef
    : qualifiedName (LBRACK typeRef (COMMA typeRef)* RBRACK)? QUESTION?
    | plainFunctionType
    | LPAREN functionType RPAREN QUESTION?
    ;
plainFunctionType: FN LPAREN (typeRef (COMMA typeRef)*)? RPAREN ARROW returnTypeRef;
variableDeclaration: (VAR | LET) IDENT typeAnnotation? ASSIGN expression;
typeAnnotation: COLON typeRef;

// At the start of a statement, 'match' and 'if' always begin the statement
// forms below: an expression statement is an orExpression, which never starts
// with either keyword, so one token of lookahead decides. (A predicate would
// let prediction read a whole if statement as a possible if expression, and an
// error in a later branch would then be reported against the first line.)
statement
    : simpleStatement statementEnd
    | ifStatement | whileStatement | forStatement | tryStatement | matchStatement
    ;
// A block expression already ends in DEDENT, which closes its physical line.
statementEnd: NEWLINE | {_input.LT(-1).getType() == DEDENT}?;
simpleStatement
    : variableDeclaration | assignment | requiresStatement | ensuresStatement
    | RETURN expression? | BREAK | CONTINUE | PASS | THROW expression
    | orExpression
    ;
// Capability bounds come first. A Boolean requirement has no colon.
requiresStatement: REQUIRES (IDENT COLON qualifiedName | expression);
// Contextual like 'to'. In particular, ensures(x) remains a function call.
ensuresStatement
    : {"ensures".equals(_input.LT(1).getText())
       && _input.LT(1).getStopIndex() + 1 < _input.LT(2).getStartIndex()}? IDENT expression
    ;
assignment: assignmentTarget assignmentOperator expression;
assignmentTarget: IDENT (DOT IDENT | LBRACK expression RBRACK)*;
assignmentOperator: ASSIGN | PLUS_ASSIGN | MINUS_ASSIGN | STAR_ASSIGN | SLASH_ASSIGN | PERCENT_ASSIGN;

ifStatement: IF expression COLON suite
    (ELIF expression COLON suite)* (ELSE COLON suite)?;
whileStatement: WHILE expression COLON suite;
forStatement: FOR IDENT IN expression COLON suite;
tryStatement
    : TRY COLON suite catchClause+ (FINALLY COLON suite)?
    | TRY COLON suite FINALLY COLON suite
    ;
catchClause: CATCH IDENT COLON typeRef (COMMA typeRef)* COLON suite;
suite: NEWLINE INDENT (NEWLINE | statement | functionDefinition)+ DEDENT;

// Statement match retains its existing suites. A branch names one enum case
// or variant case, with an optional binding of the entire payload, or several
// cases that share its body and bind nothing.
// The type checker rejects non-variant/non-enum scrutinees, duplicate cases,
// missing cases, bindings on payloadless enum cases and a binding on a branch
// for several cases. No wildcard/default: every case is named.
matchStatement: MATCH expression COLON matchSuite;
matchSuite: NEWLINE INDENT (NEWLINE | matchBranch)+ DEDENT;
matchBranch: CASE qualifiedName (COMMA qualifiedName)* (AS IDENT)? COLON suite;

matchExpression: MATCH expression COLON NEWLINE INDENT (NEWLINE | matchExpressionBranch)+ DEDENT;
matchExpressionBranch: CASE qualifiedName (COMMA qualifiedName)* (AS IDENT)? COLON NEWLINE INDENT NEWLINE* expression statementEnd NEWLINE* DEDENT;

// Both layouts build the same if expression. Only the indented form has
// elif branches. Let the AST builder diagnose a missing else so the editor
// can still check the condition, existing branches and surrounding code.
ifExpression
    : IF expression COLON
      ( ifExpressionBranch (ELIF expression COLON ifExpressionBranch)*
        // A malformed else after a dedent still belongs to this choice.
        (ELSE COLON ifExpressionBranch | {_input.LA(1) != ELSE}?)
      | shortIfBranch (ELSE COLON shortIfBranch)?
      )
    ;
ifExpressionBranch: NEWLINE INDENT NEWLINE* expression statementEnd NEWLINE* DEDENT;
// Inside delimiters layout drops NEWLINE. Keep the start of the value
// beside its colon there too. Parentheses delimit a nested short choice.
shortIfBranch: {_input.LT(-1).getLine() == _input.LT(1).getLine()}? orExpression;
expression: ifExpression | matchExpression | orExpression;
orExpression: andExpression (OR andExpression)*;
andExpression: notExpression (AND notExpression)*;
notExpression: NOT notExpression | comparisonExpression;
// No chained comparisons, assignment expressions or pipe operators.
comparisonExpression: additiveExpression (comparisonOperator additiveExpression)?;
comparisonOperator: EQEQ | NEQ | LT | LE | GT | GE | IN;
additiveExpression: multiplicativeExpression ((PLUS | MINUS) multiplicativeExpression)*;
multiplicativeExpression: unaryExpression ((STAR | SLASH | PERCENT) unaryExpression)*;
unaryExpression: (PLUS | MINUS) unaryExpression | postfixExpression;
postfixExpression
    : primaryExpression (DOT IDENT | LPAREN arguments? RPAREN
      | subscript)*
    ;
// The bracket payload is syntactically a type argument list when it parses
// as type references, otherwise an index expression. Which one applies is
// decided by the checker from symbol kinds (a type name versus a value), so
// `values[index]` keeps indexing while `Box[Int](...)` is a generic use.
subscript: LBRACK subscriptContent RBRACK;
subscriptContent: typeRef (COMMA typeRef)* | expression;
// Agent-friendly: positional and named arguments cannot mix syntactically.
// The checker ALSO enforces category: Sprig class/variant constructors are
// named-only; ordinary functions and JVM calls use positional arguments.
arguments: positionalArguments | namedArguments;
positionalArguments: expression (COMMA expression)* COMMA?;
namedArguments: namedArgument (COMMA namedArgument)* COMMA?;
namedArgument: IDENT ASSIGN expression;
primaryExpression
    : literal | IDENT | LPAREN expression RPAREN
    | listLiteral | mapLiteral | lambdaExpression
    ;
listLiteral: LBRACK (expression (COMMA expression)* COMMA?)? RBRACK;
mapLiteral: LBRACE (mapEntry (COMMA mapEntry)* COMMA?)? RBRACE;
mapEntry: expression COLON expression;
// Only lambdas can take their inputs from the enclosing function type.
lambdaExpression: FN LPAREN (lambdaParameter (COMMA lambdaParameter)* COMMA?)? RPAREN FAT_ARROW expression;
lambdaParameter: IDENT (COLON typeRef)? (ASSIGN expression)?;
literal: INT | FLOAT | STRING | TEXT_BLOCK | TRUE | FALSE | NULL;
