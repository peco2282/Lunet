import java.util.*;
import lunet.runtime.*;

/** Nullable function calls: short circuit, declared signatures and higher-order inference. */
public final class SafeFunctionRuntimeTest {
    private static int checks;
    private static final class N implements Node {
        final String kind; final Map<String,String> props=new HashMap<>();
        final Map<String,List<Node>> children=new HashMap<>(); Node target;
        N(String kind){this.kind=kind;}
        N p(String name,String value){props.put(name,value);return this;}
        N c(String role,Node... nodes){children.put(role,List.of(nodes));return this;}
        N t(Node node){target=node;return this;}
        public String kind(){return kind;}
        public String property(String name){return props.get(name);}
        public List<Node> children(String role){return children.getOrDefault(role,List.of());}
        public Node target(){return target;}
    }
    static N n(String kind){return new N(kind);}
    static N type(String kind){return n(kind+"Type");}
    static N i(int value){return n("IntLiteral").p("value",""+value);}
    static N s(String value){return n("StringLiteral").p("value",value);}
    static N ref(Node target){return n("VariableReference").t(target);}
    static N tp(String name){return n("TypeParameter").p("name",name);}
    static N tt(Node target){return n("TypeParameterType").t(target);}
    static N param(String name,Node type){return n("Parameter").p("name",name).c("typeAnnotation",type);}
    static N val(String name,Node value){return n("VariableDeclaration").p("name",name).c("value",value);}
    static N call(Node fn,Node type,Node... args){return n("GenericFunctionCall").t(fn).c("typeArguments",type).c("arguments",args);}
    static N function(String name,Node t,Node p,Node result){return n("FunctionDeclaration").p("name",name).c("typeParameters",t).c("params",p).c("returnType",tt(t)).c("expressionBody",result);}
    static N nullable(Node t){return n("NullableType").c("baseType",t);}
    static N nil(Node t){return n("NullLiteral").c("type",nullable(t));}
    static Map<String,Value> run(Node... nodes){return new Interpreter().executeFile(n("File").c("statements",nodes));}
    static void eq(Object actual,String expected){checks++;String result=actual instanceof Value v?Value.display(v):String.valueOf(actual);if(!result.equals(expected))throw new AssertionError(result+" != "+expected);}
    static void error(String text,Runnable action){checks++;try{action.run();}catch(RuntimeError e){if(e.getMessage().contains(text))return;throw new AssertionError(e);}throw new AssertionError("Expected "+text);}
    static N ft(Node result, Node... parameters) { return n("FunctionType").c("parameterTypes",parameters).c("returnType",result); }
    static N lambda(Node type, Node implementation) { N result=n("FunctionLambdaExpression").c("implementation",implementation);if(type!=null)result.c("type",type);return result; }
    static N body(Node expression, Node... parameters) { return n("LambdaBody").p("name","lambda").c("params",parameters).c("expressionBody",expression); }
    static N invoke(Node fn, Node... arguments) {return n("FunctionValueCall").c("function",fn).c("arguments",arguments);}
    static N safe(Node fn,Node...args){return n("SafeFunctionValueCall").c("function",fn).c("arguments",args);}
    public static void main(String[] args) throws Exception {
        N p=param("x",type("Int"));
        N f=val("f",lambda(null,body(ref(p),p))).c("typeAnnotation",nullable(ft(type("Int"),type("Int"))));
        eq(run(f,val("v",safe(ref(f),i(42)))).get("v"),"42");
        error("Expected function type",()->run(f,val("v",invoke(ref(f),i(42)))));
        error("Type mismatch",()->run(f,val("v",safe(ref(f),s("bad")))));
        error("count",()->run(f,val("v",safe(ref(f)))));
        N absent=val("absent",nil(ft(type("Int"),type("Int"))));
        N divide=n("BinaryExpression").p("operator","/").c("left",i(1)).c("right",i(0));
        Value missing=run(absent,val("v",safe(ref(absent),divide))).get("v");eq(missing,"null");
        eq(((Value.NullValue)missing).baseType().kind(),"IntType");
        N nested=val("nested",nil(ft(nullable(type("String")))));
        Value normalized=run(nested,val("v",safe(ref(nested)))).get("v");
        eq(((Value.NullValue)normalized).baseType().kind(),"StringType");
        error("Expected function type",()->run(val("bad",safe(nil(type("Int"))))));
        N counter=n("MutableVariableDeclaration").p("name","counter").c("value",i(0));
        N bump=n("AssignmentStatement").c("target",ref(counter)).c("value",n("BinaryExpression").p("operator","+").c("left",ref(counter)).c("right",i(1)));
        N factory=n("FunctionDeclaration").p("name","factory").c("returnType",nullable(ft(type("Int"),type("Int"))))
            .c("body",n("Block").c("statements",bump,n("ReturnStatement").c("value",ref(f))));
        var result=run(counter,f,factory,val("v",safe(n("FunctionCall").t(factory),i(9))));
        eq(result.get("counter"),"1");eq(result.get("v"),"9");
        factory.c("body",n("Block").c("statements",bump,n("ReturnStatement").c("value",nil(ft(type("Int"),type("Int"))))));
        result=run(counter,factory,val("v",safe(n("FunctionCall").t(factory),divide)));
        eq(result.get("counter"),"1");eq(result.get("v"),"null");
        N callback=param("fn",ft(type("Int"),type("Int")));
        N higher=val("higher",lambda(null,body(invoke(ref(callback),i(12)),callback)))
            .c("typeAnnotation",nullable(ft(type("Int"),ft(type("Int"),type("Int")))));
        N x=n("Parameter").p("name","x");
        eq(run(higher,val("v",safe(ref(higher),lambda(null,body(ref(x),x))))).get("v"),"12");
        N t=tp("T"),v=param("v",tt(t));N identity=function("identity",t,v,ref(v));
        N inferred=val("inferred",n("FunctionCall").t(identity).c("arguments",safe(ref(f),i(4))));
        eq(run(f,identity,inferred).get("inferred"),"4");
        t.c("upperBound",type("Any"));
        error("non-null Any bound",()->run(f,identity,inferred));
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase2SafeFunctionPresent"),"43");
            eq(saved.get("phase2SafeFunctionMissing"),"null");
            eq(saved.get("phase2SafeFunctionLambda"),"12");
        }
        System.out.println("PASS: "+checks+" safe function runtime assertions");
    }
}
