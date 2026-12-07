import java.util.*;
import lunet.runtime.*;

/** Explicit generic function instantiation, including independent and recursive calls. */
public final class GenericRuntimeTest {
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
    public static void main(String[] args) throws Exception {
        N t=tp("T"),p=param("value",tt(t)); N identity=function("identity",t,p,ref(p));
        Map<String,Value> independent=run(identity,val("a",call(identity,type("Int"),i(7))),val("b",call(identity,type("String"),s("text"))),val("c",call(identity,type("Int"),i(9))));
        eq(independent.get("a"),"7");eq(independent.get("b"),"text");eq(independent.get("c"),"9");
        eq(p.child("typeAnnotation").target()==t,"true");eq(identity.child("returnType").target()==t,"true");
        eq(run(identity,val("v",call(identity,nullable(type("Int")),nil(type("Int"))))).get("v"),"null");
        eq(run(identity,val("v",call(identity,nullable(type("Int")),i(5)))).get("v"),"5");
        eq(run(identity,val("v",call(identity,type("Any"),s("wide")))).get("v"),"wide");
        eq(run(identity,val("v",call(identity,nullable(type("Any")),nil(type("Int"))))).get("v"),"null");
        eq(run(identity,val("v",call(identity,type("Array").c("elementType",type("Int")),n("ArrayLiteral").c("elements",i(1),i(2))))).get("v"),"[1, 2]");
        eq(run(identity,val("v",n("ArrayLiteral").c("elements",call(identity,type("Any"),i(1)),call(identity,type("Any"),s("two"))))).get("v"),"[1, two]");
        error("Type mismatch",()->run(identity,val("v",call(identity,type("Int"),s("bad")))));
        error("Type mismatch",()->run(identity,val("v",call(identity,type("Any"),nil(type("Int"))))));
        error("count",()->run(identity,val("v",call(identity,type("Int")).c("typeArguments"))));
        error("count",()->run(identity,val("v",call(identity,type("Int"),i(1)).c("typeArguments",type("Int"),type("String")))));
        error("parameter count",()->run(identity,val("v",call(identity,type("Int")))));
        eq(run(identity,val("v",n("FunctionCall").t(identity).c("arguments",i(1)))).get("v"),"1");
        eq(run(identity,val("v",call(identity,type("Int"),n("NamedArgument").t(p).c("value",i(1))))).get("v"),"1");
        N u=tp("T"),q=param("value",tt(u));N forward=function("forward",u,q,call(identity,tt(u),ref(q)));
        eq(run(identity,forward,val("v",call(forward,type("String"),s("nested")))).get("v"),"nested");
        eq(run(identity,forward,val("v",call(forward,type("Int"),i(17)))).get("v"),"17");
        eq(run(forward,identity,val("v",call(forward,type("Int"),i(18)))).get("v"),"18");
        error("Type mismatch",()->run(identity,val("v",call(identity,nullable(type("Int")),nil(type("String"))))));
        forward.c("expressionBody",call(identity,tt(t),ref(q)));
        error("scope",()->run(identity,forward,val("v",call(forward,type("Int"),i(1)))));
        forward.c("expressionBody",s("bad"));
        error("Type mismatch",()->run(forward,val("v",call(forward,type("Int"),i(1)))));
        N r=tp("R"),v=param("value",tt(r)),count=param("count",type("Int"));N recursive=function("recursive",r,v,ref(v)).c("params",v,count);
        recursive.c("expressionBody").c("body",n("Block").c("statements",
            n("IfStatement").c("condition",n("ComparisonExpression").p("operator",">").c("left",ref(count)).c("right",i(0))).c("body",n("Block").c("statements",
                n("ReturnStatement").c("value",call(recursive,tt(r),ref(v),n("BinaryExpression").p("operator","-").c("left",ref(count)).c("right",i(1)))))),
            n("ReturnStatement").c("value",ref(v))));
        eq(run(recursive,val("v",call(recursive,type("String"),s("recursive"),i(4)))).get("v"),"recursive");
        // generic functions take defaults, with explicit or inferred type arguments
        p.c("defaultValue",i(7));
        eq(run(identity,val("v",call(identity,type("Int")))).get("v"),"7");
        eq(run(identity,val("v",call(identity,type("Int"),i(1)))).get("v"),"1");
        error("Type mismatch",()->run(identity,val("v",call(identity,type("String")))));
        p.c("defaultValue");
        N a=tp("A"),b=tp("B"),first=param("first",tt(a)),extra=param("extra",type("Int")).c("defaultValue",i(2));
        N pick=function("pick",a,first,ref(first)).c("params",first,extra);
        eq(run(pick,val("v",n("FunctionCall").t(pick).c("arguments",s("x")))).get("v"),"x");
        eq(run(pick,val("v",n("FunctionCall").t(pick).c("arguments",n("NamedArgument").t(extra).c("value",i(3)),n("NamedArgument").t(first).c("value",s("y"))))).get("v"),"y");
        error("count mismatch",()->run(pick,val("v",n("FunctionCall").t(pick).c("arguments",n("NamedArgument").t(extra).c("value",i(3))))));
        error("count mismatch",()->run(pick,val("v",n("FunctionCall").t(pick).c("arguments",i(1),i(2),i(3)))));
        // a type argument that no value fixes comes from the expected result type
        N element=tp("E");
        N none=function("none",element,param("unused",type("Int")),n("ArrayLiteral").c("elements")).c("params")
                .c("returnType",type("Array").c("elementType",tt(element)));
        java.util.function.Supplier<N> callNone=()->n("FunctionCall").t(none).c("arguments");
        N annotated=val("v",callNone.get()).c("typeAnnotation",type("Array").c("elementType",type("Int")));
        eq(run(none,annotated).get("v"),"[]");
        N wrapper=n("FunctionDeclaration").p("name","wrapped").c("returnType",type("Array").c("elementType",type("String"))).c("expressionBody",callNone.get());
        eq(run(none,wrapper,val("v",n("FunctionCall").t(wrapper))).get("v"),"[]");
        error("Cannot infer type argument",()->run(none,val("v",callNone.get())));
        identity.c("typeParameters",t,tp("T"));error("duplicate",()->run(identity,val("v",call(identity,type("Int"),i(1)).c("typeArguments",type("Int"),type("Int")))));identity.c("typeParameters",t);
        error("scope",()->run(identity,val("v",call(identity,tt(tp("T")),i(1)))));
        error("scope",()->run(identity,val("v",call(identity,type("Array").c("elementType",tt(t)),n("ArrayLiteral")))));
        error("Repeated nullable",()->run(identity,val("v",call(identity,nullable(nullable(type("Int"))),i(1)))));
        error("Missing type argument",()->run(identity,val("v",call(identity,type("Array"),n("ArrayLiteral")))));
        N ordinary=n("FunctionDeclaration").p("name","ordinary").c("returnType",type("Int")).c("expressionBody",i(1));
        error("count",()->run(ordinary,val("v",call(ordinary,type("Int")))));
        error("out-of-file",()->run(val("v",call(identity,type("Int"),i(1)))));
        p.c("typeAnnotation",type("Array").c("elementType",tt(t)));
        identity.c("returnType",type("Array").c("elementType",tt(t)));
        eq(run(identity,val("v",call(identity,type("Int"),n("ArrayLiteral").c("elements",i(1))))).get("v"),"[1]");
        error("Type mismatch",()->run(identity,val("v",call(identity,type("Int"),n("ArrayLiteral").c("elements",s("bad"))))));
        eq(p.child("typeAnnotation").child("elementType").target()==t,"true");
        identity.c("returnType",tt(t));
        p.c("typeAnnotation",tt(t));
        t.p("name","");error("type parameter",()->run(identity,val("v",call(identity,type("Int"),i(1)))));t.p("name","T");
        // Nullable wrappers introduced by substitution are normalized; literal T?? remains invalid.
        p.c("typeAnnotation",nullable(tt(t)));identity.c("returnType",nullable(tt(t)));
        eq(run(identity,val("v",call(identity,type("Int"),nil(type("Int"))))).get("v"),"null");
        eq(run(identity,val("v",call(identity,type("Int"),i(4)))).get("v"),"4");
        eq(run(identity,val("v",call(identity,nullable(type("Int")),nil(type("Int"))))).get("v"),"null");
        eq(run(identity,val("v",call(identity,nullable(type("Int")),i(6)))).get("v"),"6");
        error("Type mismatch",()->run(identity,val("v",call(identity,type("Int"),nil(type("String"))))));
        p.c("typeAnnotation",type("Array").c("elementType",nullable(tt(t))));
        identity.c("returnType",type("Array").c("elementType",nullable(tt(t))));
        eq(run(identity,val("v",call(identity,nullable(type("Int")),n("ArrayLiteral").c("elements",i(7),nil(type("Int")))))).get("v"),"[7, null]");
        p.c("typeAnnotation",nullable(type("Array").c("elementType",tt(t))));
        identity.c("returnType",nullable(type("Array").c("elementType",tt(t))));
        eq(run(identity,val("v",call(identity,type("Int"),nil(type("Array").c("elementType",type("Int")))))).get("v"),"null");
        p.c("typeAnnotation",type("Array").c("elementType",type("Array").c("elementType",tt(t))));
        identity.c("returnType",type("Array").c("elementType",type("Array").c("elementType",tt(t))));
        eq(run(identity,val("v",call(identity,type("String"),n("ArrayLiteral").c("elements",n("ArrayLiteral").c("elements",s("deep")))))).get("v"),"[[deep]]");
        eq(run(identity,val("v",n("ArrayLiteral").c("elements",call(identity,type("Int"),n("ArrayLiteral").c("elements",n("ArrayLiteral").c("elements",i(8))))))).get("v"),"[[[8]]]");
        p.c("typeAnnotation",tt(t));identity.c("returnType",tt(t));
        q.c("typeAnnotation",type("Array").c("elementType",tt(u)));
        forward.c("returnType",type("Array").c("elementType",tt(u))).c("expressionBody",call(identity,type("Array").c("elementType",tt(u)),ref(q)));
        eq(run(identity,forward,val("v",call(forward,type("Int"),n("ArrayLiteral").c("elements",i(3))))).get("v"),"[3]");
        p.c("typeAnnotation",type("Array"));
        error("Missing type argument",()->run(identity,val("v",call(identity,type("Int"),n("ArrayLiteral")))));
        p.c("typeAnnotation",tt(t));
        N unused=tp("A"),second=tp("B"),items=param("items",type("Array").c("elementType",tt(second)));
        N multi=function("multi",unused,items,ref(items)).c("typeParameters",unused,second)
                .c("returnType",type("Array").c("elementType",tt(second)));
        eq(run(multi,val("v",call(multi,type("Int"),n("ArrayLiteral").c("elements",s("second")))
                .c("typeArguments",type("Int"),type("String")))).get("v"),"[second]");
        error("Type mismatch",()->run(multi,val("v",call(multi,type("Int"),n("ArrayLiteral").c("elements",i(1)))
                .c("typeArguments",type("Int"),type("String")))));
        if(args.length>0){var sandbox=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(sandbox.get("phase2GenericInt"),"42");eq(sandbox.get("phase2GenericString"),"Lunet");eq(sandbox.get("phase2GenericForward"),"forward");eq(sandbox.get("phase2GenericArray"),"[2, 3]");
            eq(sandbox.get("phase2NestedArray"),"[4, 5]");eq(sandbox.get("phase2NestedForward"),"[6]");
            eq(sandbox.get("phase2NestedNullable"),"null");eq(sandbox.get("phase2NestedNormalized"),"null");}
        System.out.println("PASS: "+checks+" generic runtime assertions");
    }
}
