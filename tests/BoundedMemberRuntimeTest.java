import java.util.*;
import lunet.runtime.*;

public final class BoundedMemberRuntimeTest {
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
    public static void main(String[] args) throws Exception {
        N f=n("RecordField").p("name","value").c("typeAnnotation",n("IntType"));
        N m=method("doubled",add(i(20),i(1)));
        N base=n("ClassDeclaration").p("name","Base").c("fields",f).c("methods",m);
        N t=n("TypeParameter").p("name","T").c("upperBound",type("ClassType",base));
        N x=n("Parameter").p("name","x").c("typeAnnotation",type("TypeParameterType",t));
        N read=n("FunctionDeclaration").p("name","read").c("typeParameters",t).c("params",x).c("returnType",n("IntType"))
            .c("expressionBody",add(field(ref(x),f),call(ref(x),m)));
        N object=var("object",construct(base,i(7)));
        eq(run(base,read,object,var("r",n("GenericFunctionCall").t(read).c("arguments",ref(object)))).get("r"),"28");
        N other=n("RecordField").p("name","value").c("typeAnnotation",n("IntType"));
        N foreign=n("ClassDeclaration").p("name","Other").c("fields",other);
        N y=n("Parameter").p("name","y").c("typeAnnotation",type("TypeParameterType",t));
        N bad=n("FunctionDeclaration").p("name","bad").c("typeParameters",t).c("params",y).c("returnType",n("IntType")).c("expressionBody",field(ref(y),other));
        error("does not belong",()->run(base,foreign,bad,object,var("r",n("GenericFunctionCall").t(bad).c("arguments",ref(object)))));
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase2BoundedFieldResult"),"Pochi");eq(saved.get("phase2BoundedSafeFieldResult"),"Pochi");eq(saved.get("phase2BoundedMethodResult"),"woof");}
        System.out.println("PASS: "+assertions+" bounded member assertions");
    }
}
