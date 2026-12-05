import java.util.*;
import lunet.runtime.*;

public final class NullCoalescingFieldRuntimeTest {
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
    private static N safe(Node receiver,Node field){return n("SafeFieldAccess").t(field).c("receiver",receiver);}
    private static N nullable(Node t){return n("NullableType").c("baseType",t);}
    private static N nil(Node t){return n("NullLiteral").c("type",nullable(t));}
    private static N fill(Node receiver,Node field,Node value){return n("NullCoalescingFieldAssignment").t(field).c("receiver",receiver).c("value",value);}
    public static void main(String[] args) throws Exception {
        N name=n("MutableField").p("name","name").c("typeAnnotation",nullable(n("StringType")));
        N fixed=n("RecordField").p("name","fixed").c("typeAnnotation",nullable(n("StringType")));
        N plain=n("MutableField").p("name","plain").c("typeAnnotation",n("IntType"));
        N base=n("ClassDeclaration").p("name","Base").c("fields",name,fixed,plain);
        N child=n("ClassDeclaration").p("name","Child").c("superType",type("ClassType",base));
        N object=var("object",construct(child,nil(n("StringType")),nil(n("StringType")),i(1)));
        N read=var("v",field(ref(object),name));
        eq(run(base,child,object,fill(ref(object),name,s("first")),read).get("v"),"first");
        eq(run(base,child,object,fill(ref(object),name,s("first")),fill(ref(object),name,s("second")),read).get("v"),"first");
        N count=n("MutableVariableDeclaration").p("name","count").c("value",i(0));
        N factory=n("FunctionDeclaration").p("name","factory").c("returnType",type("ClassType",base))
            .c("body",block(n("AssignmentStatement").c("target",ref(count)).c("value",add(ref(count),i(1))),n("ReturnStatement").c("value",ref(object))));
        eq(run(base,child,object,count,factory,fill(n("FunctionCall").t(factory),name,s("x"))).get("count"),"1");
        N text=n("FunctionDeclaration").p("name","text").c("returnType",n("StringType"))
            .c("body",block(n("AssignmentStatement").c("target",ref(count)).c("value",add(ref(count),i(1))),n("ReturnStatement").c("value",s("t"))));
        eq(run(base,child,object,count,text,fill(ref(object),name,n("FunctionCall").t(text)),fill(ref(object),name,n("FunctionCall").t(text))).get("count"),"1");
        error("mutable field",()->run(base,child,object,fill(ref(object),fixed,s("x"))));
        error("nullable field",()->run(base,child,object,fill(ref(object),plain,i(2))));
        error("non-null",()->run(base,child,object,fill(ref(object),name,nil(n("StringType")))));
        error("",()->run(base,child,object,fill(ref(object),name,i(2))));
        N other=n("MutableField").p("name","name").c("typeAnnotation",nullable(n("StringType")));
        error("does not belong",()->run(base,child,object,fill(ref(object),other,s("x"))));
        error("",()->run(base,child,fill(nil(type("ClassType",base)),name,s("x"))));
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase2FieldNullAssigned"),"guest");eq(saved.get("phase2BoundedSpeak"),"woof");}
        System.out.println("PASS: "+assertions+" null coalescing field assertions");
    }
}
