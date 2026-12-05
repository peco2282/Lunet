import java.util.*;
import lunet.runtime.*;

/** Structural function types, variance, contextual lambda typing and lexical capture. */
public final class FunctionValueRuntimeTest {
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
    public static void main(String[] args) throws Exception {
        N p=n("Parameter").p("name","x");
        N plus=n("BinaryExpression").p("operator","+").c("left",ref(p)).c("right",i(1));
        N implementation=body(plus,p),l=lambda(ft(type("Int"),type("Int")),implementation),f=val("f",l);
        eq(run(f,val("v",invoke(ref(f),i(4)))).get("v"),"5");
        eq(run(f,val("v",invoke(ref(f),i(8)))).get("v"),"9");
        error("count",()->run(f,val("v",invoke(ref(f)))));
        error("Type mismatch",()->run(f,val("v",invoke(ref(f),s("bad")))));
        l.c("type");f.c("typeAnnotation",ft(type("Int"),type("Int")));
        eq(run(f,val("v",invoke(ref(f),i(5)))).get("v"),"6");
        f.c("typeAnnotation");p.c("typeAnnotation",type("Int"));
        eq(run(f,val("v",invoke(ref(f),i(6)))).get("v"),"7");
        p.c("typeAnnotation");error("Cannot infer lambda parameter",()->run(f));
        N broadParam=param("value",type("Any"));
        N broad=lambda(ft(type("Int"),type("Any")),body(i(7),broadParam));
        N viewed=val("viewed",broad).c("typeAnnotation",ft(type("Any"),type("Int")));
        eq(run(viewed,val("v",invoke(ref(viewed),i(4)))).get("v"),"7");
        error("Type mismatch",()->run(viewed,val("v",invoke(ref(viewed),s("rejected by declared signature")))));
        N narrowParam=param("value",type("Int"));
        N narrow=lambda(ft(type("Int"),type("Int")),body(ref(narrowParam),narrowParam));
        error("Type mismatch",()->run(val("bad",narrow).c("typeAnnotation",ft(type("Int"),type("Any")))));
        N broadResult=lambda(ft(type("Any"),type("Any")),body(ref(broadParam),broadParam));
        error("Type mismatch",()->run(val("bad",broadResult).c("typeAnnotation",ft(type("Int"),type("Int")))));
        N nullableParam=param("value",nullable(type("Any")));
        N nullableInput=lambda(ft(type("Int"),nullable(type("Any"))),body(i(2),nullableParam));
        N nullableView=val("f",nullableInput).c("typeAnnotation",ft(nullable(type("Int")),type("Int")));
        eq(run(nullableView,val("v",invoke(ref(nullableView),i(1)))).get("v"),"2");
        error("Type mismatch",()->run(val("bad",broad).c("typeAnnotation",ft(type("Int"),nullable(type("Any"))))));
        N captured=val("captured",i(3));N closure=val("closure",lambda(null,body(ref(captured))));
        N shadow=param("captured",type("Int"));N caller=n("FunctionDeclaration").p("name","caller").c("params",shadow).c("returnType",type("Int")).c("expressionBody",invoke(ref(closure)));
        eq(run(captured,closure,caller,val("v",n("FunctionCall").t(caller).c("arguments",i(99)))).get("v"),"3");
        N expected=n("Parameter").p("name","fn").c("typeAnnotation",ft(type("Int"),type("Int")));
        N apply=n("FunctionDeclaration").p("name","apply").c("params",expected).c("returnType",type("Int")).c("expressionBody",invoke(ref(expected),i(10)));
        p.c("typeAnnotation");l.c("type");
        eq(run(apply,val("v",n("FunctionCall").t(apply).c("arguments",l))).get("v"),"11");
        N callback=param("callback",ft(type("Int"),type("Int")));
        N higher=val("higher",lambda(null,body(invoke(ref(callback),i(12)),callback)));
        eq(run(higher,val("v",invoke(ref(higher),l))).get("v"),"13");
        N block=n("LambdaBody").p("name","block").c("body",n("Block").c("statements",n("ReturnStatement").c("value",i(14))));
        N blockValue=val("block",lambda(ft(type("Int")),block));
        eq(run(blockValue,val("v",invoke(ref(blockValue)))).get("v"),"14");
        block.c("body",n("Block").c("statements",n("ReturnStatement").c("value",s("wrong"))));
        error("Type mismatch",()->run(blockValue,val("v",invoke(ref(blockValue)))));
        block.c("body",n("Block"));error("without return",()->run(blockValue,val("v",invoke(ref(blockValue)))));
        error("Expected function",()->run(val("v",invoke(i(1)))));
        error("signature mismatch",()->run(val("v",lambda(ft(type("String")),body(i(1))))));
        N inferred=val("inferred",lambda(null,body(i(15))));
        eq(run(inferred,val("v",invoke(ref(inferred)))).get("v"),"15");
        eq(p.child("typeAnnotation")==null,"true");
        N t=tp("T"),u=tp("U");
        N input=param("input",tt(t)), transform=param("transform",ft(tt(u),tt(t)));
        N map=n("FunctionDeclaration").p("name","mapValue").c("typeParameters",t,u)
            .c("params",input,transform).c("returnType",tt(u))
            .c("expressionBody",invoke(ref(transform),ref(input)));
        N x=n("Parameter").p("name","x");
        N identity=lambda(null,body(ref(x),x));
        eq(run(map,val("v",n("FunctionCall").t(map).c("arguments",i(21),identity))).get("v"),"21");
        eq(run(map,val("v",n("FunctionCall").t(map).c("arguments",s("generic"),identity))).get("v"),"generic");
        N constant=lambda(null,body(s("mapped"),x));
        eq(run(map,val("v",n("FunctionCall").t(map).c("arguments",i(21),constant))).get("v"),"mapped");
        eq(run(map,val("v",n("GenericFunctionCall").t(map).c("typeArguments",type("Int"),type("String")).c("arguments",i(21),constant))).get("v"),"mapped");
        N reverse=n("FunctionDeclaration").p("name","reverse").c("typeParameters",t,u)
            .c("params",transform,input).c("returnType",tt(u))
            .c("expressionBody",invoke(ref(transform),ref(input)));
        eq(run(reverse,val("v",n("FunctionCall").t(reverse).c("arguments",identity,i(22)))).get("v"),"22");
        N ftParam=param("f",ft(tt(t),tt(t)));
        N keep=n("FunctionDeclaration").p("name","keep").c("typeParameters",t).c("params",ftParam)
            .c("returnType",ft(tt(t),tt(t))).c("expressionBody",ref(ftParam));
        N annotated=param("x",type("Int"));
        N kept=val("kept",n("FunctionCall").t(keep).c("arguments",lambda(null,body(ref(annotated),annotated))));
        eq(run(keep,kept,val("v",invoke(ref(kept),i(23)))).get("v"),"23");
        error("infer",()->run(keep,val("bad",n("FunctionCall").t(keep).c("arguments",identity))));
        eq(x.child("typeAnnotation")==null,"true");
        N capturedT=tp("T"),capturedParam=param("value",tt(capturedT));
        N make=n("FunctionDeclaration").p("name","make").c("typeParameters",capturedT)
            .c("params",capturedParam).c("returnType",ft(tt(capturedT)))
            .c("expressionBody",lambda(null,body(ref(capturedParam))));
        N made=val("made",n("FunctionCall").t(make).c("arguments",s("captured generic")));
        eq(run(make,made,val("v",invoke(ref(made)))).get("v"),"captured generic");
        N callableT=tp("F").c("upperBound",ft(type("Int"),type("Int"))),callable=param("fn",tt(callableT));
        N bounded=n("FunctionDeclaration").p("name","bounded").c("typeParameters",callableT)
            .c("params",callable).c("returnType",type("Int")).c("expressionBody",invoke(ref(callable),i(24)));
        eq(run(bounded,val("v",n("FunctionCall").t(bounded).c("arguments",lambda(null,body(ref(annotated),annotated))))).get("v"),"24");
        if(args.length>0){
            var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase2FunctionResult"),"42");
            eq(saved.get("phase2ClosureResult"),"40");
            eq(saved.get("phase2FunctionMapped"),"25");
            eq(saved.get("phase2FunctionMappedString"),"function inference");
            eq(saved.get("phase2VarianceResult"),"7");
        }
        System.out.println("PASS: "+checks+" function value runtime assertions");
    }
}
