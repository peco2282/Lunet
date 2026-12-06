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
        // arrays
        java.util.function.Supplier<N> ints=()->n("ArrayType").c("elementType",n("IntType"));
        java.util.function.Supplier<N> strs=()->n("ArrayType").c("elementType",n("StringType"));
        java.util.function.Function<int[],N> lit=v->{N l=n("ArrayLiteral"); Node[] e=new Node[v.length]; for(int k=0;k<v.length;k++) e[k]=i(v[k]); return l.c("elements",e);};
        N sum=nat("sum","array.sum",n("IntType"),n("Parameter").p("name","a").c("typeAnnotation",ints.get()));
        eq(one(sum,lit.apply(new int[]{1,2,3})),"6"); eq(one(sum,lit.apply(new int[]{})),"0");
        error("Integer overflow",()->one(sum,lit.apply(new int[]{Integer.MAX_VALUE,1})));
        N amax=nat("amax","array.max",n("IntType"),n("Parameter").p("name","a").c("typeAnnotation",ints.get()));
        eq(one(amax,lit.apply(new int[]{4,9,2})),"9"); error("empty array",()->one(amax,lit.apply(new int[]{})));
        N mean=nat("mean","array.mean",n("IntType"),n("Parameter").p("name","a").c("typeAnnotation",ints.get()));
        eq(one(mean,lit.apply(new int[]{1,2,4})),"2");
        N take=nat("take","array.take",ints.get(),n("Parameter").p("name","a").c("typeAnnotation",ints.get()),intp("n"));
        eq(one(take,lit.apply(new int[]{5,6,7}),i(2)),"[5, 6]"); eq(one(take,lit.apply(new int[]{5}),i(9)),"[5]");
        N drop=nat("drop","array.drop",ints.get(),n("Parameter").p("name","a").c("typeAnnotation",ints.get()),intp("n"));
        eq(one(drop,lit.apply(new int[]{5,6,7}),i(2)),"[7]");
        N idx=nat("idx","array.indexOf",n("IntType"),n("Parameter").p("name","a").c("typeAnnotation",ints.get()),intp("x"));
        eq(one(idx,lit.apply(new int[]{5,6,7}),i(7)),"2"); eq(one(idx,lit.apply(new int[]{5}),i(1)),"-1");
        N rng=nat("rng","array.rangeOf",ints.get(),intp("a"),intp("b"));
        eq(one(rng,i(2),i(5)),"[2, 3, 4]"); error("out of range",()->one(rng,i(0),i(100000)));
        // strings
        N toInt=nat("toInt","string.toInt",n("IntType"),strp("s"));
        eq(one(toInt,s(" 42 ")),"42"); error("Not an Int",()->one(toInt,s("4x")));
        N cnt=nat("cnt","string.count",n("IntType"),strp("s"),strp("p"));
        eq(one(cnt,s("abababa"),s("aba")),"2"); error("non-empty part",()->one(cnt,s("a"),s("")));
        N words=nat("words","string.words",strs.get(),strp("s"));
        eq(one(words,s("  a  bc d ")),"[a, bc, d]"); eq(one(words,s("   ")),"[]");
        N lines=nat("lines","string.lines",strs.get(),strp("s"));
        eq(one(lines,s("x")),"[x]");
        // a declaration must use the registered types exactly
        error("parameter type",()->run(nat("x","array.sum",n("IntType"),n("Parameter").p("name","a").c("typeAnnotation",strs.get()))));
        error("parameter type",()->run(nat("x","array.sum",n("IntType"),intp("a"))));
        // random: the same seed gives the same value
        N next=nat("next","random.next",n("IntType"),intp("seed"));
        eq(Value.display(one(next,i(1))).equals(Value.display(one(next,i(1)))),true);
        N between=nat("between","random.between",n("IntType"),intp("seed"),intp("lo"),intp("hi"));
        for (int seed=1; seed<40; seed++) { int v=((Value.IntValue)one(between,i(seed),i(3),i(5))).value(); assertions++; if (v<3||v>5) throw new AssertionError("between "+v); }
        error("low <= high",()->one(between,i(1),i(5),i(2)));
        N shuffle=nat("shuffle","random.shuffle",ints.get(),intp("seed"),n("Parameter").p("name","a").c("typeAnnotation",ints.get()));
        eq(one(shuffle,i(7),lit.apply(new int[]{1,2,3,4,5})).toString().equals(one(shuffle,i(7),lit.apply(new int[]{1,2,3,4,5})).toString()),true);
        java.util.List<Value> shuffled=((Value.ArrayValue)one(shuffle,i(7),lit.apply(new int[]{1,2,3,4,5}))).values();
        assertions++; if (shuffled.stream().mapToInt(x->((Value.IntValue)x).value()).sum()!=15||shuffled.size()!=5) throw new AssertionError("shuffle keeps elements");
        // time
        N leap=nat("leap","time.isLeapYear",n("BoolType"),intp("y"));
        eq(one(leap,i(2024)),"true"); eq(one(leap,i(1900)),"false"); eq(one(leap,i(2000)),"true");
        N dim=nat("dim","time.daysInMonth",n("IntType"),intp("y"),intp("m"));
        eq(one(dim,i(2024),i(2)),"29"); eq(one(dim,i(2023),i(2)),"28"); error("Invalid date",()->one(dim,i(2023),i(13)));
        N dow=nat("dow","time.dayOfWeek",n("IntType"),intp("y"),intp("m"),intp("d"));
        eq(one(dow,i(2024),i(1),i(1)),"0"); eq(one(dow,i(2024),i(12),i(7)),"5"); error("Invalid date",()->one(dow,i(2023),i(2),i(30)));
        N between2=nat("db","time.daysBetween",n("IntType"),intp("a"),intp("b"),intp("c"),intp("d"),intp("e"),intp("f"));
        eq(one(between2,i(2024),i(1),i(1),i(2024),i(12),i(31)),"365");
        // function references: native and user functions become first-class values
        N refMax=n("FunctionReference").t(max);
        java.util.function.Supplier<N> fn2=()->n("FunctionType").c("parameterTypes",n("IntType"),n("IntType")).c("returnType",n("IntType"));
        N viaRef=var("f",refMax).c("typeAnnotation",fn2.get());
        eq(run(max,viaRef,var("v",n("FunctionValueCall").c("function",ref(viaRef)).c("arguments",i(3),i(8)))).get("v"),"8");
        error("Type mismatch",()->run(max,viaRef,var("v",n("FunctionValueCall").c("function",ref(viaRef)).c("arguments",i(3),s("x")))));
        N wrong=var("g",n("FunctionReference").t(max)).c("typeAnnotation",n("FunctionType").c("parameterTypes",n("IntType")).c("returnType",n("IntType")));
        error("Type mismatch",()->run(max,wrong));
        N sq=n("Parameter").p("name","x").c("typeAnnotation",n("IntType"));
        N square=n("FunctionDeclaration").p("name","square").c("params",sq).c("returnType",n("IntType")).c("expressionBody",n("BinaryExpression").p("operator","*").c("left",ref(sq)).c("right",ref(sq)));
        N userRef=var("h",n("FunctionReference").t(square));
        eq(run(square,userRef,var("v",n("FunctionValueCall").c("function",ref(userRef)).c("arguments",i(7)))).get("v"),"49");
        // a native reference works as an argument of array operations
        N isqrt2=nat("root","math.isqrt",n("IntType"),intp("a"));
        N mapped=var("m",n("ArrayMap").c("array",lit.apply(new int[]{4,9,16})).c("function",n("FunctionReference").t(isqrt2)));
        eq(run(isqrt2,mapped).get("m"),"[2, 3, 4]");
        N generic=n("FunctionDeclaration").p("name","id").c("typeParameters",n("TypeParameter").p("name","T")).c("params",intp("a")).c("returnType",n("IntType")).c("expressionBody",i(1));
        error("Generic functions",()->run(generic,var("r",n("FunctionReference").t(generic))));
        error("out-of-file",()->run(var("r",n("FunctionReference").t(max))));
        // declarations are checked before anything runs
        error("Unknown native function",()->run(nat("x","math.nope",n("IntType"))));
        error("parameter count",()->run(nat("x","math.max",n("IntType"),intp("a"))));
        error("parameter type",()->run(nat("x","math.max",n("IntType"),intp("a"),strp("b"))));
        error("return type",()->run(nat("x","math.max",n("StringType"),intp("a"),intp("b"))));
        error("cannot have a body",()->run(nat("x","math.max",n("IntType"),intp("a"),intp("b")).c("expressionBody",i(1))));
        // argument types are still checked at the call
        error("Type mismatch",()->one(max,i(1),s("no")));
        // a host can register its own function, and the standard set is unchanged
        NativeFunction triple=NativeLibrary.function("host.triple",List.of("Int"),"Int",a->new Value.IntValue(((Value.IntValue)a.get(0)).value()*3));
        N tr=nat("triple","host.triple",n("IntType"),intp("a"));
        Interpreter host=new Interpreter().withNatives(NativeLibrary.standard().with(triple));
        N call=var("v",fcall(tr,i(4)));
        eq(host.executeFile(n("File").c("statements",tr,call)).get("v"),"12");
        error("Unknown native function",()->run(tr,var("v",fcall(tr,i(4)))));
        try { NativeLibrary.standard().with(triple,triple); throw new AssertionError("duplicate"); } catch (IllegalArgumentException e) { assertions++; }
        System.out.println("PASS: "+assertions+" native function assertions");
    }
}
