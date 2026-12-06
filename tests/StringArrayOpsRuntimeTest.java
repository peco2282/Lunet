import java.util.*;
import lunet.runtime.*;

public final class StringArrayOpsRuntimeTest {
    private static int assertions;
    private static final class N implements Node {
        final String kind;
        final Map<String, String> props = new HashMap<>();
        final Map<String, List<Node>> children = new HashMap<>();
        N(String kind) { this.kind = kind; }
        N p(String key, String value) { props.put(key, value); return this; }
        N c(String key, Node... values) { children.put(key, List.of(values)); return this; }
        public String kind() { return kind; }
        public String property(String key) { return props.get(key); }
        public List<Node> children(String key) { return children.getOrDefault(key, List.of()); }
        public Node target() { return null; }
    }
    private static N n(String kind) { return new N(kind); }
    private static N i(int v) { return n("IntLiteral").p("value", "" + v); }
    private static N s(String v) { return n("StringLiteral").p("value", v); }
    private static N var(String name, Node value) { return n("VariableDeclaration").p("name", name).c("value", value); }
    private static N op(String kind, Node left, Node right) { return n(kind).c("left", left).c("right", right); }
    private static N array(Node... values) { return n("ArrayLiteral").c("elements", values); }
    private static String run(Node value) {
        Map<String, Value> result = new Interpreter().executeFile(n("File").c("statements", var("r", value)));
        return Value.display(result.get("r"));
    }
    private static void eq(Object actual, Object expected) {
        assertions++;
        if (!Objects.equals(actual, expected)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private static void error(String message, Runnable task) {
        assertions++;
        try { task.run(); }
        catch (RuntimeError e) { if (!e.getMessage().contains(message)) throw new AssertionError(e); return; }
        throw new AssertionError("Expected: " + message);
    }
    public static void main(String[] args) {
        eq(run(op("StringRepeat", s("ab"), i(3))), "ababab");
        eq(run(op("StringRepeat", s("ab"), i(0))), "");
        error("must not be negative", () -> run(op("StringRepeat", s("ab"), i(-1))));
        error("too long", () -> run(op("StringRepeat", s("abcdefghij"), i(200000))));
        eq(run(op("StringSplit", s("a,b,,c"), s(","))), "[a, b, , c]");
        eq(run(op("StringSplit", s("abc"), s(","))), "[abc]");
        eq(run(op("StringSplit", s(""), s(","))), "[]");
        error("must not be empty", () -> run(op("StringSplit", s("abc"), s(""))));
        eq(run(op("ArrayJoin", array(s("a"), s("b"), s("c")), s("-"))), "a-b-c");
        eq(run(op("ArrayJoin", array(), s("-"))), "");
        eq(run(op("ArrayJoin", array(s("only")), s(", "))), "only");
        error("String elements", () -> run(op("ArrayJoin", array(i(1), i(2)), s("-"))));
        eq(run(op("ArrayJoin", op("StringSplit", s("x y z"), s(" ")), s("+"))), "x+y+z");
        System.out.println("PASS: " + assertions + " string and array operation assertions");
    }
}
