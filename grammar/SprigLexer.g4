// Sprig v0.7 / Java target. LayoutTokenSource adds INDENT and DEDENT.
// Lexical rules only: all type and effect checks are performed after parsing.
lexer grammar SprigLexer;

tokens { INDENT, DEDENT }

GENERIC: 'generic';
CLASS: 'class';
ENUM: 'enum';
VARIANT: 'variant';
CONFORM: 'conform';
MATCH: 'match';
CASE: 'case';
FUNC: 'func';
FN: 'fn';
VAR: 'var';
LET: 'let';
IF: 'if';
ELIF: 'elif';
ELSE: 'else';
WHILE: 'while';
FOR: 'for';
IN: 'in';
RETURN: 'return';
BREAK: 'break';
CONTINUE: 'continue';
PASS: 'pass';
IMPORT: 'import';
AS: 'as';
TRY: 'try';
CATCH: 'catch';
FINALLY: 'finally';
THROW: 'throw';
THROWS: 'throws';
RETHROWS: 'rethrows';
REQUIRES: 'requires';
AND: 'and';
OR: 'or';
NOT: 'not';
TRUE: 'true';
FALSE: 'false';
NULL: 'null';

ARROW: '->';
FAT_ARROW: '=>';
EQEQ: '==';
NEQ: '!=';
LE: '<=';
GE: '>=';
PLUS_ASSIGN: '+=';
MINUS_ASSIGN: '-=';
STAR_ASSIGN: '*=';
SLASH_ASSIGN: '/=';
PERCENT_ASSIGN: '%=';
ASSIGN: '=';
LT: '<';
GT: '>';
PLUS: '+';
MINUS: '-';
STAR: '*';
SLASH: '/';
PERCENT: '%';
DOT: '.';
QUESTION: '?';
COLON: ':';
COMMA: ',';
LPAREN: '(';
RPAREN: ')';
LBRACK: '[';
RBRACK: ']';
LBRACE: '{';
RBRACE: '}';

// A number may hold a single '_' between two digits (1_000_000, 0xFF_FF); the
// separator changes nothing but how the number reads. An integer literal is
// decimal, or hexadecimal after 0x or 0X.
FLOAT: DIGITS '.' DIGITS EXP? | DIGITS EXP;
INT: DIGITS | '0' [xX] HEX_DIGITS;
// \u{...} names one Unicode scalar value with one to six hexadecimal digits;
// LayoutTokenSource checks the value.
STRING: '"' ('\\' (["\\nrt] | 'u{' HEX_DIGIT+ '}') | ~["\\\r\n])* '"';
// A closed string with an escape the language does not have. It is not part of
// the syntax: LayoutTokenSource reports the escape by name, so that the rest
// of the line is read as written.
BAD_STRING: '"' ('\\' ~[\r\n] | ~["\\\r\n])* '"';
IDENT: [a-zA-Z_] [a-zA-Z_0-9]*;
NEWLINE: '\r\n' | '\n' | '\r' {
    // ANTLR advances physical line/column state only for LF. Bare CR is also
    // a Sprig newline, so keep subsequent token positions consistent with it.
    setLine(getLine() + 1);
    setCharPositionInLine(0);
};
COMMENT: '#' ~[\r\n]* -> channel(HIDDEN);
SPACE: [ ]+ -> channel(HIDDEN);
TAB: '\t'; // LayoutTokenSource rejects tabs, including inline tabs.
ERROR_CHAR: .; // LayoutTokenSource rejects unknown characters; never silently skip.
fragment EXP: [eE] [+-]? DIGIT+;
fragment DIGITS: DIGIT ('_'? DIGIT)*;
fragment HEX_DIGITS: HEX_DIGIT ('_'? HEX_DIGIT)*;
fragment DIGIT: [0-9];
fragment HEX_DIGIT: [0-9a-fA-F];
