import java.util.*;
import lunet.runtime.*;

public final class ResultRuntimeTest {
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
    private static N block(Node... nodes) { return n("Block").c("statements", nodes); }
    private static N ret(Node value) { return n("ReturnStatement").c("value", value); }
    private static N success(Node value) { return n("SuccessExpression").c("value", value); }
    private static N failure(Node value) { return n("FailureExpression").c("value", value); }
    private static N attempt(Node operand) { return n("TryExpression").c("operand", operand); }
    private static N result(Node value, Node error) { return n("ResultType").c("typeArguments", value, error); }
    private static N param(String name, Node type) { return n("Parameter").p("name", name).c("typeAnnotation", type); }
    private static N call(Node function, Node... args) { return n("FunctionCall").t(function).c("arguments", args); }
    private static N fn(String name, Node returnType, Node body, Node... params) {
        N function = n("FunctionDeclaration").p("name", name).c("params", params).c("returnType", returnType);
        return "Block".equals(body.kind()) ? function.c("body", body) : function.c("expressionBody", body);
    }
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
        java.util.function.Supplier<N> intOrText = () -> result(n("IntType"), n("StringType"));
        N x = param("x", n("IntType"));
        N positive = fn("positive", intOrText.get(), block(
                n("IfStatement").c("condition", n("ComparisonExpression").p("operator", "<").c("left", ref(x)).c("right", i(0)))
                        .c("body", block(ret(failure(s("negative"))))),
                ret(success(ref(x)))), x);
        N a = param("a", n("IntType")), b = param("b", n("IntType"));
        N first = var("first", attempt(call(positive, ref(a))));
        N second = var("second", attempt(call(positive, ref(b))));
        N sum = fn("sum", intOrText.get(), block(first, second,
                ret(success(n("BinaryExpression").p("operator", "+").c("left", ref(first)).c("right", ref(second))))), a, b);
        eq(run(positive, sum, var("r", call(sum, i(2), i(3)))).get("r"), "Success(5)");
        eq(run(positive, sum, var("r", call(sum, i(2), i(-1)))).get("r"), "Failure(negative)");
        // the failure leaves before the second operand is evaluated
        N boom = param("x", n("IntType"));
        N explode = fn("explode", intOrText.get(), success(n("BinaryExpression").p("operator", "/").c("left", i(1)).c("right", i(0))), boom);
        N early = var("early", attempt(failure(s("stop"))));
        N never = var("never", attempt(call(explode, i(0))));
        N stops = fn("stops", intOrText.get(), block(early, never, ret(success(i(1)))));
        eq(run(explode, stops, var("r", call(stops))).get("r"), "Failure(stop)");
        // ? works in an expression body and in the middle of an expression
        N y = param("y", n("IntType"));
        N twice = fn("twice", intOrText.get(), success(n("BinaryExpression").p("operator", "*")
                .c("left", attempt(call(positive, ref(y)))).c("right", i(2))), y);
        eq(run(positive, twice, var("r", call(twice, i(4)))).get("r"), "Success(8)");
        eq(run(positive, twice, var("r", call(twice, i(-4)))).get("r"), "Failure(negative)");
        // typed Results are checked against their arguments
        eq(run(var("r", success(i(1))).c("typeAnnotation", intOrText.get())).get("r"), "Success(1)");
        eq(run(var("r", failure(s("e"))).c("typeAnnotation", intOrText.get())).get("r"), "Failure(e)");
        eq(run(var("r", success(i(1))).c("typeAnnotation", n("ResultType"))).get("r"), "Success(1)");
        error("Type mismatch", () -> run(var("r", success(s("x"))).c("typeAnnotation", intOrText.get())));
        error("Type mismatch", () -> run(var("r", failure(i(1))).c("typeAnnotation", intOrText.get())));
        N wrongError = fn("wrong", result(n("IntType"), n("IntType")), success(attempt(failure(s("text")))));
        error("Type mismatch", () -> run(wrongError, var("r", call(wrongError))));
        error("value type and an error type", () -> run(var("r", success(i(1))).c("typeAnnotation", n("ResultType").c("typeArguments", n("IntType")))));
        // ? needs a Result, inside a function that returns one
        N notResult = fn("plain", intOrText.get(), success(attempt(i(1))));
        error("requires a Result", () -> run(notResult, var("r", call(notResult))));
        N intReturn = fn("intReturn", n("IntType"), attempt(success(i(1))));
        error("returning Result", () -> run(intReturn));
        error("outside function", () -> run(var("r", attempt(success(i(1))))));
        N dflt = param("d", n("IntType")).c("defaultValue", attempt(success(i(1))));
        error("cannot leave", () -> run(fn("useDefault", intOrText.get(), success(ref(dflt)), dflt)));
        // generic functions infer the arguments of a Result parameter
        N t = n("TypeParameter").p("name", "T"), e = n("TypeParameter").p("name", "E");
        java.util.function.Function<Node, N> tp = p -> n("TypeParameterType").t(p);
        N input = param("input", result(tp.apply(t), tp.apply(e))), other = param("other", tp.apply(t));
        N value = var("value", attempt(ref(input)));
        N keep = fn("keep", result(tp.apply(t), tp.apply(e)), block(value, ret(success(ref(value)))), input, other).c("typeParameters", t, e);
        N typed = var("typed", success(i(7))).c("typeAnnotation", intOrText.get());
        eq(run(keep, typed, var("r", call(keep, ref(typed), i(0)))).get("r"), "Success(7)");
        // a success alone says nothing about the error type
        error("Cannot infer type argument", () -> run(keep, var("r", call(keep, success(i(3)), i(0)))));
        // map, mapError, flatMap and unwrapOr
        java.util.function.BiFunction<N, Node, N> lambda = (p, body) -> n("FunctionLambdaExpression")
                .c("implementation", n("LambdaBody").c("params", p).c("expressionBody", body));
        java.util.function.BiFunction<String, Node[], N> op = (kind, parts) ->
                n(kind).c("operand", parts[0]).c("ResultUnwrapOr".equals(kind) ? "value" : "function", parts[1]);
        java.util.function.Supplier<N> good = () -> var("g", success(i(4))).c("typeAnnotation", intOrText.get());
        java.util.function.Supplier<N> bad = () -> var("b", failure(s("no"))).c("typeAnnotation", intOrText.get());
        java.util.function.BiFunction<String, N, N> times = (name, p) -> n("BinaryExpression").p("operator", "*").c("left", ref(p)).c("right", i(10));
        N v1 = n("Parameter").p("name", "v"), g1 = good.get(), b1 = bad.get();
        eq(run(g1, var("r", op.apply("ResultMap", new Node[]{ref(g1), lambda.apply(v1, times.apply("", v1))}))).get("r"), "Success(40)");
        N v2 = n("Parameter").p("name", "v");
        eq(run(b1, var("r", op.apply("ResultMap", new Node[]{ref(b1), lambda.apply(v2, times.apply("", v2))}))).get("r"), "Failure(no)");
        N msg = n("Parameter").p("name", "m");
        N b2 = bad.get(), g2 = good.get();
        eq(run(b2, var("r", op.apply("ResultMapError", new Node[]{ref(b2), lambda.apply(msg, n("StringLiteral").p("value", "wrapped"))}))).get("r"), "Failure(wrapped)");
        N msg2 = n("Parameter").p("name", "m");
        eq(run(g2, var("r", op.apply("ResultMapError", new Node[]{ref(g2), lambda.apply(msg2, ref(msg2))}))).get("r"), "Success(4)");
        N q = param("q", n("IntType")), g3 = good.get(), b3 = bad.get();
        N half = fn("half", intOrText.get(), success(n("BinaryExpression").p("operator", "/").c("left", ref(q)).c("right", i(2))), q);
        N reference = n("FunctionReference").t(half);
        eq(run(half, g3, var("r", op.apply("ResultFlatMap", new Node[]{ref(g3), reference}))).get("r"), "Success(2)");
        eq(run(half, b3, var("r", op.apply("ResultFlatMap", new Node[]{ref(b3), n("FunctionReference").t(half)}))).get("r"), "Failure(no)");
        N g4 = good.get(), b4 = bad.get();
        N zero = n("BinaryExpression").p("operator", "/").c("left", i(1)).c("right", i(0));
        eq(run(g4, var("r", op.apply("ResultUnwrapOr", new Node[]{ref(g4), zero}))).get("r"), "4");
        eq(run(b4, var("r", op.apply("ResultUnwrapOr", new Node[]{ref(b4), i(-1)}))).get("r"), "-1");
        N b5 = bad.get();
        error("Type mismatch", () -> run(b5, var("r", op.apply("ResultUnwrapOr", new Node[]{ref(b5), s("x")}))));
        error("Expected a Result", () -> run(var("r", op.apply("ResultUnwrapOr", new Node[]{i(1), i(2)}))));
        // the operations chain, and their static types feed a ?
        N g5 = good.get(), v5 = n("Parameter").p("name", "v");
        N chained = op.apply("ResultFlatMap", new Node[]{
                op.apply("ResultMap", new Node[]{ref(g5), lambda.apply(v5, times.apply("", v5))}), n("FunctionReference").t(half)});
        eq(run(half, g5, var("r", chained)).get("r"), "Success(20)");
        N g6 = good.get();
        N unwrap = fn("unwrap", intOrText.get(), success(attempt(op.apply("ResultFlatMap", new Node[]{success(i(8)), n("FunctionReference").t(half)}))));
        eq(run(half, unwrap, var("r", call(unwrap))).get("r"), "Success(4)");
        // an error says where it happened, innermost first place wins
        N broken = fn("broken", n("IntType"), n("BinaryExpression").p("operator", "/").c("left", i(1)).c("right", i(0)));
        try {
            run(broken, var("boom", call(broken)));
            throw new AssertionError("Expected a failure");
        } catch (RuntimeError failure) {
            if (!"main > broken > BinaryExpression".equals(failure.location())) throw new AssertionError(failure.location());
            if (!failure.describe().equals(failure.getMessage() + "\n  at main > broken > BinaryExpression")) {
                throw new AssertionError(failure.describe());
            }
        }
        System.out.println("PASS: " + assertions + " result assertions");
    }
}
