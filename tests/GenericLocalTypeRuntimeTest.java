import java.util.*;
import lunet.runtime.*;

/** Reified generic types in local annotations, tests, casts and typed nulls. */
public final class GenericLocalTypeRuntimeTest {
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
        N t=tp("T"),p=param("value",tt(t));
        N local=val("copy",ref(p)).c("typeAnnotation",tt(t));
        N f=function("localCopy",t,p,ref(p)).c("expressionBody").c("body",n("Block").c("statements",local,n("ReturnStatement").c("value",ref(local))));
        eq(run(f,val("v",call(f,type("Int"),i(5)))).get("v"),"5");
        eq(run(f,val("v",call(f,type("String"),s("local")))).get("v"),"local");
        local.c("value",s("wrong"));error("Type mismatch",()->run(f,val("v",call(f,type("Int"),i(5)))));local.c("value",ref(p));
        N mutable=n("MutableVariableDeclaration").p("name","slot").c("typeAnnotation",tt(t)).c("value",ref(p));
        N assign=n("AssignmentStatement").c("target",ref(mutable)).c("value",ref(p));
        f.c("body",n("Block").c("statements",mutable,assign,n("ReturnStatement").c("value",ref(mutable))));
        eq(run(f,val("v",call(f,type("Int"),i(6)))).get("v"),"6");
        assign.c("value",s("wrong"));error("Type mismatch",()->run(f,val("v",call(f,type("Int"),i(6)))));
        t.c("upperBound",type("Any"));mutable.c("typeAnnotation",nullable(tt(t))).c("value",nil(tt(t)));
        N fallback=n("NullCoalescingAssignment").c("target",ref(mutable)).c("value",ref(p));
        f.c("returnType",nullable(tt(t))).c("body",n("Block").c("statements",mutable,fallback,n("ReturnStatement").c("value",ref(mutable))));
        eq(run(f,val("v",call(f,type("String"),s("fallback")))).get("v"),"fallback");
        t.c("upperBound");f.c("body").c("returnType",nullable(tt(t))).c("expressionBody",nil(tt(t)));
        eq(run(f,val("v",call(f,nullable(type("Int")),nil(type("Int"))))).get("v"),"null");
        f.c("returnType",type("Bool")).c("expressionBody",n("TypeTestExpression").c("operand",ref(p)).c("type",tt(t)));
        eq(run(f,val("v",call(f,type("Int"),i(7)))).get("v"),"true");
        p.c("typeAnnotation",type("Any"));
        eq(run(f,val("v",call(f,type("String"),i(7)))).get("v"),"false");
        f.c("returnType",tt(t)).c("expressionBody",n("CheckedCastExpression").c("operand",ref(p)).c("type",tt(t)));
        eq(run(f,val("v",call(f,type("Int"),i(8)))).get("v"),"8");
        error("Type mismatch",()->run(f,val("v",call(f,type("String"),i(8)))));
        t.c("upperBound",type("Int"));p.c("typeAnnotation",nullable(tt(t)));
        f.c("returnType",nullable(type("Int"))).c("expressionBody",ref(p));
        eq(run(f,val("v",call(f,type("Int"),nil(type("Int"))))).get("v"),"null");
        eq(run(f,val("v",call(f,type("Int"),i(11)))).get("v"),"11");
        N base=n("ClassDeclaration").p("name","Base");
        N derived=n("ClassDeclaration").p("name","Derived").c("superType",type("Class").t(base));
        eq(run(base,derived,val("v",nil(type("Class").t(derived))).c("typeAnnotation",nullable(type("Class").t(base)))).get("v"),"null");
        error("Type mismatch",()->run(base,derived,val("v",nil(type("Class").t(base))).c("typeAnnotation",nullable(type("Class").t(derived)))));
        t.c("upperBound",type("Array").c("elementType",type("Int")));p.c("typeAnnotation",tt(t));
        f.c("returnType",type("Int")).c("expressionBody",n("ArrayAccess").c("array",ref(p)).c("index",i(0)));
        eq(run(f,val("v",call(f,type("Array").c("elementType",type("Int")),n("ArrayLiteral").c("elements",i(12))))).get("v"),"12");
        N arrayType=type("Array").c("elementType",type("Int"));
        N data=n("ArrayLiteral").c("elements",i(3),i(1),i(3));
        f.c("returnType",type("Int")).c("expressionBody",n("ArrayLength").c("array",ref(p)));
        eq(run(f,val("v",call(f,arrayType,data))).get("v"),"3");
        f.c("returnType",type("Array").c("elementType",type("Int"))).c("expressionBody",n("BinaryExpression").p("operator","+").c("left",ref(p)).c("right",i(1)));
        eq(run(f,val("v",call(f,arrayType,data))).get("v"),"[4, 2, 4]");
        f.c("returnType",type("Bool")).c("expressionBody",n("InExpression").c("left",i(1)).c("right",ref(p)));
        eq(run(f,val("v",call(f,arrayType,data))).get("v"),"true");
        N binding=val("element",i(0));
        f.c("returnType",type("Int")).c("expressionBody").c("body",n("Block").c("statements",
            n("ForStatement").c("variable",binding).c("iterable",ref(p)).c("body",n("Block").c("statements",n("ReturnStatement").c("value",ref(binding)))),
            n("ReturnStatement").c("value",i(-1))));
        eq(run(f,val("v",call(f,arrayType,data))).get("v"),"3");
        eq(run(f,val("v",call(f,arrayType,n("ArrayLiteral")))).get("v"),"-1");
        error("upper bound",()->run(f,val("v",call(f,type("Array").c("elementType",type("String")),n("ArrayLiteral").c("elements",s("bad"))))));
        eq(mutable.child("typeAnnotation").child("baseType").target()==t,"true");
        System.out.println("PASS: "+checks+" generic local type assertions");
    }
}
