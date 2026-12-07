import java.util.*;
import lunet.runtime.*;

public final class EnumRuntimeTest {
    private static int assertions;
    private static final class N implements Node {
        final String kind;
        final Map<String, String> props = new HashMap<>();
        final Map<String, List<Node>> children = new HashMap<>();
        Node target;
        N(String kind) { this.kind = kind; }
        N p(String key, String value) { props.put(key, value); return this; }
        N c(String key, Node... values) { children.put(key, List.of(values)); return this; }
        N t(Node value) { target = value; return this; }
        public String kind() { return kind; }
        public String property(String key) { return props.get(key); }
        public List<Node> children(String key) { return children.getOrDefault(key, List.of()); }
        public Node target() { return target; }
    }
    private static N n(String kind) { return new N(kind); }
    private static N i(int v) { return n("IntLiteral").p("value", "" + v); }
    private static N s(String v) { return n("StringLiteral").p("value", v); }
    private static N ref(Node v) { return n("VariableReference").t(v); }
    private static N var(String name, Node value) { return n("VariableDeclaration").p("name", name).c("value", value); }
    private static N entry(String name) { return n("EnumEntry").p("name", name); }
    private static N enumOf(String name, Node... entries) { return n("EnumDeclaration").p("name", name).c("entries", entries); }
    private static N type(Node declaration) { return n("EnumType").t(declaration); }
    private static N value(Node declaration, Node entry) { return n("EnumValue").t(entry).c("type", type(declaration)); }
    private static N when(Node entry, Node result) { return n("EnumCase").t(entry).c("value", result); }
    private static N match(Node subject, Node resultType, Node... cases) {
        return n("EnumMatch").c("subject", subject).c("type", resultType).c("cases", cases);
    }
    private static N cmp(String op, Node a, Node b) { return n("ComparisonExpression").p("operator", op).c("left", a).c("right", b); }
    private static Map<String, Value> run(Node... nodes) { return new Interpreter().executeFile(n("File").p("name", "main").c("statements", nodes)); }
    private static void eq(Value actual, String expected) {
        assertions++;
        if (!Value.display(actual).equals(expected)) throw new AssertionError("Expected " + expected + ", got " + Value.display(actual));
    }
    private static void error(String message, Runnable task) {
        assertions++;
        try { task.run(); }
        catch (RuntimeError e) { if (!e.getMessage().contains(message)) throw new AssertionError(e); return; }
        throw new AssertionError("Expected: " + message);
    }

    public static void main(String[] args) throws Exception {
        N red = entry("Red"), green = entry("Green"), blue = entry("Blue");
        N color = enumOf("Color", red, green, blue);
        eq(run(color, var("c", value(color, green))).get("c"), "Color.Green");
        // an exhaustive match, and one completed by else
        java.util.function.Function<Node, N> full = subject -> match(subject, n("IntType"), when(red, i(1)), when(green, i(2)), when(blue, i(3)));
        eq(run(color, var("r", full.apply(value(color, blue)))).get("r"), "3");
        eq(run(color, var("r", match(value(color, blue), n("IntType"), when(red, i(1))).c("elseValue", i(9)))).get("r"), "9");
        // only the chosen branch is evaluated
        N boom = n("BinaryExpression").p("operator", "/").c("left", i(1)).c("right", i(0));
        eq(run(color, var("r", match(value(color, red), n("IntType"), when(red, i(1)), when(green, boom)).c("elseValue", i(0)))).get("r"), "1");
        error("not exhaustive: missing Blue", () -> run(color, var("r", match(value(color, red), n("IntType"), when(red, i(1)), when(green, i(2))))));
        error("Duplicate case", () -> run(color, var("r", match(value(color, red), n("IntType"), when(red, i(1)), when(red, i(2))).c("elseValue", i(0)))));
        N other = entry("Other"); N shape = enumOf("Shape", other);
        error("does not belong", () -> run(color, shape, var("r", match(value(color, red), n("IntType"), when(other, i(1))).c("elseValue", i(0)))));
        error("does not belong", () -> run(color, shape, var("r", value(color, other))));
        error("Type mismatch", () -> run(color, var("r", match(value(color, red), n("IntType"), when(red, s("x"))).c("elseValue", i(0)))));
        N absent = var("a", n("NullLiteral").c("type", n("NullableType").c("baseType", type(color))));
        error("non-null enum", () -> run(color, absent, var("r", full.apply(ref(absent)))));
        // equality and the type system around enum values
        eq(run(color, var("r", cmp("==", value(color, red), value(color, red)))).get("r"), "true");
        eq(run(color, var("r", cmp("!=", value(color, red), value(color, green)))).get("r"), "true");
        eq(run(color, absent, var("r", cmp("==", ref(absent), value(color, red)))).get("r"), "false");
        error("same type", () -> run(color, shape, var("r", cmp("==", value(color, red), value(shape, other)))));
        error("Ordering comparisons", () -> run(color, var("r", cmp("<", value(color, red), value(color, green)))));
        eq(run(color, var("r", n("TypeTestExpression").c("operand", value(color, red)).c("type", type(color)))).get("r"), "true");
        error("Type mismatch", () -> run(color, shape, var("r", value(shape, other)).c("typeAnnotation", type(color))));
        N p = n("Parameter").p("name", "c").c("typeAnnotation", type(color));
        N code = n("FunctionDeclaration").p("name", "code").c("params", p).c("returnType", n("IntType")).c("expressionBody", full.apply(ref(p)));
        eq(run(color, code, var("r", n("FunctionCall").t(code).c("arguments", value(color, green)))).get("r"), "2");
        N identity = n("TypeParameter").p("name", "T");
        N ip = n("Parameter").p("name", "x").c("typeAnnotation", n("TypeParameterType").t(identity));
        N same = n("FunctionDeclaration").p("name", "same").c("typeParameters", identity).c("params", ip)
                .c("returnType", n("TypeParameterType").t(identity)).c("expressionBody", ref(ip));
        eq(run(color, same, var("r", n("FunctionCall").t(same).c("arguments", value(color, blue)))).get("r"), "Color.Blue");
        // declarations are checked, and imported enums are visible
        error("at least one entry", () -> run(enumOf("Empty")));
        error("duplicate declaration name", () -> run(enumOf("Twice", entry("A"), entry("A"))));
        error("duplicate type name", () -> run(color, enumOf("Color", entry("A"))));
        N lib = n("File").p("name", "lib").c("statements", color);
        eq(run(n("ImportDeclaration").t(lib), var("r", full.apply(value(color, red)))).get("r"), "1");
        error("not imported", () -> {
            N shapes = n("File").p("name", "shapes").c("statements", shape);
            N via = n("File").p("name", "via").c("statements", n("ImportDeclaration").t(shapes));
            run(n("ImportDeclaration").t(via), var("r", value(shape, other)));
        });
        if (args.length > 0) {
            var saved = new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]), "main"));
            if (saved.containsKey("phase20Code")) eq(saved.get("phase20Code"), "2");
        }
        System.out.println("PASS: " + assertions + " enum assertions");
    }
}
