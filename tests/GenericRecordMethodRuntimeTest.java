import java.util.*;
import lunet.runtime.*;

public final class GenericRecordMethodRuntimeTest {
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
    private static N tp(String name){return n("TypeParameter").p("name",name);}
    private static N ref0(Node parameter){return type("TypeParameterType",parameter);}
    private static N rtype(Node record,Node... arguments){return type("RecordType",record).c("typeArguments",arguments);}
    private static N make(Node type,Node... arguments){return n("RecordConstruction").c("type",type).c("arguments",arguments);}
    private static N nullable(Node t){return n("NullableType").c("baseType",t);}
    private static N is(Node value,Node type){return n("TypeTestExpression").c("operand",value).c("type",type);}
    private static N rf(String name,Node type){return n("RecordField").p("name",name).c("typeAnnotation",type);}
    public static void main(String[] args) {
        N e=tp("E");
        N read=n("AbstractMethodDeclaration").p("name","read").c("returnType",ref0(e));
        N echoParam=n("Parameter").p("name","e").c("typeAnnotation",ref0(e));
        N echo=n("MethodDeclaration").p("name","echo").c("params",echoParam).c("returnType",ref0(e)).c("expressionBody",ref(echoParam));
        N source=n("InterfaceDeclaration").p("name","Source").c("typeParameters",e).c("methods",read,echo);
        N x=tp("X");
        N held=rf("held",ref0(x));
        N readImpl=n("MethodDeclaration").p("name","read").c("returnType",ref0(x)).t(read);
        N holder=n("RecordDeclaration").p("name","Holder").c("typeParameters",x).c("fields",held).c("methods",readImpl)
                .c("interfaces",type("InterfaceType",source).c("typeArguments",ref0(x)));
        readImpl.c("expressionBody",n("RecordFieldAccess").t(held).c("receiver",n("ThisExpression").c("type",rtype(holder,ref0(x)))));
        N h=var("h",make(rtype(holder,n("IntType")),i(4)));
        eq(run(source,holder,h,var("r",call(ref(h),read))).get("r"),"4");
        eq(run(source,holder,h,var("r",call(ref(h),echo,i(8)))).get("r"),"8");
        N asSource=var("s",ref(h)).c("typeAnnotation",type("InterfaceType",source).c("typeArguments",n("IntType")));
        eq(run(source,holder,h,asSource,var("r",call(ref(asSource),read))).get("r"),"4");
        eq(run(source,holder,h,var("r",is(ref(h),type("InterfaceType",source).c("typeArguments",n("IntType"))))).get("r"),"true");
        eq(run(source,holder,h,var("r",is(ref(h),type("InterfaceType",source).c("typeArguments",n("StringType"))))).get("r"),"false");
        error("Type mismatch",()->run(source,holder,h,var("r",ref(h)).c("typeAnnotation",type("InterfaceType",source).c("typeArguments",n("StringType")))));
        error("Type mismatch",()->run(source,holder,h,var("r",call(ref(h),echo,s("no")))));
        System.out.println("PASS: "+assertions+" generic record method assertions");
    }
}
