package lunet.runtime;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import lunet.runtime.SourceParser.SourceNode;

/**
 * .ln ソースの実行前の型検査。名前は SourceParser が解決済みです。
 * MPS の型規則とは別の実装で、テキスト構文が持つ範囲だけを扱います。
 */
final class SourceTypeChecker {
    /** The interpreter rejects a deeper tree anyway; stopping here also protects this recursion. */
    private static final int MAX_DEPTH = 128;

    private final Map<Node, String> variables = new IdentityHashMap<>();
    private String returnType;
    private int depth;

    private SourceTypeChecker() {}

    static void check(Node file) {
        SourceTypeChecker checker = new SourceTypeChecker();
        for (Node statement : file.children("statements")) checker.statement(statement);
    }

    private void statement(Node node) {
        enter(node);
        switch (node.kind()) {
            case "VariableDeclaration", "MutableVariableDeclaration" -> {
                Node annotation = node.child("typeAnnotation");
                Node value = node.child("value");
                String actual = type(value);
                if (annotation != null) require(value, name(annotation), actual, "Value of '" + node.property("name") + "'");
                variables.put(node, actual);
            }
            case "AssignmentStatement" -> {
                Node declaration = node.child("target").target();
                String expected = variables.get(declaration);
                Node value = node.child("value");
                String operator = node.property("operator");
                if (operator == null) {
                    require(value, expected, type(value), "Value of '" + declaration.property("name") + "'");
                } else {
                    require(node, "Int", expected, "Left side of " + operator);
                    require(value, "Int", type(value), "Right side of " + operator);
                }
            }
            case "PrintStatement" -> type(node.child("value"));
            case "ReturnStatement" -> {
                Node value = node.child("value");
                require(value, returnType, type(value), "Return value");
            }
            case "IfStatement" -> {
                condition(node.child("condition"), "if");
                block(node.child("body"));
                if (node.child("elseBody") != null) block(node.child("elseBody"));
            }
            case "WhileStatement" -> {
                condition(node.child("condition"), "while");
                block(node.child("body"));
            }
            case "FunctionDeclaration" -> function(node);
            case "BreakStatement", "ContinueStatement" -> { }
            default -> throw error(node, "Unsupported statement: " + node.kind());
        }
        depth--;
    }

    private void block(Node block) {
        enter(block);
        for (Node statement : block.children("statements")) statement(statement);
        depth--;
    }

    private void condition(Node condition, String keyword) {
        require(condition, "Bool", type(condition), "Condition of " + keyword);
    }

    private void function(Node node) {
        for (Node parameter : node.children("params")) {
            variables.put(parameter, name(parameter.child("typeAnnotation")));
        }
        returnType = name(node.child("returnType"));
        Node expression = node.child("expressionBody");
        if (expression != null) {
            require(expression, returnType, type(expression), "Body of '" + node.property("name") + "'");
        } else {
            block(node.child("body"));
            if (!returns(node.child("body"))) {
                throw error(node, "Function '" + node.property("name") + "' may finish without return");
            }
        }
        returnType = null;
    }

    /** Whether control can never fall past this statement or block. */
    private static boolean returns(Node node) {
        return switch (node.kind()) {
            case "ReturnStatement" -> true;
            case "Block" -> node.children("statements").stream().anyMatch(SourceTypeChecker::returns);
            case "IfStatement" -> node.child("elseBody") != null
                    && returns(node.child("body")) && returns(node.child("elseBody"));
            case "WhileStatement" -> "true".equals(node.child("condition").property("value"))
                    && "BoolLiteral".equals(node.child("condition").kind()) && !breaks(node.child("body"));
            default -> false;
        };
    }

    /** Whether a break leaves the loop whose body this is; a nested loop keeps its own breaks. */
    private static boolean breaks(Node node) {
        if ("BreakStatement".equals(node.kind())) return true;
        if ("Block".equals(node.kind())) return node.children("statements").stream().anyMatch(SourceTypeChecker::breaks);
        if (!"IfStatement".equals(node.kind())) return false;
        Node elseBody = node.child("elseBody");
        return breaks(node.child("body")) || (elseBody != null && breaks(elseBody));
    }

    private String type(Node node) {
        enter(node);
        String result = switch (node.kind()) {
            case "IntLiteral" -> "Int";
            case "StringLiteral" -> "String";
            case "BoolLiteral" -> "Bool";
            case "VariableReference" -> variables.get(node.target());
            case "NegateExpression" -> operand(node, "Int", "-");
            case "LogicalNotExpression" -> operand(node, "Bool", "!");
            case "BinaryExpression" -> operands(node, node.property("operator"), "Int", "Int");
            case "RemainderExpression" -> operands(node, "%", "Int", "Int");
            case "StringConcatenation" -> operands(node, "concat", "String", "String");
            case "LogicalBinaryExpression" -> operands(node, node.property("operator"), "Bool", "Bool");
            case "ComparisonExpression" -> comparison(node);
            case "FunctionCall" -> call(node);
            default -> throw error(node, "Unsupported expression: " + node.kind());
        };
        depth--;
        return result;
    }

    private String operand(Node node, String expected, String operator) {
        Node operand = node.child("operand");
        require(operand, expected, type(operand), "Operand of " + operator);
        return expected;
    }

    private String operands(Node node, String operator, String expected, String result) {
        Node left = node.child("left"), right = node.child("right");
        String leftType = type(left), rightType = type(right);
        if (operator.equals("+") && (leftType.equals("String") || rightType.equals("String"))) {
            throw error(node, "Strings are joined with concat, not +");
        }
        require(left, expected, leftType, "Left side of " + operator);
        require(right, expected, rightType, "Right side of " + operator);
        return result;
    }

    private String comparison(Node node) {
        String operator = node.property("operator");
        if (!operator.equals("==") && !operator.equals("!=")) return operands(node, operator, "Int", "Bool");
        String left = type(node.child("left")), right = type(node.child("right"));
        if (!left.equals(right)) throw error(node, "Cannot compare " + left + " with " + right);
        return "Bool";
    }

    private String call(Node node) {
        Node function = node.target();
        List<Node> parameters = function.children("params"), arguments = node.children("arguments");
        String name = function.property("name");
        if (parameters.size() != arguments.size()) {
            throw error(node, "Wrong argument count for '" + name + "': expected " + parameters.size()
                    + ", got " + arguments.size());
        }
        for (int i = 0; i < arguments.size(); i++) {
            require(arguments.get(i), name(parameters.get(i).child("typeAnnotation")), type(arguments.get(i)),
                    "Argument " + (i + 1) + " of '" + name + "'");
        }
        return name(function.child("returnType"));
    }

    private static String name(Node type) {
        return type.kind().substring(0, type.kind().length() - "Type".length());
    }

    private static void require(Node node, String expected, String actual, String subject) {
        if (!expected.equals(actual)) throw error(node, subject + " must be " + expected + ", not " + actual);
    }

    private void enter(Node node) {
        if (++depth > MAX_DEPTH) throw error(node, "Code is nested too deeply");
    }

    private static RuntimeError error(Node node, String message) {
        SourceNode source = (SourceNode) node;
        return new RuntimeError("Line " + source.line + ", column " + source.column + ": " + message);
    }
}
