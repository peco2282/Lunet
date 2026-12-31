import java.util.*;
import lunet.runtime.*;

public final class ModuleImportRuntimeTest {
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
    private static N ref(Node v) { return n("VariableReference").t(v); }
    private static N var(String name, Node value) { return n("VariableDeclaration").p("name", name).c("value", value); }
    private static N file(String name, Node... statements) { return n("File").p("name", name).c("statements", statements); }
    private static N use(Node module) { return n("ImportDeclaration").t(module); }
    private static N call(Node function, Node... args) { return n("FunctionCall").t(function).c("arguments", args); }
    private static N fn(String name, Node body, Node... params) {
        return n("FunctionDeclaration").p("name", name).c("params", params).c("returnType", n("IntType")).c("expressionBody", body);
    }
    private static N param(String name) { return n("Parameter").p("name", name).c("typeAnnotation", n("IntType")); }
    private static N times(Node a, Node b) { return n("BinaryExpression").p("operator", "*").c("left", a).c("right", b); }
    private static N triple(String name) { N x = param("x"); return fn(name, times(ref(x), i(3)), x); }
    private static Map<String, Value> run(Node entry) { return new Interpreter().executeFile(entry); }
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

    public static void main(String[] args) {
        // an imported function is callable and referenceable; imported statements are not executed
        N lib3 = triple("triple");
        N boom = var("boom", n("BinaryExpression").p("operator", "/").c("left", i(1)).c("right", i(0)));
        N lib = file("lib", lib3, boom);
        N main = file("main", use(lib), var("a", call(lib3, i(14))), var("f", n("FunctionReference").t(lib3)),
                var("m", n("ArrayMap").c("array", n("ArrayLiteral").c("elements", i(1), i(2))).c("function", n("FunctionReference").t(lib3))));
        Map<String, Value> result = run(main);
        eq(result.get("a"), "42");
        eq(result.get("m"), "[3, 6]");
        assertions++;
        if (result.containsKey("boom")) throw new AssertionError("imported variables must not appear");
        // without the import the same link is rejected
        N plain = triple("triple");
        N hidden = file("hidden", plain);
        error("out-of-file", () -> run(file("main", var("a", call(plain, i(1))))));
        // imports are not transitive
        N deep = triple("deep");
        N bottom = file("bottom", deep);
        N middleCall = fn("viaMiddle", call(deep, i(2)));
        N middle = file("middle", use(bottom), middleCall);
        eq(run(file("main", use(middle), var("r", call(middleCall)))).get("r"), "6");
        N deep2 = triple("deep");
        N bottom2 = file("bottom", deep2);
        N middle2 = file("middle", use(bottom2));
        error("not imported", () -> run(file("main", use(middle2), var("r", call(deep2, i(1))))));
        // cycles are fine: functions of two Files may call each other
        N ping = n("FunctionDeclaration").p("name", "ping").c("returnType", n("IntType"));
        N pong = n("FunctionDeclaration").p("name", "pong").c("returnType", n("IntType")).c("expressionBody", i(5));
        N first = n("File").p("name", "first");
        N second = file("second", use(first), pong);
        first.c("statements", use(second), ping);
        ping.c("expressionBody", call(pong));
        eq(run(file("main", use(first), var("r", call(ping)))).get("r"), "5");
        // records and classes cross the File boundary
        N x = n("RecordField").p("name", "x").c("typeAnnotation", n("IntType"));
        N point = n("RecordDeclaration").p("name", "Point").c("fields", x);
        N shapes = file("shapes", point);
        N made = var("p", n("RecordConstruction").c("type", n("RecordType").t(point)).c("arguments", i(7)));
        eq(run(file("main", use(shapes), made, var("r", n("RecordFieldAccess").t(x).c("receiver", ref(made))))).get("r"), "7");
        N read = n("MethodDeclaration").p("name", "read").c("returnType", n("IntType")).c("expressionBody", i(9));
        N base = n("ClassDeclaration").p("name", "Base").c("methods", read);
        N classes = file("classes", base);
        N child = n("ClassDeclaration").p("name", "Child").c("superType", n("ClassType").t(base));
        N obj = var("o", n("ClassConstruction").c("type", n("ClassType").t(child)).c("arguments"));
        eq(run(file("main", use(classes), child, obj, var("r", n("MethodCall").t(read).c("receiver", ref(obj)).c("arguments")))).get("r"), "9");
        N base2 = n("ClassDeclaration").p("name", "Base");
        N classes2 = file("classes", base2);
        N child2 = n("ClassDeclaration").p("name", "Child").c("superType", n("ClassType").t(base2));
        N via = file("via", use(classes2));
        error("not imported", () -> run(file("main", use(via), child2)));
        // names must be unique among the File and its imports
        N one = triple("same"), two = triple("same");
        N other = file("other", two);
        error("Duplicate declaration name", () -> run(file("main", use(other), one)));
        N three = triple("dup"), four = triple("dup");
        error("Duplicate declaration name", () -> run(file("main", use(file("a", three)), use(file("b", four)))));
        // an imported function can use a top-level val of its File, but no var
        N seed = var("seed", i(1));
        N leak = fn("leak", ref(seed));
        N leaky = file("leaky", seed, leak);
        eq(run(file("main", use(leaky), var("r", call(leak)))).get("r"), "1");
        N changing = n("MutableVariableDeclaration").p("name", "seed").c("value", i(1));
        error("top-level var: seed", () -> run(file("main", use(file("leaky", changing, fn("leak", ref(changing)))))));
        N own = var("own", i(4));
        N readOwn = fn("readOwn", ref(own));
        eq(run(file("main", own, readOwn, var("r", call(readOwn)))).get("r"), "4");
        // malformed imports
        N self = n("File").p("name", "main");
        self.c("statements", use(self));
        error("import itself", () -> run(self));
        error("import target", () -> run(file("main", use(null))));
        N twice = file("lib");
        error("Duplicate import", () -> run(file("main", use(twice), use(twice))));
        error("precede", () -> run(file("main", var("v", i(1)), use(file("late")))));
        error("Only a File", () -> run(file("main", use(n("Block")))));
        error("directly in a File", () -> run(file("main", n("IfStatement").c("condition", n("BoolLiteral").p("value", "true"))
                .c("body", n("Block").c("statements", use(file("inner")))))));
        System.out.println("PASS: " + assertions + " module import assertions");
    }
}
