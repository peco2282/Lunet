import java.util.*;
import lunet.runtime.*;

public final class GenericNamedArgumentRuntimeTest {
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
        N t=n("TypeParameter").p("name","T"), u=n("TypeParameter").p("name","U");
        N a=n("Parameter").p("name","a").c("typeAnnotation",type("TypeParameterType",t));
        N b=n("Parameter").p("name","b").c("typeAnnotation",type("TypeParameterType",u));
        N first=n("FunctionDeclaration").p("name","first").c("typeParameters",t,u).c("params",a,b)
            .c("returnType",type("TypeParameterType",t)).c("expressionBody",ref(a));
        java.util.function.BiFunction<Node,Node,N> named=(p,v)->n("NamedArgument").t(p).c("value",v);
        java.util.function.Function<Node[],String> eval=values->Value.display(run(first,var("r",n("FunctionCall").t(first).c("arguments",values))).get("r"));
        eq(eval.apply(new Node[]{named.apply(b,s("x")),named.apply(a,i(3))}),"3");
        eq(eval.apply(new Node[]{i(4),named.apply(b,s("x"))}),"4");
        error("Duplicate",()->eval.apply(new Node[]{i(4),named.apply(a,i(5))}));
        error("Positional argument after",()->eval.apply(new Node[]{named.apply(a,i(5)),s("x")}));
        eq(Value.display(run(first,var("r",n("GenericFunctionCall").t(first).c("typeArguments",n("IntType"),n("IntType")).c("arguments",named.apply(b,i(2)),named.apply(a,i(1))))).get("r")),"1");
        error("Type mismatch",()->run(first,var("r",n("GenericFunctionCall").t(first).c("typeArguments",n("IntType"),n("StringType")).c("arguments",named.apply(a,i(1)),named.apply(b,i(2))))));
        // a type argument that only the result mentions comes from where the value goes
        N r=n("TypeParameter").p("name","R");
        N none=n("FunctionDeclaration").p("name","none").c("typeParameters",r)
            .c("returnType",n("NullableType").c("baseType",type("TypeParameterType",r)))
            .c("expressionBody",n("NullLiteral").c("type",n("NullableType").c("baseType",type("TypeParameterType",r))));
        N slot=n("Parameter").p("name","slot").c("typeAnnotation",n("NullableType").c("baseType",n("IntType")));
        N take=n("FunctionDeclaration").p("name","take").c("params",slot).c("returnType",n("IntType")).c("expressionBody",i(9));
        java.util.function.Supplier<N> missing=()->n("FunctionCall").t(none);
        eq(run(none,take,var("x",n("FunctionCall").t(take).c("arguments",missing.get()))).get("x"),"9");
        eq(run(none,take,var("x",n("FunctionCall").t(take).c("arguments",named.apply(slot,missing.get())))).get("x"),"9");
        N held=n("MutableVariableDeclaration").p("name","held").c("typeAnnotation",n("NullableType").c("baseType",n("IntType"))).c("value",i(1));
        eq(run(none,held,n("AssignmentStatement").c("target",ref(held)).c("value",missing.get())).get("held"),"null");
        error("Cannot infer",()->run(none,var("x",missing.get())));
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase2NamedGenericResult"),"7");}
        System.out.println("PASS: "+assertions+" generic named argument assertions");
    }
}
