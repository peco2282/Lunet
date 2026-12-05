import java.util.*;
import lunet.runtime.*;

public final class StringTemplateRuntimeTest {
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
    private static N type(String kind, Node target) { return n(kind).t(target); }
    private static N param(String name) { return n("Parameter").p("name", name).c("typeAnnotation", n("IntType")); }
    private static N method(String name, Node expr, Node... params) {
        N result = n(expr == null ? "AbstractMethodDeclaration" : "MethodDeclaration").p("name", name)
                .c("params", params).c("returnType", n("IntType"));
        if (expr != null) result.c("expressionBody", expr);
        return result;
    }
    private static N call(Node receiver, Node method, Node... args) {
        return n("MethodCall").t(method).c("receiver", receiver).c("arguments", args);
    }
    private static N construct(Node declaration, Node... args) {
        return n("ClassConstruction").c("type", type("ClassType", declaration)).c("arguments", args);
    }
    private static N self(Node declaration) { return n("ThisExpression").c("type", type("ClassType", declaration)); }
    private static N field(Node receiver, Node field) { return n("RecordFieldAccess").t(field).c("receiver", receiver); }
    private static N assign(Node receiver, Node field, Node value) { return n("FieldAssignment").t(field).c("receiver", receiver).c("value", value); }
    private static N add(Node a, Node b) { return n("BinaryExpression").p("operator", "+").c("left", a).c("right", b); }
    private static Map<String, Value> run(Node... nodes) { return new Interpreter().executeFile(n("File").c("statements", nodes)); }
    private static void eq(Object actual, Object expected) {
        assertions++;
        if (actual instanceof Value value) actual = Value.display(value);
        if (!Objects.equals(actual, expected)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private static void error(String message, Runnable task) {
        assertions++;
        try { task.run(); }
        catch (RuntimeError e) { if (!e.getMessage().contains(message)) throw new AssertionError(e); return; }
        throw new AssertionError("Expected: " + message);
    }
    private static N text(String v){return n("TemplateText").p("value",v);}
    private static N expr(Node v){return n("TemplateExpression").c("expression",v);}
    private static N template(Node... parts){return n("StringTemplate").c("parts",parts);}
    public static void main(String[] args) throws Exception {
        N name=var("name",s("Lunet"));
        eq(run(name,var("r",template(text("Hello, "),expr(ref(name)),text("!")))).get("r"),"Hello, Lunet!");
        eq(run(var("r",template(expr(add(i(1),i(2))),text(" = "),expr(n("BoolLiteral").p("value","true"))))).get("r"),"3 = true");
        eq(run(var("r",template())).get("r"),"");
        eq(run(var("r",template(expr(n("ArrayLiteral").c("elements",i(1),i(2)))))).get("r"),"[1, 2]");
        eq(run(var("r",template(expr(template(text("a"),expr(i(1))))))).get("r"),"a1");
        // parts are evaluated once, left to right
        N count=n("MutableVariableDeclaration").p("name","count").c("value",i(0));
        N next=n("FunctionDeclaration").p("name","next").c("returnType",n("IntType"))
            .c("body",block(n("AssignmentStatement").c("target",ref(count)).c("value",add(ref(count),i(1))),n("ReturnStatement").c("value",ref(count))));
        var result=run(count,next,var("r",template(expr(n("FunctionCall").t(next)),text(","),expr(n("FunctionCall").t(next)))));
        eq(result.get("r"),"1,2");eq(result.get("count"),"2");
        error("",()->run(var("r",template(n("IntLiteral").p("value","1")))));
        error("",()->run(var("r",template(n("TemplateExpression")))));
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase4Greeting"),"Hello, Lunet! 1 + 2 = 3");}
        System.out.println("PASS: "+assertions+" string template assertions");
    }
}
