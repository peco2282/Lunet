import java.util.*;
import lunet.runtime.*;

public final class GenericRecordRuntimeTest {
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
    public static void main(String[] args) throws Exception {
        N t=tp("T");
        N value=rf("value",ref0(t));
        N box=n("RecordDeclaration").p("name","Box").c("typeParameters",t).c("fields",value);
        Node intT=n("IntType");
        N b=var("b",make(rtype(box,n("IntType")),i(41)));
        eq(run(box,b,var("r",add(field(ref(b),value),i(1)))).get("r"),"42");
        eq(run(box,b,var("r",is(ref(b),rtype(box,n("IntType"))))).get("r"),"true");
        eq(run(box,b,var("r",is(ref(b),rtype(box,n("StringType"))))).get("r"),"false");
        N copy=var("c",n("RecordUpdateExpression").c("receiver",ref(b)).c("updates",n("RecordFieldUpdate").t(value).c("value",i(7))));
        eq(run(box,b,copy,var("r",field(ref(copy),value))).get("r"),"7");
        error("Type mismatch",()->run(box,var("x",make(rtype(box,n("IntType")),s("no")))));
        eq(run(box,var("x",make(rtype(box),i(1)))).get("x"),"Box(1)");
        error("count mismatch",()->run(box,var("x",make(rtype(box,n("IntType"),n("IntType")),i(1)))));
        error("Type mismatch",()->run(box,b,n("VariableDeclaration").p("name","x").c("value",ref(b)).c("typeAnnotation",rtype(box,n("StringType")))));
        // bounds are checked before value arguments are evaluated
        N u=n("TypeParameter").p("name","U").c("upperBound",n("IntType"));
        N num=n("RecordDeclaration").p("name","Num").c("typeParameters",u).c("fields",rf("n",ref0(u)));
        error("upper bound",()->run(num,var("x",make(rtype(num,n("StringType")),field(i(0),value)))));
        // nested instantiation and wrappers
        N items=rf("items",n("ArrayType").c("elementType",ref0(t)));
        N w=tp("W");
        N bag=n("RecordDeclaration").p("name","Bag").c("typeParameters",w).c("fields",rf("items",n("ArrayType").c("elementType",ref0(w))));
        eq(run(box,bag,var("r",make(rtype(bag,rtype(box,n("IntType"))),n("ArrayLiteral").c("elements",make(rtype(box,n("IntType")),i(1)))))).get("r"),"Bag([Box(1)])");
        // construction inside a generic function forwards its own type argument
        N f=tp("F");
        N x=n("Parameter").p("name","x").c("typeAnnotation",ref0(f));
        N wrap=n("FunctionDeclaration").p("name","wrap").c("typeParameters",f).c("params",x)
            .c("returnType",rtype(box,ref0(f))).c("expressionBody",make(rtype(box,ref0(f)),ref(x)));
        N wrapped=var("w",n("GenericFunctionCall").t(wrap).c("typeArguments",n("StringType")).c("arguments",s("a")));
        eq(run(box,wrap,wrapped,var("r",field(ref(wrapped),value))).get("r"),"a");
        eq(run(box,wrap,wrapped,var("r",is(ref(wrapped),rtype(box,n("StringType"))))).get("r"),"true");
        // a field read from a generic record drives type argument inference
        N g=tp("G");
        N y=n("Parameter").p("name","y").c("typeAnnotation",ref0(g));
        N same=n("FunctionDeclaration").p("name","same").c("typeParameters",g).c("params",y).c("returnType",ref0(g)).c("expressionBody",ref(y));
        eq(run(box,same,b,var("r",n("FunctionCall").t(same).c("arguments",field(ref(b),value)))).get("r"),"41");
        // safe access on a typed null keeps the substituted field type
        N absent=var("a",n("NullLiteral").c("type",nullable(rtype(box,n("IntType")))));
        Value v=run(box,absent,var("r",n("SafeFieldAccess").t(value).c("receiver",ref(absent)))).get("r");
        eq(((Value.NullValue)v).baseType().kind(),"IntType");
        N method=n("MethodDeclaration").p("name","m").c("returnType",n("IntType")).c("expressionBody",i(1));
        N withMethod=n("RecordDeclaration").p("name","M").c("typeParameters",tp("T")).c("fields",rf("a",n("IntType"))).c("methods",method);
        N withValue=var("x",make(rtype(withMethod,n("IntType")),i(1)));
        eq(run(withMethod,withValue,var("r",n("MethodCall").t(method).c("receiver",ref(withValue)))).get("r"),"1");
        System.out.println("PASS: "+assertions+" generic record assertions");
    }
}
