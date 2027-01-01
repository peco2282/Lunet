import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import lunet.mps.InputAssist;
import org.jetbrains.mps.openapi.language.*;
import org.jetbrains.mps.openapi.model.SNode;

/** Types expressions left to right into stand-in SNodes and checks the tree that results. */
public final class InputAssistTest {
    private static final class Tree {
        String concept, operator, role, text;
        Tree parent, left, right;
        SNode proxy;
    }

    private static final java.util.Map<SNode, Tree> trees = new java.util.IdentityHashMap<>();

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static Tree node(String concept, String text) {
        Tree tree = new Tree();
        tree.concept = concept;
        tree.text = text;
        tree.proxy = proxy(SNode.class, (self, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(self);
            case "equals" -> self == args[0];
            case "getParent" -> tree.parent == null ? null : tree.parent.proxy;
            case "getContainmentLink" -> proxy(SContainmentLink.class, (s, m, a) -> tree.role);
            case "getConcept" -> proxy(SConcept.class, (s, m, a) -> tree.concept);
            case "getProperties" -> tree.operator == null ? List.of()
                    : List.of(proxy(SProperty.class, (s, m, a) -> "operator"));
            case "getProperty" -> tree.operator;
            default -> throw new UnsupportedOperationException(method.getName());
        });
        trees.put(tree.proxy, tree);
        return tree;
    }

    /** Mirrors the editor: wrap the chosen operand, then continue typing at the new right operand. */
    private static String type(String... input) {
        Tree root = node("IntLiteral", input[0]), caret = root;
        for (int i = 1; i < input.length; i += 2) {
            Tree left = trees.get(InputAssist.leftOperand(caret.proxy, input[i]));
            Tree created = node("BinaryExpression", null), right = node("IntLiteral", input[i + 1]);
            created.operator = input[i];
            created.parent = left.parent;
            created.role = left.role;
            if (left.parent == null) root = created;
            else if (left.role.equals("left")) left.parent.left = created;
            else left.parent.right = created;
            attach(created, left, "left");
            attach(created, right, "right");
            caret = right;
        }
        return print(root);
    }

    private static void attach(Tree parent, Tree child, String role) {
        child.parent = parent;
        child.role = role;
        if (role.equals("left")) parent.left = child;
        else parent.right = child;
    }

    private static String print(Tree tree) {
        return tree.operator == null ? tree.text
                : "(" + print(tree.left) + " " + tree.operator + " " + print(tree.right) + ")";
    }

    private static int checks;

    private static void expect(String expected, String... input) {
        String actual = type(input);
        if (!actual.equals(expected)) throw new AssertionError("expected " + expected + " but was " + actual);
        checks++;
    }

    public static void main(String[] args) {
        expect("((10 - 2) - 3)", "10", "-", "2", "-", "3");
        expect("(1 + (2 * 3))", "1", "+", "2", "*", "3");
        expect("((1 * 2) + 3)", "1", "*", "2", "+", "3");
        expect("((1 + (2 * 3)) - 4)", "1", "+", "2", "*", "3", "-", "4");
        expect("(((8 / 4) / 2) + 1)", "8", "/", "4", "/", "2", "+", "1");
        expect("((a < (b + 1)) && (c == d))", "a", "<", "b", "+", "1", "&&", "c", "==", "d");
        expect("((a && b) || (c && d))", "a", "&&", "b", "||", "c", "&&", "d");
        Tree negate = node("NegateExpression", null), five = node("IntLiteral", "5");
        five.parent = negate;
        five.role = "operand";
        for (String operator : new String[] {"+", "*", "&&"}) {
            if (InputAssist.leftOperand(five.proxy, operator) != negate.proxy) throw new AssertionError("-5 " + operator);
            checks++;
        }
        System.out.println("PASS " + checks + " typing sequences");
    }
}
