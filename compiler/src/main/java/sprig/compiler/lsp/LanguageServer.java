package sprig.compiler.lsp;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import sprig.compiler.ast.Decl;
import sprig.compiler.ast.Module;
import sprig.compiler.diag.Diagnostic;
import sprig.compiler.diag.Diagnostics;
import sprig.compiler.diag.Phase;
import sprig.compiler.diag.Span;
import sprig.compiler.front.SourceFormatter;
import sprig.compiler.lsp.SymbolIndex.Occurrence;
import sprig.compiler.lsp.SymbolIndex.Target;
import sprig.compiler.project.Project;
import sprig.compiler.sem.ImportNames;
import sprig.compiler.tooling.Catalog;
import sprig.compiler.tooling.JsonReader;
import sprig.compiler.tooling.ToolJson;

/**
 * {@code sprig lsp}: a Language Server Protocol server on standard input and
 * output. Every answer comes from the same parser, resolver and checker as
 * {@code sprig check}; when the current text does not get far enough through
 * the compiler, requests return nothing rather than a guess.
 */
public final class LanguageServer {
    private static final long CHANGE_DELAY_MS = 300;
    private static final int MAX_REFERENCE_FILES = 200;
    private static final Object NO_RESPONSE = new Object();
    private static final Object END = new Object();
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> SKIPPED_DIRECTORIES = Set.of("build", "sprig-build", "node_modules", "dist",
            "out", "target");

    private static final int REQUEST_FAILED = -32803;
    private static final int INVALID_PARAMS = -32602;
    private static final String QUICK_FIX = "quickfix";

    private static final class Document {
        final String uri;
        final Path path;
        int version;
        TextLines lines;
        Analysis analysis;
        Analysis lastChecked;
        long analyzedGeneration = -1;
        /** The last version of this document that parsed, for the outline and completion fallback. */
        Module outline;
        TextLines outlineLines;

        Document(String uri, Path path, int version, String text) {
            this.uri = uri;
            this.path = path;
            this.version = version;
            this.lines = new TextLines(text);
        }
    }

    private static final class RequestFailure extends RuntimeException {
        final int code;

        RequestFailure(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private final Transport transport;
    private final Analyzer analyzer;
    private final Map<Path, Document> documents = new LinkedHashMap<>();
    private final Set<Path> pending = new LinkedHashSet<>();
    private long generation;
    private long diagnosticsDue = Long.MAX_VALUE;
    private boolean initialized;
    private boolean shutdown;
    private boolean prepareRename;
    private boolean snippetSupport;
    /** Whether the client takes CodeAction literals; a quick fix is an edit, which a bare Command cannot carry. */
    private boolean codeActionLiterals;
    private Integer exitCode;

    private LanguageServer(Transport transport, List<String> classpath) {
        this.transport = transport;
        this.analyzer = new Analyzer(classpath);
    }

    /** Entry point for {@code sprig lsp [--stdio] [--classpath PATH]...}. */
    public static int run(String[] args) {
        List<String> classpath = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--stdio")) {
                continue;
            }
            if (args[i].equals("--classpath") && i + 1 < args.length) {
                classpath.add(args[++i]);
                continue;
            }
            if (args[i].equals("--classpath-file") && i + 1 < args.length) {
                try {
                    classpath.addAll(sprig.compiler.Compiler.readClasspathFile(java.nio.file.Path.of(args[++i])));
                } catch (java.io.IOException e) {
                    System.err.println("sprig lsp: " + e.getMessage());
                    return 2;
                }
                continue;
            }
            System.err.println("sprig lsp: unexpected argument '" + args[i] + "'");
            System.err.println("Usage: sprig lsp [--stdio] [--classpath JAR_OR_DIR]... [--classpath-file FILE]");
            return 2;
        }
        // Standard output carries the protocol; anything else printed goes to stderr.
        PrintStream protocol = System.out;
        System.setOut(System.err);
        LanguageServer server = new LanguageServer(
                new Transport(new BufferedInputStream(System.in), protocol), classpath);
        try {
            return server.serve();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 1;
        }
    }

    private int serve() throws InterruptedException {
        BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> {
            try {
                for (String body = transport.read(); body != null; body = transport.read()) {
                    queue.put(body);
                }
            } catch (IOException e) {
                System.err.println("sprig lsp: cannot read from the client: " + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            queue.add(END);
        }, "sprig-lsp-reader");
        reader.setDaemon(true);
        reader.start();
        while (exitCode == null) {
            Object next;
            if (pending.isEmpty()) {
                next = queue.take();
            } else {
                long wait = diagnosticsDue - System.currentTimeMillis();
                next = wait > 0 ? queue.poll(wait, TimeUnit.MILLISECONDS) : queue.poll();
                if (next == null) {
                    flushDiagnostics();
                    continue;
                }
            }
            if (next == END) {
                return shutdown ? 0 : 1;
            }
            dispatch((String) next);
        }
        return exitCode;
    }

    // ------------------------------------------------------------------
    // JSON-RPC
    // ------------------------------------------------------------------

    private void dispatch(String body) {
        Map<String, Object> message;
        try {
            message = Json.object(JsonReader.parse(body));
        } catch (JsonReader.ParseException e) {
            sendError(null, -32700, "Parse error: " + e.getMessage());
            return;
        }
        if (message == null) {
            sendError(null, -32600, "A message must be a JSON object");
            return;
        }
        String method = Json.string(message, "method");
        if (method == null) {
            return; // A response; this server sends no requests.
        }
        boolean request = message.containsKey("id");
        Object id = message.get("id");
        Map<String, Object> params = Json.object(message, "params");
        try {
            Object result = handle(method, params, request);
            if (request) {
                sendResult(id, result == NO_RESPONSE ? null : result);
            }
        } catch (RequestFailure failure) {
            if (request) {
                sendError(id, failure.code, failure.getMessage());
            }
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            System.err.println("sprig lsp: internal error while handling " + method);
            e.printStackTrace(System.err);
            if (request) {
                sendError(id, -32603, "Internal error: " + e);
            }
        }
    }

    private Object handle(String method, Map<String, Object> params, boolean request) {
        if (method.equals("exit")) {
            exitCode = shutdown ? 0 : 1;
            return NO_RESPONSE;
        }
        if (!initialized && !method.equals("initialize")) {
            if (request) {
                throw new RequestFailure(-32002, "The server is not initialized");
            }
            return NO_RESPONSE;
        }
        if (shutdown && request) {
            throw new RequestFailure(-32600, "The server is shutting down");
        }
        switch (method) {
            case "initialize":
                return initialize(params);
            case "shutdown":
                shutdown = true;
                return null;
            case "textDocument/didOpen":
                didOpen(params);
                return NO_RESPONSE;
            case "textDocument/didChange":
                didChange(params);
                return NO_RESPONSE;
            case "textDocument/didClose":
                didClose(params);
                return NO_RESPONSE;
            case "textDocument/didSave":
                generation++;
                for (Path path : documents.keySet()) {
                    schedule(path, 0);
                }
                return NO_RESPONSE;
            case "textDocument/hover":
                return hover(params);
            case "textDocument/definition":
                return definition(params);
            case "textDocument/references":
                return references(params);
            case "textDocument/documentSymbol":
                return documentSymbols(params);
            case "textDocument/completion":
                return completion(params);
            case "textDocument/signatureHelp":
                return signatureHelp(params);
            case "textDocument/semanticTokens/full":
                return semanticTokens(params);
            case "textDocument/formatting":
                return formatting(params);
            case "textDocument/prepareRename":
                return prepareRename(params);
            case "textDocument/rename":
                return rename(params);
            case "textDocument/codeAction":
                return codeActions(params);
            default:
                if (request) {
                    throw new RequestFailure(-32601, "Unsupported method: " + method);
                }
                return NO_RESPONSE;
        }
    }

    private void sendResult(Object id, Object result) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put("result", result);
        send(message);
    }

    private void sendError(Object id, int code, String text) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", text);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put("error", error);
        send(message);
    }

    private void notify(String method, Object params) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("method", method);
        message.put("params", params);
        send(message);
    }

    private void send(Map<String, Object> message) {
        try {
            transport.write(ToolJson.encode(message));
        } catch (IOException e) {
            System.err.println("sprig lsp: cannot write to the client: " + e.getMessage());
            exitCode = 1;
        }
    }

    // ------------------------------------------------------------------
    // Lifecycle and document synchronization
    // ------------------------------------------------------------------

    private Map<String, Object> initialize(Map<String, Object> params) {
        initialized = true;
        Map<String, Object> textDocument = Json.object(Json.object(params, "capabilities"), "textDocument");
        snippetSupport = Json.bool(Json.object(Json.object(textDocument, "completion"), "completionItem"), "snippetSupport");
        prepareRename = Json.bool(Json.object(textDocument, "rename"), "prepareSupport");
        codeActionLiterals = Json.object(Json.object(textDocument, "codeAction"), "codeActionLiteralSupport") != null;
        Map<String, Object> sync = new LinkedHashMap<>();
        sync.put("openClose", true);
        sync.put("change", 1);
        sync.put("save", Map.of("includeText", false));
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("positionEncoding", "utf-16");
        capabilities.put("textDocumentSync", sync);
        capabilities.put("hoverProvider", true);
        capabilities.put("definitionProvider", true);
        capabilities.put("referencesProvider", true);
        capabilities.put("documentSymbolProvider", true);
        capabilities.put("completionProvider", Map.of("triggerCharacters", List.of("."), "resolveProvider", false));
        capabilities.put("signatureHelpProvider", Map.of("triggerCharacters", List.of("(", ","),
                "retriggerCharacters", List.of(",", ")")));
        capabilities.put("semanticTokensProvider", Map.of("legend", SemanticTokens.legend(), "full", true));
        capabilities.put("documentFormattingProvider", true);
        capabilities.put("renameProvider", prepareRename ? Map.of("prepareProvider", true) : true);
        if (codeActionLiterals) {
            capabilities.put("codeActionProvider", Map.of("codeActionKinds", List.of(QUICK_FIX)));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("capabilities", capabilities);
        result.put("serverInfo", Map.of("name", "sprig", "version", Catalog.COMPILER_VERSION));
        return result;
    }

    private void didOpen(Map<String, Object> params) {
        Map<String, Object> item = Json.object(params, "textDocument");
        String uri = Json.string(item, "uri");
        String text = Json.string(item, "text");
        Path path = pathOf(uri);
        if (path == null || text == null) {
            return;
        }
        documents.put(path, new Document(uri, path, Json.integer(item, "version", 0), text));
        generation++;
        schedule(path, 0);
        scheduleDependents(path, 0);
    }

    private void didChange(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return;
        }
        String text = document.lines.text;
        List<Object> changes = Json.array(params.get("contentChanges"));
        for (Object value : changes == null ? List.of() : changes) {
            Map<String, Object> change = Json.object(value);
            String replacement = Json.string(change, "text");
            if (replacement == null) {
                continue;
            }
            Map<String, Object> range = Json.object(change, "range");
            if (range == null) {
                text = replacement;
            } else {
                TextLines lines = new TextLines(text);
                int from = offset(lines, Json.object(range, "start"));
                int to = offset(lines, Json.object(range, "end"));
                text = text.substring(0, Math.min(from, to)) + replacement + text.substring(Math.max(from, to));
            }
        }
        document.version = Json.integer(Json.object(params, "textDocument"), "version", document.version + 1);
        document.lines = new TextLines(text);
        generation++;
        schedule(document.path, CHANGE_DELAY_MS);
        scheduleDependents(document.path, CHANGE_DELAY_MS);
    }

    private void didClose(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return;
        }
        documents.remove(document.path);
        pending.remove(document.path);
        generation++;
        notify("textDocument/publishDiagnostics", Map.of("uri", document.uri, "diagnostics", List.of()));
        scheduleDependents(document.path, 0);
    }

    private void schedule(Path path, long delay) {
        pending.add(path);
        diagnosticsDue = System.currentTimeMillis() + delay;
    }

    /** Open documents whose last check read this file need a new check. */
    private void scheduleDependents(Path changed, long delay) {
        for (Document other : documents.values()) {
            if (other.path.equals(changed)) {
                continue;
            }
            if (other.analysis == null || other.analysis.compilation == null
                    || other.analysis.compilation.modules.stream().anyMatch(m -> m.path.equals(changed))) {
                schedule(other.path, delay);
            }
        }
    }

    private void flushDiagnostics() {
        List<Path> due = new ArrayList<>(pending);
        pending.clear();
        diagnosticsDue = Long.MAX_VALUE;
        for (Path path : due) {
            Document document = documents.get(path);
            if (document == null) {
                continue;
            }
            try {
                analysis(document);
            } catch (RuntimeException | LinkageError | StackOverflowError e) {
                // One file the compiler cannot handle must not stop the server.
                System.err.println("sprig lsp: internal error while checking " + path);
                e.printStackTrace(System.err);
            }
        }
    }

    /** The analysis of the document's current text, publishing its diagnostics when it is new. */
    private Analysis analysis(Document document) {
        if (document.analysis != null && document.analyzedGeneration == generation) {
            return document.analysis;
        }
        Analysis analysis = analyzer.analyze(document.path, overlays());
        document.analysis = analysis;
        document.analyzedGeneration = generation;
        Module module = analysis.module(document.path);
        if (module != null && parsed(analysis, document)) {
            document.outline = module;
            document.outlineLines = document.lines;
            if (analysis.checked()) document.lastChecked = analysis;
        }
        pending.remove(document.path);
        publish(document, analysis);
        return analysis;
    }

    private boolean parsed(Analysis analysis, Document document) {
        for (Diagnostic diagnostic : analysis.diagnostics) {
            if ((diagnostic.phase == Phase.LEX || diagnostic.phase == Phase.SYNTAX) && !diagnostic.recoverable
                    && document.path.equals(pathOf(diagnostic.uri))) {
                return false;
            }
        }
        return true;
    }

    private Map<Path, String> overlays() {
        Map<Path, String> overlays = new HashMap<>();
        for (Document document : documents.values()) {
            overlays.put(document.path, document.lines.text);
        }
        return overlays;
    }

    private Map<Path, String> overlaysWith(Path path, String text) {
        Map<Path, String> overlays = overlays();
        overlays.put(path, text);
        return overlays;
    }

    // ------------------------------------------------------------------
    // Diagnostics
    // ------------------------------------------------------------------

    private void publish(Document document, Analysis analysis) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("uri", document.uri);
        params.put("version", document.version);
        params.put("diagnostics", diagnostics(document, analysis));
        notify("textDocument/publishDiagnostics", params);
    }

    private List<Map<String, Object>> diagnostics(Document document, Analysis analysis) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Diagnostic diagnostic : analysis.diagnostics) {
            out.add(published(document, analysis, diagnostic));
        }
        return out;
    }

    /** One compiler diagnostic as an LSP diagnostic of this document, the form it is published in. */
    private Map<String, Object> published(Document document, Analysis analysis, Diagnostic diagnostic) {
        TextLines lines = analysis.text(document.path);
        Path path = pathOf(diagnostic.uri);
        String message = message(diagnostic);
        List<Map<String, Object>> related = new ArrayList<>();
        Map<String, Object> range;
        if (document.path.equals(path)) {
            range = lines.range(diagnostic.span);
            for (Diagnostic.Related item : diagnostic.related) {
                if (item.span != null) {
                    related.add(related(document.uri, lines.range(item.span), item.message));
                }
            }
        } else {
            // Reported elsewhere (an imported module or the manifest): show it on
            // the import that leads there, or on the first line.
            range = lines.range(importLeadingTo(analysis.module(document.path), path));
            if (path != null) {
                message = path.getFileName() + (diagnostic.span == null ? "" : ":" + diagnostic.span.display())
                        + ": " + message;
                related.add(related(uriOf(path), analysis.text(path).range(diagnostic.span), diagnostic.message));
            }
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("range", range);
        item.put("severity", diagnostic.isError() ? 1 : 2);
        item.put("code", diagnostic.code);
        item.put("source", "sprig");
        item.put("message", message);
        if (!related.isEmpty()) {
            item.put("relatedInformation", related);
        }
        if (diagnostic.relatedHelp != null) {
            // The `sprig help` topic, as `relatedHelp` in `sprig check --json`.
            item.put("data", Map.of("relatedHelp", diagnostic.relatedHelp));
        }
        if (diagnostic.example != null) {
            // An editor opens this page from the diagnostic's code.
            item.put("codeDescription", Map.of("href", diagnostic.example));
        }
        return item;
    }

    private static String message(Diagnostic diagnostic) {
        StringBuilder out = new StringBuilder(diagnostic.message);
        if (diagnostic.expectedType != null || diagnostic.actualType != null) {
            out.append(" (expected ").append(diagnostic.expectedType == null ? "?" : diagnostic.expectedType)
                    .append(", actual ").append(diagnostic.actualType == null ? "?" : diagnostic.actualType)
                    .append(')');
        }
        if (diagnostic.hint != null) {
            out.append("\nhint: ").append(diagnostic.hint);
        }
        return out.toString();
    }

    private static Map<String, Object> related(String uri, Map<String, Object> range, String message) {
        Map<String, Object> location = new LinkedHashMap<>();
        location.put("uri", uri);
        location.put("range", range);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("location", location);
        out.put("message", message);
        return out;
    }

    private static Span importLeadingTo(Module main, Path target) {
        if (main == null || target == null) {
            return null;
        }
        for (Decl.Import imp : main.imports) {
            String alias = ImportNames.aliasFor(imp);
            Module imported = alias == null ? null : main.importedModules.get(alias);
            if (imported != null && reaches(imported, target, new HashSet<>())) {
                return imp.span;
            }
        }
        return null;
    }

    private static boolean reaches(Module module, Path target, Set<Module> seen) {
        if (module.path.equals(target)) {
            return true;
        }
        if (!seen.add(module)) {
            return false;
        }
        for (Module dependency : module.importedModules.values()) {
            if (reaches(dependency, target, seen)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Language features
    // ------------------------------------------------------------------

    private Map<String, Object> signatureHelp(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) return null;
        Map<String, Object> position = Json.object(params, "position");
        int cursor = document.lines.offset(Json.integer(position, "line", 0), Json.integer(position, "character", 0));
        return SignatureHelp.help(document.path, document.lines, cursor,
                text -> analyzer.analyze(document.path, overlaysWith(document.path, text)));
    }

    private Map<String, Object> semanticTokens(Map<String, Object> params) {
        Document document = document(params);
        return Map.of("data", document == null ? List.of() : SemanticTokens.full(analysis(document), document.path));
    }

    /** A stale index may answer navigation only, never edits. Keep the
     * exact line number and text of both the use and its declaration. */
    private Analysis navigation(Document document, Map<String, Object> params) {
        Analysis live = analysis(document);
        Analysis last = document.lastChecked;
        if (last == null || live == last || parsed(live, document)) return live;
        int line = Json.integer(Json.object(params, "position"), "line", 0);
        if (!unchanged(last, live, document.path, line)) return live;
        Occurrence site = occurrenceAt(document, last, params);
        if (site == null) return live;
        if (site.target != null && site.target.nameSpan != null
                && !unchanged(last, live, site.target.path, site.target.nameSpan.startLine)) return live;
        return last;
    }

    private static boolean unchanged(Analysis snapshot, Analysis current, Path path, int line) {
        TextLines old = snapshot.text(path);
        TextLines live = current.text(path);
        return line >= 0 && line < old.lineCount() && line < live.lineCount()
                && old.line(line).equals(live.line(line));
    }

    private Map<String, Object> hover(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        Analysis analysis = navigation(document, params);
        Occurrence occurrence = occurrenceAt(document, analysis, params);
        if (occurrence == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("contents", Map.of("kind", "markdown", "value", Describe.hover(analysis, occurrence)));
        result.put("range", analysis.text(document.path).range(occurrence.span));
        return result;
    }

    private Map<String, Object> definition(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        Analysis analysis = navigation(document, params);
        Occurrence occurrence = occurrenceAt(document, analysis, params);
        if (occurrence == null || occurrence.target == null) {
            return null;
        }
        Target target = occurrence.target;
        if (target.kind == SymbolIndex.Kind.MODULE) {
            return location(target.path, null, analysis);
        }
        return target.nameSpan == null ? null : location(target.path, target.nameSpan, analysis);
    }

    private List<Map<String, Object>> references(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        Analysis analysis = navigation(document, params);
        Occurrence occurrence = occurrenceAt(document, analysis, params);
        if (occurrence == null || occurrence.target == null) {
            return List.of();
        }
        Target target = occurrence.target;
        boolean includeDeclaration = Json.bool(Json.object(params, "context"), "includeDeclaration");
        List<Analysis> analyses = new ArrayList<>();
        analyses.add(analysis);
        if (!target.local()) {
            analyses.addAll(otherAnalyses(document, target.name, false));
        }
        Map<String, Map<String, Object>> locations = new LinkedHashMap<>();
        for (Analysis other : analyses) {
            for (Occurrence found : other.index().occurrencesOf(target.key())) {
                if (analysis != document.analysis && !unchanged(other, document.analysis, found.path, found.span.startLine)) continue;
                if (found.declaration && !includeDeclaration) {
                    continue;
                }
                String key = found.path + ":" + found.span.startLine + ":" + found.span.startColumn;
                locations.putIfAbsent(key, location(found.path, found.span, other));
            }
        }
        return new ArrayList<>(locations.values());
    }

    /**
     * Other places that can refer to a non-local declaration: open documents,
     * and the files of the same project that mention the name.
     */
    private List<Analysis> otherAnalyses(Document document, String name, boolean rename) {
        List<Analysis> out = new ArrayList<>();
        Set<Path> seen = new HashSet<>();
        seen.add(document.path);
        Path manifest = Project.findManifest(document.path.getParent());
        Pattern word = Pattern.compile("\\b" + Pattern.quote(name) + "\\b");
        for (Document other : new ArrayList<>(documents.values())) {
            if (!seen.add(other.path)) continue;
            if (rename && (!manifest.equals(Project.findManifest(other.path.getParent()))
                    || !word.matcher(other.lines.text).find())) continue;
            out.add(analysis(other));
        }
        if (manifest == null) {
            return out;
        }
        Map<Path, String> overlays = overlays();
        for (Path file : projectSources(manifest.getParent(), rename)) {
            if (!seen.add(file) || !manifest.equals(Project.findManifest(file.getParent()))) {
                continue;
            }
            try {
                if (!word.matcher(Files.readString(file, StandardCharsets.UTF_8)).find()) {
                    continue;
                }
            } catch (IOException | RuntimeException e) {
                if (rename) throw new RequestFailure(REQUEST_FAILED, "Cannot read " + file + " to verify this rename.");
                continue;
            }
            if (out.size() >= MAX_REFERENCE_FILES) {
                if (rename) throw new RequestFailure(REQUEST_FAILED,
                        "Rename would be incomplete at the " + MAX_REFERENCE_FILES + "-file analysis limit.");
                notify("window/showMessage", Map.of("type", 2, "message",
                        "Sprig: Find References is incomplete; the search reached its "
                                + MAX_REFERENCE_FILES + "-file analysis limit. Some matching files were not checked."));
                break;
            }
            out.add(analyzer.analyze(file, overlays));
        }
        return out;
    }

    private static List<Path> projectSources(Path root, boolean rename) {
        List<Path> out = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                    String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
                    if (!dir.equals(root) && (name.startsWith(".") || SKIPPED_DIRECTORIES.contains(name))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (file.toString().endsWith(".spr")) {
                        out.add(file.toAbsolutePath().normalize());
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                    if (rename) throw e;
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            if (rename) throw new RequestFailure(REQUEST_FAILED, "Cannot read the whole project to verify this rename.");
            return out;
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    private List<Map<String, Object>> documentSymbols(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        analysis(document);
        return document.outline == null ? List.of() : Outline.symbols(document.outline, document.outlineLines);
    }

    private Map<String, Object> completion(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        Map<String, Object> position = Json.object(params, "position");
        int line = Json.integer(position, "line", 0);
        int character = Json.integer(position, "character", 0);
        List<Map<String, Object>> items = Completion.complete(document.path, document.lines, line, character,
                document.outline, snippetSupport, text -> analyzer.analyze(document.path, overlaysWith(document.path, text)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("isIncomplete", false);
        result.put("items", items);
        return result;
    }

    private List<Map<String, Object>> formatting(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        // Editors on Windows usually keep CRLF documents, while `sprig fmt`
        // writes LF: compare in LF and answer in the document's line endings.
        String text = document.lines.text;
        boolean crlf = text.contains("\r\n");
        String lf = crlf ? text.replace("\r\n", "\n") : text;
        String formatted;
        try {
            formatted = SourceFormatter.format(document.path, lf, new Diagnostics());
        } catch (RuntimeException e) {
            formatted = null;
        }
        if (formatted == null) {
            return null;
        }
        if (formatted.equals(lf)) {
            return List.of();
        }
        Map<String, Object> edit = new LinkedHashMap<>();
        edit.put("range", document.lines.fullRange());
        edit.put("newText", crlf ? formatted.replace("\n", "\r\n") : formatted);
        return List.of(edit);
    }

    /**
     * Quick fixes: one action per suggested edit of each diagnostic of this
     * document that overlaps the requested range. Diagnostics and edits come
     * from this server's own check of the current text; the diagnostics a
     * client sends in the request context are never used.
     */
    private List<Map<String, Object>> codeActions(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        Map<String, Object> context = Json.object(params, "context");
        List<Object> only = context == null ? null : Json.array(context.get("only"));
        // `only` names the kinds the client will show; the empty kind contains every kind.
        if (!codeActionLiterals || (only != null && !only.contains(QUICK_FIX) && !only.contains(""))) {
            return List.of();
        }
        Map<String, Object> range = Json.object(params, "range");
        Map<String, Object> from = Json.object(range, "start");
        Map<String, Object> to = Json.object(range, "end");
        if (compare(from, to) > 0) {
            Map<String, Object> swap = from;
            from = to;
            to = swap;
        }
        Analysis analysis = analysis(document);
        TextLines lines = analysis.text(document.path);
        boolean crlf = lines.text.contains("\r\n");
        List<Map<String, Object>> actions = new ArrayList<>();
        for (Diagnostic diagnostic : analysis.diagnostics) {
            // A diagnostic of an imported file is shown on an import here, but its edits are for that file.
            if (diagnostic.suggestedEdits.isEmpty() || !document.path.equals(pathOf(diagnostic.uri))) {
                continue;
            }
            Map<String, Object> item = published(document, analysis, diagnostic);
            Map<String, Object> at = Json.object(item, "range");
            if (compare(Json.object(at, "start"), to) > 0 || compare(from, Json.object(at, "end")) > 0) {
                continue;
            }
            List<Map<String, Object>> fixes = new ArrayList<>();
            for (Map<String, Object> edit : diagnostic.suggestedEdits) {
                Map<String, Object> change = textEdit(edit, lines, crlf);
                String title = Json.string(edit, "description");
                if (change == null || title == null) {
                    continue;
                }
                Map<String, Object> action = new LinkedHashMap<>();
                action.put("title", title);
                action.put("kind", QUICK_FIX);
                action.put("diagnostics", List.of(item));
                action.put("edit", Map.of("changes", Map.of(document.uri, List.of(change))));
                fixes.add(action);
            }
            for (Map<String, Object> fix : fixes) {
                fix.put("isPreferred", fixes.size() == 1);
            }
            actions.addAll(fixes);
        }
        return actions;
    }

    /**
     * A suggested edit as an LSP text edit. Its range counts code points, like
     * every compiler range, and becomes UTF-16 here; inserted line breaks
     * follow the document's line endings, as formatting does.
     */
    private static Map<String, Object> textEdit(Map<String, Object> edit, TextLines lines, boolean crlf) {
        Map<String, Object> range = Json.object(edit, "range");
        Map<String, Object> start = Json.object(range, "start");
        Map<String, Object> end = Json.object(range, "end");
        String newText = Json.string(edit, "newText");
        if (start == null || end == null || newText == null) {
            return null;
        }
        Map<String, Object> converted = new LinkedHashMap<>();
        converted.put("start", lines.position(Json.integer(start, "line", 0), Json.integer(start, "character", 0)));
        converted.put("end", lines.position(Json.integer(end, "line", 0), Json.integer(end, "character", 0)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("range", converted);
        out.put("newText", crlf ? newText.replace("\r\n", "\n").replace("\n", "\r\n") : newText);
        return out;
    }

    /** Orders two LSP positions by line, then character. */
    private static int compare(Map<String, Object> a, Map<String, Object> b) {
        int line = Integer.compare(Json.integer(a, "line", 0), Json.integer(b, "line", 0));
        return line != 0 ? line : Integer.compare(Json.integer(a, "character", 0), Json.integer(b, "character", 0));
    }

    private Map<String, Object> prepareRename(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        Analysis analysis = analysis(document);
        Occurrence occurrence = renameable(document, analysis, params);
        if (occurrence == null) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("range", analysis.text(document.path).range(occurrence.span));
        result.put("placeholder", occurrence.target.name);
        return result;
    }

    private Map<String, Object> rename(Map<String, Object> params) {
        Document document = document(params);
        if (document == null) {
            return null;
        }
        String newName = Json.string(params, "newName");
        if (newName == null || !IDENTIFIER.matcher(newName).matches() || Completion.KEYWORDS.contains(newName)
                || newName.equals(Completion.PLACEHOLDER)) {
            throw new RequestFailure(INVALID_PARAMS, "'" + newName + "' is not a valid Sprig name.");
        }
        Analysis before = analysis(document);
        Occurrence occurrence = renameable(document, before, params);
        if (occurrence == null) {
            return null;
        }
        Target target = occurrence.target;
        if (newName.equals(target.name)) return Map.of("changes", Map.of());
        List<Analysis> roots = new ArrayList<>();
        roots.add(before);
        if (!target.local()) roots.addAll(otherAnalyses(document, target.name, true));
        return verifiedEdits(roots, target, newName);
    }

    private Occurrence renameable(Document document, Analysis analysis, Map<String, Object> params) {
        Occurrence occurrence = occurrenceAt(document, analysis, params);
        if (occurrence == null || occurrence.target == null) {
            return null;
        }
        Target target = occurrence.target;
        if (!target.local()) {
            Path manifest = Project.findManifest(document.path.getParent());
            if (manifest == null) throw new RequestFailure(REQUEST_FAILED,
                    "Only local variables and parameters can be renamed outside a project.");
            if (target.kind == SymbolIndex.Kind.MODULE || !manifest.equals(Project.findManifest(target.path.getParent())))
                throw new RequestFailure(REQUEST_FAILED, "Choose a declaration in this project, outside its dependencies.");
            if (target.node instanceof Decl.Func method && method.foreignBoundary)
                throw new RequestFailure(REQUEST_FAILED, "This method implements a Java method and cannot be renamed.");
        }
        if (!analysis.resolved()) {
            throw new RequestFailure(REQUEST_FAILED,
                    "This file has errors that stop name resolution; fix them before renaming.");
        }
        return occurrence;
    }

    private record NameSite(Path path, int line, int column) {
        static NameSite of(Occurrence site) {
            return new NameSite(site.path, site.span.startLine, site.span.startColumn);
        }
    }

    /** Several roots can import the same module. Deduplicate by source position,
     * then check every root with all the edits applied at once. No partial edits. */
    private Map<String, Object> verifiedEdits(List<Analysis> roots, Target target, String newName) {
        String refusal = "Renaming '" + target.name + "' to '" + newName + "' would change what other names refer to.";
        Map<Path, TextLines> texts = new LinkedHashMap<>();
        Map<Path, List<Occurrence>> files = new LinkedHashMap<>();
        Set<NameSite> seen = new HashSet<>();
        Path manifest = Project.findManifest(target.path.getParent());
        for (Analysis root : roots) {
            if (!root.resolved() || !target.local() && errors(root) != 0 && root.module(target.path) != null)
                throw new RequestFailure(REQUEST_FAILED, "Fix the errors in " + root.root.getFileName() + " before renaming.");
            for (Occurrence site : root.index().occurrencesOf(target.key())) {
                if (!target.local() && (!manifest.equals(Project.findManifest(site.path.getParent()))
                        || Files.isSymbolicLink(site.path)))
                    throw new RequestFailure(REQUEST_FAILED, "Rename would leave the project.");
                TextLines text = texts.computeIfAbsent(site.path, root::text);
                Module module = root.module(site.path);
                if (module == null || !text.text.equals(module.source))
                    throw new RequestFailure(REQUEST_FAILED, "A file changed during the rename. Try again.");
                if (seen.add(NameSite.of(site))) files.computeIfAbsent(site.path, k -> new ArrayList<>()).add(site);
            }
        }
        Map<Path, String> edited = overlays();
        Map<String, Object> changes = new LinkedHashMap<>();
        Set<NameSite> expected = new HashSet<>();
        NameSite declaration = null;
        int delta = newName.length() - target.name.length();
        for (var entry : files.entrySet()) {
            Path path = entry.getKey();
            TextLines lines = texts.get(path);
            List<Occurrence> sites = entry.getValue();
            sites.sort(Comparator.<Occurrence>comparingInt(s -> s.span.startLine).thenComparingInt(s -> s.span.startColumn));
            List<Map<String, Object>> edits = new ArrayList<>();
            StringBuilder replacement = new StringBuilder();
            int previous = 0, line = -1, shift = 0;
            for (Occurrence site : sites) {
                Span span = site.span;
                if (line != span.startLine) { line = span.startLine; shift = 0; }
                int from = lines.offset(line, lines.utf16(line, span.startColumn));
                int to = lines.offset(span.endLine, lines.utf16(span.endLine, span.endColumn));
                if (from < previous || !lines.text.substring(from, to).equals(target.name))
                    throw new RequestFailure(REQUEST_FAILED, refusal);
                replacement.append(lines.text, previous, from).append(newName);
                previous = to;
                edits.add(Map.of("range", lines.range(span), "newText", newName));
                NameSite point = new NameSite(path, line, span.startColumn + shift);
                if (site.declaration) declaration = point;
                expected.add(point);
                shift += delta;
            }
            changes.put(uriOf(path), edits);
            edited.put(path, replacement.append(lines.text, previous, lines.text.length()).toString());
        }
        if (declaration == null) throw new RequestFailure(REQUEST_FAILED, refusal);
        Set<NameSite> actual = new HashSet<>();
        String introduced = null;
        for (Analysis before : roots) {
            if (before.module(target.path) == null) continue;
            Analysis after = analyzer.analyze(before.root, edited);
            if (!after.resolved())
                throw new RequestFailure(REQUEST_FAILED, newError(before, after, newName));
            if (errors(after) > errors(before)) introduced = newError(before, after, newName);
            Occurrence renamed = after.index().at(declaration.path, declaration.line, declaration.column);
            if (renamed == null || !renamed.declaration || renamed.target == null
                    || renamed.target.kind != target.kind || !renamed.target.name.equals(newName))
                throw new RequestFailure(REQUEST_FAILED, refusal);
            for (Occurrence found : after.index().occurrencesOf(renamed.target.key())) actual.add(NameSite.of(found));
        }
        if (!actual.equals(expected)) throw new RequestFailure(REQUEST_FAILED, refusal);
        if (introduced != null) throw new RequestFailure(REQUEST_FAILED, introduced);
        return Map.of("changes", changes);
    }

    private static int errors(Analysis analysis) {
        int count = 0;
        for (Diagnostic diagnostic : analysis.diagnostics) {
            if (diagnostic.isError()) {
                count++;
            }
        }
        return count;
    }

    private static String newError(Analysis before, Analysis after, String newName) {
        Set<String> known = new HashSet<>();
        for (Diagnostic diagnostic : before.diagnostics) {
            known.add(diagnostic.code + " " + diagnostic.message);
        }
        for (Diagnostic diagnostic : after.diagnostics) {
            if (diagnostic.isError() && !known.contains(diagnostic.code + " " + diagnostic.message)) {
                return "Renaming to '" + newName + "' would cause " + diagnostic.code + ": " + diagnostic.message;
            }
        }
        return "Renaming to '" + newName + "' would introduce an error.";
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private Document document(Map<String, Object> params) {
        Path path = pathOf(Json.string(Json.object(params, "textDocument"), "uri"));
        return path == null ? null : documents.get(path);
    }

    private static Occurrence occurrenceAt(Document document, Analysis analysis, Map<String, Object> params) {
        Map<String, Object> position = Json.object(params, "position");
        int line = Json.integer(position, "line", 0);
        int character = Json.integer(position, "character", 0);
        int column = analysis.text(document.path).codePoints(line, character);
        return analysis.index().at(document.path, line, column);
    }

    private Map<String, Object> location(Path path, Span span, Analysis analysis) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uri", uriOf(path));
        out.put("range", analysis.text(path).range(span));
        return out;
    }

    private String uriOf(Path path) {
        Document document = documents.get(path);
        return document != null ? document.uri : path.toUri().toString();
    }

    private static int offset(TextLines lines, Map<String, Object> position) {
        return lines.offset(Json.integer(position, "line", 0), Json.integer(position, "character", 0));
    }

    static Path pathOf(String uri) {
        if (uri == null) {
            return null;
        }
        try {
            URI parsed = URI.create(uri);
            if (!"file".equalsIgnoreCase(parsed.getScheme())) {
                return null;
            }
            return Path.of(parsed).toAbsolutePath().normalize();
        } catch (IllegalArgumentException | FileSystemNotFoundException e) {
            return null;
        }
    }
}
