import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.antlr.v4.runtime.*;

/** Usage: ParseSmoke file.spr; nonzero exit on lexical/layout/syntax errors. */
public final class ParseSmoke {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: ParseSmoke <file.spr>");
        if ("--batch".equals(args[0])) {
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            String path;
            while ((path = input.readLine()) != null) {
                System.out.println(parse(Path.of(path)) ? "accept" : "reject");
            }
            return;
        }
        if (!parse(Path.of(args[0]))) System.exit(1);
        System.out.println("PARSE OK: " + args[0]);
    }

    private static boolean parse(Path file) throws Exception {
        var lexer = new SprigLexer(CharStreams.fromPath(file));
        var errors = new ErrorCounter(file);
        lexer.removeErrorListeners();
        lexer.addErrorListener(errors);
        CommonTokenStream stream;
        try {
            stream = new CommonTokenStream(new LayoutTokenSource(lexer));
        } catch (IllegalArgumentException error) {
            System.err.println(file + ": " + error.getMessage());
            return false;
        }
        var parser = new SprigParser(stream);
        parser.removeErrorListeners();
        parser.addErrorListener(errors);
        parser.program();
        return errors.count == 0 && parser.getNumberOfSyntaxErrors() == 0;
    }
    private static final class ErrorCounter extends BaseErrorListener {
        final Path file;
        ErrorCounter(Path file) { this.file = file; }
        int count;
        @Override public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol,
                int line, int charPositionInLine, String msg, RecognitionException e) {
            count++;
            System.err.println(file + ": line " + line + ":" + charPositionInLine + " " + msg);
        }
    }
}
