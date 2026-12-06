import java.util.*;
import lunet.runtime.*;

public final class NativeLibraryRuntimeTest {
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
    private static N intp(String name){return n("Parameter").p("name",name).c("typeAnnotation",n("IntType"));}
    private static N strp(String name){return n("Parameter").p("name",name).c("typeAnnotation",n("StringType"));}
    private static N nat(String name,String symbol,Node result,Node... params){
        return n("NativeFunctionDeclaration").p("name",name).p("symbol",symbol).c("params",params).c("returnType",result);
    }
    private static N fcall(Node f,Node... args){return n("FunctionCall").t(f).c("arguments",args);}
    private static Value one(Node f,Node... args){return run(f,var("v",fcall(f,args))).get("v");}
    public static void main(String[] args) {
        N max=nat("max","math.max",n("IntType"),intp("a"),intp("b"));
        eq(one(max,i(3),i(9)),"9");
        N pow=nat("pow","math.pow",n("IntType"),intp("a"),intp("b"));
        eq(one(pow,i(2),i(10)),"1024"); eq(one(pow,i(-2),i(3)),"-8"); eq(one(pow,i(0),i(0)),"1"); eq(one(pow,i(-1),i(1000000001)),"-1");
        error("Integer overflow",()->one(pow,i(2),i(40)));
        error("non-negative exponent",()->one(pow,i(2),i(-1)));
        N clamp=nat("clamp","math.clamp",n("IntType"),intp("v"),intp("lo"),intp("hi"));
        eq(one(clamp,i(15),i(0),i(10)),"10"); eq(one(clamp,i(-4),i(0),i(10)),"0");
        error("lower <= upper",()->one(clamp,i(1),i(5),i(2)));
        N gcd=nat("gcd","math.gcd",n("IntType"),intp("a"),intp("b"));
        eq(one(gcd,i(12),i(-18)),"6"); eq(one(gcd,i(0),i(7)),"7");
        N isqrt=nat("isqrt","math.isqrt",n("IntType"),intp("a"));
        eq(one(isqrt,i(99)),"9"); error("non-negative",()->one(isqrt,i(-1)));
        N pad=nat("pad","string.padStart",n("StringType"),strp("s"),intp("w"),strp("f"));
        eq(one(pad,s("7"),i(3),s("0")),"007"); eq(one(pad,s("12345"),i(3),s("0")),"12345"); eq(one(pad,s("a"),i(5),s("xy")),"xyxya");
        error("non-empty fill",()->one(pad,s("7"),i(3),s("")));
        N rev=nat("rev","string.reverse",n("StringType"),strp("s"));
        eq(one(rev,s("abc")),"cba");
        N digits=nat("digits","string.isDigits",n("BoolType"),strp("s"));
        eq(one(digits,s("123")),"true"); eq(one(digits,s("12a")),"false"); eq(one(digits,s("")),"false");
        // declarations are checked before anything runs
        error("Unknown native function",()->run(nat("x","math.nope",n("IntType"))));
        error("parameter count",()->run(nat("x","math.max",n("IntType"),intp("a"))));
        error("parameter type",()->run(nat("x","math.max",n("IntType"),intp("a"),strp("b"))));
        error("return type",()->run(nat("x","math.max",n("StringType"),intp("a"),intp("b"))));
        error("cannot have a body",()->run(nat("x","math.max",n("IntType"),intp("a"),intp("b")).c("expressionBody",i(1))));
        // argument types are still checked at the call
        error("Type mismatch",()->one(max,i(1),s("no")));
        // a host can register its own function, and the standard set is unchanged
        NativeFunction triple=NativeLibrary.function("host.triple",List.of("IntType"),"IntType",a->new Value.IntValue(((Value.IntValue)a.get(0)).value()*3));
        N tr=nat("triple","host.triple",n("IntType"),intp("a"));
        Interpreter host=new Interpreter().withNatives(NativeLibrary.standard().with(triple));
        N call=var("v",fcall(tr,i(4)));
        eq(host.executeFile(n("File").c("statements",tr,call)).get("v"),"12");
        error("Unknown native function",()->run(tr,var("v",fcall(tr,i(4)))));
        try { NativeLibrary.standard().with(triple,triple); throw new AssertionError("duplicate"); } catch (IllegalArgumentException e) { assertions++; }
        System.out.println("PASS: "+assertions+" native function assertions");
    }
}
