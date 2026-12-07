import java.util.*;
import lunet.runtime.*;

public final class MethodReferenceRuntimeTest {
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
    private static N var0(Node parameter){return type("TypeParameterType",parameter);}
    private static N ct(Node declaration,Node... arguments){return type("ClassType",declaration).c("typeArguments",arguments);}
    private static N make(Node type,Node... arguments){return n("ClassConstruction").c("type",type).c("arguments",arguments);}
    private static N is(Node value,Node type){return n("TypeTestExpression").c("operand",value).c("type",type);}
    public static void main(String[] args) throws Exception {
        N t=tp("T");
        N current=n("MutableField").p("name","current").c("typeAnnotation",var0(t));
        N next=n("Parameter").p("name","next").c("typeAnnotation",var0(t));
        N get=n("MethodDeclaration").p("name","get").c("returnType",var0(t));
        N swap=n("MethodDeclaration").p("name","swap").c("params",next).c("returnType",var0(t));
        N cell=n("ClassDeclaration").p("name","Cell").c("typeParameters",t).c("fields",current).c("methods",get,swap);
        get.c("expressionBody",field(n("ThisExpression").c("type",ct(cell,var0(t))),current));
        swap.c("body",block(assign(n("ThisExpression").c("type",ct(cell,var0(t))),current,ref(next)),
                n("ReturnStatement").c("value",ref(next))));
        java.util.function.Function<Node[],N> fn=ts->n("FunctionType").c("parameterTypes",java.util.Arrays.copyOf(ts,ts.length-1)).c("returnType",ts[ts.length-1]);
        N c=var("c",make(ct(cell,n("IntType")),i(1)));
        N getRef=var("g",n("MethodReference").t(get).c("receiver",ref(c))).c("typeAnnotation",fn.apply(new Node[]{n("IntType")}));
        N callGet=var("r",n("FunctionValueCall").c("function",ref(getRef)).c("arguments"));
        eq(run(cell,c,getRef,callGet).get("r"),"1");
        // the reference is bound to the receiver object: later calls see its state
        N swapRef=var("s",n("MethodReference").t(swap).c("receiver",ref(c))).c("typeAnnotation",fn.apply(new Node[]{n("IntType"),n("IntType")}));
        N viaSwap=var("w",n("FunctionValueCall").c("function",ref(swapRef)).c("arguments",i(5)));
        eq(run(cell,c,swapRef,viaSwap,getRef,callGet).get("r"),"5");
        // reassigning the variable afterwards does not change the bound receiver
        N a=var("a",make(ct(cell,n("IntType")),i(10)));
        N b=var("b",make(ct(cell,n("IntType")),i(20)));
        N cur=n("MutableVariableDeclaration").p("name","cur").c("value",ref(a));
        N curRef=var("f",n("MethodReference").t(get).c("receiver",ref(cur)));
        N moveCur=n("AssignmentStatement").c("target",ref(cur)).c("value",ref(b));
        eq(run(cell,a,b,cur,curRef,moveCur,var("r",n("FunctionValueCall").c("function",ref(curRef)).c("arguments"))).get("r"),"10");
        // the class type argument is substituted into the signature
        N wrongType=var("h",n("MethodReference").t(get).c("receiver",ref(c))).c("typeAnnotation",fn.apply(new Node[]{n("StringType")}));
        error("Type mismatch",()->run(cell,c,wrongType));
        N wrongArg=var("x",n("FunctionValueCall").c("function",ref(getRef)).c("arguments",i(1)));
        error("argument count",()->run(cell,c,getRef,wrongArg));
        N badSwap=var("y",n("FunctionValueCall").c("function",ref(swapRef)).c("arguments",s("no")));
        error("Type mismatch",()->run(cell,c,swapRef,badSwap));
        // a method reference works as an array operation argument
        N p=n("Parameter").p("name","x").c("typeAnnotation",n("IntType"));
        N read=n("MethodDeclaration").p("name","read").c("params",p).c("returnType",n("IntType")).c("expressionBody",ref(p));
        N base=n("ClassDeclaration").p("name","Base").c("methods",read);
        N p2=n("Parameter").p("name","x").c("typeAnnotation",n("IntType"));
        N over=n("MethodDeclaration").p("name","read").c("params",p2).c("returnType",n("IntType"))
                .c("expressionBody",n("BinaryExpression").p("operator","+").c("left",ref(p2)).c("right",i(100))).t(read);
        N child=n("ClassDeclaration").p("name","Child").c("superType",type("ClassType",base)).c("methods",over);
        N obj=var("obj",n("ClassConstruction").c("type",type("ClassType",child)).c("arguments"));
        N mapped=var("m",n("ArrayMap").c("array",n("ArrayLiteral").c("elements",i(1),i(2))).c("function",n("MethodReference").t(read).c("receiver",ref(obj))));
        eq(run(base,child,obj,mapped).get("m"),"[101, 102]");
        // missing, null and foreign receivers and unsupported methods are rejected
        N missing=var("z",n("MethodReference").t(read));
        error("receiver",()->run(base,child,obj,missing));
        N nullable=var("n",n("NullLiteral").c("type",n("NullableType").c("baseType",type("ClassType",child))));
        error("receiver is null",()->run(base,child,nullable,var("z",n("MethodReference").t(read).c("receiver",ref(nullable)))));
        N foreign=n("MethodDeclaration").p("name","read").c("returnType",n("IntType")).c("expressionBody",i(7));
        N other=n("ClassDeclaration").p("name","Other").c("methods",foreign);
        error("does not belong",()->run(base,child,other,obj,var("z",n("MethodReference").t(foreign).c("receiver",ref(obj)))));
        // a generic method needs explicit type arguments, which are bound into the signature and the body
        N q=tp("Q");
        N qp=n("Parameter").p("name","v").c("typeAnnotation",var0(q));
        N generic=n("MethodDeclaration").p("name","id").c("typeParameters",q).c("params",qp).c("returnType",var0(q)).c("expressionBody",ref(qp));
        N gen=n("ClassDeclaration").p("name","Gen").c("methods",generic);
        N genObj=var("o",n("ClassConstruction").c("type",type("ClassType",gen)).c("arguments"));
        error("explicit type arguments",()->run(gen,genObj,var("z",n("MethodReference").t(generic).c("receiver",ref(genObj)))));
        N idInt=var("f",n("MethodReference").t(generic).c("receiver",ref(genObj)).c("typeArguments",n("IntType"))).c("typeAnnotation",fn.apply(new Node[]{n("IntType"),n("IntType")}));
        eq(run(gen,genObj,idInt,var("r",n("FunctionValueCall").c("function",ref(idInt)).c("arguments",i(7)))).get("r"),"7");
        error("Type mismatch",()->run(gen,genObj,idInt,var("r",n("FunctionValueCall").c("function",ref(idInt)).c("arguments",s("no")))));
        N idStr=var("f",n("MethodReference").t(generic).c("receiver",ref(genObj)).c("typeArguments",n("StringType"))).c("typeAnnotation",fn.apply(new Node[]{n("IntType"),n("IntType")}));
        error("Type mismatch",()->run(gen,genObj,idStr));
        error("count mismatch",()->run(gen,genObj,var("z",n("MethodReference").t(generic).c("receiver",ref(genObj)).c("typeArguments",n("IntType"),n("IntType")))));
        // the same works through a generic class receiver and a safe reference
        N safeObj=var("sr",n("SafeMethodReference").t(generic).c("receiver",ref(genObj)).c("typeArguments",n("IntType")));
        eq(run(gen,genObj,safeObj,var("r",n("SafeFunctionValueCall").c("function",ref(safeObj)).c("arguments",i(3)))).get("r"),"3");
        // a safe reference of a null receiver is a null function value; a plain one is rejected
        N nullGen=var("ng",n("NullLiteral").c("type",n("NullableType").c("baseType",type("ClassType",gen))));
        N nullRef=var("nr",n("SafeMethodReference").t(generic).c("receiver",ref(nullGen)).c("typeArguments",n("IntType")));
        Value nv=run(gen,nullGen,nullRef).get("nr"); eq(nv,"null");
        eq(((Value.NullValue)nv).baseType().kind(),"FunctionType");
        eq(run(gen,nullGen,nullRef,var("r",n("SafeFunctionValueCall").c("function",ref(nullRef)).c("arguments",i(3)))).get("r"),"null");
        error("receiver is null",()->run(gen,nullGen,var("z",n("MethodReference").t(generic).c("receiver",ref(nullGen)).c("typeArguments",n("IntType")))));
        N foreignSafe=var("fs",n("SafeMethodReference").t(foreign).c("receiver",ref(nullGen)));
        error("does not belong",()->run(base,child,other,gen,nullGen,foreignSafe));
        // a lambda receiver: the single abstract method and a default method keep their captured state
        N input=n("Parameter").p("name","input").c("typeAnnotation",n("IntType"));
        N apply=n("AbstractMethodDeclaration").p("name","apply").c("params",input).c("returnType",n("IntType"));
        N twice=n("MethodDeclaration").p("name","twice").c("params",n("Parameter").p("name","w").c("typeAnnotation",n("IntType"))).c("returnType",n("IntType"));
        N functional=n("FunctionalInterfaceDeclaration").p("name","IntTransform").c("methods",apply,twice);
        N cap=n("MutableVariableDeclaration").p("name","captured").c("value",i(2));
        N lp=n("Parameter").p("name","input").c("typeAnnotation",n("IntType"));
        N lambdaBody=n("LambdaBody").c("params",lp).c("returnType",n("IntType")).c("expressionBody",add(ref(lp),ref(cap)));
        N lam=var("lam",n("LambdaExpression").c("type",type("InterfaceType",functional)).c("implementation",lambdaBody));
        Node tw=twice.children("params").get(0);
        twice.c("expressionBody",call(n("ThisExpression").c("type",type("InterfaceType",functional)),apply,call(n("ThisExpression").c("type",type("InterfaceType",functional)),apply,ref(tw))));
        N applyRef=var("ar",n("MethodReference").t(apply).c("receiver",ref(lam))).c("typeAnnotation",fn.apply(new Node[]{n("IntType"),n("IntType")}));
        N move=n("AssignmentStatement").c("target",ref(cap)).c("value",i(9));
        eq(run(functional,cap,lam,applyRef,move,var("r",n("FunctionValueCall").c("function",ref(applyRef)).c("arguments",i(3)))).get("r"),"12");
        N twiceRef=var("tr",n("MethodReference").t(twice).c("receiver",ref(lam)));
        eq(run(functional,cap,lam,twiceRef,var("r",n("FunctionValueCall").c("function",ref(twiceRef)).c("arguments",i(3)))).get("r"),"7");
        N foreignLam=var("fl",n("MethodReference").t(foreign).c("receiver",ref(lam)));
        error("does not belong",()->run(base,child,other,functional,cap,lam,foreignLam));
        N dflt=n("Parameter").p("name","d").c("typeAnnotation",n("IntType")).c("defaultValue",i(1));
        N withDefault=n("MethodDeclaration").p("name","dd").c("params",dflt).c("returnType",n("IntType")).c("expressionBody",i(1));
        N dd=n("ClassDeclaration").p("name","Dd").c("methods",withDefault);
        N ddObj=var("o",n("ClassConstruction").c("type",type("ClassType",dd)).c("arguments"));
        error("defaults",()->run(dd,ddObj,var("z",n("MethodReference").t(withDefault).c("receiver",ref(ddObj)))));
        // omitted type arguments are inferred from the expected function type
        N inferId=var("f",n("MethodReference").t(generic).c("receiver",ref(genObj))).c("typeAnnotation",fn.apply(new Node[]{n("StringType"),n("StringType")}));
        eq(run(gen,genObj,inferId,var("r",n("FunctionValueCall").c("function",ref(inferId)).c("arguments",s("ok")))).get("r"),"ok");
        N mappedGeneric=var("m",n("ArrayMap").c("array",n("ArrayLiteral").c("elements",i(4),i(5))).c("function",n("MethodReference").t(generic).c("receiver",ref(genObj))));
        eq(run(gen,genObj,mappedGeneric).get("m"),"[4, 5]");
        N conflict=var("f",n("MethodReference").t(generic).c("receiver",ref(genObj))).c("typeAnnotation",fn.apply(new Node[]{n("StringType"),n("IntType")}));
        error("Type mismatch",()->run(gen,genObj,conflict));
        error("expected function type",()->run(gen,genObj,var("z",n("MethodReference").t(generic).c("receiver",ref(genObj)))));
        // unbound references take the receiver as the first argument and dispatch on it
        N unbound=var("u",n("UnboundMethodReference").t(read).c("type",type("ClassType",base))).c("typeAnnotation",fn.apply(new Node[]{type("ClassType",base),n("IntType"),n("IntType")}));
        N baseObj=var("bo",n("ClassConstruction").c("type",type("ClassType",base)).c("arguments"));
        eq(run(base,child,baseObj,unbound,var("r",n("FunctionValueCall").c("function",ref(unbound)).c("arguments",ref(baseObj),i(1)))).get("r"),"1");
        eq(run(base,child,obj,unbound,var("r",n("FunctionValueCall").c("function",ref(unbound)).c("arguments",ref(obj),i(1)))).get("r"),"101");
        error("Type mismatch",()->run(base,child,genObj,gen,unbound,var("r",n("FunctionValueCall").c("function",ref(unbound)).c("arguments",ref(genObj),i(1)))));
        error("argument count",()->run(base,child,obj,unbound,var("r",n("FunctionValueCall").c("function",ref(unbound)).c("arguments",ref(obj)))));
        // class type arguments are part of the referenced type, and the reference works with array operations
        N cellGet=n("UnboundMethodReference").t(get).c("type",ct(cell,n("IntType")));
        N gets=var("g",n("ArrayMap").c("array",n("ArrayLiteral").c("elements",ref(a),ref(b))).c("function",cellGet));
        eq(run(cell,a,b,gets).get("g"),"[10, 20]");
        error("Type argument count",()->run(cell,var("z",n("UnboundMethodReference").t(get).c("type",ct(cell)))));
        error("does not belong",()->run(base,child,cell,var("z",n("UnboundMethodReference").t(get).c("type",type("ClassType",base)))));
        // an unbound generic method infers its argument behind the receiver
        N unboundId=var("u",n("UnboundMethodReference").t(generic).c("type",type("ClassType",gen))).c("typeAnnotation",fn.apply(new Node[]{type("ClassType",gen),n("IntType"),n("IntType")}));
        eq(run(gen,genObj,unboundId,var("r",n("FunctionValueCall").c("function",ref(unboundId)).c("arguments",ref(genObj),i(6)))).get("r"),"6");
        System.out.println("PASS: " + assertions + " method reference assertions");
    }
}
