import java.util.*;
import lunet.runtime.*;

public final class SafeMethodRuntimeTest {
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
    private static N safe(Node receiver,Node method,Node...args){return n("SafeMethodCall").t(method).c("receiver",receiver).c("arguments",args);}
    private static N nullable(Node t){return n("NullableType").c("baseType",t);}
    private static N nil(Node t){return n("NullLiteral").c("type",nullable(t));}
    public static void main(String[] args) throws Exception {
        N p=param("x"),m=method("read",ref(p),p);
        N base=n("ClassDeclaration").p("name","Base").c("methods",m);
        N cp=param("x"),over=method("read",add(ref(cp),i(1)),cp).t(m);
        N child=n("ClassDeclaration").p("name","Child").c("superType",type("ClassType",base)).c("methods",over);
        N object=var("object",construct(child));
        eq(run(base,child,object,var("v",safe(ref(object),m,i(4)))).get("v"),"5");
        N absent=var("absent",nil(type("ClassType",child)));
        N bad=n("BinaryExpression").p("operator","/").c("left",i(1)).c("right",i(0));
        Value missing=run(base,child,absent,var("v",safe(ref(absent),m,bad))).get("v");eq(missing,"null");eq(((Value.NullValue)missing).baseType().kind(),"IntType");
        N foreignMethod=method("read",i(7),param("x"));N foreign=n("ClassDeclaration").p("name","Other").c("methods",foreignMethod);
        error("does not belong",()->run(base,child,foreign,object,var("v",safe(ref(object),foreignMethod,i(1)))));
        error("does not belong",()->run(base,child,foreign,absent,var("v",safe(ref(absent),foreignMethod,i(1)))));
        error("count",()->run(base,child,object,var("v",safe(ref(object),m))));
        error("Type mismatch",()->run(base,child,object,var("v",safe(ref(object),m,s("bad")))));
        N contract=method("read",null,param("x"));N iface=n("InterfaceDeclaration").p("name","Readable").c("methods",contract);
        N rp=param("x"),impl=method("read",ref(rp),rp).t(contract);
        N record=n("RecordDeclaration").p("name","Data").c("interfaces",type("InterfaceType",iface)).c("methods",impl);
        N recordValue=var("data",n("RecordConstruction").c("type",type("RecordType",record)));
        eq(run(iface,record,recordValue,var("v",safe(ref(recordValue),contract,i(8)))).get("v"),"8");
        eq(run(iface,var("v",safe(nil(type("InterfaceType",iface)),contract,bad))).get("v"),"null");
        eq(run(iface,record,var("v",safe(nil(type("RecordType",record)),contract,bad))).get("v"),"null");
        N nullableMethod=method("maybe",nil(n("StringType"))).c("returnType",nullable(n("StringType")));
        N owner=n("ClassDeclaration").p("name","Optional").c("methods",nullableMethod);
        Value nested=run(owner,var("v",safe(nil(type("ClassType",owner)),nullableMethod))).get("v");
        eq(((Value.NullValue)nested).baseType().kind(),"StringType");
        N count=n("MutableVariableDeclaration").p("name","count").c("value",i(0));
        N factory=n("FunctionDeclaration").p("name","factory").c("returnType",type("ClassType",base)).c("body",block(
            n("AssignmentStatement").c("target",ref(count)).c("value",add(ref(count),i(1))),n("ReturnStatement").c("value",construct(base))));
        var values=run(base,count,factory,var("v",safe(n("FunctionCall").t(factory),m,i(6))));eq(values.get("count"),"1");eq(values.get("v"),"6");
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase2SafeMethodPresent"),"woof");eq(saved.get("phase2SafeMethodMissing"),"null");}
        System.out.println("PASS: "+assertions+" safe method assertions");
    }
}
