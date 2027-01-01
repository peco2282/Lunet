import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lunet.runtime.Interpreter;
import lunet.runtime.Node;
import lunet.runtime.SavedModel;
import lunet.runtime.SourceParser;
import lunet.runtime.Value;

/**
 * 保存済み Sandbox をテキスト構文に書き出し、読み直して実行し、結果が同じことを確かめます。
 * .ln の構文が、Sandbox で使うすべての文法を表せることの検査です。
 */
public final class SandboxRoundTripTest {
    public static void main(String[] args) throws IOException {
        Node main = SavedModel.load(Path.of(args[0]), "main");
        Map<Node, String> files = new IdentityHashMap<>();
        List<Node> pending = new ArrayList<>(List.of(main));
        files.put(main, "main");
        while (!pending.isEmpty()) {
            Node file = pending.remove(0);
            for (Node statement : file.children("statements")) {
                if (statement.kind().equals("ImportDeclaration") && !files.containsKey(statement.target())) {
                    files.put(statement.target(), statement.target().property("name"));
                    pending.add(statement.target());
                }
            }
        }
        Path directory = Files.createTempDirectory("lunet-ln-");
        try {
            for (var file : files.entrySet()) {
                Files.writeString(directory.resolve(file.getValue() + ".ln"), file(file.getKey()));
            }
            List<String> expectedOutput = new ArrayList<>(), actualOutput = new ArrayList<>();
            Map<String, Value> expected = new Interpreter(expectedOutput::add).executeFile(main);
            Map<String, Value> actual = new Interpreter(actualOutput::add)
                    .executeFile(SourceParser.load(directory.resolve("main.ln")));
            Map<String, String> before = display(expected), after = display(actual);
            for (var entry : before.entrySet()) {
                if (!entry.getValue().equals(after.get(entry.getKey()))) {
                    throw new AssertionError(entry.getKey() + ": model " + entry.getValue() + ", text " + after.get(entry.getKey()));
                }
            }
            if (before.size() != after.size()) throw new AssertionError("variable count " + before.size() + " " + after.size());
            if (!expectedOutput.equals(actualOutput)) throw new AssertionError("printed output differs");
            System.out.println("PASS SandboxRoundTrip " + before.size() + " variables");
        } finally {
            if (System.getProperty("lunet.keep") == null) {
                for (var name : files.values()) Files.deleteIfExists(directory.resolve(name + ".ln"));
                Files.delete(directory);
            } else System.out.println("kept " + directory);
        }
    }

    private static Map<String, String> display(Map<String, Value> values) {
        Map<String, String> result = new LinkedHashMap<>();
        values.forEach((name, value) -> result.put(name, Value.display(value)));
        return result;
    }

    private static String file(Node file) {
        return file.children("statements").stream().map(SandboxRoundTripTest::statement)
                .collect(Collectors.joining("\n", "", "\n"));
    }

    private static String list(List<Node> nodes) {
        return nodes.stream().map(SandboxRoundTripTest::expression).collect(Collectors.joining(", "));
    }

    private static String name(Node node) {
        return node.property("name");
    }

    private static String block(Node block) {
        return "{\n" + block.children("statements").stream().map(SandboxRoundTripTest::statement)
                .collect(Collectors.joining("\n")) + "\n}";
    }

    private static String annotation(Node node) {
        Node written = node.child("typeAnnotation");
        // the model may leave out both sides of a Result; the text may not
        if (written != null && written.kind().equals("ResultType") && written.children("typeArguments").isEmpty()) return "";
        return written == null ? "" : ": " + type(node.child("typeAnnotation"));
    }

    private static String statement(Node node) {
        return switch (node.kind()) {
            case "VariableDeclaration" -> "val " + name(node) + annotation(node) + " = " + expression(node.child("value"));
            case "MutableVariableDeclaration" -> "var " + name(node) + annotation(node) + " = " + expression(node.child("value"));
            case "AssignmentStatement" -> name(node.child("target").target()) + " "
                    + (node.property("operator") == null ? "=" : node.property("operator")) + " " + expression(node.child("value"));
            case "NullCoalescingAssignment" -> name(node.child("target").target()) + " ??= " + expression(node.child("value"));
            case "FieldAssignment", "NullCoalescingFieldAssignment" -> receiver(node.child("receiver")) + "." + name(node.target())
                    + (node.kind().equals("FieldAssignment") ? " = " : " ??= ") + expression(node.child("value"));
            case "PrintStatement" -> "print(" + expression(node.child("value")) + ")";
            case "AssertStatement" -> "assert(" + expression(node.child("condition")) + ")";
            case "ReturnStatement" -> "return " + expression(node.child("value"));
            case "YieldStatement" -> "yield " + expression(node.child("value"));
            case "CancelStatement" -> "cancel " + expression(node.child("operand"));
            case "DeferStatement" -> "defer " + block(node.child("body"));
            case "Block" -> block(node);
            case "BreakStatement" -> "break";
            case "ContinueStatement" -> "continue";
            case "IfStatement" -> "if " + expression(node.child("condition")) + " " + block(node.child("body"))
                    + (node.child("elseBody") == null ? "" : " else " + block(node.child("elseBody")));
            case "WhenStatement" -> "when {\n" + node.children("branches").stream()
                    .map(b -> expression(b.child("condition")) + " -> " + block(b.child("body")))
                    .collect(Collectors.joining("\n")) + "\nelse -> " + block(node.child("elseBody")) + "\n}";
            case "WhileStatement" -> "while " + expression(node.child("condition")) + " " + block(node.child("body"));
            case "DoWhileStatement" -> "do " + block(node.child("body")) + " while " + expression(node.child("condition"));
            case "ForStatement" -> "for " + name(node.child("variable")) + annotation(node.child("variable")) + " in "
                    + expression(node.child(node.child("iterable") != null ? "iterable" : "in")) + " " + block(node.child("body"));
            case "ImportDeclaration" -> "import \"" + name(node.target()) + ".ln\"";
            case "FunctionDeclaration" -> "fn " + function(node);
            case "NativeFunctionDeclaration" -> "native fn " + name(node) + "(" + parameters(node.children("params")) + "): "
                    + type(node.child("returnType")) + " = " + quote(node.property("symbol"));
            case "RecordDeclaration" -> "record " + name(node) + typeParameters(node) + "("
                    + fields(node) + ")" + interfaces(node) + methods(node);
            case "ClassDeclaration", "AbstractClassDeclaration" -> (node.kind().startsWith("Abstract") ? "abstract " : "")
                    + "class " + name(node) + typeParameters(node) + "(" + fields(node) + ")"
                    + (node.child("superType") == null ? "" : " extends " + type(node.child("superType")))
                    + interfaces(node) + methods(node);
            case "InterfaceDeclaration", "FunctionalInterfaceDeclaration" ->
                    (node.kind().startsWith("Functional") ? "fun " : "") + "interface " + name(node) + typeParameters(node)
                    + methods(node);
            case "EnumDeclaration" -> "enum " + name(node) + typeParameters(node) + " { " + node.children("entries").stream()
                    .map(e -> name(e) + (e.children("fields").isEmpty() ? "" : "(" + parameters(e.children("fields")) + ")"))
                    .collect(Collectors.joining(", ")) + " }";
            default -> throw new AssertionError("statement " + node.kind());
        };
    }

    private static String fields(Node owner) {
        return owner.children("fields").stream()
                .map(f -> (f.kind().equals("MutableField") ? "var " : "") + name(f) + annotation(f))
                .collect(Collectors.joining(", "));
    }

    private static String interfaces(Node owner) {
        return owner.children("interfaces").isEmpty() ? "" : " implements "
                + owner.children("interfaces").stream().map(SandboxRoundTripTest::type).collect(Collectors.joining(", "));
    }

    private static String methods(Node owner) {
        return " {\n" + owner.children("methods").stream().map(method -> {
            String prefix = (method.target() != null ? "override " : "")
                    + (method.kind().startsWith("Abstract") ? "abstract " : "");
            return prefix + "fn " + function(method);
        }).collect(Collectors.joining("\n")) + "\n}";
    }

    private static String typeParameters(Node node) {
        if (node.children("typeParameters").isEmpty()) return "";
        return "<" + node.children("typeParameters").stream().map(p -> (p.kind().startsWith("Out") ? "out "
                : p.kind().startsWith("In") ? "in " : "") + name(p)
                + (p.child("upperBound") == null ? "" : ": " + type(p.child("upperBound"))))
                .collect(Collectors.joining(", ")) + ">";
    }

    private static String parameters(List<Node> parameters) {
        return parameters.stream().map(p -> name(p) + annotation(p)
                + (p.child("defaultValue") == null ? "" : " = " + expression(p.child("defaultValue"))))
                .collect(Collectors.joining(", "));
    }

    private static String body(Node function) {
        if (function.child("expressionBody") != null) return " => " + expression(function.child("expressionBody"));
        return function.child("body") == null ? "" : " " + block(function.child("body"));
    }

    private static String function(Node node) {
        return name(node) + typeParameters(node) + "(" + parameters(node.children("params")) + "): "
                + type(node.child("returnType")) + body(node);
    }

    private static String lambda(Node implementation) {
        return "(" + parameters(implementation.children("params")) + ")"
                + (implementation.child("returnType") == null ? "" : ": " + type(implementation.child("returnType")))
                + body(implementation);
    }

    private static String typeArguments(Node node) {
        List<Node> arguments = node.children("typeArguments");
        return arguments.isEmpty() ? "" : "<" + arguments.stream().map(SandboxRoundTripTest::type)
                .collect(Collectors.joining(", ")) + ">";
    }

    private static String type(Node type) {
        return switch (type.kind()) {
            case "ArrayType" -> "Array<" + type(type.child("elementType")) + ">";
            case "NullableType" -> {
                Node base = type.child("baseType");
                yield base.kind().equals("FunctionType") ? "(" + type(base) + ")?" : type(base) + "?";
            }
            case "FunctionType" -> "(" + type.children("parameterTypes").stream().map(SandboxRoundTripTest::type)
                    .collect(Collectors.joining(", ")) + ") -> " + type(type.child("returnType"));
            case "IntersectionType" -> type(type.child("left")) + " & " + type(type.child("right"));
            case "ResultType" -> "Result" + typeArguments(type);
            case "TypeParameterType" -> name(type.target());
            case "RecordType", "ClassType", "InterfaceType", "EnumType" -> name(type.target()) + typeArguments(type);
            default -> type.kind().substring(0, type.kind().length() - "Type".length());
        };
    }

    private static String quote(String value) {
        return "\"" + escape(value) + "\"";
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\t", "\\t")
                .replace("\r", "\\r");
    }

    private static String receiver(Node node) {
        if (node.kind().equals("VariableReference")) return name(node.target());
        if (node.kind().equals("ThisExpression")) return "this";
        return "(" + expression(node) + ")";
    }

    private static String infix(Node node, String operator) {
        return "(" + expression(node.child("left")) + " " + operator + " " + expression(node.child("right")) + ")";
    }

    private static String member(Node node, String role, String name, String... arguments) {
        return receiver(node.child(role)) + "." + name + "(" + String.join(", ", arguments) + ")";
    }

    private static String expression(Node node) {
        return switch (node.kind()) {
            case "IntLiteral" -> node.property("value");
            case "BoolLiteral" -> node.property("value");
            case "StringLiteral" -> quote(node.property("value"));
            case "StringTemplate" -> "$\"" + node.children("parts").stream().map(p -> p.kind().equals("TemplateText")
                    ? escape(p.property("value") == null ? "" : p.property("value")).replace("$", "\\$")
                    : "${" + expression(p.child("expression")) + "}").collect(Collectors.joining()) + "\"";
            case "VariableReference" -> name(node.target());
            case "ThisExpression" -> "this";
            case "BinaryExpression", "ComparisonExpression", "LogicalBinaryExpression" -> infix(node, node.property("operator"));
            case "RemainderExpression" -> infix(node, "%");
            case "StringConcatenation" -> infix(node, "+");
            case "ElvisExpression" -> infix(node, "?:");
            case "InExpression" -> infix(node, "in");
            case "RangeExpression" -> "(" + expression(node.child("start")) + " ..< " + expression(node.child("end")) + ")";
            case "NullCheckExpression" -> "(" + expression(node.child("operand")) + " " + node.property("operator") + " null)";
            case "NegateExpression" -> "(-" + expression(node.child("operand")) + ")";
            case "LogicalNotExpression" -> "(!" + expression(node.child("operand")) + ")";
            case "ConditionalExpression" -> "(" + expression(node.child("condition")) + " ? "
                    + expression(node.child("trueValue")) + " : " + expression(node.child("falseValue")) + ")";
            case "IfExpression" -> "(if " + expression(node.child("condition")) + " then "
                    + expression(node.child("trueValue")) + " else " + expression(node.child("falseValue")) + ")";
            case "NullLiteral" -> "(null as " + type(node.child("type")) + ")";
            case "TypeTestExpression" -> "(" + expression(node.child("operand")) + " is " + type(node.child("type")) + ")";
            case "CheckedCastExpression" -> "(" + expression(node.child("operand")) + " as " + type(node.child("type")) + ")";
            case "ArrayLiteral" -> "[" + list(node.children("elements")) + "]";
            case "ArrayAccess" -> receiver(node.child(node.child("array") != null ? "array" : "operand")) + "["
                    + expression(node.child("index")) + "]";
            case "ArrayLength", "ArraySize" -> receiver(node.child("array")) + ".length";
            case "ArrayReduction" -> member(node, "array", node.property("operation"));
            case "ArrayReverse" -> member(node, "array", "reversed");
            case "ArrayDistinct" -> member(node, "array", "distinct");
            case "ArraySorted" -> member(node, "array", "sorted");
            case "ArrayMap", "ArrayFilter", "ArrayAny", "ArrayAll", "ArrayFind" -> member(node, "array",
                    node.kind().substring(5).toLowerCase(), expression(node.child("function")));
            case "ArrayFold" -> member(node, "array", "fold", expression(node.child("initial")), expression(node.child("function")));
            case "ArrayJoin" -> member(node, "left", "join", expression(node.child("right")));
            case "StringTrim" -> member(node, "operand", "trim");
            case "StringLowercase" -> member(node, "operand", "lowercase");
            case "StringUppercase" -> member(node, "operand", "uppercase");
            case "StringLength" -> member(node, "operand", "length");
            case "StringIsBlank" -> member(node, "operand", "isBlank");
            case "IntAbsolute" -> member(node, "operand", "abs");
            case "IntSign" -> member(node, "operand", "sign");
            case "ToStringExpression" -> member(node, "operand", "toString");
            case "StringStartsWith" -> member(node, "left", "startsWith", expression(node.child("right")));
            case "StringEndsWith" -> member(node, "left", "endsWith", expression(node.child("right")));
            case "StringContains" -> member(node, "left", "contains", expression(node.child("right")));
            case "StringRemovePrefix" -> member(node, "left", "removePrefix", expression(node.child("right")));
            case "StringRemoveSuffix" -> member(node, "left", "removeSuffix", expression(node.child("right")));
            case "StringRepeat" -> member(node, "left", "repeat", expression(node.child("right")));
            case "StringSplit" -> member(node, "left", "split", expression(node.child("right")));
            case "FunctionCall" -> name(node.target()) + "(" + list(node.children("arguments")) + ")";
            case "GenericFunctionCall" -> name(node.target()) + typeArguments(node) + "(" + list(node.children("arguments")) + ")";
            case "PipelineCall" -> "((" + list(node.children("arguments")) + ") |> " + name(node.target()) + ")";
            case "NamedArgument" -> name(node.target()) + " = " + expression(node.child("value"));
            case "RecordConstruction", "ClassConstruction" -> type(node.child("type")) + "(" + list(node.children("arguments")) + ")";
            case "RecordFieldAccess" -> receiver(node.child("receiver")) + "." + name(node.target());
            case "SafeFieldAccess" -> receiver(node.child("receiver")) + "?." + name(node.target());
            case "MethodCall", "SafeMethodCall" -> receiver(node.child("receiver")) + (node.kind().startsWith("Safe") ? "?." : ".")
                    + name(node.target()) + typeArguments(node) + "(" + list(node.children("arguments")) + ")";
            case "EnumValue" -> type(node.child("type")) + "." + name(node.target())
                    + (node.children("arguments").isEmpty() ? "" : "(" + list(node.children("arguments")) + ")");
            case "EnumMatch" -> "match " + receiver(node.child("subject")) + " as " + type(node.child("type")) + " { "
                    + node.children("cases").stream().map(c -> name(c.target())
                            + (c.children("bindings").isEmpty() ? "" : "(" + parameters(c.children("bindings")) + ")")
                            + " => " + expression(c.child("value"))).collect(Collectors.joining(", "))
                    + (node.child("elseValue") == null ? "" : ", else => " + expression(node.child("elseValue"))) + " }";
            case "ResultMatchExpression" -> "match " + receiver(node.child("value")) + " as " + type(node.child("resultType"))
                    + " { " + handler("Success", node.child("successHandler")) + ", "
                    + handler("Failure", node.child("failureHandler")) + " }";
            case "LambdaExpression" -> type(node.child("type")) + " { " + lambda(node.child("implementation")) + " }";
            case "FunctionLambdaExpression" -> node.child("type") == null ? "(" + lambda(node.child("implementation")) + ")"
                    : "function<" + type(node.child("type")) + "> { " + lambda(node.child("implementation")) + " }";
            case "FunctionValueCall" -> receiver(node.child("function")) + "(" + list(node.children("arguments")) + ")";
            case "SafeFunctionValueCall" -> receiver(node.child("function")) + "?(" + list(node.children("arguments")) + ")";
            case "FunctionReference" -> "::" + name(node.target());
            case "MethodReference", "SafeMethodReference" -> "::" + receiver(node.child("receiver"))
                    + (node.kind().startsWith("Safe") ? "?." : ".") + name(node.target()) + typeArguments(node);
            case "UnboundMethodReference" -> "::" + type(node.child("type")) + "." + name(node.target()) + typeArguments(node);
            case "SuccessExpression" -> "Success(" + expression(node.child("value")) + ")";
            case "FailureExpression" -> "Failure(" + expression(node.child("value")) + ")";
            case "ResultMap" -> member(node, "operand", "map", expression(node.child("function")));
            case "ResultMapError" -> member(node, "operand", "mapError", expression(node.child("function")));
            case "ResultFlatMap" -> member(node, "operand", "flatMap", expression(node.child("function")));
            case "ResultUnwrapOr" -> member(node, "operand", "unwrapOr", expression(node.child("value")));
            case "TryExpression" -> "(" + receiver(node.child("operand")) + "?)";
            case "RecordUpdateExpression" -> "(" + receiver(node.child("receiver")) + " with { " + node.children("updates").stream()
                    .map(u -> name(u.target()) + " = " + expression(u.child("value"))).collect(Collectors.joining(", ")) + " })";
            case "AsyncExpression" -> "(async " + expression(node.child("operand")) + ")";
            case "AwaitExpression" -> "(await " + receiver(node.child("operand")) + " as " + type(node.child("resultType")) + ")";
            case "CollectExpression" -> "collect as " + type(node.child("resultType")) + " " + block(node.child("body"));
            case "TaskScopeExpression" -> "taskScope as " + type(node.child("resultType")) + " " + block(node.child("body"));
            default -> throw new AssertionError("expression " + node.kind());
        };
    }

    private static String handler(String label, Node handler) {
        if (handler.child("expressionBody") == null) throw new AssertionError("match handler with a block");
        return label + "(" + parameters(handler.children("params")) + ") => " + expression(handler.child("expressionBody"));
    }
}
