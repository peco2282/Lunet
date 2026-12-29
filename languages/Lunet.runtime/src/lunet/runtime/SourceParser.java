package lunet.runtime;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * テキストの .ln ファイルを、インタプリタが実行できる Node に変換します（構文は docs/TEXT_SYNTAX.md）。
 * 名前はここで解決して実参照にし、読み込みの最後に SourceTypeChecker で型を検査します。
 */
public final class SourceParser {
    private static final int MAX_SOURCE = 1_000_000;
    private static final int MAX_NESTING = 100;
    private static final List<String> KEYWORDS = List.of("val", "var", "fn", "if", "else", "while", "break",
            "continue", "return", "print", "true", "false", "concat", "Int", "String", "Bool");
    private static final List<String> SYMBOLS = List.of("==", "!=", "<=", ">=", "&&", "||", "+=", "-=", "*=", "/=",
            "%=", "(", ")", "{", "}", ",", ":", ";", "=", "<", ">", "+", "-", "*", "/", "%", "!");

    private enum Kind { NAME, INT, STRING, SYMBOL, END }

    private record Token(Kind kind, String text, int line, int column, boolean newlineBefore) {}

    private record PendingCall(SourceNode call, Token name) {}

    private final List<Token> tokens;
    private int position;
    private int parentheses;
    private int nesting;
    private int loops;
    private boolean inFunction;
    private final Deque<Map<String, SourceNode>> scopes = new ArrayDeque<>();
    private final Map<String, SourceNode> functions = new HashMap<>();
    private final List<PendingCall> calls = new ArrayList<>();

    private SourceParser(String source) {
        tokens = tokenize(source);
    }

    public static Node load(Path path) {
        try {
            if (Files.size(path) > MAX_SOURCE) throw new RuntimeError("Source file is too large");
            return parse(Files.readString(path));
        } catch (CharacterCodingException error) {
            throw new RuntimeError("Source file is not UTF-8");
        } catch (IOException error) {
            throw new RuntimeError("Cannot read source file: " + error.getMessage());
        }
    }

    public static Node parse(String source) {
        if (source.length() > MAX_SOURCE) throw new RuntimeError("Source file is too large");
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        return new SourceParser(source).file();
    }

    private static List<Token> tokenize(String source) {
        List<Token> result = new ArrayList<>();
        int index = 0, line = 1, lineStart = 0;
        boolean newline = false;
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
                continue;
            }
            if (source.startsWith("//", index)) {
                while (index < source.length() && source.charAt(index) != '\n') index++;
                continue;
            }
            int column = index - lineStart + 1;
            int start = index;
            if (isNameStart(c)) {
                while (index < source.length() && isNamePart(source.charAt(index))) index++;
                result.add(new Token(Kind.NAME, source.substring(start, index), line, column, newline));
            } else if (c >= '0' && c <= '9') {
                while (index < source.length() && isNamePart(source.charAt(index))) index++;
                String number = source.substring(start, index);
                if (!number.chars().allMatch(d -> d >= '0' && d <= '9')) throw error(line, column, "Invalid number: " + number);
                result.add(new Token(Kind.INT, number, line, column, newline));
            } else if (c == '"') {
                StringBuilder text = new StringBuilder();
                index++;
                while (true) {
                    if (index >= source.length() || source.charAt(index) == '\n') throw error(line, column, "Unterminated string");
                    char next = source.charAt(index++);
                    if (next == '"') break;
                    if (next == '\\') {
                        char escape = index < source.length() ? source.charAt(index++) : '\0';
                        next = switch (escape) {
                            case 'n' -> '\n';
                            case 't' -> '\t';
                            case '"', '\\' -> escape;
                            default -> throw error(line, column, "Unknown escape in string");
                        };
                    }
                    text.append(next);
                }
                result.add(new Token(Kind.STRING, text.toString(), line, column, newline));
            } else {
                String symbol = null;
                for (String candidate : SYMBOLS) {
                    if (source.startsWith(candidate, index)) {
                        symbol = candidate;
                        break;
                    }
                }
                if (symbol == null) throw error(line, column, "Unexpected character: " + c);
                index += symbol.length();
                result.add(new Token(Kind.SYMBOL, symbol, line, column, newline));
            }
            newline = false;
        }
        result.add(new Token(Kind.END, "", line, index - lineStart + 1, true));
        return result;
    }

    private static boolean isNameStart(char c) {
        return c == '_' || Character.isLetter(c);
    }

    private static boolean isNamePart(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    private Node file() {
        SourceNode file = new SourceNode("File").with("name", "main");
        scopes.push(new HashMap<>());
        while (peek().kind != Kind.END) {
            file.add("statements", statement(true));
            endStatement();
        }
        for (PendingCall pending : calls) {
            SourceNode function = functions.get(pending.name.text);
            if (function == null) throw error(pending.name, "Unknown function: " + pending.name.text);
            pending.call.target = function;
        }
        SourceTypeChecker.check(file);
        return file;
    }

    private SourceNode statement(boolean topLevel) {
        Token token = peek();
        if (token.kind != Kind.NAME) throw error(token, "Expected a statement");
        return switch (token.text) {
            case "val" -> variable("VariableDeclaration");
            case "var" -> variable("MutableVariableDeclaration");
            case "fn" -> {
                if (!topLevel) throw error(token, "Functions can only be declared at the top level");
                yield function();
            }
            case "if" -> ifStatement();
            case "while" -> whileStatement();
            case "break", "continue" -> {
                advance();
                if (loops == 0) throw error(token, token.text + " is only allowed inside a loop");
                yield new SourceNode(token.text.equals("break") ? "BreakStatement" : "ContinueStatement").at(token);
            }
            case "return" -> {
                advance();
                if (!inFunction) throw error(token, "return is only allowed inside a function");
                yield new SourceNode("ReturnStatement").at(token).add("value", expression());
            }
            case "print" -> {
                advance();
                expect("(");
                parentheses++;
                SourceNode value = expression();
                parentheses--;
                expect(")");
                yield new SourceNode("PrintStatement").at(token).add("value", value);
            }
            default -> assignment();
        };
    }

    private void endStatement() {
        if (accept(";")) return;
        Token next = peek();
        if (next.kind == Kind.END || next.text.equals("}") || next.newlineBefore) return;
        throw error(next, "Expected a new line or ';' before '" + next.text + "'");
    }

    private SourceNode variable(String kind) {
        advance();
        Token name = name();
        SourceNode declaration = new SourceNode(kind).at(name).with("name", name.text);
        if (accept(":")) declaration.add("typeAnnotation", type());
        expect("=");
        // The initial value is parsed first, so a declaration cannot refer to itself.
        declaration.add("value", expression());
        declare(name, declaration);
        return declaration;
    }

    private void declare(Token name, SourceNode declaration) {
        if (scopes.peek().put(name.text, declaration) != null) {
            throw error(name, "Duplicate variable name: " + name.text);
        }
    }

    private SourceNode assignment() {
        Token name = name();
        Token operator = peek();
        if (!List.of("=", "+=", "-=", "*=", "/=", "%=").contains(operator.text) || operator.kind != Kind.SYMBOL) {
            throw error(name, "Expected a statement (a value on its own is not one; use print or val)");
        }
        advance();
        SourceNode declaration = lookup(name);
        if (!declaration.kind.equals("MutableVariableDeclaration")) {
            throw error(name, "Cannot assign to '" + name.text + "'; declare it with var");
        }
        SourceNode target = new SourceNode("VariableReference");
        target.target = declaration;
        SourceNode statement = new SourceNode("AssignmentStatement").at(name).add("target", target);
        if (!operator.text.equals("=")) statement.with("operator", operator.text);
        return statement.add("value", expression());
    }

    private SourceNode function() {
        advance();
        Token name = name();
        SourceNode function = new SourceNode("FunctionDeclaration").at(name).with("name", name.text);
        if (functions.put(name.text, function) != null) throw error(name, "Duplicate function name: " + name.text);
        expect("(");
        parentheses++;
        scopes.push(new HashMap<>());
        if (!peek().text.equals(")")) {
            do {
                Token parameterName = name();
                expect(":");
                SourceNode parameter = new SourceNode("Parameter").with("name", parameterName.text)
                        .add("typeAnnotation", type());
                declare(parameterName, parameter);
                function.add("params", parameter);
            } while (accept(","));
        }
        parentheses--;
        expect(")");
        expect(":");
        function.add("returnType", type());
        boolean outerFunction = inFunction;
        int outerLoops = loops;
        inFunction = true;
        loops = 0;
        if (accept("=")) function.add("expressionBody", expression());
        else function.add("body", block());
        inFunction = outerFunction;
        loops = outerLoops;
        scopes.pop();
        return function;
    }

    private SourceNode ifStatement() {
        enter();
        Token keyword = advance();
        SourceNode statement = new SourceNode("IfStatement").at(keyword).add("condition", expression()).add("body", block());
        if (peek().text.equals("else") && peek().kind == Kind.NAME) {
            advance();
            // `else if` is an else block holding one if.
            statement.add("elseBody", peek().text.equals("if")
                    ? new SourceNode("Block").at(peek()).add("statements", ifStatement())
                    : block());
        }
        nesting--;
        return statement;
    }

    private SourceNode whileStatement() {
        Token keyword = advance();
        SourceNode statement = new SourceNode("WhileStatement").at(keyword).add("condition", expression());
        loops++;
        statement.add("body", block());
        loops--;
        return statement;
    }

    private SourceNode block() {
        enter();
        Token brace = peek();
        expect("{");
        SourceNode block = new SourceNode("Block").at(brace);
        scopes.push(new HashMap<>());
        while (!accept("}")) {
            if (peek().kind == Kind.END) throw error(peek(), "Missing '}'");
            block.add("statements", statement(false));
            endStatement();
        }
        scopes.pop();
        nesting--;
        return block;
    }

    private SourceNode type() {
        Token token = advance();
        return switch (token.text) {
            case "Int", "String", "Bool" -> new SourceNode(token.text + "Type");
            default -> throw error(token, "Expected a type (Int, String or Bool)");
        };
    }

    private SourceNode expression() {
        return binary(1);
    }

    /** Operators of one level group from the left; higher ranks bind tighter, as in the MPS editor. */
    private SourceNode binary(int minimum) {
        SourceNode left = unary();
        while (true) {
            Token token = peek();
            // Outside parentheses a new line ends the expression.
            if (token.newlineBefore && parentheses == 0) return left;
            int rank = token.kind == Kind.STRING ? 0 : rank(token.text);
            if (rank < minimum) return left;
            advance();
            SourceNode right = binary(rank + 1);
            String kind = switch (token.text) {
                case "||", "&&" -> "LogicalBinaryExpression";
                case "==", "!=", "<", "<=", ">", ">=" -> "ComparisonExpression";
                case "%" -> "RemainderExpression";
                case "concat" -> "StringConcatenation";
                default -> "BinaryExpression";
            };
            SourceNode node = new SourceNode(kind).at(token).add("left", left).add("right", right);
            if (!kind.equals("RemainderExpression") && !kind.equals("StringConcatenation")) {
                node.with("operator", token.text);
            }
            left = node;
        }
    }

    private static int rank(String operator) {
        return switch (operator) {
            case "||" -> 1;
            case "&&" -> 2;
            case "==", "!=" -> 3;
            case "<", "<=", ">", ">=" -> 4;
            case "+", "-", "concat" -> 7;
            case "*", "/", "%" -> 8;
            default -> 0;
        };
    }

    private SourceNode unary() {
        enter();
        SourceNode result;
        Token token = peek();
        if (accept("-")) result = new SourceNode("NegateExpression").at(token).add("operand", unary());
        else if (accept("!")) result = new SourceNode("LogicalNotExpression").at(token).add("operand", unary());
        else result = primary();
        nesting--;
        return result;
    }

    private SourceNode primary() {
        Token token = advance();
        if (token.kind == Kind.INT) {
            try {
                Integer.parseInt(token.text);
            } catch (NumberFormatException error) {
                throw error(token, "Int literal is out of range: " + token.text);
            }
            return new SourceNode("IntLiteral").at(token).with("value", token.text);
        }
        if (token.kind == Kind.STRING) return new SourceNode("StringLiteral").at(token).with("value", token.text);
        if (token.kind == Kind.SYMBOL && token.text.equals("(")) {
            parentheses++;
            SourceNode inner = expression();
            parentheses--;
            expect(")");
            return inner;
        }
        if (token.text.equals("true") || token.text.equals("false")) {
            return new SourceNode("BoolLiteral").at(token).with("value", token.text);
        }
        if (token.kind != Kind.NAME || KEYWORDS.contains(token.text)) throw error(token, "Expected a value");
        Token next = peek();
        if (next.text.equals("(") && next.kind == Kind.SYMBOL && (!next.newlineBefore || parentheses > 0)) {
            advance();
            SourceNode call = new SourceNode("FunctionCall").at(token);
            calls.add(new PendingCall(call, token));
            parentheses++;
            if (!peek().text.equals(")") || peek().kind != Kind.SYMBOL) {
                do call.add("arguments", expression());
                while (accept(","));
            }
            parentheses--;
            expect(")");
            return call;
        }
        SourceNode reference = new SourceNode("VariableReference").at(token);
        reference.target = lookup(token);
        return reference;
    }

    private SourceNode lookup(Token name) {
        for (Map<String, SourceNode> scope : scopes) {
            SourceNode declaration = scope.get(name.text);
            if (declaration != null) return declaration;
        }
        throw error(name, "Unknown variable: " + name.text);
    }

    private void enter() {
        if (++nesting > MAX_NESTING) throw error(peek(), "Code is nested too deeply");
    }

    private Token peek() {
        return tokens.get(position);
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

    private Token name() {
        Token token = advance();
        if (token.kind != Kind.NAME || KEYWORDS.contains(token.text)) throw error(token, "Expected a name");
        return token;
    }

    private static RuntimeError error(Token token, String message) {
        return error(token.line, token.column, message);
    }

    private static RuntimeError error(int line, int column, String message) {
        return new RuntimeError("Line " + line + ", column " + column + ": " + message);
    }

    static final class SourceNode implements Node {
        /** Where the node was written, for errors found after parsing. */
        int line;
        int column;
        private final String kind;
        private final Map<String, String> properties = new HashMap<>();
        private final Map<String, List<Node>> children = new LinkedHashMap<>();
        private Node target;

        private SourceNode(String kind) {
            this.kind = kind;
        }

        private SourceNode at(Token token) {
            line = token.line;
            column = token.column;
            return this;
        }

        private SourceNode with(String name, String value) {
            properties.put(name, value);
            return this;
        }

        private SourceNode add(String role, SourceNode child) {
            children.computeIfAbsent(role, key -> new ArrayList<>()).add(child);
            return this;
        }

        public String kind() { return kind; }
        public String property(String name) { return properties.get(name); }
        public List<Node> children(String role) { return List.copyOf(children.getOrDefault(role, List.of())); }
        public Node target() { return target; }
    }
}
