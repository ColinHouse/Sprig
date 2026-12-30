package sprig.compiler.front;
import sprig.compiler.parser.SprigLexer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.antlr.v4.runtime.CharStream;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.TokenFactory;
import org.antlr.v4.runtime.TokenSource;
import sprig.compiler.diag.Codes;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.Phase;
import sprig.compiler.diag.Span;

/**
 * Layout adapter for Sprig: converts physical NEWLINE plus leading columns into
 * logical NEWLINE/INDENT/DEDENT. Newlines inside (), [] and {} are ignored.
 *
 * <p>Unlike the design-kit reference harness this version reports diagnostics
 * through the shared sink and keeps going (error recovery), so a single run can
 * report several layout problems.
 */
public final class LayoutTokenSource implements TokenSource {
    private final TokenSource lexer;
    private final Diagnostics diagnostics;
    private final String uri;
    private final List<Token> output = new ArrayList<>();
    private int cursor = 0;
    private boolean unclosedGrouping;
    private boolean unterminatedString;

    public LayoutTokenSource(TokenSource lexer, Diagnostics diagnostics, String uri) {
        this.lexer = lexer;
        this.diagnostics = diagnostics;
        this.uri = uri;
        List<Token> raw = new ArrayList<>();
        while (true) {
            Token t = lexer.nextToken();
            if (t.getChannel() == Token.DEFAULT_CHANNEL || t.getType() == Token.EOF) raw.add(t);
            if (t.getType() == Token.EOF) {
                break;
            }
        }
        normalize(raw);
    }

    public boolean hasUnclosedGrouping() {
        return unclosedGrouping;
    }

    public boolean hasUnterminatedString() {
        return unterminatedString;
    }

    private static Span spanOf(Token token) {
        int line = Math.max(0, token.getLine() - 1);
        int column = Math.max(0, token.getCharPositionInLine());
        int length = token.getText() == null ? 0 : token.getText().length();
        return new Span(line, column, line, column + length,
                token.getStartIndex(), token.getStopIndex() + 1);
    }

    private CommonToken generated(int type, String text, Token near) {
        CommonToken token = new CommonToken(
                new org.antlr.v4.runtime.misc.Pair<>(lexer, lexer.getInputStream()),
                type, Token.DEFAULT_CHANNEL, near.getStartIndex(), near.getStartIndex() - 1);
        token.setText(text);
        token.setLine(near.getLine());
        token.setCharPositionInLine(near.getCharPositionInLine());
        token.setStartIndex(near.getStartIndex());
        token.setStopIndex(near.getStartIndex() - 1);
        return token;
    }

    /** The Sprig spelling for an operator or separator from another language, or null. */
    private static String foreignCharacterHint(String text) {
        return switch (text) {
            case ";" -> "Statements end at the line break; remove the ';'.";
            case "&" -> "Write 'and' for logical and, for example 'if ready and count > 0:'.";
            case "|" -> "Write 'or' for logical or, for example 'if empty or done:'.";
            case "!" -> "Write 'not' for negation, for example 'if not done:'; '!=' is inequality.";
            case "$", "`" -> "Build text with +, for example \"total: \" + total; Sprig has no string interpolation.";
            default -> null;
        };
    }

    private void error(String code, String message, Token near, String hint) {
        Diagnostic diagnostic = Diagnostic.error(code, Phase.LEX, message, uri, spanOf(near));
        if (hint != null) {
            diagnostic.withHint(hint);
        }
        diagnostics.add(diagnostic);
    }

    /** An escape is reported where it stands in the literal, not at the literal's quote. */
    private void escapeError(Token string, StringEscapes.Problem problem) {
        Span span = AstBuilder.inside(string, problem.start(), problem.end());
        diagnostics.add(Diagnostic.error(Codes.LEX_STRING, Phase.LEX, problem.message(), uri, span)
                .withHint(problem.hint()).withRelatedHelp("language"));
    }

    private void newline(Token near) {
        if (output.isEmpty()) {
            return;
        }
        int last = output.get(output.size() - 1).getType();
        if (last != SprigLexer.NEWLINE && last != SprigLexer.INDENT && last != SprigLexer.DEDENT) {
            output.add(generated(SprigLexer.NEWLINE, "\\n", near));
        }
    }

    private void normalize(List<Token> raw) {
        Deque<Integer> indents = new ArrayDeque<>();
        indents.push(0);
        Deque<Token> bracketOpeners = new ArrayDeque<>();
        for (int i = 0; i < raw.size(); i++) {
            Token token = raw.get(i);
            int type = token.getType();
            if (type == SprigLexer.TAB) {
                error(Codes.LEX_TAB, "Tabs are not allowed for indentation or inline whitespace",
                        token, "Sprig code blocks use spaces only; replace the tab with spaces.");
                continue;
            }
            if (type == SprigLexer.UNCLOSED_TEXT_BLOCK || type == SprigLexer.BAD_BLOCK_START) {
                String message = type == SprigLexer.UNCLOSED_TEXT_BLOCK
                        ? "Unterminated text block" : "The opening quotes of a text block must be followed by a newline";
                diagnostics.add(Diagnostic.error(Codes.LEX_STRING, Phase.LEX, message, uri,
                        AstBuilder.inside(token, 0, 3)).withRelatedHelp("language"));
                unterminatedString = true;
                // An unterminated block consumed the rest of the input, including
                // any real closing brackets. Avoid reporting those as missing.
                if (type == SprigLexer.UNCLOSED_TEXT_BLOCK) bracketOpeners.clear();
                continue;
            }
            if (type == SprigLexer.TEXT_BLOCK) {
                int tab = token.getText().indexOf('\t');
                if (tab >= 0) diagnostics.add(Diagnostic.error(Codes.LEX_TAB, Phase.LEX,
                        "Use spaces for indentation and \\t for a tab in a text block", uri,
                        AstBuilder.inside(token, tab, tab + 1)).withRelatedHelp("language"));
            }
            if (type == SprigLexer.STRING || type == SprigLexer.BAD_STRING || type == SprigLexer.TEXT_BLOCK) {
                StringEscapes.Problem problem = StringEscapes.firstProblem(token.getText());
                if (problem != null) {
                    escapeError(token, problem);
                }
                if (type == SprigLexer.BAD_STRING) {
                    // The escape is reported; the parser reads the literal as a string.
                    CommonToken string = new CommonToken(token);
                    string.setType(SprigLexer.STRING);
                    token = string;
                    type = SprigLexer.STRING;
                }
            }
            if (type == SprigLexer.ERROR_CHAR) {
                if ("\"".equals(token.getText())) {
                    int lineEndIndex = i + 1;
                    while (lineEndIndex < raw.size() && raw.get(lineEndIndex).getType() != SprigLexer.NEWLINE
                            && raw.get(lineEndIndex).getType() != Token.EOF) {
                        lineEndIndex++;
                    }
                    Token lineEnd = raw.get(lineEndIndex);
                    int line = Math.max(0, token.getLine() - 1);
                    int startColumn = Math.max(0, token.getCharPositionInLine());
                    int endColumn = Math.max(startColumn + 1, lineEnd.getCharPositionInLine());
                    Span span = new Span(line, startColumn, line, endColumn,
                            token.getStartIndex(), lineEnd.getStartIndex());
                    diagnostics.add(Diagnostic.error(Codes.LEX_STRING, Phase.LEX,
                            "Unterminated string literal", uri, span).withRelatedHelp("language"));
                    unterminatedString = true;
                    i = lineEndIndex - 1;
                    continue;
                }
                error(Codes.LEX_CHAR, "Invalid character '" + token.getText() + "'", token,
                        foreignCharacterHint(token.getText()));
                continue;
            }
            if (type == SprigLexer.NEWLINE) {
                if (!bracketOpeners.isEmpty()) {
                    continue;
                }
                int j = i + 1;
                while (j < raw.size() && raw.get(j).getType() == SprigLexer.NEWLINE) {
                    j++;
                }
                Token next = raw.get(j);
                newline(token);
                if (next.getType() != Token.EOF) {
                    adjustIndent(next, indents);
                }
                i = j - 1;
                continue;
            }
            if (type == Token.EOF) {
                if (!bracketOpeners.isEmpty()) {
                    error(Codes.LEX_UNCLOSED, "Unclosed grouping delimiter at end of file",
                            bracketOpeners.peek(), null);
                    unclosedGrouping = true;
                    bracketOpeners.clear();
                }
                newline(token);
                while (indents.size() > 1) {
                    indents.pop();
                    output.add(generated(SprigLexer.DEDENT, "<DEDENT>", token));
                }
                output.add(token);
                return;
            }
            if (output.isEmpty() && token.getCharPositionInLine() != 0) {
                error(Codes.LEX_INDENT_FIRST, "Unexpected indentation on the first code line",
                        token, null);
            }
            output.add(token);
            if (type == SprigLexer.LPAREN || type == SprigLexer.LBRACK || type == SprigLexer.LBRACE) {
                bracketOpeners.push(token);
            } else if (type == SprigLexer.RPAREN || type == SprigLexer.RBRACK || type == SprigLexer.RBRACE) {
                if (bracketOpeners.isEmpty()) {
                    error(Codes.LEX_UNMATCHED, "Unmatched closing delimiter", token, null);
                } else {
                    bracketOpeners.pop();
                }
            }
        }
    }

    private void adjustIndent(Token next, Deque<Integer> indents) {
        int column = next.getCharPositionInLine();
        int current = indents.peek();
        if (column > current) {
            indents.push(column);
            output.add(generated(SprigLexer.INDENT, "<INDENT>", next));
        } else if (column < current) {
            while (indents.size() > 1 && column < indents.peek()) {
                indents.pop();
                output.add(generated(SprigLexer.DEDENT, "<DEDENT>", next));
            }
            if (column != indents.peek()) {
                error(Codes.LEX_INDENT_INCONSISTENT,
                        "Inconsistent indentation: column " + (column + 1)
                                + " does not match any enclosing block",
                        next, "Use a consistent number of spaces per nesting level.");
            }
        }
    }

    @Override
    public Token nextToken() {
        if (cursor >= output.size()) {
            return output.get(output.size() - 1); // EOF is the final synthetic token
        }
        return output.get(cursor++);
    }

    @Override
    public int getLine() {
        return lexer.getLine();
    }

    @Override
    public int getCharPositionInLine() {
        return lexer.getCharPositionInLine();
    }

    @Override
    public CharStream getInputStream() {
        return lexer.getInputStream();
    }

    @Override
    public String getSourceName() {
        return lexer.getSourceName();
    }

    @Override
    public void setTokenFactory(TokenFactory<?> factory) {
        lexer.setTokenFactory(factory);
    }

    @Override
    public TokenFactory<?> getTokenFactory() {
        return lexer.getTokenFactory();
    }
}
