import java.util.*;
import lunet.runtime.*;

public final class GenericFunInterfaceRuntimeTest {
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
    private static N method(String name, Node expr, Node... params) {
        N result = n(expr == null ? "AbstractMethodDeclaration" : "MethodDeclaration").p("name", name).c("params", params);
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
    private static N var0(Node p){return type("TypeParameterType",p);}
    private static N it(Node decl,Node... a){return type("InterfaceType",decl).c("typeArguments",a);}
    public static void main(String[] args) {
        N t=tp("T"), r=tp("R");
        N in=n("Parameter").p("name","input").c("typeAnnotation",var0(t));
        N sam=n("AbstractMethodDeclaration").p("name","apply").c("params",in).c("returnType",var0(r));
        N fn=n("FunctionalInterfaceDeclaration").p("name","Fn").c("typeParameters",t,r).c("methods",sam);
                java.util.function.Supplier<N> lps=()->n("Parameter").p("name","x").c("typeAnnotation",n("IntType"));
        N lp=lps.get();
        N body=n("LambdaBody").c("params",lp).c("returnType",n("StringType")).c("expressionBody",s("ok"));
        N lam=var("f",n("LambdaExpression").c("type",it(fn,n("IntType"),n("StringType"))).c("implementation",body));
        eq(run(fn,lam,var("v",call(ref(lam),sam,i(3)))).get("v"),"ok");
        error("Type mismatch",()->run(fn,lam,var("v",call(ref(lam),sam,s("no")))));
        N badBody=n("LambdaBody").c("params",lps.get()).c("returnType",n("IntType")).c("expressionBody",i(1));
        error("signature mismatch",()->run(fn,var("g",n("LambdaExpression").c("type",it(fn,n("IntType"),n("StringType"))).c("implementation",badBody))));
                java.util.function.Supplier<N> infs=()->{N u=n("Parameter").p("name","y");return n("LambdaBody").c("params",u).c("expressionBody",add(ref(u),i(1)));};
        N inferred=infs.get();
        N plus=var("p",n("LambdaExpression").c("type",it(fn,n("IntType"),n("IntType"))).c("implementation",inferred));
        eq(run(fn,plus,var("v",call(ref(plus),sam,i(4)))).get("v"),"5");
        error("count mismatch",()->run(fn,var("g",n("LambdaExpression").c("type",it(fn,n("IntType"))).c("implementation",inferred))));
        // the value keeps its type arguments
        eq(run(fn,lam,var("v",n("TypeTestExpression").c("operand",ref(lam)).c("type",it(fn,n("IntType"),n("StringType"))))).get("v"),"true");
        eq(run(fn,lam,var("v",n("TypeTestExpression").c("operand",ref(lam)).c("type",it(fn,n("StringType"),n("StringType"))))).get("v"),"false");
        N typedVar=var("h",ref(lam)).c("typeAnnotation",it(fn,n("IntType"),n("StringType")));
        eq(run(fn,lam,typedVar,var("v",call(ref(typedVar),sam,i(1)))).get("v"),"ok");
        error("Type mismatch",()->run(fn,lam,var("h",ref(lam)).c("typeAnnotation",it(fn,n("StringType"),n("StringType")))));
        System.out.println("PASS: "+assertions+" generic functional interface assertions");
    }
}
