import java.util.*;
import lunet.runtime.*;

/** Phase 2 execution contracts; not a substitute for MPS inference. */
public final class Phase2RuntimeTest {
    private static int checks;
    private static final class N implements Node {
        final String kind; final Map<String,String> props = new HashMap<>();
        final Map<String,List<Node>> kids = new HashMap<>(); Node target;
        N(String k) { kind=k; }
        N p(String k,String v) { props.put(k,v); return this; }
        N c(String k,Node... v) { kids.put(k,List.of(v)); return this; }
        N t(Node v) { target=v; return this; }
        public String kind(){return kind;}
        public String property(String k){return props.get(k);}
        public List<Node> children(String k){return kids.getOrDefault(k,List.of());}
        public Node target(){return target;}
    }
    static N n(String k){return new N(k);}
    static N i(int v){return n("IntLiteral").p("value",""+v);}
    static N s(String v){return n("StringLiteral").p("value",v);}
    static N ref(Node v){return n("VariableReference").t(v);}
    static N nullable(Node t){return n("NullableType").c("baseType",t);}
    static N nil(Node t){return n("NullLiteral").c("type",nullable(t));}
    static N val(String name,Node v){return n("VariableDeclaration").p("name",name).c("value",v);}
    static Map<String,Value> run(Node... nodes){return new Interpreter().executeFile(n("File").c("statements",nodes));}
    static void eq(Object v,String expected){checks++;String actual=v instanceof Value x?Value.display(x):String.valueOf(v);if(!actual.equals(expected))throw new AssertionError(actual+" != "+expected);}
    static void error(String expected,Runnable test){checks++;try{test.run();}catch(RuntimeError e){if(e.getMessage().contains(expected))return;throw new AssertionError(e);}throw new AssertionError("Expected "+expected);}
    static N assign(Node slot,Node value){return n("NullCoalescingAssignment").c("target",ref(slot)).c("value",value);}
    static N safe(Node receiver,Node field){return n("SafeFieldAccess").t(field).c("receiver",receiver);}
    static N divzero(){return n("BinaryExpression").p("operator","/").c("left",i(1)).c("right",i(0));}
    public static void main(String[] args) throws Exception {
        eq(run(val("a",i(3)).c("typeAnnotation",n("AnyType"))).get("a"),"3");
        eq(run(val("a",s("text")).c("typeAnnotation",n("AnyType"))).get("a"),"text");
        error("Type mismatch",()->run(val("a",nil(n("StringType"))).c("typeAnnotation",n("AnyType"))));
        eq(run(val("a",nil(n("StringType"))).c("typeAnnotation",nullable(n("AnyType")))).get("a"),"null");
        eq(run(val("a",n("TypeTestExpression").c("operand",i(2)).c("type",n("AnyType")))).get("a"),"true");
        eq(run(val("a",n("TypeTestExpression").c("operand",nil(n("IntType"))).c("type",n("AnyType")))).get("a"),"false");
        eq(run(val("a",n("TypeTestExpression").c("operand",nil(n("IntType"))).c("type",nullable(n("AnyType"))))).get("a"),"true");
        N av=val("av",i(1)).c("typeAnnotation",n("AnyType"));
        N bv=val("bv",s("b")).c("typeAnnotation",n("AnyType"));
        eq(run(av,bv,val("a",n("ArrayLiteral").c("elements",ref(av),ref(bv)))).get("a"),"[1, b]");
        N field=n("RecordField").p("name","x").c("typeAnnotation",n("IntType"));
        N record=n("RecordDeclaration").p("name","Box").c("fields",field);
        N instance=val("box",n("RecordConstruction").c("type",n("RecordType").t(record)).c("arguments",i(7)));
        eq(run(record,instance,val("a",safe(ref(instance),field))).get("a"),"7");
        eq(run(record,val("a",safe(nil(n("RecordType").t(record)),field))).get("a"),"null");
        error("Safe field access",()->run(record,val("a",safe(i(1),field))));
        N other=n("RecordField").p("name","x").c("typeAnnotation",n("IntType"));
        N otherRecord=n("RecordDeclaration").p("name","Other").c("fields",other);
        error("does not belong",()->run(record,otherRecord,instance,val("a",safe(ref(instance),other))));
        error("does not belong",()->run(record,otherRecord,val("a",safe(nil(n("RecordType").t(record)),other))));
        N maybe=n("MutableVariableDeclaration").p("name","maybe").c("typeAnnotation",nullable(n("IntType"))).c("value",nil(n("IntType")));
        eq(run(maybe,assign(maybe,i(8))).get("maybe"),"8");
        eq(run(maybe,assign(maybe,i(8)),assign(maybe,divzero())).get("maybe"),"8");
        error("zero",()->run(maybe,assign(maybe,divzero())));
        error("non-null",()->run(maybe,assign(maybe,nil(n("IntType")))));
        error("Type mismatch",()->run(maybe,assign(maybe,s("bad"))));
        N immutable=val("immutable",nil(n("IntType")));
        error("immutable",()->run(immutable,assign(immutable,i(1))));
        N nonnullable=n("MutableVariableDeclaration").p("name","v").c("typeAnnotation",n("IntType")).c("value",i(1));
        error("nullable variable",()->run(nonnullable,assign(nonnullable,i(2))));
        N inferred=n("MutableVariableDeclaration").p("name","inferred").c("value",nil(n("StringType")));
        eq(run(inferred,assign(inferred,s("ok"))).get("inferred"),"ok");
        N anySlot=n("MutableVariableDeclaration").p("name","anySlot").c("typeAnnotation",nullable(n("AnyType"))).c("value",nil(n("AnyType")));
        eq(run(anySlot,assign(anySlot,s("ok"))).get("anySlot"),"ok");
        anySlot.c("value",nil(n("IntType")));
        eq(run(anySlot,assign(anySlot,s("broad"))).get("anySlot"),"broad");
        N inferredAny=n("MutableVariableDeclaration").p("name","inferredAny").c("value",ref(anySlot));
        eq(run(anySlot,inferredAny,assign(inferredAny,s("inferred"))).get("inferredAny"),"inferred");
        N counter=n("MutableVariableDeclaration").p("name","counter").c("typeAnnotation",n("IntType")).c("value",i(0));
        N next=n("FunctionDeclaration").p("name","next").c("returnType",n("IntType")).c("body",n("Block").c("statements",
                n("AssignmentStatement").c("target",ref(counter)).c("value",n("BinaryExpression").p("operator","+").c("left",ref(counter)).c("right",i(1))),
                n("ReturnStatement").c("value",ref(counter))));
        Map<String,Value> once=run(counter,next,maybe,assign(maybe,n("FunctionCall").t(next)),assign(maybe,n("FunctionCall").t(next)));
        eq(once.get("counter"),"1"); eq(once.get("maybe"),"1");
        N contractParameter=n("Parameter").p("name","input").c("typeAnnotation",n("IntType"));
        N contract=n("AbstractMethodDeclaration").p("name","apply").c("params",contractParameter).c("returnType",n("IntType"));
        N sam=n("FunctionalInterfaceDeclaration").p("name","Transform").c("methods",contract);
        N parameter=n("Parameter").p("name","input");
        N body=n("LambdaBody").c("params",parameter).c("expressionBody",n("BinaryExpression").p("operator","+").c("left",ref(parameter)).c("right",i(1)));
        N lambda=val("lambda",n("LambdaExpression").c("type",n("InterfaceType").t(sam)).c("implementation",body));
        eq(run(sam,lambda,val("answer",n("MethodCall").t(contract).c("receiver",ref(lambda)).c("arguments",i(5)))).get("answer"),"6");
        error("Type mismatch",()->run(sam,lambda,val("answer",n("MethodCall").t(contract).c("receiver",ref(lambda)).c("arguments",s("bad")))));
        body.c("expressionBody",s("bad"));
        error("Type mismatch",()->run(sam,lambda,val("answer",n("MethodCall").t(contract).c("receiver",ref(lambda)).c("arguments",i(5)))));
        body.c("expressionBody").c("body",n("Block").c("statements",n("ReturnStatement").c("value",ref(parameter))));
        eq(run(sam,lambda,val("answer",n("MethodCall").t(contract).c("receiver",ref(lambda)).c("arguments",i(9)))).get("answer"),"9");
        parameter.c("typeAnnotation",n("StringType"));
        error("Lambda signature mismatch",()->run(sam,lambda));
        parameter.c("typeAnnotation",n("IntType"));
        body.c("returnType",n("StringType"));
        error("Lambda signature mismatch",()->run(sam,lambda));
        body.c("returnType",n("IntType"));
        eq(run(sam,lambda,val("answer",n("MethodCall").t(contract).c("receiver",ref(lambda)).c("arguments",i(11)))).get("answer"),"11");
        parameter.c("defaultValue",i(1));
        error("defaults",()->run(sam,lambda));
        parameter.c("defaultValue");
        body.c("params");
        error("Lambda signature mismatch",()->run(sam,lambda));
        if(args.length>0){
            Map<String,Value> sandbox=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(sandbox.get("phase2SafePresent"),"10"); eq(sandbox.get("phase2SafeMissing"),"null");
            eq(sandbox.get("phase2Coalesced"),"8"); eq(sandbox.get("phase2SmartResult"),"6");
            eq(sandbox.get("phase2InferredLambdaResult"),"true");
        }
        System.out.println("PASS: "+checks+" Phase 2 runtime assertions");
    }
}

