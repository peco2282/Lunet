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
        // entries with fields: construction, binding in a case, equality and display
        java.util.function.BiFunction<String, Node, N> param = (name, t) -> n("Parameter").p("name", name).c("typeAnnotation", t);
        N radius = param.apply("radius", n("IntType")), width = param.apply("width", n("IntType")), height = param.apply("height", n("IntType"));
        N circle = n("EnumEntry").p("name", "Circle").c("fields", radius);
        N rect = n("EnumEntry").p("name", "Rect").c("fields", width, height);
        N none = entry("Nothing");
        N figure = enumOf("Figure", circle, rect, none);
        java.util.function.Function<Integer, N> circleOf = r -> value(figure, circle).c("arguments", i(r));
        N rectOf = value(figure, rect).c("arguments", i(3), i(4));
        eq(run(figure, var("c", circleOf.apply(5))).get("c"), "Figure.Circle(5)");
        eq(run(figure, var("c", value(figure, none))).get("c"), "Figure.Nothing");
        java.util.function.Function<Node, N> area = subject -> {
            N r = param.apply("r", n("IntType")), w = param.apply("w", n("IntType")), h = param.apply("h", n("IntType"));
            return match(subject, n("IntType"),
                    when(circle, n("BinaryExpression").p("operator", "*").c("left", ref(r)).c("right", ref(r))).c("bindings", r),
                    when(rect, n("BinaryExpression").p("operator", "*").c("left", ref(w)).c("right", ref(h))).c("bindings", w, h),
                    when(none, i(0)));
        };
        eq(run(figure, var("a", area.apply(circleOf.apply(5)))).get("a"), "25");
        eq(run(figure, var("a", area.apply(rectOf))).get("a"), "12");
        // bindings may be omitted
        eq(run(figure, var("a", match(circleOf.apply(2), n("IntType"), when(circle, i(1))).c("elseValue", i(0)))).get("a"), "1");
        eq(run(figure, var("r", cmp("==", circleOf.apply(1), circleOf.apply(1)))).get("r"), "true");
        eq(run(figure, var("r", cmp("==", circleOf.apply(1), circleOf.apply(2)))).get("r"), "false");
        eq(run(figure, var("r", cmp("!=", circleOf.apply(1), value(figure, none)))).get("r"), "true");
        error("argument count", () -> run(figure, var("c", value(figure, circle))));
        error("Type mismatch", () -> run(figure, var("c", value(figure, circle).c("arguments", s("x")))));
        N one = param.apply("one", n("IntType"));
        error("binding count", () -> run(figure, var("a", match(circleOf.apply(1), n("IntType"), when(rect, ref(one)).c("bindings", one)).c("elseValue", i(0)))));
        N wrong = param.apply("w", n("StringType"));
        error("binding type", () -> run(figure, var("a", match(circleOf.apply(1), n("IntType"), when(circle, i(1)).c("bindings", wrong)).c("elseValue", i(0)))));
        // a binding is visible only inside its own case
        N leaked = param.apply("leaked", n("IntType"));
        error("scope", () -> run(figure, var("a", match(rectOf, n("IntType"), when(circle, i(1)).c("bindings", leaked), when(rect, ref(leaked))).c("elseValue", i(0)))));
        error("default", () -> run(enumOf("Bad", n("EnumEntry").p("name", "A").c("fields", param.apply("x", n("IntType")).c("defaultValue", i(1))))));
        error("duplicate declaration name", () -> run(enumOf("Bad", n("EnumEntry").p("name", "A").c("fields", param.apply("x", n("IntType")), param.apply("x", n("IntType"))))));
        // a recursive shape of data
        N head = param.apply("head", n("IntType"));
        N nil = entry("Nil"), cons = n("EnumEntry").p("name", "Cons");
        N list = enumOf("IntList", nil, cons);
        N tail = param.apply("tail", type(list));
        cons.c("fields", head, tail);
        N lp = param.apply("list", type(list));
        N sum = n("FunctionDeclaration").p("name", "sum").c("params", lp).c("returnType", n("IntType"));
        N h = param.apply("h", n("IntType")), rest = param.apply("rest", type(list));
        sum.c("expressionBody", match(ref(lp), n("IntType"), when(nil, i(0)),
                when(cons, n("BinaryExpression").p("operator", "+").c("left", ref(h))
                        .c("right", n("FunctionCall").t(sum).c("arguments", ref(rest)))).c("bindings", h, rest)));
        N two = value(list, cons).c("arguments", i(2), value(list, nil));
        N chain = value(list, cons).c("arguments", i(40), two);
        eq(run(list, sum, var("total", n("FunctionCall").t(sum).c("arguments", chain))).get("total"), "42");
        // generic enums: type arguments are explicit, substituted into fields and bindings, and invariant
        N tp = n("TypeParameter").p("name", "T");
        java.util.function.Supplier<N> t = () -> n("TypeParameterType").t(tp);
        N content = param.apply("value", t.get());
        N some = n("EnumEntry").p("name", "Some").c("fields", content), empty = entry("None");
        N option = enumOf("Option", some, empty).c("typeParameters", tp);
        java.util.function.Function<Node, N> of = argument -> n("EnumType").t(option).c("typeArguments", argument);
        java.util.function.BiFunction<Node, Node, N> someOf = (argument, v) -> n("EnumValue").t(some).c("type", of.apply(argument)).c("arguments", v);
        java.util.function.Function<Node, N> noneOf = argument -> n("EnumValue").t(empty).c("type", of.apply(argument));
        eq(run(option, var("v", someOf.apply(n("IntType"), i(5)))).get("v"), "Option.Some(5)");
        error("Type mismatch", () -> run(option, var("v", someOf.apply(n("IntType"), s("x")))));
        error("Type argument count", () -> run(option, var("v", n("EnumValue").t(empty).c("type", n("EnumType").t(option)))));
        java.util.function.Function<Node, N> orZero = subject -> {
            N v = param.apply("v", n("IntType"));
            return match(subject, n("IntType"), when(some, ref(v)).c("bindings", v), when(empty, i(0)));
        };
        eq(run(option, var("r", orZero.apply(someOf.apply(n("IntType"), i(7))))).get("r"), "7");
        eq(run(option, var("r", orZero.apply(noneOf.apply(n("IntType"))))).get("r"), "0");
        error("binding type", () -> run(option, var("r", orZero.apply(someOf.apply(n("StringType"), s("x"))))));
        error("Type mismatch", () -> run(option, var("v", noneOf.apply(n("IntType"))).c("typeAnnotation", of.apply(n("StringType")))));
        eq(run(option, var("v", noneOf.apply(n("IntType"))).c("typeAnnotation", of.apply(n("IntType")))).get("v"), "Option.None");
        eq(run(option, var("r", cmp("==", noneOf.apply(n("IntType")), noneOf.apply(n("StringType"))))).get("r"), "false");
        // a generic function over the enum infers its argument from the value
        N u = n("TypeParameter").p("name", "U");
        java.util.function.Supplier<N> ut = () -> n("TypeParameterType").t(u);
        N box = param.apply("box", of.apply(ut.get())), fallback = param.apply("fallback", ut.get());
        N got = param.apply("got", ut.get());
        N orElse = n("FunctionDeclaration").p("name", "orElse").c("typeParameters", u).c("params", box, fallback).c("returnType", ut.get())
                .c("expressionBody", match(ref(box), ut.get(), when(some, ref(got)).c("bindings", got), when(empty, ref(fallback))));
        eq(run(option, orElse, var("r", n("FunctionCall").t(orElse).c("arguments", someOf.apply(n("StringType"), s("a")), s("b")))).get("r"), "a");
        eq(run(option, orElse, var("r", n("FunctionCall").t(orElse).c("arguments", noneOf.apply(n("IntType")), i(9)))).get("r"), "9");
        error("invariant", () -> run(enumOf("Bad", entry("A")).c("typeParameters", n("OutTypeParameter").p("name", "T"))));
        if (args.length > 0) {
            var saved = new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]), "main"));
            if (saved.containsKey("phase20Code")) eq(saved.get("phase20Code"), "2");
        }
        System.out.println("PASS: " + assertions + " enum assertions");
    }
}
