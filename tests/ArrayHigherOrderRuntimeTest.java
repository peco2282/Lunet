import java.util.*;
import lunet.runtime.*;

public final class ArrayHigherOrderRuntimeTest {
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
    private static N p(String name){return n("Parameter").p("name",name);}
    private static N lambda(N param,Node body){return n("FunctionLambdaExpression").c("implementation",n("LambdaBody").c("params",param).c("expressionBody",body));}
    private static N array(Node... values){return n("ArrayLiteral").c("elements",values);}
    private static N map(Node array,Node fn){return n("ArrayMap").c("array",array).c("function",fn);}
    private static N filter(Node array,Node fn){return n("ArrayFilter").c("array",array).c("function",fn);}
    private static N times(Node a,Node b){return n("BinaryExpression").p("operator","*").c("left",a).c("right",b);}
    private static N greater(Node a,Node b){return n("ComparisonExpression").p("operator",">").c("left",a).c("right",b);}
    private static N lambda2(N a,N b,Node body){return n("FunctionLambdaExpression").c("implementation",n("LambdaBody").c("params",a,b).c("expressionBody",body));}
    private static N op(String kind,Node array,Node fn){return n(kind).c("array",array).c("function",fn);}
    private static N fold(Node array,Node initial,Node fn){return n("ArrayFold").c("array",array).c("initial",initial).c("function",fn);}
    public static void main(String[] args) throws Exception {
        N x=p("x");
        eq(run(var("r",map(array(i(1),i(2),i(3)),lambda(x,times(ref(x),i(10)))))).get("r"),"[10, 20, 30]");
        N y=p("y");
        eq(run(var("r",filter(array(i(1),i(2),i(3)),lambda(y,greater(ref(y),i(1)))))).get("r"),"[2, 3]");
        N a=p("a"),b=p("b");
        eq(run(var("r",map(filter(array(i(1),i(2),i(3)),lambda(a,greater(ref(a),i(1)))),lambda(b,times(ref(b),ref(b)))))).get("r"),"[4, 9]");
        // the element type may change, the source is untouched, and outer values are captured
        N factor=var("factor",i(2));
        N nums=var("nums",array(i(1),i(2)));
        N z=p("z");
        var result=run(factor,nums,var("r",map(ref(nums),lambda(z,s("v")))));
        eq(result.get("r"),"[v, v]");eq(result.get("nums"),"[1, 2]");
        N w=p("w");
        eq(run(factor,var("r",map(array(i(4)),lambda(w,times(ref(w),ref(factor)))))).get("r"),"[8]");
        N bad=p("bad");
        error("",()->run(var("r",filter(array(i(1)),lambda(bad,ref(bad))))));
        N q=p("q");
        error("",()->run(var("r",map(i(1),lambda(q,ref(q))))));
        for(String[] row:new String[][]{{"ArrayAny","1","true"},{"ArrayAny","9","false"},{"ArrayAll","0","true"},{"ArrayAll","1","false"}}){
            N v=p("v");
            eq(run(var("r",op(row[0],array(i(1),i(2),i(3)),lambda(v,greater(ref(v),i(Integer.parseInt(row[1]))))))).get("r"),row[2]);
        }
        N e=p("e");
        eq(run(var("r",op("ArrayFind",array(i(1),i(2),i(3)),lambda(e,greater(ref(e),i(1)))))).get("r"),"2");
        N m=p("m");
        eq(run(var("r",op("ArrayFind",array(i(1)),lambda(m,greater(ref(m),i(5)))))).get("r"),"null");
        N acc=p("acc"),item=p("item");
        eq(run(var("r",fold(array(i(1),i(2),i(3)),i(0),lambda2(acc,item,add(ref(acc),ref(item)))))).get("r"),"6");
        N text=p("text"),num=p("num");
        eq(run(var("r",fold(array(i(1),i(2)),s(">"),lambda2(text,num,
            n("StringTemplate").c("parts",n("TemplateExpression").c("expression",ref(text)),n("TemplateExpression").c("expression",ref(num))))))).get("r"),">12");
        N one=p("one");
        error("parameter count",()->run(var("r",fold(array(i(1)),i(0),lambda(one,ref(one))))));
        // any stops at the first match: the division by zero for later elements is never evaluated
        N d=p("d");
        eq(run(var("r",op("ArrayAny",array(i(1),i(0)),lambda(d,greater(n("BinaryExpression").p("operator","/").c("left",i(1)).c("right",ref(d)),i(0)))))).get("r"),"true");
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase4Mapped"),"[10, 20, 30, 40]");eq(saved.get("phase4Filtered"),"[3, 4]");eq(saved.get("phase4Chained"),"[9, 16]");
            eq(saved.get("phase4Any"),"true");eq(saved.get("phase4All"),"false");eq(saved.get("phase4Found"),"3");eq(saved.get("phase4Sum"),"10");}
        System.out.println("PASS: "+assertions+" array higher-order assertions");
    }
}
