import java.util.*;
import lunet.runtime.*;

/** Concrete and nominal type bounds; these runtime checks do not execute MPS inference. */
public final class TypeBoundRuntimeTest {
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
        N t=tp("T").c("upperBound",type("Any")),p=param("value",tt(t));
        N f=function("asAny",t,p,ref(p)).c("returnType",type("Any"));
        eq(run(f,val("v",call(f,type("Int"),i(5)))).get("v"),"5");
        eq(run(f,val("v",call(f,type("String"),s("text")))).get("v"),"text");
        eq(run(f,val("v",call(f,type("Any"),s("wide")))).get("v"),"wide");
        eq(run(f,val("v",call(f,type("Array").c("elementType",nullable(type("Int"))),n("ArrayLiteral").c("elements",nil(type("Int")))))).get("v"),"[null]");
        error("non-null Any bound",()->run(f,val("v",call(f,nullable(type("Int")),i(1)))));
        error("non-null Any bound",()->run(f,val("v",call(f,nullable(type("Any")),s("value")))));
        error("Type mismatch",()->run(f,val("v",call(f,type("Any"),nil(type("Int"))))));
        error("non-null Any bound",()->run(f,val("v",call(f,nullable(type("Int")),n("BinaryExpression").p("operator","/").c("left",i(1)).c("right",i(0))))));
        N u=tp("U").c("upperBound",type("Any")),q=param("item",tt(u));
        N forward=function("forward",u,q,call(f,tt(u),ref(q))).c("returnType",type("Any"));
        eq(run(f,forward,val("v",call(forward,type("String"),s("forward")))).get("v"),"forward");
        eq(run(f,forward,val("v",call(forward,type("Int"),i(6)))).get("v"),"6");
        u.c("upperBound");
        error("Forwarded type parameter",()->run(f,forward,val("v",call(forward,type("String"),s("unbounded")))));
        u.c("upperBound",nullable(type("Any")));
        error("Forwarded type parameter",()->run(f,forward,val("v",call(forward,type("String"),s("nullable bound")))));
        u.c("upperBound",type("Any"));
        p.c("typeAnnotation",nullable(tt(t)));f.c("returnType",nullable(tt(t)));
        eq(run(f,val("v",call(f,type("Int"),nil(type("Int"))))).get("v"),"null");
        error("non-null Any bound",()->run(f,val("v",call(f,nullable(type("Int")),nil(type("Int"))))));
        p.c("typeAnnotation",tt(t));f.c("returnType",tt(t));
        t.c("upperBound",nullable(type("Any")));
        eq(run(f,val("v",call(f,nullable(type("Int")),nil(type("Int"))))).get("v"),"null");
        eq(run(f,val("v",call(f,type("String"),s("unrestricted")))).get("v"),"unrestricted");
        t.c("upperBound");
        eq(run(f,val("v",call(f,nullable(type("Int")),nil(type("Int"))))).get("v"),"null");
        t.c("upperBound",type("Int"));
        eq(run(f,val("v",call(f,type("Int"),i(1)))).get("v"),"1");
        error("violates upper bound",()->run(f,val("v",call(f,type("String"),s("wrong")))));
        error("violates upper bound",()->run(f,val("v",call(f,nullable(type("Int")),i(1)))));
        error("violates upper bound",()->run(f,val("v",call(f,type("String"),n("BinaryExpression").p("operator","/").c("left",i(1)).c("right",i(0))))));
        t.c("upperBound",type("Array").c("elementType",type("Any")));
        error("violates upper bound",()->run(f,val("v",call(f,type("Array").c("elementType",type("Int")),n("ArrayLiteral").c("elements",i(1))))));
        t.c("upperBound",type("Array").c("elementType",type("Int")));
        eq(run(f,val("v",call(f,type("Array").c("elementType",type("Int")),n("ArrayLiteral").c("elements",i(2))))).get("v"),"[2]");
        t.c("upperBound",nullable(type("Int")));
        eq(run(f,val("v",call(f,type("Int"),i(1)))).get("v"),"1");
        eq(run(f,val("v",call(f,nullable(type("Int")),nil(type("Int"))))).get("v"),"null");
        t.c("upperBound",type("Nullable"));
        error("Missing type argument",()->run(f,val("v",call(f,type("Int"),i(1)))));
        t.c("upperBound",tt(t));
        eq(run(f,val("v",call(f,type("Int"),i(1)))).get("v"),"1"); // a bound may mention its own parameter
        t.c("upperBound",type("Int"));u.c("upperBound",type("Int"));
        forward.c("returnType",type("Int"));
        eq(run(f,forward,val("v",call(forward,type("Int"),i(8)))).get("v"),"8");
        u.c("upperBound",type("Any"));
        error("Forwarded type parameter",()->run(f,forward,val("v",call(forward,type("Int"),i(8)))));
        N iface=n("InterfaceDeclaration").p("name","Marker");
        N base=n("ClassDeclaration").p("name","Base").c("interfaces",type("Interface").t(iface));
        N derived=n("ClassDeclaration").p("name","Derived").c("superType",type("Class").t(base));
        N other=n("ClassDeclaration").p("name","Other");
        N obj=n("ClassConstruction").c("type",type("Class").t(derived));
        t.c("upperBound",type("Class").t(base));
        eq(run(iface,base,derived,f,val("v",call(f,type("Class").t(derived),obj))).containsKey("v"),"true");
        error("violates upper bound",()->run(iface,base,other,f,val("v",call(f,type("Class").t(other),n("ClassConstruction").c("type",type("Class").t(other))))));
        t.c("upperBound",type("Interface").t(iface));
        eq(run(iface,base,derived,f,val("v",call(f,type("Class").t(derived),obj))).containsKey("v"),"true");
        N record=n("RecordDeclaration").p("name","Record").c("interfaces",type("Interface").t(iface));
        eq(run(iface,record,f,val("v",call(f,type("Record").t(record),n("RecordConstruction").c("type",type("Record").t(record))))).containsKey("v"),"true");
        t.c("upperBound",type("Record").t(record));
        error("violates upper bound",()->run(iface,base,derived,record,f,val("v",call(f,type("Class").t(derived),obj))));
        t.c("upperBound",type("Class").t(iface));
        error("Invalid nominal type",()->run(iface,f,val("v",call(f,type("Int"),i(1)))));
        t.c("upperBound",type("Any"));
        eq(p.child("typeAnnotation").target()==t,"true");
        u.c("upperBound");q.c("typeAnnotation",type("Array").c("elementType",tt(u)));
        forward.c("returnType",type("Any"));
        forward.c("expressionBody",call(f,type("Array").c("elementType",tt(u)),ref(q)));
        eq(run(f,forward,val("v",call(forward,nullable(type("Int")),n("ArrayLiteral").c("elements",nil(type("Int")))))).get("v"),"[null]");
        if(args.length>0){var sandbox=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(sandbox.get("phase2BoundInt"),"11");eq(sandbox.get("phase2BoundString"),"bounded");
            eq(sandbox.get("phase2BoundForwarded"),"forward");eq(sandbox.get("phase2BoundNullable"),"null");
            eq(sandbox.get("phase2BoundIncrementResult"),"42");
            eq(sandbox.get("phase2BoundArrayResult"),"[2, 3]");
            eq(sandbox.get("phase2BoundOptionalResult"),"null");}
        System.out.println("PASS: "+checks+" type bound runtime assertions");
    }
}
