import java.util.*;
import lunet.runtime.*;

/** Inference must preserve static annotations and never evaluate expressions twice. */
public final class InferredGenericRuntimeTest {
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
    static N infer(Node fn, Node... args) { return n("GenericFunctionCall").t(fn).c("arguments",args); }
    public static void main(String[] args) throws Exception {
        N t=tp("T"),p=param("value",tt(t)),f=function("identity",t,p,ref(p));
        var independent=run(f,val("a",infer(f,i(7))),val("b",infer(f,s("text"))),val("c",infer(f,i(9))));
        eq(independent.get("a"),"7");eq(independent.get("b"),"text");eq(independent.get("c"),"9");
        eq(run(f,val("v",infer(f,infer(f,i(6))))).get("v"),"6");
        eq(run(f,val("v",n("FunctionCall").t(f).c("arguments",i(12)))).get("v"),"12");
        eq(run(f,val("v",infer(f,n("FunctionCall").t(f).c("arguments",i(13))))).get("v"),"13");
        eq(run(f,val("v",infer(f,nil(type("Int"))))).get("v"),"null");
        N broad=val("broad",i(5)).c("typeAnnotation",type("Any"));
        t.c("upperBound",type("Int"));
        error("upper bound",()->run(f,broad,val("v",infer(f,ref(broad)))));
        eq(run(f,val("v",infer(f,i(8)))).get("v"),"8");
        t.c("upperBound",type("Any"));
        error("non-null Any",()->run(f,val("v",infer(f,nil(type("Int"))))));
        t.c("upperBound");
        N q=param("other",tt(t));f.c("params",p,q);
        error("Conflicting",()->run(f,val("v",infer(f,i(1),s("two")))));
        error("Conflicting",()->run(f,val("v",infer(f,i(1),nil(type("Int"))))));
        eq(run(f,val("v",infer(f,i(1),i(2)))).get("v"),"1");
        f.c("params",p);p.c("typeAnnotation",type("Array").c("elementType",tt(t)));
        f.c("returnType",type("Array").c("elementType",tt(t)));
        eq(run(f,val("v",infer(f,n("ArrayLiteral").c("elements",i(1),i(2))))).get("v"),"[1, 2]");
        error("Cannot infer",()->run(f,val("v",infer(f,n("ArrayLiteral")))));
        p.c("typeAnnotation",nullable(tt(t)));f.c("returnType",nullable(tt(t)));
        eq(run(f,val("v",infer(f,i(4)))).get("v"),"4");
        eq(run(f,val("v",infer(f,nil(type("Int"))))).get("v"),"null");
        p.c("typeAnnotation",tt(t));f.c("returnType",tt(t));
        N counter=n("MutableVariableDeclaration").p("name","counter").c("value",i(0));
        N tick=n("FunctionDeclaration").p("name","tick").c("returnType",type("Int")).c("body",n("Block").c("statements",
            n("AssignmentStatement").c("target",ref(counter)).c("value",n("BinaryExpression").p("operator","+").c("left",ref(counter)).c("right",i(1))),
            n("ReturnStatement").c("value",ref(counter))));
        var once=run(f,counter,tick,val("v",infer(f,n("FunctionCall").t(tick))));
        eq(once.get("v"),"1");eq(once.get("counter"),"1");
        N u=tp("U"),x=param("x",tt(u)),forward=function("forward",u,x,infer(f,ref(x)));
        eq(run(f,forward,val("v",infer(forward,s("forward")))).get("v"),"forward");
        t.c("upperBound",type("Int"));
        error("Forwarded type parameter",()->run(f,forward,val("v",infer(forward,i(1)))));
        u.c("upperBound",type("Int"));eq(run(f,forward,val("v",infer(forward,i(2)))).get("v"),"2");
        N item=param("item",type("Any"));
        N narrow=n("FunctionDeclaration").p("name","narrow").c("params",item).c("returnType",type("Int"));
        for (int shape=0;shape<4;shape++) {
            N test=n("TypeTestExpression").c("operand",ref(item)).c("type",type("Int"));
            boolean useElse=shape==0;
            if (shape==0) test=n("LogicalNotExpression").c("operand",test);
            if (shape==1) test=n("LogicalBinaryExpression").p("operator","&&").c("left",test)
                    .c("right",n("ComparisonExpression").p("operator",">").c("left",ref(item)).c("right",i(0)));
            if (shape==2) test=n("LogicalBinaryExpression").p("operator","&&").c("left",test)
                    .c("right",n("ComparisonExpression").p("operator",">").c("left",infer(f,ref(item))).c("right",i(0)));
            if (shape==3) {test=n("LogicalBinaryExpression").p("operator","||").c("left",n("LogicalNotExpression").c("operand",test))
                    .c("right",n("ComparisonExpression").p("operator","<").c("left",infer(f,ref(item))).c("right",i(0)));useElse=true;}
            N yes=n("Block").c("statements",n("ReturnStatement").c("value",infer(f,ref(item))));
            N no=n("Block").c("statements",n("ReturnStatement").c("value",i(0)));
            narrow.c("body",n("Block").c("statements",n("IfStatement").c("condition",test).c("body",useElse?no:yes).c("elseBody",useElse?yes:no)));
            eq(run(f,narrow,val("v",n("FunctionCall").t(narrow).c("arguments",i(7)))).get("v"),"7");
            eq(run(f,narrow,val("v",n("FunctionCall").t(narrow).c("arguments",s("not an int")))).get("v"),"0");
        }
        N resultOnly=n("FunctionDeclaration").p("name","resultOnly").c("typeParameters",tp("Unused")).c("returnType",type("Int")).c("expressionBody",i(1));
        error("Cannot infer",()->run(resultOnly,val("v",infer(resultOnly))));
        N isInt=n("TypeTestExpression").c("operand",ref(item)).c("type",type("Int"));
        N exit=n("Block").c("statements",n("ReturnStatement").c("value",i(0)));
        N guard=n("IfStatement").c("condition",n("LogicalNotExpression").c("operand",isInt)).c("body",exit);
        N after=n("ReturnStatement").c("value",infer(f,ref(item)));
        narrow.c("body",n("Block").c("statements",guard,after));
        eq(run(f,narrow,val("v",n("FunctionCall").t(narrow).c("arguments",i(19)))).get("v"),"19");
        eq(run(f,narrow,val("v",n("FunctionCall").t(narrow).c("arguments",s("other")))).get("v"),"0");
        guard.c("condition",isInt).c("body",n("Block")).c("elseBody",exit);
        eq(run(f,narrow,val("v",n("FunctionCall").t(narrow).c("arguments",i(20)))).get("v"),"20");
        guard.c("elseBody",n("Block"));
        error("upper bound",()->run(f,narrow,val("v",n("FunctionCall").t(narrow).c("arguments",i(21)))));
        narrow.c("body",n("Block").c("statements",after,guard));
        error("upper bound",()->run(f,narrow,val("v",n("FunctionCall").t(narrow).c("arguments",i(21)))));
        eq(f.child("returnType").target()==t,"true");eq(f.children("typeParameters").get(0)==t,"true");
        if(args.length>0) {
            var sandbox=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(sandbox.get("phase2InferredInt"),"23");eq(sandbox.get("phase2InferredString"),"inferred");
            eq(sandbox.get("phase2InferredArray"),"[2, 3]");
            eq(sandbox.get("phase2EarlyReturnResult"),"31");
            eq(sandbox.get("phase2EarlyReturnFallback"),"0");
            eq(sandbox.get("phase2BoundedFirstResult"),"17");
        }
        System.out.println("PASS: "+checks+" inferred generic runtime assertions");
    }
}
