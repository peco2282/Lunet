import java.util.*;
import lunet.runtime.*;

public final class GenericClassRuntimeTest {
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
        N self=n("ThisExpression").c("type",ct(cell,var0(t)));
        get.c("expressionBody",field(self,current));
        swap.c("body",block(assign(n("ThisExpression").c("type",ct(cell,var0(t))),current,ref(next)),
                n("ReturnStatement").c("value",ref(next))));
        N c=var("c",make(ct(cell,n("IntType")),i(1)));
        eq(run(cell,c,var("r",call(ref(c),get))).get("r"),"1");
        eq(run(cell,c,var("s",call(ref(c),swap,i(5))),var("r",field(ref(c),current))).get("r"),"5");
        eq(run(cell,c,assign(ref(c),current,i(9)),var("r",add(call(ref(c),get),i(1)))).get("r"),"10");
        eq(run(cell,c,var("r",is(ref(c),ct(cell,n("IntType"))))).get("r"),"true");
        eq(run(cell,c,var("r",is(ref(c),ct(cell,n("StringType"))))).get("r"),"false");
        error("Type mismatch",()->run(cell,var("x",make(ct(cell,n("IntType")),s("no")))));
        error("Type mismatch",()->run(cell,c,var("x",call(ref(c),swap,s("no")))));
        error("Type mismatch",()->run(cell,c,assign(ref(c),current,s("no"))));
        // omitted type arguments are inferred from the constructor arguments
        N inferred=var("x",make(ct(cell),s("t")));
        eq(run(cell,inferred,var("r",is(ref(inferred),ct(cell,n("StringType"))))).get("r"),"true");
        eq(run(cell,inferred,var("r",is(ref(inferred),ct(cell,n("IntType"))))).get("r"),"false");
        error("Type mismatch",()->run(cell,inferred,assign(ref(inferred),current,i(2))));
        // a method result of an inferred construction keeps the inferred argument
        eq(run(cell,var("y",call(make(ct(cell),i(5)),get))).get("y"),"5");
        // a method result drives inference of a generic function
        N u=tp("U");
        N p=n("Parameter").p("name","p").c("typeAnnotation",var0(u));
        N same=n("FunctionDeclaration").p("name","same").c("typeParameters",u).c("params",p).c("returnType",var0(u)).c("expressionBody",ref(p));
        eq(run(cell,same,c,var("r",n("FunctionCall").t(same).c("arguments",call(ref(c),get)))).get("r"),"1");
        // a generic class may be inferred from a parameter of type Cell<U>
        N w=tp("W");
        N q=n("Parameter").p("name","q").c("typeAnnotation",ct(cell,var0(w)));
        N open=n("FunctionDeclaration").p("name","open").c("typeParameters",w).c("params",q).c("returnType",var0(w))
            .c("expressionBody",field(ref(q),current));
        eq(run(cell,open,c,var("r",n("FunctionCall").t(open).c("arguments",ref(c)))).get("r"),"1");
        // inheritance: a fixed argument, a forwarded parameter, and lifting to the ancestor
        N sub=n("ClassDeclaration").p("name","Sub").c("superType",ct(cell,n("IntType")));
        N sv=var("c",make(ct(sub),i(3)));
        eq(run(cell,sub,sv,var("r",call(ref(sv),get))).get("r"),"3");
        eq(run(cell,sub,sv,var("r",field(ref(sv),current))).get("r"),"3");
        eq(run(cell,sub,sv,var("r",is(ref(sv),ct(cell,n("IntType"))))).get("r"),"true");
        eq(run(cell,sub,sv,var("r",is(ref(sv),ct(cell,n("StringType"))))).get("r"),"false");
        eq(run(cell,sub,open,sv,var("r",n("FunctionCall").t(open).c("arguments",ref(sv)))).get("r"),"3");
        error("Type mismatch",()->run(cell,sub,var("x",make(ct(sub),s("no")))));
        error("Type mismatch",()->run(cell,sub,sv,var("x",call(ref(sv),swap,s("no")))));
        error("Type mismatch",()->run(cell,sub,sv,assign(ref(sv),current,s("no"))));
        N v=tp("V");
        N label=n("RecordField").p("name","label").c("typeAnnotation",n("StringType"));
        N named=n("ClassDeclaration").p("name","Named").c("typeParameters",v).c("superType",ct(cell,var0(v))).c("fields",label);
        N nv=var("c",make(ct(named,n("StringType")),s("a"),s("tag")));
        eq(run(cell,named,nv,var("r",call(ref(nv),swap,s("b")))).get("r"),"b");
        eq(run(cell,named,nv,var("r",is(ref(nv),ct(cell,n("StringType"))))).get("r"),"true");
        eq(run(cell,named,nv,var("r",is(ref(nv),ct(named,n("IntType"))))).get("r"),"false");
        error("Type mismatch",()->run(cell,named,nv,var("x",call(ref(nv),swap,i(1)))));
        // overrides are compared after substituting the superclass arguments
        N fixed=n("MethodDeclaration").p("name","get").c("returnType",n("IntType")).c("expressionBody",i(7));
        fixed.t(get);
        N override=n("ClassDeclaration").p("name","Fixed").c("superType",ct(cell,n("IntType"))).c("methods",fixed);
        eq(run(cell,override,var("r",call(make(ct(override),i(1)),get))).get("r"),"7");
        N wrong=n("ClassDeclaration").p("name","Wrong").c("superType",ct(cell,n("StringType"))).c("methods",fixed);
        error("signature mismatch",()->run(cell,wrong));
        N raw=n("ClassDeclaration").p("name","Raw").c("superType",ct(cell));
        error("count mismatch",()->run(cell,raw));
        // generic interfaces: implementation, substitution, subtyping, and inference
        N e=tp("E");
        N read=n("AbstractMethodDeclaration").p("name","read").c("returnType",var0(e));
        N echoParam=n("Parameter").p("name","e").c("typeAnnotation",var0(e));
        N echo=n("MethodDeclaration").p("name","echo").c("params",echoParam).c("returnType",var0(e)).c("expressionBody",ref(echoParam));
        N source=n("InterfaceDeclaration").p("name","Source").c("typeParameters",e).c("methods",read,echo);
        N it=type("InterfaceType",source).c("typeArguments",n("IntType"));
        N st=type("InterfaceType",source).c("typeArguments",n("StringType"));
        N x=tp("X");
        N held=n("RecordField").p("name","held").c("typeAnnotation",var0(x));
        N readImpl=n("MethodDeclaration").p("name","read").c("returnType",var0(x));
        readImpl.t(read);
        N holder=n("ClassDeclaration").p("name","Holder").c("typeParameters",x).c("fields",held).c("methods",readImpl)
                .c("interfaces",type("InterfaceType",source).c("typeArguments",var0(x)));
        readImpl.c("expressionBody",field(n("ThisExpression").c("type",ct(holder,var0(x))),held));
        N h=var("h",make(ct(holder,n("IntType")),i(4)));
        N asSource=var("s",ref(h)).c("typeAnnotation",it);
        eq(run(source,holder,h,var("r",call(ref(h),read))).get("r"),"4");
        eq(run(source,holder,h,asSource,var("r",call(ref(asSource),read))).get("r"),"4");
        eq(run(source,holder,h,var("r",call(ref(h),echo,i(8)))).get("r"),"8");
        eq(run(source,holder,h,var("r",is(ref(h),it))).get("r"),"true");
        eq(run(source,holder,h,var("r",is(ref(h),st))).get("r"),"false");
        error("Type mismatch",()->run(source,holder,h,var("r",call(ref(h),echo,s("no")))));
        error("Type mismatch",()->run(source,holder,h,var("r",ref(h)).c("typeAnnotation",st)));
        N y=tp("Y");
        N from=n("Parameter").p("name","from").c("typeAnnotation",type("InterfaceType",source).c("typeArguments",var0(y)));
        N pull=n("FunctionDeclaration").p("name","pull").c("typeParameters",y).c("params",from).c("returnType",var0(y))
                .c("expressionBody",call(ref(from),read));
        eq(run(source,holder,pull,h,var("r",n("FunctionCall").t(pull).c("arguments",ref(h)))).get("r"),"4");
        N intRead=n("MethodDeclaration").p("name","read").c("returnType",n("IntType")).c("expressionBody",i(6));
        intRead.t(read);
        N six=n("RecordDeclaration").p("name","Six").c("methods",intRead).c("interfaces",it);
        N bad=n("ClassDeclaration").p("name","Bad").c("methods",intRead).c("interfaces",st);
        error("signature mismatch",()->run(source,bad));
        N raw2=n("ClassDeclaration").p("name","Raw2").c("methods",intRead).c("interfaces",type("InterfaceType",source));
        error("count mismatch",()->run(source,raw2));
        N plain=n("ClassDeclaration").p("name","Plain").c("methods",intRead).c("interfaces",it);
        N pv=var("p",make(type("ClassType",plain)));
        eq(run(source,plain,pv,var("r",call(ref(pv),read))).get("r"),"6");
        N twice=n("ClassDeclaration").p("name","Twice").c("superType",ct(plain)).c("interfaces",st);
        error("Conflicting interface",()->run(source,plain,twice,var("t",make(type("ClassType",twice)))));
        // generic methods: the class parameter and the method parameter together
        N mu=tp("U");
        N other=n("Parameter").p("name","other").c("typeAnnotation",var0(mu));
        N pt=tp("T");
        N kept=n("RecordField").p("name","kept").c("typeAnnotation",var0(pt));
        N pick=n("MethodDeclaration").p("name","pick").c("typeParameters",mu).c("params",other).c("returnType",var0(mu)).c("expressionBody",ref(other));
        N pair=n("ClassDeclaration").p("name","Pair").c("typeParameters",pt).c("fields",kept).c("methods",pick);
        N pv2=var("p",make(ct(pair,n("IntType")),i(1)));
        eq(run(pair,pv2,var("r",call(ref(pv2),pick,s("text")))).get("r"),"text");
        eq(run(pair,pv2,var("r",call(ref(pv2),pick,i(2)))).get("r"),"2");
        N explicit=call(ref(pv2),pick,s("a")); explicit.c("typeArguments",n("StringType"));
        eq(run(pair,pv2,var("r",explicit)).get("r"),"a");
        N wrongArg=call(ref(pv2),pick,s("a")); wrongArg.c("typeArguments",n("IntType"));
        error("Type mismatch",()->run(pair,pv2,var("r",wrongArg)));
        N many=call(ref(pv2),pick,i(1)); many.c("typeArguments",n("IntType"),n("IntType"));
        error("count mismatch",()->run(pair,pv2,var("r",many)));
        N plainCall=call(ref(pv),read); plainCall.c("typeArguments",n("IntType"));
        error("count mismatch",()->run(source,plain,pv,var("r",plainCall)));
        // a method result drives inference of an outer generic function
        eq(run(pair,same,pv2,var("r",n("FunctionCall").t(same).c("arguments",call(ref(pv2),pick,s("z"))))).get("r"),"z");
        // the class parameter in a method parameter stays checked
        N kp=n("Parameter").p("name","k").c("typeAnnotation",var0(pt));
        N wp=tp("W");
        N wparam=n("Parameter").p("name","w").c("typeAnnotation",var0(wp));
        N both=n("MethodDeclaration").p("name","both").c("typeParameters",wp).c("params",kp,wparam).c("returnType",var0(wp)).c("expressionBody",ref(wparam));
        N pairTwo=n("ClassDeclaration").p("name","PairTwo").c("typeParameters",pt).c("fields",kept).c("methods",both);
        N pv3=var("q",make(ct(pairTwo,n("IntType")),i(1)));
        eq(run(pairTwo,pv3,var("r",call(ref(pv3),both,i(2),s("ok")))).get("r"),"ok");
        error("Type mismatch",()->run(pairTwo,pv3,var("r",call(ref(pv3),both,s("no"),s("ok")))));
        N maybePair=var("m",n("NullLiteral").c("type",n("NullableType").c("baseType",ct(pair,n("IntType")))));
        N safe=n("SafeMethodCall").t(pick).c("receiver",ref(maybePair)).c("arguments",s("x"));
        eq(run(pair,maybePair,var("r",safe)).get("r"),"null");
        N abstractGeneric=n("AbstractMethodDeclaration").p("name","g").c("typeParameters",tp("G")).c("returnType",n("IntType"));
        N faceG=n("InterfaceDeclaration").p("name","G").c("methods",abstractGeneric);
        error("cannot be abstract or override",()->run(faceG));
        // declaration-site variance
        N ro=n("OutTypeParameter").p("name","R");
        N rv=n("RecordField").p("name","v").c("typeAnnotation",var0(ro));
        N outBox=n("RecordDeclaration").p("name","OutBox").c("typeParameters",ro).c("fields",rv);
        N rt=n("TypeParameter").p("name","S");
        N fixedField=n("RecordField").p("name","v").c("typeAnnotation",var0(rt));
        N fixedBox=n("RecordDeclaration").p("name","FixedBox").c("typeParameters",rt).c("fields",fixedField);
        N intOut=var("o",n("RecordConstruction").c("type",type("RecordType",outBox).c("typeArguments",n("IntType"))).c("arguments",i(3)));
        N anyOut=type("RecordType",outBox).c("typeArguments",n("AnyType"));
        eq(run(outBox,intOut,var("r",ref(intOut)).c("typeAnnotation",anyOut)).get("r"),"OutBox(3)");
        eq(run(outBox,intOut,var("r",is(ref(intOut),anyOut))).get("r"),"true");
        error("Type mismatch",()->run(outBox,var("o",n("RecordConstruction").c("type",anyOut).c("arguments",i(1))).c("typeAnnotation",type("RecordType",outBox).c("typeArguments",n("IntType")))));
        N intFixed=var("o",n("RecordConstruction").c("type",type("RecordType",fixedBox).c("typeArguments",n("IntType"))).c("arguments",i(3)));
        eq(run(fixedBox,intFixed,var("r",is(ref(intFixed),type("RecordType",fixedBox).c("typeArguments",n("AnyType"))))).get("r"),"false");
        // in parameters accept the opposite direction
        N ci=n("InTypeParameter").p("name","C");
        N item=n("Parameter").p("name","item").c("typeAnnotation",var0(ci));
        N accept=n("MethodDeclaration").p("name","accept").c("params",item).c("returnType",n("IntType")).c("expressionBody",i(1));
        N sink=n("ClassDeclaration").p("name","Sink").c("typeParameters",ci).c("methods",accept);
        N anySink=var("k",make(ct(sink,n("AnyType")))).c("typeAnnotation",ct(sink,n("IntType")));
        eq(run(sink,anySink,var("r",call(ref(anySink),accept,i(4)))).get("r"),"1");
        error("Type mismatch",()->run(sink,var("k",make(ct(sink,n("IntType")))).c("typeAnnotation",ct(sink,n("AnyType")))));
        // out and in are checked where the parameter is used
        N co=n("OutTypeParameter").p("name","O");
        N held2=n("MutableField").p("name","h").c("typeAnnotation",var0(co));
        error("Variance violation",()->run(n("ClassDeclaration").p("name","MutOut").c("typeParameters",co).c("fields",held2)));
        N co2=n("OutTypeParameter").p("name","P");
        N p2=n("Parameter").p("name","p").c("typeAnnotation",var0(co2));
        N put=n("MethodDeclaration").p("name","put").c("params",p2).c("returnType",n("IntType")).c("expressionBody",i(0));
        error("Variance violation",()->run(n("ClassDeclaration").p("name","PutOut").c("typeParameters",co2).c("methods",put)));
        N ci2=n("InTypeParameter").p("name","Q");
        N get2=n("MethodDeclaration").p("name","get").c("returnType",var0(ci2)).c("expressionBody",i(0));
        error("Variance violation",()->run(n("ClassDeclaration").p("name","GetIn").c("typeParameters",ci2).c("methods",get2)));
        // a function parameter flips the direction again
        N co3=n("OutTypeParameter").p("name","W");
        N fn=n("FunctionType").c("parameterTypes",var0(co3)).c("returnType",n("IntType"));
        N use=n("MethodDeclaration").p("name","use").c("params",n("Parameter").p("name","f").c("typeAnnotation",n("FunctionType").c("parameterTypes",var0(co3)).c("returnType",n("IntType")))).c("returnType",n("IntType")).c("expressionBody",i(0));
        eq(run(n("ClassDeclaration").p("name","UseOut").c("typeParameters",co3).c("methods",use),var("ok2",i(1))).get("ok2"),"1");
        N co5=n("OutTypeParameter").p("name","V5");
        N useBad=n("MethodDeclaration").p("name","useBad").c("params",n("Parameter").p("name","f").c("typeAnnotation",n("FunctionType").c("returnType",var0(co5)))).c("returnType",n("IntType")).c("expressionBody",i(0));
        error("Variance violation",()->run(n("ClassDeclaration").p("name","UseBad").c("typeParameters",co5).c("methods",useBad)));
        // nested generic types follow the variance of their own parameters
        N co4=n("OutTypeParameter").p("name","Z");
        N nested=n("RecordField").p("name","n").c("typeAnnotation",type("RecordType",outBox).c("typeArguments",var0(co4)));
        eq(run(outBox,n("RecordDeclaration").p("name","Wrap").c("typeParameters",co4).c("fields",nested),var("ok",i(1))).get("ok"),"1");
        N nestedFixed=n("RecordField").p("name","n").c("typeAnnotation",type("RecordType",fixedBox).c("typeArguments",var0(co4)));
        error("Variance violation",()->run(fixedBox,n("RecordDeclaration").p("name","WrapFixed").c("typeParameters",co4).c("fields",nestedFixed)));
        System.out.println("PASS: "+assertions+" generic class assertions");
    }
}
