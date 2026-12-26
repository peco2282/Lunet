import java.util.*;
import lunet.runtime.*;

public final class SmartCastRuntimeTest {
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
    private static N is(Node v,String t){return n("TypeTestExpression").c("operand",ref(v)).c("type",n(t));}
    private static N ret(Node v){return n("ReturnStatement").c("value",v);}
    private static N iff(Node c,Node then,Node other){N r=n("IfStatement").c("condition",c).c("body",then);if(other!=null)r.c("elseBody",other);return r;}
    private static N branch(Node c,Node body){return n("WhenBranch").c("condition",c).c("body",body);}
    private static N not(Node v){return n("LogicalNotExpression").c("operand",v);}
    private static N tp(){return n("TypeParameter").p("name","T").c("upperBound",n("IntType"));}
    // twice<T: Int>(value) is only inferable when the argument's static type is narrowed from Any to Int.
    private static String probe(java.util.function.Function<Node,List<Node>> make, boolean mutable, boolean reassign){
        N t=tp(); N tt=type("TypeParameterType",t);
        N x=n("Parameter").p("name","x").c("typeAnnotation",tt);
        N twice=n("FunctionDeclaration").p("name","twice").c("typeParameters",t).c("params",x).c("returnType",n("IntType")).c("expressionBody",add(ref(x),ref(x)));
        N value=n(mutable?"MutableVariableDeclaration":"VariableDeclaration").p("name","value").c("typeAnnotation",n("AnyType")).c("value",i(21));
        Node use=n("GenericFunctionCall").t(twice).c("arguments",ref(value));
        List<Node> body=new ArrayList<>(); body.add(value);
        if(reassign) body.add(n("AssignmentStatement").c("target",ref(value)).c("value",i(22)));
        body.addAll(make.apply(new Pair(value,use)));
        body.add(ret(i(0)));
        N main=n("FunctionDeclaration").p("name","main").c("returnType",n("IntType")).c("body",block(body.toArray(Node[]::new)));
        return Value.display(run(twice,main,var("r",n("FunctionCall").t(main))).get("r"));
    }
    // like probe, but the narrowed value is a nullable Int that twice<T: Int> only accepts once the nullable wrapper is gone.
    private static String probeNullable(java.util.function.Function<Node,List<Node>> make, boolean mutable){
        N t=tp(); N tt=type("TypeParameterType",t);
        N x=n("Parameter").p("name","x").c("typeAnnotation",tt);
        N twice=n("FunctionDeclaration").p("name","twice").c("typeParameters",t).c("params",x).c("returnType",n("IntType")).c("expressionBody",add(ref(x),ref(x)));
        N value=n(mutable?"MutableVariableDeclaration":"VariableDeclaration").p("name","value").c("typeAnnotation",n("NullableType").c("baseType",n("IntType"))).c("value",i(21));
        Node use=n("GenericFunctionCall").t(twice).c("arguments",ref(value));
        List<Node> body=new ArrayList<>(); body.add(value);
        body.addAll(make.apply(new Pair(value,use)));
        body.add(ret(i(0)));
        N main=n("FunctionDeclaration").p("name","main").c("returnType",n("IntType")).c("body",block(body.toArray(Node[]::new)));
        return Value.display(run(twice,main,var("r",n("FunctionCall").t(main))).get("r"));
    }
    private record Pair(Node value, Node use) implements Node {
        public String kind(){return "";} public String property(String n){return null;}
        public List<Node> children(String r){return List.of();} public Node target(){return null;}
    }
    private static Node v(Node p){return ((Pair)p).value();}
    private static Node u(Node p){return ((Pair)p).use();}
    public static void main(String[] args) throws Exception {
        java.util.function.Function<Node,List<Node>> inWhen=p->List.of(n("WhenStatement")
            .c("branches",branch(is(v(p),"IntType"),block(ret(u(p))))).c("elseBody",block()));
        java.util.function.Function<Node,List<Node>> whenElse=p->List.of(n("WhenStatement")
            .c("branches",branch(not(is(v(p),"IntType")),block())).c("elseBody",block(ret(u(p)))));
        java.util.function.Function<Node,List<Node>> laterBranch=p->List.of(n("WhenStatement")
            .c("branches",branch(not(is(v(p),"IntType")),block()),branch(n("BoolLiteral").p("value","true"),block(ret(u(p))))).c("elseBody",block()));
        java.util.function.Function<Node,List<Node>> nested=p->List.of(
            iff(not(is(v(p),"IntType")),block(iff(n("BoolLiteral").p("value","true"),block(ret(i(1))),block(ret(i(2))))),null), ret(u(p)));
        java.util.function.Function<Node,List<Node>> nestedWhen=p->List.of(
            iff(not(is(v(p),"IntType")),block(n("WhenStatement").c("branches",branch(n("BoolLiteral").p("value","true"),block(ret(i(1))))).c("elseBody",block(ret(i(2))))),null), ret(u(p)));
        java.util.function.Function<Node,List<Node>> fallsThrough=p->List.of(
            iff(not(is(v(p),"IntType")),block(iff(n("BoolLiteral").p("value","false"),block(ret(i(1))),null)),null), ret(u(p)));
        for(var make:List.of(inWhen,whenElse,laterBranch,nested,nestedWhen)) eq(probe(make,false,false),"42");
        error("",()->probe(fallsThrough,false,false));
        eq(probe(inWhen,true,false),"42");
        // an assignment before the check does not stop the narrowing; one between the check and the use does
        eq(probe(inWhen,true,true),"44");
        java.util.function.Function<Node,List<Node>> assignedInside=p->List.of(n("WhenStatement")
            .c("branches",branch(is(v(p),"IntType"),block(n("AssignmentStatement").c("target",ref(v(p))).c("value",i(5)),ret(u(p))))).c("elseBody",block()));
        error("",()->probe(assignedInside,true,true));
        error("",()->probe(assignedInside,true,false));
        // while body
        java.util.function.Function<Node,List<Node>> whileBody=p->List.of(n("WhileStatement").c("condition",is(v(p),"IntType")).c("body",block(ret(u(p)))));
        eq(probe(whileBody,false,false),"42");
        eq(probe(whileBody,true,false),"42");
        // break and continue leave the loop body like return
        java.util.function.Function<Node,List<Node>> breakGuard=p->List.of(n("WhileStatement").c("condition",n("BoolLiteral").p("value","true"))
            .c("body",block(iff(not(is(v(p),"IntType")),block(n("BreakStatement")),null),ret(u(p)))));
        eq(probe(breakGuard,false,false),"42");
        java.util.function.Function<Node,List<Node>> continueGuard=p->List.of(n("WhileStatement").c("condition",n("BoolLiteral").p("value","true"))
            .c("body",block(iff(not(is(v(p),"IntType")),block(n("ContinueStatement")),null),ret(u(p)))));
        eq(probe(continueGuard,false,false),"42");
        // a when whose leading branches exit narrows what follows
        java.util.function.Function<Node,List<Node>> whenPrefix=p->List.of(n("WhenStatement")
            .c("branches",branch(not(is(v(p),"IntType")),block(ret(i(1))))).c("elseBody",block()),ret(u(p)));
        eq(probe(whenPrefix,false,false),"42");
        eq(probe(whenPrefix,true,false),"42");
        java.util.function.Function<Node,List<Node>> whenFalls=p->List.of(n("WhenStatement")
            .c("branches",branch(not(is(v(p),"IntType")),block()),branch(n("BoolLiteral").p("value","true"),block())).c("elseBody",block()),ret(u(p)));
        error("",()->probe(whenFalls,false,false));
        // null checks: x != null (and the failure of x == null) removes the nullable wrapper
        java.util.function.Function<Node,Node> notNull=x->n("NullCheckExpression").p("operator","!=").c("operand",ref(x));
        java.util.function.Function<Node,Node> isNull=x->n("NullCheckExpression").p("operator","==").c("operand",ref(x));
        java.util.function.Function<Node,List<Node>> nullThen=p->List.of(iff(notNull.apply(v(p)),block(ret(u(p))),null));
        java.util.function.Function<Node,List<Node>> nullElse=p->List.of(iff(isNull.apply(v(p)),block(),block(ret(u(p)))));
        java.util.function.Function<Node,List<Node>> nullGuard=p->List.of(iff(isNull.apply(v(p)),block(ret(i(1))),null),ret(u(p)));
        java.util.function.Function<Node,List<Node>> nullWrong=p->List.of(ret(u(p)));
        java.util.function.Function<Node,List<Node>> nullAnd=p->List.of(iff(n("LogicalBinaryExpression").p("operator","&&").c("left",notNull.apply(v(p))).c("right",n("BoolLiteral").p("value","true")),block(ret(u(p))),null));
        for(var make:List.of(nullThen,nullElse,nullGuard,nullAnd)) eq(probeNullable(make,false),"42");
        for(var make:List.of(nullThen,nullGuard)) eq(probeNullable(make,true),"42");
        error("",()->probeNullable(nullWrong,false));
        // a null check evaluates to a Bool at run time
        N absent=var("absent",n("NullLiteral").c("type",n("NullableType").c("baseType",n("IntType"))));
        eq(run(absent,var("a",n("NullCheckExpression").p("operator","==").c("operand",ref(absent))),var("b",n("NullCheckExpression").p("operator","!=").c("operand",ref(absent)))).get("a"),"true");
        eq(run(absent,var("b",n("NullCheckExpression").p("operator","!=").c("operand",ref(absent)))).get("b"),"false");
        N present=var("present",i(3));
        eq(run(present,var("c",n("NullCheckExpression").p("operator","!=").c("operand",ref(present)))).get("c"),"true");
        error("Invalid null check operator",()->run(present,var("c",n("NullCheckExpression").p("operator","<").c("operand",ref(present)))));
        // nullable comparisons: two absent values are equal, an absent one differs from every present one
        java.util.function.Function<Node,N> none=t->n("NullLiteral").c("type",n("NullableType").c("baseType",t));
        java.util.function.BiFunction<String,Node[],N> cmp=(op,sides)->n("ComparisonExpression").p("operator",op).c("left",sides[0]).c("right",sides[1]);
        eq(run(var("r",cmp.apply("==",new Node[]{none.apply(n("IntType")),none.apply(n("IntType"))}))).get("r"),"true");
        eq(run(var("r",cmp.apply("==",new Node[]{none.apply(n("IntType")),i(1)}))).get("r"),"false");
        eq(run(var("r",cmp.apply("!=",new Node[]{i(1),none.apply(n("IntType"))}))).get("r"),"true");
        eq(run(var("r",cmp.apply("!=",new Node[]{none.apply(n("StringType")),none.apply(n("StringType"))}))).get("r"),"false");
        error("Ordering comparisons",()->run(var("r",cmp.apply("<",new Node[]{none.apply(n("IntType")),i(1)}))));
        error("same type",()->run(var("r",cmp.apply("==",new Node[]{none.apply(n("StringType")),i(1)}))));
        error("same type",()->run(var("r",cmp.apply("==",new Node[]{none.apply(n("StringType")),none.apply(n("IntType"))}))));
        // this.field narrows like a variable path when the field is immutable
        java.util.function.Function<Boolean,String> own=guarded->{
            N v=n("RecordField").p("name","v").c("typeAnnotation",n("NullableType").c("baseType",n("IntType")));
            N declaration=n("ClassDeclaration").p("name","Own").c("fields",v);
            N bound=n("TypeParameter").p("name","T").c("upperBound",n("IntType"));
            N bx=n("Parameter").p("name","x").c("typeAnnotation",type("TypeParameterType",bound));
            N take=n("FunctionDeclaration").p("name","take").c("typeParameters",bound).c("params",bx).c("returnType",n("IntType")).c("expressionBody",ref(bx));
            java.util.function.Supplier<N> access=()->field(self(declaration),v);
            Node use=n("GenericFunctionCall").t(take).c("arguments",access.get());
            List<Node> body=new ArrayList<>();
            if(guarded) body.add(n("IfStatement").c("condition",n("NullCheckExpression").p("operator","==").c("operand",access.get())).c("body",block(ret(i(0)))));
            body.add(ret(use));
            N probe=n("MethodDeclaration").p("name","probe").c("returnType",n("IntType")).c("body",block(body.toArray(Node[]::new)));
            declaration.c("methods",probe);
            return Value.display(run(declaration,take,var("r",call(construct(declaration,i(21)),probe))).get("r"));
        };
        eq(own.apply(true),"21");
        error("",()->own.apply(false));
        // a present result of a safe navigation chain proves the receiver present
        N field=n("RecordField").p("name","v").c("typeAnnotation",n("IntType"));
        N boxRecord=n("RecordDeclaration").p("name","Box").c("fields",field);
        java.util.function.Function<java.util.function.Function<Node,N>,String> chain=condition->{
            N bound=n("TypeParameter").p("name","T").c("upperBound",type("RecordType",boxRecord));
            N bx=n("Parameter").p("name","x").c("typeAnnotation",type("TypeParameterType",bound));
            N take=n("FunctionDeclaration").p("name","take").c("typeParameters",bound).c("params",bx).c("returnType",n("IntType")).c("expressionBody",i(42));
            N holder=var("box",n("RecordConstruction").c("type",type("RecordType",boxRecord)).c("arguments",i(21)))
                    .c("typeAnnotation",n("NullableType").c("baseType",type("RecordType",boxRecord)));
            N guard=n("IfStatement").c("condition",condition.apply(n("SafeFieldAccess").t(field).c("receiver",ref(holder))))
                    .c("body",block(ret(n("GenericFunctionCall").t(take).c("arguments",ref(holder)))));
            N main=n("FunctionDeclaration").p("name","main").c("returnType",n("IntType")).c("body",block(holder,guard,ret(i(0))));
            return Value.display(run(boxRecord,take,main,var("r",n("FunctionCall").t(main))).get("r"));
        };
        eq(chain.apply(v->n("NullCheckExpression").p("operator","!=").c("operand",v)),"42");
        eq(chain.apply(v->cmp.apply("==",new Node[]{v,i(21)})),"42");
        eq(chain.apply(v->cmp.apply("==",new Node[]{i(21),v})),"42");
        eq(chain.apply(v->n("TypeTestExpression").c("operand",v).c("type",n("IntType"))),"42");
        eq(chain.apply(v->n("LogicalNotExpression").c("operand",n("NullCheckExpression").p("operator","==").c("operand",v))),"42");
        error("",()->chain.apply(v->cmp.apply("!=",new Node[]{v,i(0)})));
        error("",()->chain.apply(v->n("TypeTestExpression").c("operand",v).c("type",n("NullableType").c("baseType",n("IntType")))));
        // immutable field paths narrow like variables; mutable fields do not
        java.util.function.BiFunction<String,java.util.function.BiFunction<Node,Node,List<Node>>,String> paths=(fieldKind,make)->{
            N v=n(fieldKind).p("name","v").c("typeAnnotation",n("NullableType").c("baseType",n("IntType")));
            N declaration=fieldKind.equals("RecordField")?n("RecordDeclaration").p("name","Cell").c("fields",v):n("ClassDeclaration").p("name","Cell").c("fields",v);
            String typeKind=fieldKind.equals("RecordField")?"RecordType":"ClassType";
            N construct=n(fieldKind.equals("RecordField")?"RecordConstruction":"ClassConstruction").c("type",type(typeKind,declaration)).c("arguments",i(21));
            N bound=n("TypeParameter").p("name","T").c("upperBound",n("IntType"));
            N bx=n("Parameter").p("name","x").c("typeAnnotation",type("TypeParameterType",bound));
            N take=n("FunctionDeclaration").p("name","take").c("typeParameters",bound).c("params",bx).c("returnType",n("IntType")).c("expressionBody",i(42));
            N holder=var("cell",construct);
            java.util.function.Supplier<N> access=()->n("RecordFieldAccess").t(v).c("receiver",ref(holder));
            Node use=n("GenericFunctionCall").t(take).c("arguments",access.get());
            List<Node> body=new ArrayList<>(); body.add(holder);
            body.addAll(make.apply(access.get(),use));
            body.add(ret(i(0)));
            N main=n("FunctionDeclaration").p("name","main").c("returnType",n("IntType")).c("body",block(body.toArray(Node[]::new)));
            return Value.display(run(declaration,take,main,var("r",n("FunctionCall").t(main))).get("r"));
        };
        java.util.function.BiFunction<Node,Node,List<Node>> checked=(condition,use)->List.of(n("IfStatement")
                .c("condition",n("NullCheckExpression").p("operator","!=").c("operand",condition)).c("body",block(ret(use))));
        eq(paths.apply("RecordField",checked),"42");
        eq(paths.apply("RecordField",(condition,use)->List.of(n("IfStatement")
                .c("condition",cmp.apply("==",new Node[]{condition,i(21)})).c("body",block(ret(use))))),"42");
        eq(paths.apply("RecordField",(condition,use)->List.of(
                n("IfStatement").c("condition",n("NullCheckExpression").p("operator","==").c("operand",condition)).c("body",block(ret(i(0)))),
                ret(use))),"42");
        error("",()->paths.apply("RecordField",(condition,use)->List.of(ret(use))));
        error("",()->paths.apply("MutableField",checked));
        // records are equal by value, class instances by identity
        N px=n("RecordField").p("name","x").c("typeAnnotation",n("IntType"));
        N point=n("RecordDeclaration").p("name","Point").c("fields",px);
        N otherPoint=n("RecordDeclaration").p("name","Other").c("fields",n("RecordField").p("name","x").c("typeAnnotation",n("IntType")));
        java.util.function.BiFunction<Node,Integer,N> pointOf=(d,v)->n("RecordConstruction").c("type",type("RecordType",d)).c("arguments",i(v));
        eq(run(point,var("r",cmp.apply("==",new Node[]{pointOf.apply(point,1),pointOf.apply(point,1)}))).get("r"),"true");
        eq(run(point,var("r",cmp.apply("==",new Node[]{pointOf.apply(point,1),pointOf.apply(point,2)}))).get("r"),"false");
        eq(run(point,var("r",cmp.apply("!=",new Node[]{pointOf.apply(point,1),none.apply(type("RecordType",point))}))).get("r"),"true");
        error("same type",()->run(point,otherPoint,var("r",cmp.apply("==",new Node[]{pointOf.apply(point,1),pointOf.apply(otherPoint,1)}))));
        error("same type",()->run(point,var("r",cmp.apply("==",new Node[]{pointOf.apply(point,1),i(1)}))));
        error("Ordering comparisons",()->run(point,var("r",cmp.apply("<",new Node[]{pointOf.apply(point,1),pointOf.apply(point,2)}))));
        N empty=n("ClassDeclaration").p("name","Empty");
        N one=var("one",n("ClassConstruction").c("type",type("ClassType",empty)).c("arguments"));
        N two=var("two",n("ClassConstruction").c("type",type("ClassType",empty)).c("arguments"));
        eq(run(empty,one,var("r",cmp.apply("==",new Node[]{ref(one),ref(one)}))).get("r"),"true");
        eq(run(empty,one,two,var("r",cmp.apply("==",new Node[]{ref(one),ref(two)}))).get("r"),"false");
        if(args.length>0){var saved=new Interpreter().executeFile(SavedModel.load(java.nio.file.Path.of(args[0]),"main"));
            eq(saved.get("phase2WhenSmart"),"22");eq(saved.get("phase2NestedExitSmart"),"32");eq(saved.get("phase2VarSmart"),"42");}
        System.out.println("PASS: "+assertions+" smart cast assertions");
    }
}
