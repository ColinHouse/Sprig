package sprig.runtime.sqlite;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import sprig.runtime.Fn1;
import sprig.runtime.NonNull;

/** Narrow file-backed JDBC boundary. SQL and business rules belong to Sprig. */
public final class Database {
    private final String file;
    private final ConnectionFactory connections;
    /** The file of the transaction that this thread is running, if it is running one. */
    private static final ThreadLocal<String> ACTIVE_TRANSACTION = new ThreadLocal<>();

    @FunctionalInterface
    interface ConnectionFactory { Connection open(String url) throws SQLException; }

    public Database(String file) { this(file, DriverManager::getConnection); }

    // Package-private test seam: the public API never accepts or exposes JDBC resources.
    Database(String file, ConnectionFactory connections) {
        Objects.requireNonNull(file, "database file");
        if (file.isBlank() || file.equals(":memory:") || file.startsWith("file:"))
            throw new SqliteError("Use an ordinary SQLite file path; URI and in-memory databases are unsupported");
        this.connections = Objects.requireNonNull(connections);
        try {
            this.file = Path.of(file).toAbsolutePath().normalize().toString();
        } catch (java.nio.file.InvalidPathException invalid) {
            // A NUL character, or on Windows a character no file name may hold.
            throw new SqliteError("Cannot open SQLite database: the path is not valid", invalid);
        }
    }
    private Connection connect() throws SQLException {
        // Inside a transaction's callback, a call on the database itself would open a
        // second connection. A query through it does not see the transaction's writes,
        // and a write waits for the lock this same thread holds until the busy timeout.
        if (file.equals(ACTIVE_TRANSACTION.get()))
            throw new SqliteError("This database has a transaction running on this thread; "
                    + "call query and execute on the Transaction passed to the callback");
        Connection connection = connections.open("jdbc:sqlite:" + file);
        try {
            try (var statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("PRAGMA busy_timeout=5000");
            }
            return connection;
        } catch (SQLException | RuntimeException | Error failure) {
            try { connection.close(); }
            catch (SQLException | RuntimeException | Error close) {
                if (close != failure) failure.addSuppressed(close);
            }
            throw failure;
        }
    }
    public void initialize() {
        try (Connection connection = connect()) {
            // Establish the driver and file now; each later operation owns its resources.
        } catch (SQLException failure) { throw new SqliteError("Cannot open SQLite database", failure); }
    }
    /**
     * The offset after leading whitespace, semicolons, byte order marks and comments,
     * or -1 when a block comment runs to the end of the text.
     */
    private static int statementStart(String sql) {
        int offset = 0;
        while (offset < sql.length()) {
            if (Character.isWhitespace(sql.charAt(offset)) || sql.charAt(offset) == ';'
                    || sql.charAt(offset) == '\uFEFF') { offset++; continue; }
            if (sql.startsWith("--", offset)) {
                int end = sql.indexOf('\n', offset + 2);
                offset = end < 0 ? sql.length() : end + 1;
                continue;
            }
            if (sql.startsWith("/*", offset)) {
                int end = sql.indexOf("*/", offset + 2);
                if (end < 0) return -1;
                offset = end + 2;
                continue;
            }
            break;
        }
        return offset;
    }
    /** Transaction lifetimes belong to the library, never SQL control statements. */
    static void checkSql(String sql) {
        Objects.requireNonNull(sql, "SQL");
        int offset = statementStart(sql);
        if (offset < 0) throw new SqliteError("Unterminated SQL comment");
        int end = offset;
        while (end < sql.length() && Character.isLetter(sql.charAt(end))) end++;
        String keyword = sql.substring(offset, end).toUpperCase(Locale.ROOT);
        if (Set.of("BEGIN", "COMMIT", "END", "ROLLBACK", "SAVEPOINT", "RELEASE").contains(keyword))
            throw new SqliteError("SQL transaction control is unsupported; use an atomic batch or scoped transaction");
    }
    /**
     * JDBC runs only the first statement of a text and ignores the rest, so a second one is an
     * error. So is a text with none (empty, semicolons or comments alone): it is refused here,
     * with its reason, where the driver would fail on it without one.
     */
    static void checkOneStatement(String sql) {
        int count = splitScript(sql).size();
        if (count == 0)
            throw new SqliteError("SQL holds no statement; use one statement per SQL text");
        if (count > 1)
            throw new SqliteError("SQL holds " + count + " statements; use one statement per SQL text, or a migration for a script");
    }
    /** Compile against the current schema. Never call execute, even for a write with RETURNING. */
    public long check(String sql) {
        checkSql(sql);
        checkOneStatement(sql);
        // Some pragmas run during sqlite3_prepare. EXPLAIN and EXPLAIN QUERY PLAN
        // go through the same parse actions, including with comments between tokens.
        String rest = sql;
        for (String prefix : List.of("EXPLAIN", "QUERY", "PLAN", "PRAGMA")) {
            int start = statementStart(rest);
            if (start < 0) throw new SqliteError("Unterminated SQL comment");
            if (rest.regionMatches(true, start, prefix, 0, prefix.length())) {
                if (prefix.equals("PRAGMA")) throw new SqliteError("Cannot check PRAGMA without running it");
                rest = rest.substring(start + prefix.length());
            }
        }
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(sql)) {
            return statement.getParameterMetaData().getParameterCount();
        } catch (SQLException failure) {
            throw new SqliteError("SQLite check failed: " + failure.getMessage(), failure);
        }
    }

    public long execute(String sql, Parameters parameters) {
        checkSql(sql);
        checkOneStatement(sql);
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(sql)) {
            Parameters.bind(statement, parameters.snapshot());
            return statement.executeUpdate();
        } catch (SQLException failure) { throw new SqliteError("SQLite execute failed", failure); }
    }
    public Rows query(String sql, Parameters parameters) {
        checkSql(sql);
        checkOneStatement(sql);
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                Rows rows;
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    Parameters.bind(statement, parameters.snapshot());
                    try (var result = statement.executeQuery()) { rows = Rows.read(result); }
                }
                connection.commit();
                return rows;
            } catch (SQLException | RuntimeException failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        } catch (SQLException failure) { throw new SqliteError("SQLite query failed", failure); }
    }

    public long batch(Batch batch) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                long changed = 0;
                for (Batch.Command command : batch.snapshot()) {
                    checkSql(command.sql());
                    if (command.script()) {
                        for (String sql : splitScript(command.sql())) {
                            checkSql(sql);
                            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                                statement.executeUpdate();
                            }
                        }
                    } else {
                        checkOneStatement(command.sql());
                        try (PreparedStatement statement = connection.prepareStatement(command.sql())) {
                            Parameters.bind(statement, command.parameters());
                            changed = Math.addExact(changed, statement.executeUpdate());
                        }
                    }
                }
                connection.commit();
                return changed;
            } catch (SQLException | RuntimeException failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        } catch (SQLException failure) { throw new SqliteError("SQLite transaction failed", failure); }
    }

    /** Run synchronous work on one connection. Nested scopes are unsupported. */
    @NonNull
    public <T> T transaction(Fn1<Transaction, T> work) {
        Objects.requireNonNull(work, "transaction work");
        if (ACTIVE_TRANSACTION.get() != null)
            throw new SqliteError("Nested SQLite transactions are unsupported");
        try (Connection connection = connect()) {
            ACTIVE_TRANSACTION.set(file);
            try {
                connection.setAutoCommit(false);
                Transaction scope = new Transaction(connection);
                try {
                    T value = work.apply(scope);
                    scope.checkUsable();
                    if (value == null) throw new SqliteError("Transaction callback returned a null host result");
                    connection.commit();
                    return value;
                } catch (SQLException | RuntimeException | Error failure) {
                    try { connection.rollback(); }
                    catch (SQLException | RuntimeException | Error rollback) {
                        if (rollback != failure) failure.addSuppressed(rollback);
                    }
                    throw failure;
                } finally {
                    scope.end();
                }
            } finally {
                ACTIVE_TRANSACTION.remove();
            }
        } catch (SQLException failure) {
            throw new SqliteError("SQLite transaction failed", failure);
        }
    }

    /**
     * Split SQLite text into statements without splitting quoted semicolons or trigger bodies;
     * whitespace, semicolons and comments alone are not a statement. A trigger body ends as
     * SQLite's own sqlite3_complete decides: only at an END that is the first token after one
     * of its semicolons (or right after BEGIN, for an empty body) and is followed by a
     * semicolon or the end of the text. So neither the END of a CASE expression nor a column
     * named end ends it.
     */
    private static List<String> splitScript(String source) {
        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        StringBuilder word = new StringBuilder();
        String first = "", second = "", third = "";
        char quote = 0;
        boolean lineComment = false, blockComment = false, trigger = false, triggerBody = false;
        // In a trigger body, endMayFollow holds while the last token was BEGIN or a semicolon,
        // and triggerEnd while it was an END that came right after one of those.
        boolean endMayFollow = false, triggerEnd = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (lineComment) {
                current.append(c);
                if (c == '\n') lineComment = false;
                continue;
            }
            if (blockComment) {
                current.append(c);
                if (c == '*' && next == '/') { current.append(next); i++; blockComment = false; }
                continue;
            }
            if (quote != 0) {
                current.append(c);
                if (c == quote) {
                    if (next == quote) { current.append(next); i++; }
                    else quote = 0;
                }
                continue;
            }
            if (word.length() > 0 && !(Character.isLetterOrDigit(c) || c == '_')) {
                String token = word.toString(); word.setLength(0);
                if (first.isEmpty()) first = token; else if (second.isEmpty()) second = token; else if (third.isEmpty()) third = token;
                if (first.equals("CREATE") && (second.equals("TRIGGER") || (second.equals("TEMP") || second.equals("TEMPORARY")) && third.equals("TRIGGER"))) trigger = true;
                if (triggerBody) { triggerEnd = endMayFollow && token.equals("END"); endMayFollow = false; }
                else if (trigger && token.equals("BEGIN")) triggerBody = endMayFollow = true;
            }
            if (c == '-' && next == '-') { current.append(c).append(next); i++; lineComment = true; continue; }
            if (c == '/' && next == '*') { current.append(c).append(next); i++; blockComment = true; continue; }
            if (c == '\'' || c == '"' || c == '`' || c == '[') {
                // A quoted name or string is a token too, never the END keyword.
                current.append(c); quote = c == '[' ? ']' : c; endMayFollow = triggerEnd = false; continue;
            }
            if (Character.isLetterOrDigit(c) || c == '_') { word.append(Character.toUpperCase(c)); current.append(c); continue; }
            if (c == ';') {
                current.append(c);
                if (!triggerBody || triggerEnd) {
                    addScriptStatement(statements, current);
                    first = second = third = ""; trigger = triggerBody = endMayFollow = triggerEnd = false;
                } else {
                    endMayFollow = true;
                }
                continue;
            }
            if (!Character.isWhitespace(c)) endMayFollow = triggerEnd = false;
            current.append(c);
        }
        addScriptStatement(statements, current);
        return statements;
    }
    private static void addScriptStatement(List<String> statements, StringBuilder current) {
        String sql = current.toString().trim();
        current.setLength(0);
        int start = statementStart(sql);
        if (start >= 0 && start < sql.length()) statements.add(sql);
    }
}
