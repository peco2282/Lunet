import java.util.*;
import lunet.runtime.*;

public final class BoundIntersectionRuntimeTest {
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
    private static N tv(Node p){return type("TypeParameterType",p);}
    private static N ct(Node d,Node... a){return type("ClassType",d).c("typeArguments",a);}
    private static N it(Node d,Node... a){return type("InterfaceType",d).c("typeArguments",a);}
    private static N both(Node l,Node r){return n("IntersectionType").c("left",l).c("right",r);}
    private static N fn(String name,Node t,Node... more){
        N p=n("Parameter").p("name","x").c("typeAnnotation",tv(t));
        return n("FunctionDeclaration").p("name",name).c("typeParameters",t).c("params",p).c("returnType",tv(t)).c("expressionBody",ref(p));
    }
    private static N gcall(Node f,Node typeArgument,Node argument){
        return n("GenericFunctionCall").t(f).c("typeArguments",typeArgument).c("arguments",argument);
    }
    public static void main(String[] args) {
        N ma=n("AbstractMethodDeclaration").p("name","a").c("returnType",n("IntType"));
        N mb=n("AbstractMethodDeclaration").p("name","b").c("returnType",n("IntType"));
        N A=n("InterfaceDeclaration").p("name","A").c("methods",ma);
        N B=n("InterfaceDeclaration").p("name","B").c("methods",mb);
        N aImpl1=n("MethodDeclaration").p("name","a").c("returnType",n("IntType")).c("expressionBody",i(1)).t(ma);
        N aImpl2=n("MethodDeclaration").p("name","a").c("returnType",n("IntType")).c("expressionBody",i(1)).t(ma);
        N bImpl=n("MethodDeclaration").p("name","b").c("returnType",n("IntType")).c("expressionBody",i(2)).t(mb);
        N onlyA=n("ClassDeclaration").p("name","OnlyA").c("interfaces",type("InterfaceType",A)).c("methods",aImpl1);
        N ab=n("ClassDeclaration").p("name","AB").c("interfaces",type("InterfaceType",A),type("InterfaceType",B)).c("methods",aImpl2,bImpl);
        // multiple bounds: T: A & B
        N t=tp("T"); t.c("upperBound",both(type("InterfaceType",A),type("InterfaceType",B)));
        N f=fn("f",t);
        eq(run(A,B,onlyA,ab,f,var("v",call(construct(ab),bImpl))).get("v"),"2");
        N okValue=var("ok",gcall(f,type("ClassType",ab),construct(ab)));
        eq(run(A,B,onlyA,ab,f,okValue,var("r",call(ref(okValue),bImpl))).get("r"),"2");
        error("violates upper bound",()->run(A,B,onlyA,ab,f,var("bad",gcall(f,type("ClassType",onlyA),construct(onlyA)))));
        // three bounds are right nested
        N C=n("InterfaceDeclaration").p("name","C").c("methods",n("AbstractMethodDeclaration").p("name","c").c("returnType",n("IntType")));
        N t3=tp("T3"); t3.c("upperBound",both(type("InterfaceType",A),both(type("InterfaceType",B),type("InterfaceType",C))));
        N f3=fn("f3",t3);
        error("violates upper bound",()->run(A,B,C,onlyA,ab,f3,var("bad",gcall(f3,type("ClassType",ab),construct(ab)))));
        // dependent bound: T: Cmp<T>
        N x=tp("X");
        N cmpMethod=n("AbstractMethodDeclaration").p("name","cmp").c("returnType",n("IntType"));
        N cmp=n("InterfaceDeclaration").p("name","Cmp").c("typeParameters",x).c("methods",cmpMethod);
        N cmpImpl=n("MethodDeclaration").p("name","cmp").c("returnType",n("IntType")).c("expressionBody",i(3)).t(cmpMethod);
        N item=n("ClassDeclaration").p("name","Item").c("methods",cmpImpl);
        N other=n("ClassDeclaration").p("name","Other").c("interfaces",type("InterfaceType",cmp).c("typeArguments",n("IntType"))).c("methods",
                n("MethodDeclaration").p("name","cmp").c("returnType",n("IntType")).c("expressionBody",i(4)).t(cmpMethod));
        // Item implements Cmp<Item>
        item.c("interfaces",type("InterfaceType",cmp).c("typeArguments",ct(item)));
        N d=tp("D");
        d.c("upperBound",it(cmp,tv(d)));
        N g=fn("g",d);
        eq(run(cmp,item,other,g,var("v",gcall(g,ct(item),construct(item)))).get("v"),"<Item instance>");
        error("violates upper bound",()->run(cmp,item,other,g,var("v",gcall(g,ct(other),construct(other)))));
        // a bound that mentions another parameter: U: Array<T>
        N u1=tp("U1"), u2=tp("U2");
        u2.c("upperBound",n("ArrayType").c("elementType",tv(u1)));
        N p2=n("Parameter").p("name","y").c("typeAnnotation",tv(u2));
        N two=n("FunctionDeclaration").p("name","two").c("typeParameters",u1,u2).c("params",p2).c("returnType",n("IntType")).c("expressionBody",i(9));
        N okTwo=n("GenericFunctionCall").t(two).c("typeArguments",n("IntType"),n("ArrayType").c("elementType",n("IntType"))).c("arguments",n("ArrayLiteral").c("elements",i(1)));
        eq(run(two,var("v",okTwo)).get("v"),"9");
        N badTwo=n("GenericFunctionCall").t(two).c("typeArguments",n("IntType"),n("ArrayType").c("elementType",n("StringType"))).c("arguments",n("ArrayLiteral").c("elements",s("a")));
        error("violates upper bound",()->run(two,var("v",badTwo)));
        System.out.println("PASS: "+assertions+" intersection and dependent bound assertions");
    }
}
