package lunet.runtime;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.Supplier;

/**
 * テキストの .ln ファイルを、インタプリタが実行できる Node に変換します（構文は docs/TEXT_SYNTAX.md）。
 * 変数・型・関数の名前はここで実参照にします。型が分かるまで決まらないメンバー参照などは
 * SourceBinder が解決し、型も検査します。
 */
public final class SourceParser {
    private static final int MAX_SOURCE = 1_000_000;
    private static final int MAX_NESTING = 100;
    private static final int MAX_FILES = 64;
    private static final int MAX_ERRORS = 20;
    private static final Set<String> KEYWORDS = Set.of("val", "var", "fn", "if", "then", "else", "while", "do", "for",
            "in", "break", "continue", "return", "print", "assert", "true", "false", "null", "when", "match", "enum",
            "record", "class", "interface", "abstract", "override", "native", "import", "defer", "async", "await",
            "cancel", "yield", "collect", "taskScope", "this", "is", "as", "concat", "with");
    private static final Set<String> BUILT_IN_TYPES = Set.of("Int", "String", "Bool", "Any", "IntRange", "Task", "Nothing",
            "Double", "Unit");
    private static final List<String> SYMBOLS = List.of("??=", "..<", "**", "?.", "?:", "=>", "->", "|>", "::", "..",
            "==", "!=", "<=", ">=", "&&", "||", "+=", "-=", "*=", "/=", "%=", "(", ")", "{", "}", "[", "]", ",", ":",
            ";", "=", "<", ">", "+", "-", "*", "/", "%", "!", "?", ".", "&", "|");

    enum Kind { NAME, INT, DOUBLE, STRING, TEMPLATE, SYMBOL, END }

    /**
     * `lead` counts the characters from the start of a template to its text, and is 0 when the text begins on the next
     * line; `margin` is the indentation taken off every line. Both tell where the expressions in a template are.
     */
    record Token(Kind kind, String text, int line, int column, boolean newlineBefore, boolean spaceBefore, int lead, int margin) {
        Token(Kind kind, String text, int line, int column, boolean newlineBefore, boolean spaceBefore) {
            this(kind, text, line, column, newlineBefore, spaceBefore, 2, 0);
        }

        /** Whether this is the symbol or word; a string such as ")" is neither. */
        boolean is(String symbol) {
            return (kind == Kind.SYMBOL || kind == Kind.NAME) && text.equals(symbol);
        }
    }

    private final Path path;
    private List<Token> tokens;
    private final SourceNode file = new SourceNode("File").with("name", "main");
    /** Top-level types and functions declared in this file, created before anything is parsed. */
    private final Map<String, SourceNode> ownTypes = new LinkedHashMap<>();
    private final Map<String, SourceNode> ownFunctions = new LinkedHashMap<>();
    private final Map<String, SourceNode> types = new HashMap<>();
    private final Map<String, SourceNode> functions = new HashMap<>();
    private final List<SourceParser> imports = new ArrayList<>();
    /** Where the name of each `typealias` is. */
    private final Map<String, Integer> aliases = new LinkedHashMap<>();
    private boolean named;
    private final Map<String, SourceNode> ownValues = new LinkedHashMap<>();
    /** What `private` keeps from other files. */
    private final Set<String> hidden = new java.util.HashSet<>();
    /** The field-less entries of the enums of this file and the files it imports; nested in a pattern, such a name is a case, not a binding. */
    private final Set<String> constants = new java.util.HashSet<>();
    /** The files imported with `as`, whose names come after that name and a dot. */
    private final Map<String, SourceParser> spaces = new LinkedHashMap<>();
    /** The labels of the loops around, as far as they have one. */
    private final List<String> labels = new ArrayList<>();
    private String label;
    private Deque<Map<String, SourceNode>> scopes = new ArrayDeque<>();
    private Deque<Map<String, SourceNode>> typeScopes = new ArrayDeque<>();
    private SourceNode owner;
    /** What `this` is in `fn Int.twice()`. */
    private SourceNode receiver;
    /** The file whose names every file can use, if this one does. */
    private SourceParser prelude;
    private int position;
    private int parentheses;
    private int nesting;
    private int loops;
    private boolean inFunction;
    /** How many parentheses were open where the value before a block began: there, `{` opens the block and no lambda. */
    private int head = -1;
    /** While the value patterns of a `match` are read: `x =>` there is no lambda. */
    private boolean patterns;
    /** Inside a block that gives a value: the values that stand as statements, until it is clear which of them it gives. */
    private Map<SourceNode, Token> plain;
    /** What the expression about to be parsed begins with, when that is already parsed. */
    private SourceNode ready;
    /** The declarations of `val (a, b) = …` after the first, which belong to the same block. */
    private List<SourceNode> more = new ArrayList<>();
    /** Functions for the default values of fields and parameters of methods, which are added to the file. */
    private final List<SourceNode> defaults = new ArrayList<>();
    private static final String NOT_A_STATEMENT = "Expected a statement (a value on its own is not one; use print or val)";

    private SourceParser(Path path, List<Token> tokens) {
        this.path = path;
        this.tokens = tokens;
    }

    public static Node load(Path path) {
        Map<Path, SourceParser> modules = new LinkedHashMap<>();
        SourceParser entry = open(path.toAbsolutePath().normalize(), modules);
        return finish(entry, List.copyOf(modules.values()));
    }

    /** A single source text; it cannot import other files. */
    public static Node parse(String source) {
        SourceParser parser = new SourceParser(null, tokenize(source));
        parser.scan();
        return finish(parser, List.of(parser));
    }

    /** The files, and after them the prelude if one of them uses its names. */
    private static List<SourceParser> withPrelude(List<SourceParser> modules) {
        if (modules.stream().anyMatch(each -> each.prelude != null)) return modules;
        SourceParser prelude = new SourceParser(null, tokenize(Prelude.SOURCE));
        prelude.file.with("source", "prelude.ln");
        prelude.scan();
        boolean used = false;
        for (SourceParser module : modules) {
            if (!module.uses(prelude)) continue;
            module.prelude = prelude;
            used = true;
        }
        if (!used) return modules;
        List<SourceParser> result = new ArrayList<>(modules);
        result.add(prelude);
        return result;
    }

    /** Whether a name of the prelude is there as a type or after a dot. */
    private boolean uses(SourceParser prelude) {
        for (int i = 0; i + 1 < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.kind != Kind.NAME) continue;
            if (prelude.ownTypes.containsKey(token.text) && !ownTypes.containsKey(token.text)) return true;
            if (i == 0 || !tokens.get(i - 1).is(".") && !tokens.get(i - 1).is("?.") || !tokens.get(i + 1).is("(") && !tokens.get(i + 1).is("<")
                    && !tokens.get(i + 1).is("{")) continue;
            for (String name : prelude.ownFunctions.keySet()) if (name.endsWith("." + token.text)) return true;
        }
        return false;
    }

    private static SourceParser open(Path path, Map<Path, SourceParser> modules) {
        SourceParser existing = modules.get(path);
        if (existing != null) return existing;
        if (modules.size() >= MAX_FILES) throw new RuntimeError("Too many imported Files");
        String source;
        try {
            if (Files.size(path) > MAX_SOURCE) throw new RuntimeError("Source file is too large");
            source = Files.readString(path);
        } catch (CharacterCodingException error) {
            throw new RuntimeError("Source file is not UTF-8: " + path.getFileName());
        } catch (IOException error) {
            throw new RuntimeError("Cannot read source file: " + error.getMessage());
        }
        String name = path.getFileName().toString();
        SourceParser parser;
        try {
            parser = new SourceParser(path, tokenize(source));
            parser.file.with("source", name);
            modules.put(path, parser);
            parser.scan();
        } catch (RuntimeError error) {
            throw inFile(name, error);
        }
        // imports come first, so they can be read before anything else is parsed
        int at = 0;
        while (parser.tokens.get(at).is("import") && parser.tokens.get(at + 1).kind == Kind.STRING) {
            Path imported;
            try {
                imported = path.resolveSibling(parser.tokens.get(at + 1).text).toAbsolutePath().normalize();
            } catch (InvalidPathException error) {
                throw new RuntimeError("Cannot read source file: " + error.getMessage());
            }
            parser.imports.add(open(imported, modules));
            at += 2;
            if (parser.tokens.get(at).is("as")) at += 2;
            if (parser.tokens.get(at).is(";")) at++;
        }
        return parser;
    }

    private static Node finish(SourceParser entry, List<SourceParser> modules) {
        modules = withPrelude(modules);
        List<String> errors = new ArrayList<>();
        for (SourceParser module : modules) module.parseFile(errors);
        if (!errors.isEmpty()) {
            throw new RuntimeError(String.join("\n", errors.subList(0, Math.min(errors.size(), MAX_ERRORS))));
        }
        List<SourceNode> files = new ArrayList<>();
        // imported files are bound first, so their declarations are complete when the entry file uses them
        importedFirst(entry.file, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()), files);
        SourceBinder.bind(files);
        return entry.file;
    }

    private static void importedFirst(SourceNode file, Set<Node> seen, List<SourceNode> files) {
        if (!seen.add(file)) return;
        for (Node statement : file.children("statements")) {
            if (statement.kind().equals("ImportDeclaration")) importedFirst((SourceNode) statement.target(), seen, files);
        }
        files.add(file);
    }

    private static final Pattern POSITION = Pattern.compile("Line (\\d+), column (\\d+): (.*)", Pattern.DOTALL);

    /** Names the file in an error message, as `file:line:column: message`; text given directly has no file. */
    static RuntimeError inFile(String name, RuntimeError error) {
        if (name == null) return error;
        Matcher position = POSITION.matcher(error.getMessage());
        return new RuntimeError(position.matches()
                ? name + ":" + position.group(1) + ":" + position.group(2) + ": " + position.group(3)
                : name + ": " + error.getMessage());
    }

    /** Finds the top-level declarations, so that they can be used before they are written. */
    private void scan() {
        int braces = 0, open = 0;
        boolean secret = false;
        for (int i = 0; i + 1 < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.kind == Kind.SYMBOL && token.is("{")) braces++;
            if (token.kind == Kind.SYMBOL && token.is("}")) braces = Math.max(0, braces - 1);
            if (token.is("(") || token.is("[")) open++;
            if (token.is(")") || token.is("]")) open = Math.max(0, open - 1);
            if (braces != 0 || token.kind != Kind.NAME) continue;
            if (open == 0 && token.is("enum")) scanEntries(i);
            if (open == 0 && startsStatement(i)) secret = token.is("private");
            Token name = tokens.get(i + 1);
            if (name.kind != Kind.NAME || KEYWORDS.contains(name.text)) continue;
            String declared = name.text;
            if (token.is("typealias") && open == 0 && (startsStatement(i) || tokens.get(i - 1).is("private"))) {
                if (aliases.put(name.text, i + 1) != null || ownTypes.containsKey(name.text) || BUILT_IN_TYPES.contains(name.text)) {
                    throw error(name, "Duplicate type name: " + name.text);
                }
                if (secret) hidden.add(name.text);
                continue;
            }
            if (token.is("val") && open == 0 && (startsStatement(i) || tokens.get(i - 1).is("private"))) {
                SourceNode stub = new SourceNode("VariableDeclaration").at(name).with("name", declared);
                // a second one of the same name is reported where it is declared
                if (ownValues.putIfAbsent(declared, stub) == null && secret) {
                    stub.with("hidden", "true");
                    hidden.add(declared);
                }
                continue;
            }
            if (token.is("fn") && extension(i + 1) > 0) {
                declared = (ownTypeParameter(name.text, extension(i + 1) + 1) ? "*" : name.text) + ".";
                name = tokens.get(extension(i + 1));
                declared += name.text;
            }
            String previous = i == 0 ? "" : tokens.get(i - 1).text;
            String kind = switch (token.text) {
                case "record" -> "RecordDeclaration";
                case "enum" -> "EnumDeclaration";
                case "class" -> previous.equals("abstract") ? "AbstractClassDeclaration" : "ClassDeclaration";
                case "interface" -> previous.equals("fun") ? "FunctionalInterfaceDeclaration" : "InterfaceDeclaration";
                case "fn" -> previous.equals("native") ? "NativeFunctionDeclaration" : "FunctionDeclaration";
                default -> null;
            };
            if (kind == null) continue;
            SourceNode stub = new SourceNode(kind).with("name", declared);
            stub.line = name.line;
            stub.column = name.column;
            if (secret) {
                stub.with("hidden", "true");
                hidden.add(declared);
            }
            Map<String, SourceNode> names = token.is("fn") ? ownFunctions : ownTypes;
            if (names.put(declared, stub) != null
                    || names == ownTypes && (BUILT_IN_TYPES.contains(name.text) || aliases.containsKey(name.text))) {
                throw error(name, "Duplicate " + (names == ownTypes ? "type" : "function") + " name: " + name.text);
            }
        }
    }

    /**
     * Collects the field-less entries from the body of an `enum`. The body holds entries only, so a name after `{`, `,`, `;`
     * or at the start of a line is one.
     */
    private void scanEntries(int from) {
        int i = from;
        while (i + 1 < tokens.size() && !tokens.get(i).is("{")) i++;
        int depth = 0, open = 0;
        for (; i + 1 < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.kind == Kind.SYMBOL) {
                if (token.is("{")) depth++;
                else if (token.is("}")) {
                    if (--depth == 0) return;
                } else if (token.is("(") || token.is("[")) open++;
                else if ((token.is(")") || token.is("]")) && open > 0) open--;
            } else if (depth == 1 && open == 0 && token.kind == Kind.NAME && !KEYWORDS.contains(token.text) && !tokens.get(i + 1).is("(")) {
                Token before = tokens.get(i - 1);
                if (before.is("{") || before.is(",") || before.is(";") || token.newlineBefore) constants.add(token.text);
            }
        }
    }

    /** Where the name is in `fn Array<T>.first<T>()`, when `at` is the place of `Array`; -1 for an ordinary function. */
    private int extension(int at) {
        int after = at + 1;
        if (tokens.get(after).is("<")) {
            int open = 0;
            do {
                if (tokens.get(after).is("<")) open++;
                if (tokens.get(after).is(">")) open--;
                if (tokens.get(after).is("{") || tokens.get(after).kind == Kind.END) return -1;
                after++;
            } while (open > 0);
        }
        return tokens.get(after).is(".") && tokens.get(after + 1).kind == Kind.NAME ? after + 1 : -1;
    }

    /** Whether the name is among the type parameters that begin at the given place. */
    private boolean ownTypeParameter(String name, int at) {
        if (!tokens.get(at).is("<")) return false;
        int open = 0;
        for (; tokens.get(at).kind != Kind.END; at++) {
            if (tokens.get(at).is("<")) open++;
            if (tokens.get(at).is(">") && --open == 0) return false;
            if (open == 1 && (tokens.get(at).is("<") || tokens.get(at).is(",")) && tokens.get(at + 1).is(name)) return true;
        }
        return false;
    }

    /** Parses the file, noting one mistake per top-level statement and going on with the next one. */
    private void parseFile(List<String> errors) {
        try {
            parseStatements(errors);
        } catch (RuntimeError error) {
            errors.add(inFile(file.property("source"), error).getMessage());
        }
    }

    private boolean startsStatement(int at) {
        return at == 0 || tokens.get(at).newlineBefore || tokens.get(at - 1).is(";");
    }

    /** Collects the names of types and functions from this file and the files that it imports. */
    private void names() {
        if (named) return;
        for (int i = 0, at = 0; i < imports.size(); i++) {
            SourceParser module = imports.get(i);
            at += 2;
            boolean apart = tokens.get(at).is("as");
            if (apart) {
                Token space = tokens.get(at + 1);
                if (space.kind != Kind.NAME || KEYWORDS.contains(space.text)) throw error(space, "Expected a name");
                if (spaces.put(space.text, module) != null) throw error(space, "Duplicate name of an import: " + space.text);
                at += 2;
            }
            if (tokens.get(at).is(";")) at++;
            if (apart) continue;
            module.ownTypes.forEach((name, type) -> { if (!module.hidden.contains(name)) importName(types, name, type); });
            module.ownFunctions.forEach((name, function) -> { if (!module.hidden.contains(name)) importName(functions, name, function); });
            constants.addAll(module.constants);
        }
        ownTypes.forEach((name, type) -> importName(types, name, type));
        ownFunctions.forEach((name, function) -> importName(functions, name, function));
        named = true;
    }

    /** The file that declares the alias, or null. */
    private SourceParser aliasing(String name) {
        if (aliases.containsKey(name)) return this;
        if (types.containsKey(name)) return null;
        for (SourceParser module : imports) {
            if (module.aliases.containsKey(name) && !module.hidden.contains(name) && !spaces.containsValue(module)) return module;
        }
        return null;
    }

    /** The file that `name` before a dot stands for, with that dot behind us; null if it is no such name. */
    private SourceParser space(Token name) {
        SourceParser result = name.kind == Kind.NAME ? spaces.get(name.text) : null;
        if (result == null || !peek().is(".")) return null;
        advance();
        return result;
    }

    /** A val of an imported file, or null. */
    private SourceNode importedValue(Token name) {
        SourceNode result = null;
        for (SourceParser module : imports) {
            SourceNode value = spaces.containsValue(module) || module.hidden.contains(name.text) ? null : module.ownValues.get(name.text);
            if (value == null) continue;
            if (result != null) throw error(name, "'" + name.text + "' is in more than one imported file; import one of them with as");
            result = value;
        }
        return result;
    }

    /** A name that is nowhere, or that an imported file keeps to itself. */
    private RuntimeError unknown(Token name, String message) {
        for (SourceParser module : imports) {
            if (module.hidden.contains(name.text)) return error(name, "'" + name.text + "' is private in " + module.file.property("source"));
        }
        return error(name, message);
    }

    /** What the alias stands for, with the type arguments that follow its name here. */
    private SourceNode expanded(Token token, SourceParser home) {
        SourceNode given = new SourceNode("Holder");
        typeArguments(given);
        List<Node> arguments = given.children("typeArguments");
        enter();
        if (home != this) home.names();
        int outer = home.position, outerNesting = home.nesting;
        Deque<Map<String, SourceNode>> outerTypes = home.typeScopes;
        home.nesting = nesting;
        home.typeScopes = new ArrayDeque<>();
        home.position = home.aliases.get(token.text) + 1;
        SourceNode holder = new SourceNode("Holder");
        home.typeParameters(holder);
        home.expect("=");
        SourceNode type = home.type();
        home.position = outer;
        home.typeScopes = outerTypes;
        home.nesting = outerNesting;
        nesting--;
        List<Node> parameters = holder.children("typeParameters");
        if (parameters.size() != arguments.size()) {
            throw error(token, "'" + token.text + "' takes " + parameters.size() + " type arguments, not " + arguments.size());
        }
        return filled(type, parameters, arguments, token);
    }

    private static SourceNode filled(SourceNode type, List<Node> parameters, List<Node> arguments, Token token) {
        int at = type.kind.equals("TypeParameterType") ? parameters.indexOf(type.target) : -1;
        if (at >= 0) return SourceNode.copy(arguments.get(at)).at(token);
        for (List<Node> children : type.children.values()) {
            children.replaceAll(child -> filled((SourceNode) child, parameters, arguments, token));
        }
        return type.at(token);
    }

    /** `typealias Name<T> = type`; the type is read again where the name is used. */
    private void alias() {
        advance();
        name();
        typeParameters(new SourceNode("Holder"));
        expect("=");
        type();
        typeScopes.pop();
    }

    private void parseStatements(List<String> errors) {
        names();
        scopes.push(new HashMap<>());
        int imported = 0;
        while (peek().is("import") && peek().kind == Kind.NAME) {
            Token keyword = advance();
            Token target = advance();
            if (target.kind != Kind.STRING) throw error(target, "import needs a file name in quotes");
            if (imported >= imports.size()) throw error(keyword, "import is only available when running a file");
            file.add("statements", new SourceNode("ImportDeclaration").at(keyword).to(imports.get(imported++).file));
            if (peek().is("as")) position += 2;
            endStatement();
        }
        if (prelude != null) {
            prelude.ownTypes.forEach(types::putIfAbsent);
            file.add("statements", new SourceNode("ImportDeclaration").to(prelude.file));
        }
        Set<String> lost = new java.util.HashSet<>();
        while (peek().kind != Kind.END) {
            int start = position;
            try {
                if (peek().is("private") && next(1).is("typealias")) advance();
                if (peek().is("typealias") && next(1).kind == Kind.NAME) alias();
                else add(file, statement(true));
                for (SourceNode each : defaults) file.add("statements", each);
                defaults.clear();
                endStatement();
            } catch (RuntimeError error) {
                // a variable whose declaration failed is not reported again where it is used
                String message = error.getMessage();
                if (lost.stream().noneMatch(name -> message.endsWith("Unknown variable: " + name))) {
                    errors.add(inFile(file.property("source"), error).getMessage());
                }
                String first = tokens.get(start).text;
                if ((first.equals("val") || first.equals("var")) && start + 1 < tokens.size()) {
                    int at = start + 1;
                    if (tokens.get(at).is("(")) while (at < position && !tokens.get(at).is(")")) lost.add(tokens.get(at++).text);
                    else lost.add(tokens.get(at).text);
                }
                resume(start);
            }
        }
    }

    /** Skips to the next line outside all brackets that can begin a top-level statement. */
    private void resume(int start) {
        while (scopes.size() > 1) scopes.pop();
        typeScopes.clear();
        owner = null;
        receiver = null;
        inFunction = false;
        plain = null;
        ready = null;
        label = null;
        labels.clear();
        head = -1;
        more.clear();
        defaults.clear();
        loops = parentheses = nesting = 0;
        Deque<String> open = new ArrayDeque<>();
        for (position = start; peek().kind != Kind.END; position++) {
            Token token = peek();
            if (position > start && open.isEmpty() && token.newlineBefore && token.kind == Kind.NAME
                    && !token.is("else")) return;
            if (token.kind != Kind.SYMBOL) continue;
            switch (token.text) {
                case "{", "(", "[" -> open.push(token.text);
                case ")" -> {
                    if ("(".equals(open.peek())) open.pop();
                }
                case "]" -> {
                    if ("[".equals(open.peek())) open.pop();
                }
                // a closing brace also ends whatever was left open inside it
                case "}" -> {
                    while (!open.isEmpty() && !open.pop().equals("{")) { }
                }
                default -> { }
            }
        }
    }

    private void importName(Map<String, SourceNode> names, String name, SourceNode declaration) {
        SourceNode previous = names.put(name, declaration);
        if (previous != null && previous != declaration) {
            throw new RuntimeError("Duplicate declaration name among File and imports: " + name);
        }
    }

    private static List<Token> tokenize(String source) {
        if (source.length() > MAX_SOURCE) throw new RuntimeError("Source file is too large");
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        List<Token> result = new ArrayList<>();
        int index = 0, line = 1, lineStart = 0;
        boolean newline = false, space = false;
        while (index < source.length()) {
            char c = source.charAt(index);
            if (c == '\n') {
                index++;
                line++;
                lineStart = index;
                newline = true;
                continue;
            }
            if (c == ' ' || c == '\t' || c == '\r') {
                index++;
                space = true;
                continue;
            }
            if (source.startsWith("//", index)) {
                while (index < source.length() && source.charAt(index) != '\n') index++;
                continue;
            }
            if (source.startsWith("/*", index)) {
                int end = source.indexOf("*/", index + 2);
                if (end < 0) throw error(line, index - lineStart + 1, "Unterminated comment");
                for (; index < end; index++) {
                    if (source.charAt(index) == '\n') {
                        line++;
                        lineStart = index + 1;
                        newline = true;
                    }
                }
                index = end + 2;
                space = true;
                continue;
            }
            int column = index - lineStart + 1;
            int start = index;
            Kind kind;
            String text;
            if (isNameStart(c)) {
                while (index < source.length() && isNamePart(source.charAt(index))) index++;
                kind = Kind.NAME;
                text = source.substring(start, index);
            } else if (c == '0' && index + 1 < source.length() && "xXbB".indexOf(source.charAt(index + 1)) >= 0) {
                while (index < source.length() && isNamePart(source.charAt(index))) index++;
                kind = Kind.INT;
                text = source.substring(start, index);
                boolean hex = text.charAt(1) == 'x' || text.charAt(1) == 'X';
                String digits = hex ? "[0-9a-fA-F]+" : "[01]+";
                String number = text.substring(2).replace("_", "").replaceFirst("^0+(?=.)", "");
                if (!text.substring(2).matches(digits + "(_" + digits + ")*") || number.length() > (hex ? 16 : 63)
                        || hex && number.length() == 16 && number.charAt(0) > '7') throw error(line, column, "Invalid number: " + text);
                text = Long.toString(Long.parseLong(number, hex ? 16 : 2));
            } else if (c >= '0' && c <= '9') {
                while (index < source.length() && isNamePart(source.charAt(index))) index++;
                kind = Kind.INT;
                // `1.5` is one number; `1.abs()` and `0..<n` are not
                if (index + 1 < source.length() && source.charAt(index) == '.' && isDigit(source.charAt(index + 1))) {
                    kind = Kind.DOUBLE;
                    index++;
                    while (index < source.length() && isNamePart(source.charAt(index))) index++;
                } else if (source.substring(start, index).matches("[0-9_]+[eE][0-9_]*")) kind = Kind.DOUBLE; // `1e9`
                // the sign of an exponent
                if (kind == Kind.DOUBLE && index + 1 < source.length() && (source.charAt(index - 1) == 'e' || source.charAt(index - 1) == 'E')
                        && (source.charAt(index) == '+' || source.charAt(index) == '-')) {
                    index++;
                    while (index < source.length() && isNamePart(source.charAt(index))) index++;
                }
                text = source.substring(start, index);
                // `1_000_000`: a separator stands only between two digits
                String digits = "[0-9]+(_[0-9]+)*";
                if (!text.matches(kind == Kind.INT ? digits : digits + "(\\." + digits + ")?([eE][+-]?[0-9]+)?")) {
                    throw error(line, column, "Invalid number: " + text);
                }
                text = text.replace("_", "");
            } else if (c == '\'') {
                // the number of the character, so it is an Int from here on
                index = characterEnd(source, index);
                if (index < 0) throw error(line, column, "Expected one character between ' and '");
                char escape = source.charAt(start + 2);
                int code = source.charAt(start + 1) != '\\' ? source.codePointAt(start + 1)
                        : escape == '\'' ? escape : unescape(escape, line, column);
                kind = Kind.INT;
                text = Integer.toString(code);
            } else if (source.startsWith("\"\"\"", index) || source.startsWith("$\"\"\"", index)) {
                kind = c == '"' ? Kind.STRING : Kind.TEMPLATE;
                index += c == '"' ? 3 : 4;
                int from = index, startLine = line, braces = 0;
                boolean quoted = false;
                while (braces > 0 || !source.startsWith("\"\"\"", index)) {
                    if (index >= source.length()) throw error(startLine, column, "Unterminated string");
                    char next = source.charAt(index++);
                    if (next == '\\' && index < source.length() && source.charAt(index) != '\n') index++;
                    else if (next == '\n') {
                        line++;
                        lineStart = index;
                    } else if (kind == Kind.TEMPLATE) {
                        if (braces > 0 && next == '"') quoted = !quoted;
                        else if (!quoted && next == '$' && index < source.length() && source.charAt(index) == '{') {
                            braces++;
                            index++;
                        } else if (!quoted && braces > 0 && next == '{') braces++;
                        else if (!quoted && braces > 0 && next == '}') braces--;
                        else if (!quoted && braces > 0 && next == '\'') index = Math.max(index, characterEnd(source, index - 1));
                    }
                }
                int[] shape = {4, 0};
                text = dedented(source.substring(from, index), shape);
                index += 3;
                if (kind == Kind.STRING) {
                    StringBuilder value = new StringBuilder();
                    for (int i = 0; i < text.length(); i++) {
                        value.append(text.charAt(i) != '\\' ? text.charAt(i) : unescape(++i < text.length() ? text.charAt(i) : '\0', startLine, column));
                    }
                    text = value.toString();
                }
                result.add(new Token(kind, text, startLine, column, newline, space || newline, shape[0], shape[1]));
                newline = false;
                space = false;
                continue;
            } else if (c == '"' || source.startsWith("$\"", index)) {
                kind = c == '"' ? Kind.STRING : Kind.TEMPLATE;
                index += c == '"' ? 1 : 2;
                int from = index;
                // a template keeps its raw text, which the parser splits into parts
                StringBuilder value = new StringBuilder();
                int braces = 0;
                boolean quoted = false;
                while (true) {
                    if (index >= source.length() || source.charAt(index) == '\n') throw error(line, column, "Unterminated string");
                    char next = source.charAt(index++);
                    if (kind == Kind.TEMPLATE) {
                        if (next == '\\' && index < source.length() && source.charAt(index) != '\n') index++;
                        else if (braces > 0 && next == '"') quoted = !quoted;
                        else if (!quoted && next == '$' && index < source.length() && source.charAt(index) == '{') {
                            braces++;
                            index++;
                        } else if (!quoted && braces > 0 && next == '{') braces++;
                        else if (!quoted && braces > 0 && next == '}') braces--;
                        else if (!quoted && braces > 0 && next == '\'') index = Math.max(index, characterEnd(source, index - 1));
                        else if (braces == 0 && next == '"') break;
                        continue;
                    }
                    if (next == '"') break;
                    if (next == '\\') {
                        char escape = index < source.length() ? source.charAt(index++) : '\0';
                        next = unescape(escape, line, column);
                    }
                    value.append(next);
                }
                text = kind == Kind.STRING ? value.toString() : source.substring(from, index - 1);
            } else {
                text = null;
                for (String candidate : SYMBOLS) {
                    if (source.startsWith(candidate, index)) {
                        text = candidate;
                        break;
                    }
                }
                if (text == null) throw error(line, column, "Unexpected character: " + Character.toString(source.codePointAt(index)));
                index += text.length();
                kind = Kind.SYMBOL;
            }
            result.add(new Token(kind, text, line, column, newline, space || newline));
            newline = false;
            space = false;
        }
        result.add(new Token(Kind.END, "", line, index - lineStart + 1, true, true));
        return result;
    }

    /** Where a character literal such as 'a' or '\n' that begins here ends, or -1. */
    /** The text between triple quotes without the indentation that all its lines share, nor the lines of the quotes. */
    private static String dedented(String raw, int[] shape) {
        String[] lines = raw.replace("\r\n", "\n").split("\n", -1);
        if (lines.length == 1) return raw;
        int first = indentation(lines[0]) == lines[0].length() ? 1 : 0, last = lines.length - 1;
        boolean closing = indentation(lines[last]) == lines[last].length();
        int shared = Integer.MAX_VALUE;
        for (int i = Math.max(first, 1); i <= last; i++) {
            int indentation = indentation(lines[i]);
            if (indentation < lines[i].length() || i == last) shared = Math.min(shared, indentation);
        }
        shape[0] = first == 1 ? 0 : 4;
        shape[1] = shared;
        List<String> result = new ArrayList<>();
        for (int i = first; i <= (closing ? last - 1 : last); i++) {
            result.add(i == 0 ? lines[i] : lines[i].substring(Math.min(shared, lines[i].length())));
        }
        return String.join("\n", result);
    }

    private static int indentation(String line) {
        int at = 0;
        while (at < line.length() && (line.charAt(at) == ' ' || line.charAt(at) == '\t')) at++;
        return at;
    }

    private static int characterEnd(String source, int from) {
        int at = from + 1;
        if (at < source.length() && source.charAt(at) == '\\') at++;
        else if (at < source.length() && source.charAt(at) == '\'') return -1;
        if (at >= source.length() || source.charAt(at) == '\n') return -1;
        at += Character.charCount(source.codePointAt(at));
        return at < source.length() && source.charAt(at) == '\'' ? at + 1 : -1;
    }

    private static char unescape(char escape, int line, int column) {
        return switch (escape) {
            case 'n' -> '\n';
            case 't' -> '\t';
            case 'r' -> '\r';
            case '"', '\\', '$' -> escape;
            default -> throw error(line, column, "Unknown escape in string");
        };
    }

    private static boolean isNameStart(char c) {
        return c == '_' || Character.isLetter(c);
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isNamePart(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    // ---- statements ----

    private SourceNode statement(boolean topLevel) {
        Token token = peek();
        String word = token.kind == Kind.NAME ? token.text : "";
        if (Set.of("fn", "record", "class", "abstract", "interface", "fun", "enum", "native").contains(word)
                && (!word.equals("fun") || next(1).is("interface"))) {
            if (!topLevel) throw error(token, "Functions and types can only be declared at the top level");
            return declaration();
        }
        if (word.equals("tailrec") && next(1).is("fn")) {
            if (!topLevel) throw error(token, "Functions and types can only be declared at the top level");
            advance();
            SourceNode function = declaration();
            looped(function, token);
            return function;
        }
        if (word.equals("private") && next(1).kind == Kind.NAME) {
            if (!topLevel) throw error(token, "private is for the declarations of a file and the members of a type");
            advance();
            return statement(true);
        }
        if (token.kind == Kind.NAME && next(1).is(":") && Set.of("for", "while", "do").contains(next(2).text) && !KEYWORDS.contains(word)) {
            advance();
            advance();
            label = word;
            return statement(false);
        }
        if (token.kind == Kind.SYMBOL && token.is("{")) return block();
        enter();
        SourceNode result = switch (word) {
            case "val" -> variable("VariableDeclaration");
            case "var" -> variable("MutableVariableDeclaration");
            case "if" -> ifStatement();
            case "when" -> whenStatement();
            case "match" -> matchStatement();
            case "while" -> whileStatement();
            case "do" -> doStatement();
            case "for" -> forStatement();
            case "return", "break", "continue" -> jump();
            case "print" -> call("PrintStatement", "value");
            case "assert" -> call("AssertStatement", "condition");
            case "defer" -> {
                advance();
                yield new SourceNode("DeferStatement").at(token).add("body", block());
            }
            case "cancel" -> {
                advance();
                yield new SourceNode("CancelStatement").at(token).add("operand", expression());
            }
            case "yield" -> {
                advance();
                yield new SourceNode("YieldStatement").at(token).add("value", expression());
            }
            case "import" -> throw error(token, "import must come before other statements");
            default -> expressionStatement();
        };
        nesting--;
        return result;
    }

    /** A value that may be the one its block gives; whether it is shows at the end of the block. */
    private SourceNode plainValue(Token start, SourceNode value) {
        SourceNode result = new SourceNode("ValueStatement").at(start).add("value", value);
        plain.put(result, start);
        return result;
    }

    /** What a statement that is a value, or begins with the given one, stands for. */
    private SourceNode continued(Token start, SourceNode given) {
        ready = given;
        SourceNode value = expression();
        if (value == given && (given.kind.endsWith("Call") || given.kind.equals("TryExpression")
                || given.kind.equals("Member") && given.properties.containsKey("call"))) {
            return new SourceNode("ExpressionStatement").at(start).add("value", given);
        }
        return plainValue(start, value);
    }

    /** A block whose last value is what it gives, unless it leaves or uses yield. */
    private SourceNode valueBlock() {
        Token token = peek();
        return valued(token, this::block);
    }

    private SourceNode valued(Token token, Supplier<SourceNode> parser) {
        Map<SourceNode, Token> outer = plain;
        plain = new LinkedHashMap<>();
        SourceNode block = parser.get();
        gives(block, "YieldStatement");
        settled();
        plain = outer;
        List<Node> statements = block.children("statements");
        if (statements.size() == 1 && statements.get(0).kind().equals("YieldStatement")) return (SourceNode) statements.get(0).child("value");
        return leaving(token, block);
    }

    private void settled() {
        for (Token first : plain.values()) throw error(first, NOT_A_STATEMENT);
    }

    /** Turns the last value of the block, or of each branch in the last place, into a yield or return. */
    private void gives(Node block, String kind) {
        List<Node> statements = block.children("statements");
        if (statements.isEmpty()) return;
        SourceNode last = (SourceNode) statements.get(statements.size() - 1);
        switch (last.kind) {
            case "ValueStatement", "ExpressionStatement" -> {
                plain.remove(last);
                last.kind = kind;
            }
            case "Block" -> gives(last, kind);
            case "IfStatement", "IfValStatement", "WhenStatement", "MatchStatement" -> {
                // without an else it may give nothing
                if (last.child("elseBody") == null && last.kind.startsWith("If")) return;
                if (last.child("body") != null) gives(last.child("body"), kind);
                for (Node each : last.children("branches")) gives(each.child("body"), kind);
                for (Node each : last.children("cases")) gives(each.child("body"), kind);
                if (last.child("elseBody") != null) gives(last.child("elseBody"), kind);
            }
            default -> { }
        }
    }

    /** `return`, `break` or `continue`. */
    private SourceNode jump() {
        Token token = advance();
        if (!token.is("return")) {
            if (loops == 0) throw error(token, token.text + " is only allowed inside a loop");
            SourceNode jump = new SourceNode(token.is("break") ? "BreakStatement" : "ContinueStatement").at(token);
            Token target = peek();
            if (target.kind != Kind.NAME || target.newlineBefore || KEYWORDS.contains(target.text)) return jump;
            advance();
            // how many loops around the innermost one it leaves too
            int out = 0;
            while (out < loops && !target.text.equals(labels.get(labels.size() - 1 - out))) out++;
            if (out == loops) throw error(target, "No loop around has the label " + target.text);
            return out == 0 ? jump : jump.with("rank", Integer.toString(out));
        }
        if (!inFunction) throw error(token, "return is only allowed inside a function");
        Token after = peek();
        boolean bare = after.newlineBefore || after.kind == Kind.END
                || after.kind == Kind.SYMBOL && Set.of(";", ",", "}", ")", ":").contains(after.text);
        return new SourceNode("ReturnStatement").at(token).add("value", bare ? new SourceNode("UnitLiteral").at(token) : expression());
    }

    /** A block where a value is expected: it yields the value or leaves. Unlike taskScope it waits for no tasks. The checker adds the type. */
    private static SourceNode leaving(Token token, SourceNode block) {
        return new SourceNode("TaskScopeExpression").at(token).with("operator", "block").add("body", block);
    }

    private static boolean ends(Token next) {
        return next.kind == Kind.END || next.is("}") || next.is(";") || next.is(",") || next.newlineBefore;
    }

    private void endStatement() {
        if (accept(";")) return;
        Token next = peek();
        if (next.kind == Kind.END || next.is("}") || next.newlineBefore) return;
        throw error(next, "Expected a new line or ';' before '" + next.text + "'");
    }

    private SourceNode call(String kind, String role) {
        Token token = advance();
        expect("(");
        parentheses++;
        SourceNode value = expression();
        parentheses--;
        expect(")");
        return new SourceNode(kind).at(token).add(role, value);
    }

    /** An assignment; a value on its own is not a statement. */
    private SourceNode expressionStatement() {
        Token start = peek();
        if (plain != null && (start.is("-") || start.is("!") || start.is("async") || start.is("await"))) return plainValue(start, expression());
        // `[1, 2].forEach(f)`
        boolean opens = start.kind == Kind.SYMBOL ? start.is("[") || start.is("(") : start.kind != Kind.END;
        if (!opens) throw error(start, "Expected a statement");
        SourceNode target = postfix(true);
        Token operator = peek();
        if ((operator.is("+") || operator.is("-")) && next(1).is(operator.text) && !next(1).spaceBefore && ends(next(2))) {
            // `i++` is `i += 1`
            advance();
            ready = new SourceNode("IntLiteral").at(operator).with("value", "1");
            operator = new Token(Kind.SYMBOL, operator.text + "=", operator.line, operator.column, false, false);
        }
        boolean assigns = operator.kind == Kind.SYMBOL
                && List.of("=", "??=", "+=", "-=", "*=", "/=", "%=").contains(operator.text);
        if (!assigns && plain != null) return continued(start, target);
        // a call may stand on its own, for what it does
        if (!assigns && (target.kind.endsWith("Call") || target.kind.equals("TryExpression")
                || target.kind.equals("Member") && target.properties.containsKey("call"))) {
            return new SourceNode("ExpressionStatement").at(start).add("value", target);
        }
        if (!assigns) {
            throw error(start, NOT_A_STATEMENT);
        }
        advance();
        if (target.kind.equals("Member") && !target.properties.containsKey("call")) {
            SourceNode result = new SourceNode(operator.is("??=") ? "NullCoalescingFieldAssignment" : "FieldAssignment")
                    .at(start).with("name", target.property("name")).add("receiver", target.child("receiver"));
            if (!operator.is("=") && !operator.is("??=")) {
                result.with("operator", operator.text).with("broadcast", "true");
            }
            return result.add("value", expression());
        }
        if (target.kind.equals("ArrayAccess")) return elementAssignment(start, target, operator);
        if (!target.kind.equals("VariableReference")) throw error(start, "This cannot be assigned to");
        if (!target.target.kind().equals("MutableVariableDeclaration")) {
            throw error(start, "Cannot assign to '" + start.text + "'; declare it with var");
        }
        SourceNode statement = new SourceNode(operator.is("??=") ? "NullCoalescingAssignment" : "AssignmentStatement")
                .at(start).add("target", target);
        if (!operator.is("=") && !operator.is("??=")) {
            statement.with("operator", operator.text).with("broadcast", "true");
        }
        return statement.add("value", expression());
    }

    /**
     * `a[i] = v` becomes `a = a.updated(i, v)`, and `m[i][j] = v` becomes `m = m.updated(i, m[i].updated(j, v))`.
     * What is needed twice and might do something, or change, is kept in a variable before.
     */
    private SourceNode elementAssignment(Token start, SourceNode target, Token operator) {
        List<SourceNode> accesses = new ArrayList<>(), before = new ArrayList<>();
        SourceNode base = target;
        for (; base.kind.equals("ArrayAccess"); base = base.node("array")) accesses.add(0, base);
        for (SourceNode access : accesses) access.properties.remove("operator");
        boolean field = base.kind.equals("Member") && !base.properties.containsKey("call") && !base.properties.containsKey("safe");
        if (operator.is("??=") || !field && !base.kind.equals("VariableReference")) throw error(start, "This cannot be assigned to");
        SourceNode value = expression();
        boolean calm = calm(value);
        for (SourceNode access : accesses) calm &= calm(access.node("index"));
        SourceNode receiver = field ? base.node("receiver") : null;
        if (field && !receiver.kind.equals("ThisExpression") && !steady(receiver, calm)) receiver = kept(receiver, before);
        List<SourceNode> indexes = new ArrayList<>();
        for (SourceNode access : accesses) {
            SourceNode index = access.node("index");
            boolean once = accesses.size() == 1 && operator.is("=");
            if (once || steady(index, calm)) indexes.add(index);
            else if (listsAxes(index)) {
                SourceNode list = made("ArrayLiteral", index).with("name", "Index").with("rank", index.property("rank"));
                for (Node each : index.children("elements")) list.add("elements", steady(each, calm) ? each : kept((SourceNode) each, before));
                indexes.add(list);
            } else indexes.add(kept(index, before));
        }
        // what the array and each row in it hold before
        List<SourceNode> rows = new ArrayList<>();
        for (int level = 0; level <= accesses.size(); level++) {
            SourceNode row = field ? made("Member", base).with("name", base.property("name")).add("receiver", again(receiver)) : again(base);
            for (int i = 0; i < level; i++) {
                row = made("ArrayAccess", accesses.get(i)).add("array", row).add("index", again(indexes.get(i)));
                if (accesses.get(i).property("rank") != null) row.with("rank", "1");
            }
            rows.add(row);
        }
        if (!operator.is("=")) {
            String sign = operator.text.substring(0, operator.text.length() - 1);
            value = new SourceNode("BinaryExpression").at(operator).with("operator", sign).with("broadcast", "true")
                    .add("left", rows.get(accesses.size())).add("right", value);
        }
        for (int i = accesses.size() - 1; i >= 0; i--) {
            // the array is looked at last, after all that might change it
            value = made("Member", accesses.get(i)).with("name", "updated").with("call", "true").with("operator", "late").add("receiver", rows.get(i))
                    .add("arguments", indexes.get(i)).add("arguments", value);
            if (accesses.get(i).property("rank") != null) value.with("rank", "1");
        }
        SourceNode result = field
                ? new SourceNode("FieldAssignment").at(start).with("name", base.property("name")).add("receiver", receiver)
                : new SourceNode("AssignmentStatement").at(start).add("target", base);
        result.add("value", value);
        if (before.isEmpty()) return result;
        SourceNode block = new SourceNode("Block").at(start);
        for (SourceNode each : before) block.add("statements", each);
        return block.add("statements", result);
    }

    /** A node that the parser adds, at the place of another. */
    private static SourceNode made(String kind, SourceNode at) {
        SourceNode result = new SourceNode(kind);
        result.line = at.line;
        result.column = at.column;
        return result;
    }

    /** Keeps the value in a variable, whose name no program can use, and returns a reference to it. */
    private static SourceNode kept(SourceNode value, List<SourceNode> before) {
        SourceNode variable = made("VariableDeclaration", value).with("name", "?" + value.line + ":" + value.column + ":" + before.size());
        before.add(variable.add("value", value));
        return made("VariableReference", value).to(variable);
    }

    /** `a[i]`, or `a[i, .., 0 ..< 2]` with one index for every axis. */
    private SourceNode indexed(Token token, SourceNode array) {
        List<SourceNode> axes = new ArrayList<>();
        parentheses++;
        do {
            Token start = peek();
            boolean whole = start.kind == Kind.SYMBOL && start.is("..") && next(1).kind == Kind.SYMBOL && (next(1).is(",") || next(1).is("]"));
            if (whole) advance();
            axes.add(whole ? new SourceNode("RangeExpression").at(start) : expression());
        } while (accept(","));
        parentheses--;
        expect("]");
        // single places before the first range are looked up one after the other, and so is the last axis
        SourceNode result = array;
        int at = 0, last = axes.size() - 1;
        for (; at <= last && (at == last ? axes.get(at).child("start") != null || !axes.get(at).kind.equals("RangeExpression")
                : !axes.get(at).kind.equals("RangeExpression")); at++) {
            result = access(token, result, axes.get(at));
            if (at < last) result.with("rank", "1");
        }
        if (at > last) return result;
        SourceNode list = new SourceNode("ArrayLiteral").at(token).with("name", "Index").with("rank", Integer.toString(axes.size() - at));
        for (SourceNode axis : axes.subList(at, axes.size())) {
            boolean range = axis.kind.equals("RangeExpression"), whole = range && axis.child("start") == null;
            list.add("elements", made("IntLiteral", axis).with("value", whole ? "0" : !range ? "1" : axis.property("operator") == null ? "2" : "3"));
            list.add("elements", whole ? made("IntLiteral", axis).with("value", "0") : range ? axis.node("start") : axis);
            list.add("elements", whole || !range ? made("IntLiteral", axis).with("value", "0") : axis.node("end"));
        }
        return access(token, result, list);
    }

    private static SourceNode access(Token token, SourceNode array, SourceNode index) {
        SourceNode access = new SourceNode("ArrayAccess").at(token).add("array", array).add("index", index);
        // an index that does something comes before the field that it looks into
        if (!calm(index) && calm(array) && innermost(array).kind.equals("Member")) access.with("operator", "late");
        return access;
    }

    /** The list that stands for several indexes. */
    private static boolean listsAxes(Node node) { return node.kind().equals("ArrayLiteral") && node.property("rank") != null; }

    private static SourceNode innermost(SourceNode node) {
        while (node.kind.equals("ArrayAccess")) node = node.node("array");
        return node;
    }

    /** Evaluating it changes no variable. */
    private static boolean calm(Node node) {
        if (listsAxes(node)) return node.children("elements").stream().allMatch(SourceParser::calm);
        if (node.property("call") != null || !Set.of("IntLiteral", "DoubleLiteral", "StringLiteral", "BoolLiteral", "VariableReference",
                "ThisExpression", "Member", "ArrayAccess", "BinaryExpression", "NegateExpression",
                "ComparisonExpression", "ConditionalExpression", "IfExpression").contains(node.kind())) return false;
        for (String role : List.of("receiver", "array", "index", "left", "right", "operand", "condition", "trueValue", "falseValue")) {
            for (Node child : node.children(role)) if (!calm(child)) return false;
        }
        return true;
    }

    /** It may be evaluated twice, with the same result. */
    private static boolean steady(Node node, boolean calm) {
        if (listsAxes(node)) return node.children("elements").stream().allMatch(each -> steady(each, calm));
        return switch (node.kind()) {
            case "IntLiteral" -> true;
            case "VariableReference" -> calm || !node.target().kind().equals("MutableVariableDeclaration");
            case "BinaryExpression" -> steady(node.child("left"), calm) && steady(node.child("right"), calm);
            default -> false;
        };
    }

    /** Another node for a steady value or `this`. */
    static SourceNode again(SourceNode node) {
        SourceNode result = made(node.kind, node).to(node.target);
        result.properties.putAll(node.properties);
        for (String role : List.of("left", "right", "elements")) for (Node child : node.children(role)) result.add(role, again((SourceNode) child));
        if (node.child("type") != null) {
            SourceNode type = made(node.node("type").kind, node).to(node.child("type").target());
            for (Node argument : node.child("type").children("typeArguments")) {
                type.add("typeArguments", made(argument.kind(), node).to(argument.target()));
            }
            result.add("type", type);
        }
        return result;
    }

    private void add(SourceNode block, SourceNode statement) {
        block.add("statements", statement);
        for (SourceNode each : more) block.add("statements", each);
        more.clear();
    }

    private SourceNode variable(String kind) {
        advance();
        if (peek().is("(")) {
            Token start = peek();
            List<SourceNode> names = names(kind);
            expect("=");
            SourceNode whole = new SourceNode("VariableDeclaration").at(start).with("name", "?" + start.line + ":" + start.column)
                    .add("value", expression());
            more = parts(whole, names);
            return whole;
        }
        Token name = name();
        SourceNode declaration = new SourceNode(kind).at(name).with("name", name.text);
        SourceNode stub = ownValues.get(name.text);
        // other files may have referred to it already
        if (scopes.size() == 1 && stub != null && stub.line == name.line && stub.column == name.column) declaration = stub;
        if (accept(":")) declaration.add("typeAnnotation", type());
        expect("=");
        // The initial value is parsed first, so a declaration cannot refer to itself.
        declaration.add("value", expression());
        declare(name, declaration);
        return declaration;
    }

    /** `(a, b)`, where a name may have a type and `_` stands for a value that is not needed. */
    private List<SourceNode> names(String kind) {
        List<SourceNode> result = new ArrayList<>();
        expect("(");
        do {
            Token name = name();
            SourceNode declaration = new SourceNode(kind).at(name).with("name", name.text);
            if (accept(":")) declaration.add("typeAnnotation", type());
            result.add(declaration);
        } while (accept(","));
        expect(")");
        return result;
    }

    /** Gives the names the values that the whole consists of; the type checker knows which these are. */
    private List<SourceNode> parts(SourceNode whole, List<SourceNode> names) {
        List<SourceNode> result = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            SourceNode name = names.get(i);
            name.add("value", made("Member", name).with("name", i + " of " + names.size())
                    .add("receiver", made("VariableReference", name).to(whole)));
            if (name.property("name").equals("_")) {
                if (i < names.size() - 1) continue;
                // the last one stays, so that the number of names is always checked
                name.with("name", whole.property("name") + ":_");
            } else if (scopes.peek().put(name.property("name"), name) != null) {
                throw error(name.line, name.column, "Duplicate variable name: " + name.property("name"));
            }
            result.add(name);
        }
        return result;
    }

    private void declare(Token name, SourceNode declaration) {
        if (scopes.peek().put(name.text, declaration) != null) {
            throw error(name, "Duplicate variable name: " + name.text);
        }
    }

    private SourceNode ifStatement() {
        enter();
        Token keyword = advance();
        SourceNode statement = new SourceNode("IfStatement").at(keyword);
        if (peek().is("val") && peek().kind == Kind.NAME) {
            // `if val x = value { }`: the block runs when there is a value, which x names
            advance();
            Token name = name();
            expect("=");
            SourceNode binding = new SourceNode("VariableDeclaration").at(name).with("name", name.text);
            statement.kind = "IfValStatement";
            statement.add("value", beforeBlock(this::expression)).add("variable", binding);
            scopes.push(new HashMap<>());
            declare(name, binding);
            statement.add("body", block());
            scopes.pop();
        } else {
            SourceNode condition = beforeBlock(this::expression);
            if (plain != null && peek().is("then")) {
                SourceNode value = ifValue(keyword, condition);
                nesting--;
                return continued(keyword, value);
            }
            statement.add("condition", condition).add("body", block());
        }
        if (peek().is("else") && peek().kind == Kind.NAME) {
            advance();
            // `else if` is an else block holding one if.
            statement.add("elseBody", peek().is("if")
                    ? new SourceNode("Block").at(peek()).add("statements", ifStatement())
                    : block());
        }
        nesting--;
        return statement;
    }

    private SourceNode whenStatement() {
        Token keyword = advance();
        SourceNode statement = new SourceNode("WhenStatement").at(keyword);
        expect("{");
        while (!accept("}")) {
            if (peek().is("else")) {
                advance();
                accept("->");
                statement.add("elseBody", caseBody());
                if (!accept(",")) accept(";");
                expect("}");
                return statement;
            }
            Token start = peek();
            SourceNode condition = expression();
            expect("->");
            statement.add("branches", new SourceNode("WhenBranch").at(start).add("condition", condition).add("body", caseBody()));
            if (!accept(",")) accept(";");
        }
        throw error(keyword, "when needs an else branch");
    }

    /** A match whose cases do something instead of giving a value: each has a block or a single statement. */
    private SourceNode matchStatement() {
        Token token = advance();
        SourceNode subject = subject();
        SourceNode node = new SourceNode("MatchStatement").at(token).add("subject", subject);
        expect("{");
        if (startsValue(peek())) return valueMatch(token, subject, null, true);
        int outer = parentheses;
        parentheses = 0;
        while (!accept("}")) {
            Token name = advance();
            if (name.kind != Kind.NAME) throw error(name, "Expected a case name");
            if (name.is("else")) {
                if (node.child("elseBody") != null) throw error(name, "Duplicate else");
                expect("=>");
                node.add("elseBody", caseBody());
            } else {
                SourceNode matchCase = new SourceNode("EnumCase").at(name).with("name", name.text);
                scopes.push(new HashMap<>());
                bindings(matchCase);
                expect("=>");
                node.add("cases", matchCase.add("body", caseBody()));
                scopes.pop();
            }
            if (!accept(",")) endStatement();
        }
        parentheses = outer;
        return node;
    }

    /** What is matched; `as` after it is not a cast, but the type of the result. */
    private SourceNode subject() { return beforeBlock(this::matched); }

    /** A value that a block follows, which is then no lambda for a call at its end. */
    private SourceNode beforeBlock(Supplier<SourceNode> parser) {
        int outer = head;
        head = parentheses;
        SourceNode result = parser.get();
        head = outer;
        return result;
    }

    private SourceNode matched() {
        if (peek().is("-") || peek().is("!")) return binary(1);
        SourceNode subject = postfix(false);
        if (peek().is("{") || peek().is("as")) return subject;
        ready = subject;
        return binary(1);
    }

    /** Whether the cases of a match are values rather than names of cases. */
    private static boolean startsValue(Token token) {
        return switch (token.kind) {
            case INT, DOUBLE, STRING, TEMPLATE -> true;
            case SYMBOL -> token.is("-");
            case NAME -> token.is("true") || token.is("false");
            default -> false;
        };
    }

    /** `match n { 1 => …, 2, 3 => …, 4 ..< 9 => …, else => … }` becomes a chain of conditions. */
    private SourceNode valueMatch(Token token, SourceNode subject, SourceNode resultType, boolean statement) {
        List<SourceNode> before = new ArrayList<>(), conditions = new ArrayList<>(), bodies = new ArrayList<>();
        if (!subject.kind.equals("VariableReference") || subject.target.kind().equals("MutableVariableDeclaration")) subject = kept(subject, before);
        SourceNode otherwise = null;
        int outer = parentheses, outerHead = head;
        parentheses = 0;
        head = -1;
        while (!accept("}")) {
            Token start = peek();
            boolean last = start.kind == Kind.NAME && start.is("else");
            if (last) {
                advance();
                if (otherwise != null) throw error(start, "Duplicate else");
            } else {
                SourceNode condition = null;
                do {
                    Token at = peek();
                    patterns = true;
                    SourceNode value = binary(8), test;
                    patterns = false;
                    if (value.kind.equals("RangeExpression")) test = new SourceNode("InExpression").at(at).add("left", again(subject)).add("right", value);
                    else {
                        test = new SourceNode("ComparisonExpression").at(at).with("operator", "==").add("left", again(subject)).add("right", value);
                    }
                    condition = condition == null ? test
                            : new SourceNode("LogicalBinaryExpression").at(at).with("operator", "||").add("left", condition).add("right", test);
                } while (accept(","));
                conditions.add(condition);
            }
            expect("=>");
            SourceNode body = statement ? caseBody() : caseValue();
            if (last) otherwise = body;
            else bodies.add(body);
            if (!accept(",")) endStatement();
        }
        parentheses = outer;
        head = outerHead;
        if (otherwise == null && bodies.size() == 2 && truth(conditions.get(0)) * truth(conditions.get(1)) < 0) {
            otherwise = bodies.remove(1);
        }
        if (otherwise == null) throw error(token, "A match on values needs else");
        for (int i = bodies.size() - 1; i >= 0; i--) {
            SourceNode at = conditions.get(i);
            otherwise = statement
                    ? made("IfStatement", at).add("condition", at).add("body", bodies.get(i)).add("elseBody", otherwise)
                    : made("IfExpression", at).add("condition", at).add("trueValue", bodies.get(i)).add("falseValue", otherwise);
            if (statement && i > 0) otherwise = made("Block", at).add("statements", otherwise);
        }
        if (before.isEmpty() && resultType == null) return otherwise;
        SourceNode block = new SourceNode("Block").at(token);
        for (SourceNode each : before) block.add("statements", each);
        if (statement) return block.add("statements", otherwise);
        block.add("statements", new SourceNode("YieldStatement").at(token).add("value", otherwise));
        SourceNode result = leaving(token, block);
        if (resultType != null) result.add("resultType", resultType);
        return result;
    }

    /** 1 for a comparison with true, -1 for one with false, and otherwise 0. */
    private static int truth(SourceNode condition) {
        SourceNode value = condition.node("right");
        return !value.kind.equals("BoolLiteral") ? 0 : value.property("value").equals("true") ? 1 : -1;
    }

    private SourceNode caseBody() {
        if (peek().kind == Kind.SYMBOL && peek().is("{")) return block();
        SourceNode block = new SourceNode("Block").at(peek());
        scopes.push(new HashMap<>());
        add(block, statement(false));
        scopes.pop();
        return block;
    }

    /** The names for the values of a case, as in `Circle(r)`. */
    /** `(a, b)`, `(n: Int)`, `_` for a value that is not used, and nested cases such as `Some(Pair(a, _))`. */
    private void bindings(SourceNode matchCase) {
        if (!accept("(")) return;
        if (!peek().is(")")) {
            do {
                Token binding = name();
                if (binding.text.equals("_")) {
                    matchCase.add("bindings", new SourceNode("Parameter").at(binding).with("name", "?"));
                } else if (peek().is("(")) {
                    SourceNode inner = new SourceNode("EnumCase").at(binding).with("name", binding.text);
                    bindings(inner);
                    matchCase.add("bindings", inner);
                } else if (constants.contains(binding.text)) {
                    // the Leaf of `Node(Leaf, _, Leaf)` is a field-less case, not a binding
                    matchCase.add("bindings", new SourceNode("EnumCase").at(binding).with("name", binding.text));
                } else {
                    SourceNode parameter = new SourceNode("Parameter").at(binding).with("name", binding.text);
                    if (accept(":")) parameter.add("typeAnnotation", type());
                    declare(binding, parameter);
                    matchCase.add("bindings", parameter);
                }
            } while (accept(","));
        }
        expect(")");
    }

    private SourceNode whileStatement() {
        Token keyword = advance();
        String name = label;
        label = null;
        SourceNode statement = new SourceNode("WhileStatement").at(keyword).add("condition", beforeBlock(this::expression));
        return statement.add("body", repeated(name));
    }

    private SourceNode repeated(String name) {
        loops++;
        labels.add(name);
        SourceNode body = block();
        labels.remove(labels.size() - 1);
        loops--;
        return body;
    }

    private SourceNode doStatement() {
        Token keyword = advance();
        String name = label;
        label = null;
        SourceNode body = repeated(name);
        if (!peek().is("while")) throw error(peek(), "Expected 'while' after a do block");
        advance();
        return new SourceNode("DoWhileStatement").at(keyword).add("body", body).add("condition", expression());
    }

    /** `for x in xs`, `for i, x in xs` with the number of the round, and `for i in a ..< b step s`. */
    private SourceNode forStatement() {
        Token keyword = advance();
        String label = this.label;
        this.label = null;
        // `for (x in xs)` works as well
        boolean enclosed = peek().is("(") && next(2).is("in");
        int outerHead = head;
        head = parentheses;
        if (enclosed) {
            advance();
            parentheses++;
        }
        Token name = peek(), number = null;
        List<SourceNode> names = name.is("(") ? names("VariableDeclaration") : null;
        SourceNode variable = loopVariable(name, names), index = null;
        if (names == null && accept(",")) {
            number = name;
            index = variable;
            name = peek();
            names = name.is("(") ? names("VariableDeclaration") : null;
            variable = loopVariable(name, names);
        }
        if (!peek().is("in")) throw error(peek(), "Expected 'in'");
        advance();
        SourceNode statement = new SourceNode("ForStatement").at(keyword).add("variable", variable).add("iterable", expression());
        if (index != null) statement.add("index", index);
        // only here is `step` a word of the language
        if (peek().is("step")) {
            advance();
            statement.add("step", expression());
        }
        if (enclosed) {
            parentheses--;
            expect(")");
        }
        head = outerHead;
        scopes.push(new HashMap<>());
        if (index != null) declare(number, index);
        List<SourceNode> parts = List.of();
        if (names != null) parts = parts(variable, names);
        else declare(name, variable);
        SourceNode body = repeated(label);
        if (names != null) {
            SourceNode inner = body;
            body = made("Block", inner);
            for (SourceNode part : parts) body.add("statements", part);
            for (Node each : inner.children("statements")) body.add("statements", (SourceNode) each);
        }
        statement.add("body", body);
        scopes.pop();
        return statement;
    }

    private SourceNode loopVariable(Token name, List<SourceNode> names) {
        if (names != null) return new SourceNode("VariableDeclaration").at(name).with("name", "?" + name.line + ":" + name.column);
        name();
        SourceNode variable = new SourceNode("VariableDeclaration").at(name).with("name", name.text);
        if (accept(":")) variable.add("typeAnnotation", type());
        return variable;
    }

    private SourceNode block() {
        enter();
        Token brace = peek();
        expect("{");
        SourceNode block = new SourceNode("Block").at(brace);
        statements(block);
        nesting--;
        return block;
    }

    /** The rest of a block after its `{`. */
    private void statements(SourceNode block) {
        scopes.push(new HashMap<>());
        int outer = parentheses, outerHead = head;
        parentheses = 0;
        head = -1;
        while (!accept("}")) {
            if (peek().kind == Kind.END) throw error(peek(), "Missing '}'");
            add(block, statement(false));
            endStatement();
        }
        parentheses = outer;
        head = outerHead;
        scopes.pop();
    }

    // ---- declarations ----

    private SourceNode declaration() {
        Token token = advance();
        return switch (token.text) {
            case "fn" -> function(false);
            case "native" -> {
                expectWord("fn");
                yield function(true);
            }
            case "record" -> record(ownTypes.get(peek().text));
            case "enum" -> enumeration(ownTypes.get(peek().text));
            case "class" -> classDeclaration(ownTypes.get(peek().text));
            case "abstract" -> {
                expectWord("class");
                yield classDeclaration(ownTypes.get(peek().text));
            }
            case "fun" -> {
                expectWord("interface");
                yield interfaceDeclaration(ownTypes.get(peek().text));
            }
            default -> interfaceDeclaration(ownTypes.get(peek().text));
        };
    }

    private void typeParameters(SourceNode declaration) {
        typeScopes.push(new HashMap<>());
        if (!accept("<")) return;
        List<Token> bounds = new ArrayList<>();
        // parameters are all declared before any bound is read, since bounds may mention each other
        int start = position;
        do {
            String variance = "TypeParameter";
            if (peek().is("out") && next(1).kind == Kind.NAME) {
                variance = "OutTypeParameter";
                advance();
            } else if (peek().is("in") && next(1).kind == Kind.NAME) {
                variance = "InTypeParameter";
                advance();
            }
            Token name = name();
            SourceNode parameter = new SourceNode(variance).at(name).with("name", name.text);
            if (typeScopes.peek().put(name.text, parameter) != null) throw error(name, "Duplicate type parameter: " + name.text);
            declaration.add("typeParameters", parameter);
            if (accept(":")) skipType();
        } while (accept(","));
        expect(">");
        position = start;
        for (Node parameter : declaration.children("typeParameters")) {
            while (!peek().text.equals(parameter.property("name"))) advance();
            advance();
            if (accept(":")) ((SourceNode) parameter).add("upperBound", bound());
            accept(",");
        }
        expect(">");
    }

    private void skipType() {
        int depth = 0;
        while (peek().kind != Kind.END) {
            String text = peek().text;
            if (depth == 0 && (text.equals(",") || text.equals(">"))) return;
            if (text.equals("<") || text.equals("(")) depth++;
            if (text.equals(">") || text.equals(")")) depth--;
            advance();
        }
    }

    private SourceNode bound() {
        SourceNode left = type();
        if (!accept("&")) return left;
        return new SourceNode("IntersectionType").add("left", left).add("right", bound());
    }

    /**
     * The value of a field or parameter that may be left out. It becomes a function without parameters, which each
     * construction or call without that value calls. Of the type parameters it has copies of those in its type.
     */
    private void defaultOf(SourceNode holder, String place, List<Node> parameters) {
        SourceNode function = made("FunctionDeclaration", holder).with("name", "?" + place + "." + holder.property("name"));
        Map<Node, SourceNode> copies = new java.util.IdentityHashMap<>();
        Node type = holder.child("typeAnnotation");
        // a bound may mention further parameters
        for (int i = 0; i < parameters.size(); i++) {
            for (Node parameter : parameters) {
                if (copies.containsKey(parameter)) continue;
                boolean used = SourceBinder.mentions(type, parameter);
                for (Node each : copies.keySet()) used |= SourceBinder.mentions(each.child("upperBound"), parameter);
                if (used) copies.put(parameter, made("TypeParameter", holder).with("name", parameter.property("name")));
            }
        }
        Map<String, SourceNode> names = new HashMap<>();
        for (Node parameter : parameters) {
            SourceNode copy = copies.get(parameter);
            if (copy == null) continue;
            if (parameter.child("upperBound") != null) copy.add("upperBound", renamed(parameter.child("upperBound"), copies));
            function.add("typeParameters", copy);
            names.put(parameter.property("name"), copy);
        }
        function.add("returnType", renamed(type, copies));
        var outerScopes = scopes;
        var outerTypes = typeScopes;
        SourceNode outerOwner = owner;
        scopes = new ArrayDeque<>(List.of(scopes.peekLast()));
        typeScopes = new ArrayDeque<>(List.of(names));
        owner = null;
        function.add("expressionBody", expression());
        scopes = outerScopes;
        typeScopes = outerTypes;
        owner = outerOwner;
        holder.target = function;
        defaults.add(function);
    }

    private static SourceNode renamed(Node type, Map<Node, SourceNode> names) {
        SourceNode result = SourceNode.copy(type);
        rename(result, names);
        return result;
    }

    private static void rename(SourceNode type, Map<Node, SourceNode> names) {
        if (names.containsKey(type.target)) type.target = names.get(type.target);
        for (List<Node> children : type.children.values()) for (Node child : children) rename((SourceNode) child, names);
    }

    /** For functions `place` is null. */
    private void parameters(SourceNode function, String place, List<Node> typeParameters) {
        expect("(");
        parentheses++;
        if (!peek().is(")")) {
            do {
                Token name = name();
                SourceNode parameter = new SourceNode("Parameter").at(name).with("name", name.text);
                expect(":");
                parameter.add("typeAnnotation", type());
                if (accept("=")) {
                    if (place == null) parameter.add("defaultValue", expression());
                    else defaultOf(parameter, place, typeParameters);
                }
                declare(name, parameter);
                function.add("params", parameter);
            } while (accept(","));
        }
        parentheses--;
        expect(")");
    }

    private SourceNode function(boolean isNative) {
        int start = position, name = peek().kind == Kind.NAME ? extension(position) : -1;
        String prefix = name < 0 ? "" : (ownTypeParameter(peek().text, name + 1) ? "*" : peek().text) + ".";
        if (name > 0) position = name;
        SourceNode function = ownFunctions.get(prefix + peek().text);
        Token called = name();
        if (function == null) throw error(called, "Expected a name");
        typeParameters(function);
        scopes.push(new HashMap<>());
        if (name > 0) {
            // the type before the dot may use the type parameters after the name; `this` is the first parameter
            int after = position;
            position = start;
            receiver = new SourceNode("Parameter").at(peek()).with("name", "this").add("typeAnnotation", type());
            if (!peek().is(".")) throw error(peek(), "Expected '.'");
            function.add("params", receiver);
            position = after;
        }
        parameters(function, null, List.of());
        if (isNative) {
            expect(":");
            function.add("returnType", type());
            expect("=");
            Token symbol = advance();
            if (symbol.kind != Kind.STRING) throw error(symbol, "A native function names its symbol in quotes");
            function.with("symbol", symbol.text);
        } else {
            returnType(function);
            body(function);
            returnNothing(function);
        }
        receiver = null;
        scopes.pop();
        typeScopes.pop();
        return function;
    }

    /** `: T`, or Unit when the function returns nothing and so has a block. The checker finds the type of `= value`. */
    private void returnType(SourceNode function) {
        if (accept(":")) {
            function.add("returnType", type());
            return;
        }
        Token next = peek();
        if (next.is("=") || next.is("=>")) return;
        if (!next.is("{")) throw error(next, "Expected ':' and a result type, or a block");
        function.add("returnType", new SourceNode("UnitType").at(next));
    }

    /** A Unit function may simply reach the end of its block. */
    private static void returnNothing(SourceNode function) {
        Node type = function.child("returnType"), body = function.child("body");
        if (type == null || !type.kind().equals("UnitType") || body == null) return;
        SourceNode block = (SourceNode) body;
        SourceNode end = new SourceNode("ReturnStatement");
        end.line = block.line;
        end.column = block.column;
        block.add("statements", end.add("value", new SourceNode("UnitLiteral")));
    }

    /**
     * `tailrec fn`: the calls of itself that are the last step become further rounds of a loop. The parameters are
     * copied into variables, and each round begins with vals of their names.
     */
    private void looped(SourceNode function, Token at) {
        List<Node> parameters = function.children("params");
        if (!function.kind.equals("FunctionDeclaration") || !parameters.isEmpty() && parameters.get(0).property("name").equals("this")) {
            throw error(at, "tailrec is for functions that are no extensions");
        }
        if (function.child("returnType") == null) throw error(at, "Write the result type of a tailrec function");
        SourceNode value = function.node("expressionBody"), body = value == null ? function.node("body") : made("Block", value);
        List<SourceNode> variables = new ArrayList<>();
        SourceNode outer = made("Block", body), round = made("Block", body);
        for (Node parameter : parameters) {
            SourceNode each = (SourceNode) parameter;
            SourceNode variable = made("MutableVariableDeclaration", each).with("name", "?" + each.property("name"))
                    .add("typeAnnotation", SourceNode.copy(each.child("typeAnnotation"))).add("value", made("VariableReference", each).to(each));
            SourceNode current = made("VariableDeclaration", each).with("name", each.property("name"))
                    .add("typeAnnotation", SourceNode.copy(each.child("typeAnnotation"))).add("value", made("VariableReference", each).to(variable));
            retarget(value == null ? body : value, each, current);
            outer.add("statements", variable);
            round.add("statements", current);
            variables.add(variable);
        }
        boolean unit = function.child("returnType").kind().equals("UnitType");
        boolean complete = value != null || SourceBinder.returns(body);
        if (value != null) body.add("statements", last(value, function, variables, 0));
        else lastOf(body, function, variables, 0, unit);
        Node rest = calling(body, function);
        if (rest != null) throw error(rest.line(), rest.column(), "This call of '" + function.property("name") + "' is not the last step, so tailrec does not work");
        for (Node statement : body.children("statements")) round.add("statements", statement);
        if (!complete) round.add("statements", made("BreakStatement", body));
        SourceNode loop = made("WhileStatement", body).add("condition", made("BoolLiteral", body).with("value", "true")).add("body", round);
        function.children.remove("expressionBody");
        function.children.remove("body");
        function.add("body", outer.add("statements", loop));
    }

    private static void retarget(SourceNode node, Node from, Node to) {
        if (node.target == from) node.target = to;
        for (List<Node> children : node.children.values()) for (Node child : children) retarget((SourceNode) child, from, to);
    }

    /** A call of the function somewhere in the node, or null. */
    private static Node calling(Node node, Node function) {
        if (node.target() == function) return node;
        for (List<Node> children : ((SourceNode) node).children.values()) {
            for (Node child : children) {
                Node found = calling(child, function);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** The statement that returns the value, or begins the next round if it is a call of the function. */
    private SourceNode last(SourceNode value, SourceNode function, List<SourceNode> variables, int loops) {
        if (calling(value, function) == null) return made("ReturnStatement", value).add("value", value);
        if (value.target == function) {
            SourceNode block = made("Block", value);
            List<Node> arguments = value.children("arguments");
            SourceNode[] given = new SourceNode[variables.size()];
            for (int i = 0; i < arguments.size(); i++) {
                SourceNode argument = (SourceNode) arguments.get(i);
                int at = i;
                if (argument.kind.equals("NamedArgument")) {
                    at = 0;
                    while (at < given.length && !variables.get(at).property("name").equals("?" + argument.property("name"))) at++;
                    argument = argument.node("value");
                }
                if (at >= given.length || given[at] != null) {
                    throw error(value.line, value.column, "A tailrec call gives every parameter one argument");
                }
                given[at] = argument;
                block.add("statements", made("AssignmentStatement", argument)
                        .add("target", made("VariableReference", argument).to(variables.get(at))).add("value", argument));
            }
            if (arguments.size() != given.length) throw error(value.line, value.column, "A tailrec call gives every parameter one argument");
            SourceNode next = made("ContinueStatement", value);
            return block.add("statements", loops == 0 ? next : next.with("rank", Integer.toString(loops)));
        }
        boolean and = "&&".equals(value.property("operator"));
        if (value.kind.equals("LogicalBinaryExpression") && calling(value.child("left"), function) == null) {
            SourceNode known = made("BoolLiteral", value).with("value", and ? "false" : "true");
            SourceNode right = made("Block", value).add("statements", last(value.node("right"), function, variables, loops));
            SourceNode settled = made("Block", value).add("statements", made("ReturnStatement", value).add("value", known));
            return made("IfStatement", value).add("condition", value.node("left")).add("body", and ? right : settled).add("elseBody", and ? settled : right);
        }
        if (Set.of("IfExpression", "ConditionalExpression").contains(value.kind) && calling(value.child("condition"), function) == null) {
            return made("IfStatement", value).add("condition", value.node("condition"))
                    .add("body", made("Block", value).add("statements", last(value.node("trueValue"), function, variables, loops)))
                    .add("elseBody", made("Block", value).add("statements", last(value.node("falseValue"), function, variables, loops)));
        }
        return made("ReturnStatement", value).add("value", value);
    }

    /** The same for the returns in the statements; with `end`, the function also ends after the last of them. */
    private void lastOf(SourceNode node, SourceNode function, List<SourceNode> variables, int loops, boolean end) {
        if (node == null) return;
        switch (node.kind) {
            case "Block" -> {
                List<Node> statements = node.children("statements");
                List<Node> result = new ArrayList<>();
                for (int i = 0; i < statements.size(); i++) {
                    SourceNode statement = (SourceNode) statements.get(i);
                    boolean ends = end && (i == statements.size() - 1 || statements.get(i + 1).kind().equals("ReturnStatement")
                            && statements.get(i + 1).child("value").kind().equals("UnitLiteral"));
                    if (statement.kind.equals("ReturnStatement") || ends && statement.kind.equals("ExpressionStatement")
                            && statement.node("value").target == function) {
                        result.add(last(statement.node("value"), function, variables, loops));
                    } else {
                        lastOf(statement, function, variables, loops, ends);
                        result.add(statement);
                    }
                }
                node.children.remove("statements");
                for (Node statement : result) node.add("statements", statement);
            }
            case "IfStatement", "IfValStatement", "WhenStatement", "MatchStatement", "WhenBranch", "EnumCase" -> {
                lastOf(node.node("body"), function, variables, loops, end);
                lastOf(node.node("elseBody"), function, variables, loops, end);
                for (String role : List.of("branches", "cases")) {
                    for (Node each : node.children(role)) lastOf((SourceNode) each, function, variables, loops, end);
                }
            }
            case "ForStatement", "WhileStatement", "DoWhileStatement" -> lastOf(node.node("body"), function, variables, loops + 1, false);
            default -> { }
        }
    }

    /** `{ ... }`, `= expression` or `=> expression`. */
    private void body(SourceNode function) {
        boolean outerFunction = inFunction;
        int outerLoops = loops, outerParentheses = parentheses;
        inFunction = true;
        loops = 0;
        if (accept("=") || accept("=>")) function.add("expressionBody", expression());
        else function.add("body", block());
        inFunction = outerFunction;
        loops = outerLoops;
        parentheses = outerParentheses;
    }

    private void fields(SourceNode declaration, boolean allowMutable) {
        expect("(");
        parentheses++;
        if (!peek().is(")")) {
            do {
                String kind = "RecordField";
                boolean secret = peek().is("private") && next(1).kind == Kind.NAME;
                if (secret) advance();
                if (peek().is("var")) {
                    if (!allowMutable) throw error(peek(), "Record fields cannot be var");
                    advance();
                    kind = "MutableField";
                } else if (peek().is("val")) advance();
                Token name = name();
                expect(":");
                SourceNode field = new SourceNode(kind).at(name).with("name", name.text).add("typeAnnotation", type());
                if (secret) field.with("hidden", "true");
                if (accept("=")) defaultOf(field, declaration.property("name"), declaration.children("typeParameters"));
                declaration.add("fields", field);
            } while (accept(","));
        }
        parentheses--;
        expect(")");
    }

    private void interfaces(SourceNode declaration) {
        if (!peek().is("implements")) return;
        advance();
        boolean bracketed = accept("[");
        do declaration.add("interfaces", supertype("InterfaceType"));
        while (accept(","));
        if (bracketed) expect("]");
    }

    private SourceNode supertype(String kind) {
        Token token = peek();
        SourceNode type = type();
        if (!type.kind.equals(kind)) {
            throw error(token, "Expected " + (kind.equals("ClassType") ? "a class" : "an interface") + " name");
        }
        return type;
    }

    private void methods(SourceNode declaration) {
        if (!accept("{")) return;
        while (!accept("}")) {
            boolean override = false, isAbstract = false, secret = false;
            while (peek().is("override") || peek().is("abstract") || peek().is("private")) {
                Token word = advance();
                if (word.is("override")) override = true;
                else if (word.is("private")) secret = true;
                else isAbstract = true;
            }
            if (declaration.kind.endsWith("ClassDeclaration") && !override && !isAbstract && (peek().is("val") || peek().is("var"))) {
                bodyField(declaration, secret);
                continue;
            }
            expectWord("fn");
            Token name = name();
            SourceNode method = new SourceNode("MethodDeclaration").at(name).with("name", name.text);
            if (override) method.with("override", "true");
            if (secret) method.with("hidden", "true");
            typeParameters(method);
            scopes.push(new HashMap<>());
            List<Node> all = new ArrayList<>(declaration.children("typeParameters"));
            all.addAll(method.children("typeParameters"));
            parameters(method, declaration.property("name") + "." + name.text, all);
            if (accept(":")) method.add("returnType", type());
            else if (override || isAbstract || !peek().is("=") && !peek().is("=>")) {
                method.add("returnType", new SourceNode("UnitType").at(name));
            }
            boolean bodiless = !peek().is("{") && !peek().is("=") && !peek().is("=>");
            if (isAbstract || (bodiless && declaration.kind.endsWith("InterfaceDeclaration"))) {
                if (!bodiless) throw error(name, "An abstract method has no body");
                method.kind = "AbstractMethodDeclaration";
            } else {
                body(method);
                returnNothing(method);
            }
            scopes.pop();
            typeScopes.pop();
            declaration.add("methods", method);
            accept(";");
        }
    }

    /** `var count = 0` inside a class: a field that no construction gives a value. */
    private void bodyField(SourceNode declaration, boolean secret) {
        String kind = advance().is("var") ? "MutableField" : "RecordField";
        Token name = name();
        SourceNode field = new SourceNode(kind).at(name).with("name", name.text).with("safe", "true");
        if (secret) field.with("hidden", "true");
        Node type = accept(":") ? type() : null;
        expect("=");
        if (type == null) {
            Token value = peek();
            String found = switch (value.kind) {
                case INT -> "IntType";
                case DOUBLE -> "DoubleType";
                case STRING, TEMPLATE -> "StringType";
                default -> value.is("true") || value.is("false") ? "BoolType" : null;
            };
            if (found == null) throw error(name, "Write the type of '" + name.text + "'");
            type = new SourceNode(found).at(name);
        }
        field.add("typeAnnotation", type);
        defaultOf(field, declaration.property("name"), declaration.children("typeParameters"));
        declaration.add("fields", field);
        if (!accept(";") && !peek().is("}") && !peek().newlineBefore) endStatement();
    }

    private SourceNode record(SourceNode record) {
        name();
        typeParameters(record);
        owner = record;
        fields(record, false);
        interfaces(record);
        methods(record);
        owner = null;
        typeScopes.pop();
        return record;
    }

    private SourceNode classDeclaration(SourceNode declaration) {
        name();
        typeParameters(declaration);
        owner = declaration;
        if (peek().is("(")) fields(declaration, true);
        if (peek().is("extends")) {
            advance();
            declaration.add("superType", supertype("ClassType"));
        }
        interfaces(declaration);
        methods(declaration);
        owner = null;
        typeScopes.pop();
        return declaration;
    }

    private SourceNode interfaceDeclaration(SourceNode declaration) {
        name();
        typeParameters(declaration);
        owner = declaration;
        methods(declaration);
        owner = null;
        typeScopes.pop();
        return declaration;
    }

    private SourceNode enumeration(SourceNode declaration) {
        name();
        typeParameters(declaration);
        expect("{");
        while (!accept("}")) {
            Token name = name();
            for (Node other : declaration.children("entries")) {
                if (other.property("name").equals(name.text)) throw error(name, "Duplicate entry name: " + name.text);
            }
            SourceNode entry = new SourceNode("EnumEntry").at(name).with("name", name.text);
            if (peek().is("(")) {
                scopes.push(new HashMap<>());
                parameters(entry, declaration.property("name") + "." + name.text, declaration.children("typeParameters"));
                scopes.pop();
                // an entry calls its parameters fields
                List<Node> params = entry.children.remove("params");
                if (params != null) entry.children.put("fields", params);
            }
            declaration.add("entries", entry);
            if (!accept(",")) accept(";");
        }
        typeScopes.pop();
        return declaration;
    }

    // ---- types ----

    SourceNode type() {
        enter();
        Token token = peek();
        SourceNode result;
        if (accept("(")) {
            List<SourceNode> parameters = new ArrayList<>();
            if (!peek().is(")")) {
                do parameters.add(type());
                while (accept(","));
            }
            expect(")");
            if (accept("->")) {
                result = new SourceNode("FunctionType").at(token);
                for (SourceNode parameter : parameters) result.add("parameterTypes", parameter);
                result.add("returnType", type());
            } else {
                if (parameters.size() != 1) throw error(peek(), "Expected '->'");
                result = parameters.get(0);
            }
        } else {
            result = namedType(advance());
        }
        // only an attached `?` belongs to the type; `x is Int ? a : b` has a conditional
        while (peek().is("?") && !peek().spaceBefore()) {
            advance();
            if (!"NullableType".equals(result.kind)) result = new SourceNode("NullableType").at(token).add("baseType", result);
        }
        nesting--;
        return result;
    }

    private SourceNode namedType(Token token) {
        if (token.kind != Kind.NAME) throw error(token, "Expected a type");
        SourceParser space = space(token);
        if (space != null) {
            Token name = advance();
            SourceParser home = space.aliases.containsKey(name.text) ? space : null;
            if (space.hidden.contains(name.text)) throw error(name, "'" + name.text + "' is private in " + space.file.property("source"));
            if (home != null) return expanded(name, home);
            SourceNode declaration = space.ownTypes.get(name.text);
            if (declaration == null) throw error(name, "'" + token.text + "' has no type " + name.text);
            return typeOf(declaration, name);
        }
        switch (token.text) {
            case "Int", "String", "Bool", "Any", "IntRange", "Task", "Nothing", "Double", "Unit" -> {
                return new SourceNode(token.text + "Type").at(token);
            }
            case "Array" -> {
                expect("<");
                SourceNode array = new SourceNode("ArrayType").at(token).add("elementType", type());
                expect(">");
                return array;
            }
            case "Result" -> {
                SourceNode result = new SourceNode("ResultType").at(token);
                typeArguments(result);
                return result;
            }
            default -> { }
        }
        for (Map<String, SourceNode> scope : typeScopes) {
            SourceNode parameter = scope.get(token.text);
            if (parameter != null) return new SourceNode("TypeParameterType").at(token).to(parameter);
        }
        SourceParser home = aliasing(token.text);
        if (home != null) return expanded(token, home);
        SourceNode declaration = types.get(token.text);
        if (declaration == null) throw unknown(token, "Expected a type, but '" + token.text + "' is not one");
        return typeOf(declaration, token);
    }

    private SourceNode typeOf(SourceNode declaration, Token token) {
        String kind = switch (declaration.kind) {
            case "RecordDeclaration" -> "RecordType";
            case "EnumDeclaration" -> "EnumType";
            case "ClassDeclaration", "AbstractClassDeclaration" -> "ClassType";
            default -> "InterfaceType";
        };
        SourceNode type = new SourceNode(kind).at(token).to(declaration);
        typeArguments(type);
        return type;
    }

    private void typeArguments(SourceNode node) {
        if (!accept("<")) return;
        do node.add("typeArguments", type());
        while (accept(","));
        expect(">");
    }

    /** Runs a parser and goes back when it does not fit. */
    private <T> T attempt(Supplier<T> parser) {
        int start = position, depth = nesting;
        try {
            return parser.get();
        } catch (RuntimeError error) {
            position = start;
            nesting = depth;
            return null;
        }
    }

    // ---- expressions ----

    private SourceNode expression() {
        enter();
        SourceNode result = conditional();
        while (peek().is("|>")) {
            advance();
            result = pipeline(List.of(result));
        }
        nesting--;
        return result;
    }

    private SourceNode pipeline(List<SourceNode> arguments) {
        Token name = name();
        SourceNode function = functions.get(name.text);
        if (function == null) throw error(name, "Unknown function: " + name.text);
        SourceNode call = new SourceNode("PipelineCall").at(name).to(function);
        for (SourceNode argument : arguments) call.add("arguments", argument);
        return call;
    }

    private SourceNode conditional() {
        SourceNode condition = binary(1);
        Token token = peek();
        if (!token.is("?") || (token.newlineBefore && parentheses == 0)) return condition;
        advance();
        SourceNode result = new SourceNode("ConditionalExpression").at(token).add("condition", condition);
        parentheses++;
        result.add("trueValue", expression());
        expect(":");
        parentheses--;
        return result.add("falseValue", expression());
    }

    /** Operators of one level group from the left; higher ranks bind tighter, as in the MPS editor. */
    private SourceNode binary(int minimum) {
        SourceNode left = unary();
        while (true) {
            Token token = peek();
            // Outside parentheses a new line ends the expression, unless it begins with what no statement begins with.
            if (token.newlineBefore && parentheses == 0
                    && !(token.kind == Kind.SYMBOL && Set.of("&&", "||", "?:").contains(token.text))) return left;
            int rank = token.kind == Kind.STRING || token.kind == Kind.TEMPLATE ? 0 : rank(token.text);
            if (rank < minimum) return left;
            advance();
            if (token.is("is")) {
                left = new SourceNode("TypeTestExpression").at(token).add("operand", left).add("type", type());
                continue;
            }
            SourceNode right = binary(rank + 1);
            String kind = switch (token.text) {
                case "||", "&&" -> "LogicalBinaryExpression";
                case "&", "|" -> "MaskExpression";
                case "==", "!=", "<", "<=", ">", ">=" -> "ComparisonExpression";
                case "concat" -> "StringConcatenation";
                case "in" -> "InExpression";
                case "?:" -> "ElvisExpression";
                case "..", "..<" -> "RangeExpression";
                default -> "BinaryExpression";
            };
            SourceNode node = new SourceNode(kind).at(token);
            node.add(kind.equals("RangeExpression") ? "start" : "left", left);
            node.add(kind.equals("RangeExpression") ? "end" : "right", right);
            if (kind.equals("LogicalBinaryExpression") || kind.equals("MaskExpression") || kind.equals("ComparisonExpression") || kind.equals("BinaryExpression")
                    || token.text.equals("..")) {
                node.with("operator", token.text);
            }
            // only .ln applies these to whole arrays of any depth
            if (kind.equals("BinaryExpression")) node.with("broadcast", "true");
            left = node;
        }
    }

    private static int rank(String operator) {
        return switch (operator) {
            case "||" -> 1;
            case "&&" -> 2;
            // looser than comparisons, so `x > 0 & x < 5` needs no parentheses
            case "|" -> 3;
            case "&" -> 4;
            case "==", "!=" -> 5;
            case "<", "<=", ">", ">=", "in", "is" -> 6;
            case "?:" -> 7;
            case "..", "..<" -> 8;
            case "+", "-", "concat" -> 9;
            case "*", "/", "%" -> 10;
            default -> 0;
        };
    }

    private SourceNode unary() {
        enter();
        SourceNode result;
        Token token = peek();
        if (ready == null && accept("-")) {
            result = new SourceNode("NegateExpression").at(token).with("broadcast", "true").add("operand", unary());
        }
        else if (ready == null && accept("!")) result = new SourceNode("LogicalNotExpression").at(token).add("operand", unary());
        else if (ready == null && token.kind == Kind.NAME && token.is("async")) {
            advance();
            result = new SourceNode("AsyncExpression").at(token).add("operand", expression());
        } else if (ready == null && token.kind == Kind.NAME && token.is("await")) {
            advance();
            SourceNode operand = postfix(false);
            expectWord("as");
            result = new SourceNode("AwaitExpression").at(token).add("operand", operand).add("resultType", type());
        } else {
            result = postfix(true);
            Token power = peek();
            if (power.kind == Kind.SYMBOL && power.is("**") && (!power.newlineBefore || parentheses > 0)) {
                // tighter than a minus before it, and grouped from the right
                advance();
                result = new SourceNode("BinaryExpression").at(power).add("left", result).add("right", unary())
                        .with("operator", "**").with("broadcast", "true");
            }
        }
        nesting--;
        return result;
    }

    private SourceNode postfix(boolean allowCast) {
        SourceNode result = ready != null ? ready : primary();
        ready = null;
        int links = 0;
        while (true) {
            Token token = peek();
            boolean sameLine = !token.newlineBefore || parentheses > 0;
            if (token.kind == Kind.SYMBOL && (token.is(".") || token.is("?."))) {
                advance();
                result = member(result, token.is("?."));
            } else if (token.kind == Kind.SYMBOL && token.is("[") && sameLine) {
                advance();
                result = indexed(token, result);
            } else if (token.kind == Kind.SYMBOL && token.is("(") && sameLine) {
                SourceNode call = new SourceNode("FunctionValueCall").at(token).add("function", result);
                arguments(call, false);
                result = call;
            } else if (token.is("?") && sameLine && next(1).is("(") && !next(1).spaceBefore) {
                advance();
                SourceNode call = new SourceNode("SafeFunctionValueCall").at(token).add("function", result);
                arguments(call, false);
                result = call;
            } else if (token.is("?") && sameLine && (endsTry(next(1)) || !token.spaceBefore && next(1).is("[") && !next(1).spaceBefore)) {
                advance();
                result = new SourceNode("TryExpression").at(token).add("operand", result);
            } else if (allowCast && token.is("as") && sameLine) {
                advance();
                result = new SourceNode("CheckedCastExpression").at(token).add("operand", result).add("type", type());
            } else if (token.is("with") && sameLine && next(1).is("{")) {
                advance();
                result = update(result, token);
            } else {
                return result;
            }
            if (++links > MAX_NESTING) throw error(token, "Code is nested too deeply");
        }
    }

    /** Whether `?` here propagates a failure rather than starting a conditional. */
    private static boolean endsTry(Token next) {
        return next.newlineBefore || next.kind == Kind.END
                || next.kind != Kind.STRING && next.kind != Kind.TEMPLATE && Set.of(")", "]", "{", "}", ",", ";", ":", ".", "?.", "+", "*", "**", "/", "%", "==", "!=", "<", "<=", ">", ">=",
                "&&", "||", "&", "|", "?:", "|>", "concat", "then", "else").contains(next.text);
    }

    private SourceNode update(SourceNode receiver, Token at) {
        SourceNode node = new SourceNode("RecordUpdateExpression").at(at).add("receiver", receiver);
        expect("{");
        parentheses++;
        while (!accept("}")) {
            Token name = name();
            expect("=");
            node.add("updates", new SourceNode("RecordFieldUpdate").at(name).with("name", name.text).add("value", expression()));
            accept(",");
        }
        parentheses--;
        return node;
    }

    /** A member whose meaning depends on the receiver's type. */
    private SourceNode member(SourceNode receiver, boolean safe) {
        Token name = advance();
        if (name.kind != Kind.NAME) throw error(name, "Expected a member name");
        return member(receiver, name, safe);
    }

    private SourceNode member(SourceNode receiver, Token name, boolean safe) {
        SourceNode member = new SourceNode("Member").at(name).with("name", name.text).add("receiver", receiver);
        if (safe) member.with("safe", "true");
        if (peek().is("<") && !peek().spaceBefore) {
            List<SourceNode> arguments = attempt(() -> {
                SourceNode holder = new SourceNode("Holder");
                typeArguments(holder);
                List<SourceNode> found = new ArrayList<>();
                for (Node argument : holder.children("typeArguments")) found.add((SourceNode) argument);
                return found;
            });
            if (arguments != null) arguments.forEach(argument -> member.add("typeArguments", argument));
        }
        if (peek().is("(") && (!peek().newlineBefore || parentheses > 0)) {
            member.with("call", "true");
            arguments(member, true);
        }
        if (lambdaFollows()) member.with("call", "true").add("arguments", trailingLambda());
        return member;
    }

    /** Whether the `{` here opens a lambda for the call before it, as in `xs.map { it * 2 }`. */
    private boolean lambdaFollows() { return peek().is("{") && !peek().newlineBefore && parentheses != head; }

    /** `{ it * 2 }`, `{ x => x * 2 }` or `{ a, b => a + b }`; statements may stand before the value. */
    private SourceNode trailingLambda() {
        Token brace = peek();
        return new SourceNode("FunctionLambdaExpression").at(brace).add("implementation", bracedLambda());
    }

    /** The inside of a lambda from `{` to `}`: `{ (x) => … }`, `{ it * 2 }` or `{ x => … }`. */
    private SourceNode bracedLambda() {
        if (!peek().is("{")) throw error(peek(), "Expected '{'");
        Token brace = advance();
        if (peek().is("(") && startsLambda()) {
            parentheses++;
            SourceNode body = lambdaBody(peek());
            parentheses--;
            expect("}");
            return body;
        }
        SourceNode body = new SourceNode("LambdaBody").at(brace);
        scopes.push(new HashMap<>());
        int after = 0;
        while (next(after).kind == Kind.NAME && next(after + 1).is(",")) after += 2;
        SourceNode implied = null;
        if (next(after).kind == Kind.NAME && next(after + 1).is("=>")) {
            do {
                Token name = name();
                SourceNode parameter = new SourceNode("Parameter").at(name).with("name", name.text);
                declare(name, parameter);
                body.add("params", parameter);
            } while (accept(","));
            expect("=>");
        } else {
            implied = new SourceNode("Parameter").at(brace).with("name", "it");
            scopes.peek().put("it", implied);
            body.add("params", implied);
        }
        boolean outerFunction = inFunction;
        int outerLoops = loops;
        Map<SourceNode, Token> outerPlain = plain;
        inFunction = true;
        loops = 0;
        plain = new LinkedHashMap<>();
        SourceNode block = new SourceNode("Block").at(brace);
        statements(block);
        List<Node> statements = block.children("statements");
        SourceNode only = statements.size() == 1 ? (SourceNode) statements.get(0) : null;
        if (only != null && Set.of("ValueStatement", "ExpressionStatement").contains(only.kind)) {
            plain.remove(only);
            body.add("expressionBody", only.node("value"));
        } else {
            if (!plain.isEmpty()) gives(block, "ReturnStatement");
            settled();
            body.add("body", block);
        }
        plain = outerPlain;
        inFunction = outerFunction;
        loops = outerLoops;
        scopes.pop();
        // it may then also stand for a function without parameters
        if (implied != null && !refers(body, implied)) body.with("operator", "it");
        return body;
    }

    static boolean refers(Node node, Node declaration) {
        if (node.target() == declaration) return true;
        for (List<Node> children : ((SourceNode) node).children.values()) {
            for (Node child : children) if (refers(child, declaration)) return true;
        }
        return false;
    }

    /** `(a, b = 1)`; named arguments need the function, so that they can point at its parameters. */
    private void arguments(SourceNode call, boolean allowNamed) {
        expect("(");
        parentheses++;
        if (!peek().is(")")) {
            do {
                if (peek().kind == Kind.NAME && next(1).is("=")) {
                    Token name = advance();
                    advance();
                    if (!allowNamed) throw error(name, "Named arguments work only when calling a function by name");
                    SourceNode named = new SourceNode("NamedArgument").at(name).with("name", name.text);
                    call.add("arguments", named.add("value", expression()));
                } else {
                    call.add("arguments", expression());
                }
            } while (accept(","));
        }
        parentheses--;
        expect(")");
    }

    private SourceNode primary() {
        Token token = peek();
        if (token.kind == Kind.INT) {
            advance();
            try {
                Long.parseLong(token.text);
            } catch (NumberFormatException error) {
                throw error(token, "Int literal is out of range: " + token.text);
            }
            return new SourceNode("IntLiteral").at(token).with("value", token.text);
        }
        if (token.kind == Kind.DOUBLE) {
            advance();
            if (!Double.isFinite(Double.parseDouble(token.text))) throw error(token, "Double literal is out of range: " + token.text);
            return new SourceNode("DoubleLiteral").at(token).with("value", token.text);
        }
        if (token.kind == Kind.STRING) {
            advance();
            return new SourceNode("StringLiteral").at(token).with("value", token.text);
        }
        if (token.kind == Kind.TEMPLATE) {
            advance();
            return template(token);
        }
        // a lambda as a value, as in `apply({ it * 2 }, 1)` or `val f: (Int) -> Int = { it + 1 }`
        if (token.is("{") && token.kind == Kind.SYMBOL && parentheses != head) return trailingLambda();
        if (token.is("(") && token.kind == Kind.SYMBOL) return parenthesized();
        if (token.is("[") && token.kind == Kind.SYMBOL) {
            advance();
            SourceNode array = new SourceNode("ArrayLiteral").at(token);
            parentheses++;
            while (!accept("]")) {
                array.add("elements", expression());
                if (!accept(",")) {
                    expect("]");
                    break;
                }
            }
            parentheses--;
            return array;
        }
        if (token.is("::")) {
            advance();
            return reference(token);
        }
        if (token.kind != Kind.NAME) throw error(token, "Expected a value");
        if (next(1).is("=>") && !patterns && !KEYWORDS.contains(token.text)) return shortLambda(token);
        switch (token.text) {
            case "true", "false" -> {
                advance();
                return new SourceNode("BoolLiteral").at(token).with("value", token.text);
            }
            case "null" -> {
                advance();
                SourceNode literal = new SourceNode("NullLiteral").at(token);
                if (peek().is("as")) {
                    advance();
                    literal.add("type", type());
                }
                return literal;
            }
            case "this" -> {
                advance();
                return thisExpression(token);
            }
            case "return", "break", "continue" -> {
                return leaving(token, new SourceNode("Block").at(token).add("statements", jump()));
            }
            case "if" -> {
                advance();
                if (peek().is("val")) {
                    position--;
                    return valued(token, () -> {
                        SourceNode statement = ifStatement();
                        if (statement.child("elseBody") == null) throw error(token, "An if that gives a value needs else");
                        return new SourceNode("Block").at(token).add("statements", statement);
                    });
                }
                return ifValue(token, beforeBlock(this::expression));
            }
            case "when" -> {
                advance();
                return whenValue(token);
            }
            case "match" -> {
                advance();
                return match(token);
            }
            case "collect", "taskScope" -> {
                advance();
                SourceNode scope = new SourceNode(token.is("collect") ? "CollectExpression" : "TaskScopeExpression")
                        .at(token);
                expectWord("as");
                scope.add("resultType", type());
                return scope.add("body", block());
            }
            case "Success", "Failure" -> {
                advance();
                SourceNode result = new SourceNode(token.text + "Expression").at(token);
                expect("(");
                parentheses++;
                result.add("value", expression());
                parentheses--;
                expect(")");
                return result;
            }
            default -> { }
        }
        if (KEYWORDS.contains(token.text)) throw error(token, "Expected a value");
        advance();
        // `function<(Int) -> Int> { ... }` states the type of a lambda where nothing else does
        if (token.is("function") && peek().is("<") && !declared(token.text)
                && !functions.containsKey(token.text)) return typedLambda(token);
        return named(token);
    }

    /** `if c then a else b` or `if c { a } else { b }`, after the condition. */
    private SourceNode ifValue(Token token, SourceNode condition) {
        enter();
        SourceNode result = new SourceNode("IfExpression").at(token).add("condition", condition);
        if (peek().is("{")) {
            result.add("trueValue", valueBlock());
            if (!peek().is("else")) throw error(token, "An if that gives a value needs else");
            advance();
            result.add("falseValue", peek().is("if") ? primary() : caseValue());
        } else {
            expectWord("then");
            result.add("trueValue", expression());
            expectWord("else");
            result.add("falseValue", caseValue());
        }
        nesting--;
        return result;
    }

    /** `when { a -> 1, b -> 2, else -> 3 }` */
    private SourceNode whenValue(Token token) {
        List<SourceNode> branches = new ArrayList<>();
        expect("{");
        int outer = parentheses, outerHead = head;
        parentheses = 0;
        head = -1;
        while (!accept("}")) {
            if (peek().is("else")) {
                advance();
                accept("->");
                SourceNode result = caseValue();
                if (!accept(",")) accept(";");
                expect("}");
                parentheses = outer;
                head = outerHead;
                for (int i = branches.size() - 1; i >= 0; i--) result = branches.get(i).add("falseValue", result);
                return result;
            }
            SourceNode branch = new SourceNode("IfExpression").at(peek()).add("condition", expression());
            expect("->");
            branches.add(branch.add("trueValue", caseValue()));
            if (!accept(",")) accept(";");
        }
        throw error(token, "when needs an else branch");
    }

    private SourceNode named(Token token) {
        for (Map<String, SourceNode> scope : scopes) {
            // a field comes before the variables of the file
            if (scope == scopes.peekLast() && hasField(token.text)) {
                if (peek().is("(") && functions.containsKey(token.text)) break;
                return member(thisExpression(token), token, false);
            }
            SourceNode declaration = scope.get(token.text);
            if (declaration != null) return new SourceNode("VariableReference").at(token).to(declaration);
        }
        if (types.containsKey(token.text) || aliasing(token.text) != null) return typeValue(token);
        SourceNode function = functions.get(token.text);
        if (function != null) return call(token, function);
        SourceParser space = space(token);
        if (space != null) {
            Token name = name();
            if (space.hidden.contains(name.text)) throw error(name, "'" + name.text + "' is private in " + space.file.property("source"));
            if (space.ownTypes.containsKey(name.text) || space.aliases.containsKey(name.text)) {
                position -= 2;
                return typeValue(token);
            }
            SourceNode value = space.ownValues.get(name.text);
            if (value != null) return new SourceNode("VariableReference").at(name).to(value);
            if (!space.ownFunctions.containsKey(name.text)) throw error(name, "'" + token.text + "' has no " + name.text);
            return call(name, space.ownFunctions.get(name.text));
        }
        SourceNode value = importedValue(token);
        if (value != null) return new SourceNode("VariableReference").at(token).to(value);
        // inside a type or an extension it can only be a member of `this`
        if (owner != null || receiver != null) return member(thisExpression(token), token, false);
        if (peek().is("(")) throw unknown(token, "Unknown function: " + token.text);
        throw unknown(token, "Unknown variable: " + token.text);
    }

    private SourceNode call(Token token, SourceNode function) {
            SourceNode call = new SourceNode("FunctionCall").at(token).to(function);
            if (peek().is("<")) {
                typeArguments(call);
                call.kind = "GenericFunctionCall";
            }
            boolean lambda = lambdaFollows();
            if (!peek().is("(") && !lambda) throw error(token, "Call '" + token.text + "' with (), or refer to it with ::");
            if (!lambda) arguments(call, true);
            if (lambdaFollows()) call.add("arguments", trailingLambda());
            return call;
    }

    private boolean hasField(String name) {
        return receiver == null && owner != null && owner.children("fields").stream().anyMatch(field -> name.equals(field.property("name")));
    }

    /** A construction, an enum value or a functional-interface lambda. */
    private SourceNode typeValue(Token token) {
        position--;
        SourceNode type = namedType(advance());
        if (type.target == null) throw error(token, "'" + token.text + "' stands for a type that has no constructor");
        if (type.kind.equals("EnumType")) {
            expect(".");
            Token entry = name();
            SourceNode value = new SourceNode("EnumValue").at(token).with("name", entry.text).add("type", type);
            if (peek().is("(")) arguments(value, true);
            return value;
        }
        if (type.kind.equals("InterfaceType")) {
            return new SourceNode("LambdaExpression").at(token).add("type", type).add("implementation", bracedLambda());
        }
        SourceNode construction = new SourceNode(type.kind.equals("ClassType") ? "ClassConstruction" : "RecordConstruction")
                .at(token).add("type", type);
        arguments(construction, true);
        return construction;
    }

    private SourceNode thisExpression(Token token) {
        if (receiver != null) return new SourceNode("VariableReference").at(token).to(receiver);
        if (owner == null) throw error(token, "this is only available inside a class, record or interface");
        String kind = owner.kind.equals("RecordDeclaration") ? "RecordType"
                : owner.kind.endsWith("ClassDeclaration") ? "ClassType" : "InterfaceType";
        SourceNode type = new SourceNode(kind).at(token).to(owner);
        for (Node parameter : owner.children("typeParameters")) {
            type.add("typeArguments", new SourceNode("TypeParameterType").at(token).to(parameter));
        }
        return new SourceNode("ThisExpression").at(token).add("type", type);
    }

    private SourceNode typedLambda(Token token) {
        expect("<");
        SourceNode type = type();
        expect(">");
        return new SourceNode("FunctionLambdaExpression").at(token).add("type", type).add("implementation", bracedLambda());
    }

    /** `(value)`, a lambda `(x: Int) => ...`, or the arguments of a pipeline `(a, b) |> f`. */
    private SourceNode parenthesized() {
        if (startsLambda()) return new SourceNode("FunctionLambdaExpression").at(peek()).add("implementation", lambdaBody(peek()));
        Token start = advance();
        if (accept(")")) return new SourceNode("UnitLiteral").at(start);
        parentheses++;
        List<SourceNode> values = new ArrayList<>();
        do values.add(expression());
        while (accept(","));
        parentheses--;
        expect(")");
        if (values.size() == 1) return values.get(0);
        if (!peek().is("|>")) throw error(peek(), "Expected '|>' after a list of values");
        advance();
        return pipeline(values);
    }

    private boolean startsLambda() {
        int depth = 0, at = position;
        for (; at < tokens.size() - 1; at++) {
            String text = tokens.get(at).kind == Kind.SYMBOL ? tokens.get(at).text : "";
            if (text.equals("(")) depth++;
            if (text.equals(")") && --depth == 0) break;
        }
        if (at >= tokens.size() - 1) return false;
        Token after = tokens.get(at + 1);
        if (after.is("=>")) return true;
        if (!after.is(":")) return false;
        // `c ? (a) : b` also has a colon here, so the type must be followed by a body
        int start = position;
        position = at + 2;
        Boolean result = attempt(() -> {
            type();
            return peek().is("=>") || peek().is("{");
        });
        position = start;
        return result != null && result;
    }

    private SourceNode lambdaBody(Token start) {
        SourceNode body = new SourceNode("LambdaBody").at(start);
        scopes.push(new HashMap<>());
        expect("(");
        parentheses++;
        if (!peek().is(")")) {
            do {
                Token name = name();
                SourceNode parameter = new SourceNode("Parameter").at(name).with("name", name.text);
                if (accept(":")) parameter.add("typeAnnotation", type());
                declare(name, parameter);
                body.add("params", parameter);
            } while (accept(","));
        }
        parentheses--;
        expect(")");
        if (accept(":")) body.add("returnType", type());
        return lambdaRest(body);
    }

    /** `x => x * 2`: one parameter needs no parentheses. */
    private SourceNode shortLambda(Token token) {
        SourceNode body = new SourceNode("LambdaBody").at(token);
        scopes.push(new HashMap<>());
        Token name = name();
        SourceNode parameter = new SourceNode("Parameter").at(name).with("name", name.text);
        declare(name, parameter);
        body.add("params", parameter);
        return new SourceNode("FunctionLambdaExpression").at(token).add("implementation", lambdaRest(body));
    }

    /** After the parameters: `=> value` or `{ … }`. */
    private SourceNode lambdaRest(SourceNode body) {
        boolean outerFunction = inFunction;
        int outerLoops = loops, outerParentheses = parentheses;
        inFunction = true;
        loops = 0;
        accept("=>");
        Map<SourceNode, Token> outerPlain = plain;
        plain = new LinkedHashMap<>();
        if (peek().is("{")) {
            SourceNode block = block();
            // a value in the last place is the result; a call there may be meant for what it does
            if (!plain.isEmpty()) gives(block, "ReturnStatement");
            settled();
            body.add("body", block);
        }
        // only reached after the caller has seen `=>` or `{` ahead
        else body.add("expressionBody", expression());
        plain = outerPlain;
        inFunction = outerFunction;
        loops = outerLoops;
        parentheses = outerParentheses;
        scopes.pop();
        return body;
    }

    private SourceNode reference(Token token) {
        Token name = peek();
        // `::Type.method`, as opposed to a method of a value being created: `::Type(1).method`
        int start = position;
        SourceNode type = name.kind == Kind.NAME && types.containsKey(name.text) && !declared(name.text)
                ? attempt(() -> namedType(advance())) : null;
        if (type != null && !peek().is(".")) {
            position = start;
            type = null;
        }
        if (type != null) {
            advance();
            SourceNode reference = member(new SourceNode("Holder"), false);
            SourceNode result = new SourceNode("UnboundMethodReference").at(token).with("name", reference.property("name"))
                    .add("type", type);
            reference.children("typeArguments").forEach(argument -> result.add("typeArguments", argument));
            return result;
        }
        if (name.kind == Kind.NAME && functions.containsKey(name.text) && !declared(name.text)) {
            advance();
            return new SourceNode("FunctionReference").at(token).to(functions.get(name.text));
        }
        SourceNode chain = primary();
        while (peek().is(".") || peek().is("?.")) {
            boolean safe = advance().is("?.");
            chain = member(chain, safe);
        }
        if (!chain.kind.equals("Member") || chain.properties.containsKey("call")) {
            throw error(token, ":: needs a function or a method");
        }
        SourceNode result = new SourceNode(chain.properties.containsKey("safe") ? "SafeMethodReference" : "MethodReference")
                .at(token).with("name", chain.property("name")).add("receiver", chain.child("receiver"));
        chain.children("typeArguments").forEach(argument -> result.add("typeArguments", argument));
        return result;
    }

    private boolean declared(String name) {
        return scopes.stream().anyMatch(scope -> scope.containsKey(name) && !(scope == scopes.peekLast() && hasField(name)));
    }

    private SourceNode match(Token token) {
        SourceNode subject = subject();
        SourceNode resultType = null;
        if (peek().is("as")) {
            advance();
            resultType = type();
        }
        expect("{");
        if (startsValue(peek())) return valueMatch(token, subject, resultType, false);
        SourceNode node = new SourceNode("EnumMatch").at(token).add("subject", subject);
        if (resultType != null) node.add("type", resultType);
        parentheses++;
        while (!accept("}")) {
            Token name = advance();
            if (name.is("else")) {
                expect("=>");
                node.add("elseValue", caseValue());
            } else {
                if (name.kind != Kind.NAME) throw error(name, "Expected a case name");
                SourceNode matchCase = new SourceNode("EnumCase").at(name).with("name", name.text);
                scopes.push(new HashMap<>());
                bindings(matchCase);
                expect("=>");
                matchCase.add("value", caseValue());
                scopes.pop();
                node.add("cases", matchCase);
            }
            accept(",");
            accept(";");
        }
        parentheses--;
        return node;
    }

    /** The value of a case, or a block that leaves the function or the loop. */
    private SourceNode caseValue() {
        return peek().kind == Kind.SYMBOL && peek().is("{") ? valueBlock() : expression();
    }

    private SourceNode template(Token token) {
        SourceNode template = new SourceNode("StringTemplate").at(token);
        String raw = token.text;
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\') {
                text.append(unescape(raw.charAt(++i), token.line, token.column));
            } else if (c == '$' && i + 1 < raw.length() && raw.charAt(i + 1) == '{') {
                if (text.length() > 0) template.add("parts", new SourceNode("TemplateText").with("value", text.toString()));
                text.setLength(0);
                int depth = 1, end = i + 2;
                boolean quoted = false;
                for (; end < raw.length(); end++) {
                    char next = raw.charAt(end);
                    if (next == '\\') end++;
                    else if (next == '"') quoted = !quoted;
                    else if (!quoted && next == '{') depth++;
                    else if (!quoted && next == '}' && --depth == 0) break;
                    else if (!quoted && next == '\'') end = Math.max(end, characterEnd(raw, end) - 1);
                }
                if (end >= raw.length()) throw error(token, "Unterminated ${ in a string");
                template.add("parts", new SourceNode("TemplateExpression").add("expression",
                        embedded(raw.substring(i + 2, end), token, raw, i + 2)));
                i = end;
            } else if (c == '$' && i + 1 < raw.length() && isNameStart(raw.charAt(i + 1))) {
                if (text.length() > 0) template.add("parts", new SourceNode("TemplateText").with("value", text.toString()));
                text.setLength(0);
                int end = i + 1;
                while (end < raw.length() && isNamePart(raw.charAt(end))) end++;
                template.add("parts", new SourceNode("TemplateExpression").add("expression",
                        embedded(raw.substring(i + 1, end), token, raw, i + 1)));
                i = end - 1;
            } else {
                text.append(c);
            }
        }
        if (text.length() > 0) template.add("parts", new SourceNode("TemplateText").with("value", text.toString()));
        return template;
    }

    /** An expression inside a template, read with the same names as the text around it. */
    private SourceNode embedded(String source, Token template, String raw, int offset) {
        int firstLine = template.lead == 0 ? template.line + 1 : template.line, lineStart = 0;
        for (int i = 0; i < offset; i++) {
            if (raw.charAt(i) != '\n') continue;
            firstLine++;
            lineStart = i + 1;
        }
        int line = firstLine, margin = template.margin;
        int column = (lineStart == 0 && template.lead > 0 ? template.column + template.lead : margin + 1) + offset - lineStart;
        // from the second line of an expression on, only the indentation is missing
        java.util.function.IntBinaryOperator columnOf = (row, at) -> row == 1 ? column + at - 1 : margin + at;
        List<Token> inner = new ArrayList<>();
        List<Token> found;
        try {
            found = tokenize(source);
        } catch (RuntimeError error) {
            // its position is counted from the start of the expression
            Matcher position = POSITION.matcher(error.getMessage());
            if (!position.matches()) throw error;
            int row = Integer.parseInt(position.group(1)), at = Integer.parseInt(position.group(2));
            throw error(line + row - 1, columnOf.applyAsInt(row, at), position.group(3));
        }
        for (Token t : found) {
            inner.add(new Token(t.kind, t.text, line + t.line - 1, columnOf.applyAsInt(t.line, t.column), false, t.spaceBefore,
                    t.lead, t.margin + margin));
        }
        List<Token> outer = tokens;
        int start = position, depth = parentheses;
        tokens = inner;
        position = 0;
        parentheses = 1;
        try {
            SourceNode result = expression();
            if (peek().kind != Kind.END) throw error(peek(), "Unexpected text inside ${}");
            return result;
        } finally {
            tokens = outer;
            position = start;
            parentheses = depth;
        }
    }

    // ---- tokens ----

    private void enter() {
        if (++nesting > MAX_NESTING) throw error(peek(), "Code is nested too deeply");
    }

    private Token peek() {
        return tokens.get(position);
    }

    private Token next(int ahead) {
        return tokens.get(Math.min(position + ahead, tokens.size() - 1));
    }

    private Token advance() {
        Token token = tokens.get(position);
        if (token.kind != Kind.END) position++;
        return token;
    }

    private boolean accept(String symbol) {
        Token token = peek();
        if (token.kind != Kind.SYMBOL || !token.text.equals(symbol)) return false;
        advance();
        return true;
    }

    private void expect(String symbol) {
        if (!accept(symbol)) throw error(peek(), "Expected '" + symbol + "'");
    }

    private void expectWord(String word) {
        if (peek().kind != Kind.NAME || !peek().text.equals(word)) throw error(peek(), "Expected '" + word + "'");
        advance();
    }

    private Token name() {
        Token token = advance();
        if (token.kind != Kind.NAME || KEYWORDS.contains(token.text)) throw error(token, "Expected a name");
        return token;
    }

    private RuntimeError error(Token token, String message) {
        return new RuntimeError("Line " + token.line + ", column " + token.column + ": " + message);
    }

    private static RuntimeError error(int line, int column, String message) {
        return new RuntimeError("Line " + line + ", column " + column + ": " + message);
    }
}
