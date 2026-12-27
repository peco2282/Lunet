package lunet.mps;

import org.jetbrains.mps.openapi.language.SContainmentLink;
import org.jetbrains.mps.openapi.language.SProperty;
import org.jetbrains.mps.openapi.model.SNode;

/** Decides what a typed operator applies to, so that typing left to right respects precedence. */
public final class InputAssist {
    private InputAssist() {}

    /**
     * The node that becomes the left operand when {@code operator} is typed after {@code node}: the widest
     * expression ending at {@code node} whose operator binds at least as tightly. The caller holds read access.
     */
    public static SNode leftOperand(SNode node, String operator) {
        int rank = rank(operator);
        SNode current = node;
        while (true) {
            SNode parent = current.getParent();
            if (parent == null) return current;
            // A prefix minus binds tighter than any operator typed after its operand.
            if (parent.getConcept().getName().equals("NegateExpression")) {
                current = parent;
                continue;
            }
            SContainmentLink link = current.getContainmentLink();
            String role = link == null ? "" : link.getName();
            if (!role.equals("right") && !role.equals("end")) return current;
            String outer = operatorOf(parent);
            if (outer == null || rank(outer) < rank) return current;
            current = parent;
        }
    }

    private static int rank(String operator) {
        return switch (operator) {
            case "||" -> 1;
            case "&&" -> 2;
            case "==", "!=" -> 3;
            case "<", "<=", ">", ">=", "in", "is" -> 4;
            case "?:" -> 5;
            case ".." -> 6;
            case "+", "-", "concat" -> 7;
            case "*", "/", "%" -> 8;
            default -> throw new IllegalArgumentException("Unknown operator: " + operator);
        };
    }

    /** The operator a two-operand expression is written with, or null for any other node. */
    private static String operatorOf(SNode node) {
        return switch (node.getConcept().getName()) {
            case "BinaryExpression", "ComparisonExpression", "LogicalBinaryExpression" -> property(node, "operator");
            case "RemainderExpression" -> "%";
            case "StringConcatenation" -> "concat";
            case "ElvisExpression" -> "?:";
            case "InExpression" -> "in";
            case "RangeExpression" -> "..";
            default -> null;
        };
    }

    private static String property(SNode node, String name) {
        for (SProperty property : node.getProperties()) {
            if (property.getName().equals(name)) return node.getProperty(property);
        }
        return null;
    }
}
