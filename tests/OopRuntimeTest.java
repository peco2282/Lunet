import java.util.*;
import lunet.runtime.*;

public final class OopRuntimeTest {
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
    public static void main(String[] args) {
        N rangeContract = method("bounds", null).c("returnType", n("IntRangeType"));
        N rangeInterface = n("InterfaceDeclaration").p("name", "Ranged").c("methods", rangeContract);
        N rangeMethod = method("bounds", n("RangeExpression").c("start", i(1)).c("end", i(3)))
                .c("returnType", n("IntRangeType")).t(rangeContract);
        N rangeRecord = n("RecordDeclaration").p("name", "Span").c("interfaces", type("InterfaceType", rangeInterface))
                .c("methods", rangeMethod);
        N rangeObject = var("span", n("RecordConstruction").c("type", type("RecordType", rangeRecord)));
        eq(run(rangeInterface, rangeRecord, rangeObject, var("v", call(ref(rangeObject), rangeContract))).get("v"), "1..<3");
        N contract = method("read", null);
        N iface = n("InterfaceDeclaration").p("name", "Readable").c("methods", contract);
        N recordMethod = method("read", i(7)).t(contract);
        N record = n("RecordDeclaration").p("name", "Data").c("interfaces", type("InterfaceType", iface)).c("methods", recordMethod);
        N data = var("data", n("RecordConstruction").c("type", type("RecordType", record)));
        eq(run(iface, record, data, var("v", call(ref(data), contract))).get("v"), "7");
        N cast = n("CheckedCastExpression").c("operand", ref(data)).c("type", type("InterfaceType", iface));
        eq(run(iface, record, data, var("v", call(cast, contract))).get("v"), "7");
        N otherContract = method("read", null);
        N otherIface = n("InterfaceDeclaration").p("name", "Other").c("methods", otherContract);
        error("does not belong", () -> run(iface, otherIface, record, data, var("v", call(ref(data), otherContract))));
        error("Type mismatch", () -> run(iface, otherIface, record, data, var("v", n("CheckedCastExpression")
                .c("operand", ref(data)).c("type", type("InterfaceType", otherIface)))));
        N abstractRead = method("read", null);
        N base = n("AbstractClassDeclaration").p("name", "Base").c("methods", abstractRead);
        N wrapper = method("wrapped", call(self(base), abstractRead));
        base.c("methods", abstractRead, wrapper);
        N derivedRead = method("read", i(42)).t(abstractRead);
        N derived = n("ClassDeclaration").p("name", "Derived").c("superType", type("ClassType", base)).c("methods", derivedRead);
        N instance = var("instance", construct(derived));
        // Forward superclass registration and virtual dispatch from an inherited body.
        eq(run(derived, base, instance, var("v", call(ref(instance), wrapper))).get("v"), "42");
        eq(run(base, derived, instance, var("v", n("TypeTestExpression").c("operand", ref(instance)).c("type", type("ClassType", base)))).get("v"), "true");
        error("Cannot instantiate abstract", () -> run(base, var("v", construct(base))));
        N unfinished = n("ClassDeclaration").p("name", "Unfinished").c("superType", type("ClassType", base));
        error("Unimplemented abstract", () -> run(base, unfinished));
        derivedRead.c("returnType", n("StringType"));
        error("Override signature", () -> run(base, derived));
        derivedRead.c("returnType", n("IntType"));
        derivedRead.t(otherContract);
        error("Override target", () -> run(base, otherIface, derived));
        derivedRead.t(abstractRead);
        error("Out-of-file superclass", () -> run(derived));
        N cycle = n("AbstractClassDeclaration").p("name", "Cycle");
        cycle.c("superType", type("ClassType", cycle));
        error("Cyclic", () -> run(cycle));
        N wrongBody = method("bad", null).c("expressionBody", i(1));
        error("Abstract method cannot", () -> run(n("AbstractClassDeclaration").p("name", "Bad").c("methods", wrongBody)));
        N member = n("MutableField").p("name", "value").c("typeAnnotation", n("IntType"));
        N box = n("ClassDeclaration").p("name", "Box").c("fields", member);
        N increment = n("MethodDeclaration").p("name", "increment").c("returnType", n("IntType"))
                .c("body", block(assign(self(box), member, add(field(self(box), member), i(1))),
                        n("ReturnStatement").c("value", field(self(box), member))));
        box.c("methods", increment);
        N boxVar = var("box", construct(box, i(0)));
        N alias = var("alias", ref(boxVar));
        Map<String, Value> result = run(box, boxVar, alias, var("v", call(ref(alias), increment)), var("after", field(ref(boxVar), member)));
        eq(result.get("v"), "1"); eq(result.get("after"), "1");
        error("Constructor argument count", () -> run(box, var("v", construct(box))));
        error("Type mismatch", () -> run(box, var("v", construct(box, s("bad")))));
        error("Type mismatch", () -> run(box, boxVar, assign(ref(boxVar), member, s("bad"))));
        error("Field does not belong", () -> run(box, boxVar, var("v", field(ref(boxVar), n("RecordField")))));
        N immutable = n("RecordField").p("name", "fixed").c("typeAnnotation", n("IntType"));
        N fixed = n("ClassDeclaration").p("name", "Fixed").c("fields", immutable);
        N fixedVar = var("fixed", construct(fixed, i(9)));
        error("immutable field", () -> run(fixed, fixedVar, assign(ref(fixedVar), immutable, i(2))));
        error("Record fields must", () -> run(n("RecordDeclaration").p("name", "Bad").c("fields", member)));
        N task = var("task", n("AsyncExpression").c("operand", call(ref(boxVar), increment)));
        result = run(box, boxVar, task, assign(ref(boxVar), member, i(10)),
                var("worker", n("AwaitExpression").c("operand", ref(task)).c("resultType", n("IntType"))), var("caller", field(ref(boxVar), member)));
        eq(result.get("worker"), "1"); eq(result.get("caller"), "10");
        N localBox = n("Parameter").p("name", "localBox").c("typeAnnotation", type("ClassType", box));
        N aliasTaskFactory = n("FunctionDeclaration").p("name", "aliasTaskFactory").c("params", localBox)
                .c("returnType", n("TaskType")).c("expressionBody", n("AsyncExpression").c("operand",
                        add(call(ref(boxVar), increment), field(ref(localBox), member))));
        N aliasTask = var("aliasTask", n("FunctionCall").t(aliasTaskFactory).c("arguments", ref(boxVar)));
        eq(run(box, boxVar, aliasTaskFactory, aliasTask, var("v", n("AwaitExpression")
                .c("operand", ref(aliasTask)).c("resultType", n("IntType")))).get("v"), "2");
        N input = param("input");
        N sam = method("apply", null, input);
        N functional = n("FunctionalInterfaceDeclaration").p("name", "IntTransform").c("methods", sam);
        N captured = n("MutableVariableDeclaration").p("name", "captured").c("value", i(2));
        N lp = param("input");
        N lambdaBody = n("LambdaBody").c("params", lp).c("returnType", n("IntType")).c("expressionBody", add(ref(lp), ref(captured)));
        N lambda = var("lambda", n("LambdaExpression").c("type", type("InterfaceType", functional)).c("implementation", lambdaBody));
        eq(run(functional, captured, lambda, var("v", call(ref(lambda), sam, i(3)))).get("v"), "5");
        eq(run(functional, captured, lambda, n("AssignmentStatement").c("target", ref(captured)).c("value", i(9)),
                var("v", call(ref(lambda), sam, i(3)))).get("v"), "12");
        N lambdaTask = var("task", n("AsyncExpression").c("operand", call(ref(lambda), sam, i(3))));
        eq(run(functional, captured, lambda, lambdaTask, n("AssignmentStatement").c("target", ref(captured)).c("value", i(9)),
                var("v", n("AwaitExpression").c("operand", ref(lambdaTask)).c("resultType", n("IntType")))).get("v"), "5");
        error("Method argument count", () -> run(functional, captured, lambda, var("v", call(ref(lambda), sam))));
        error("Type mismatch", () -> run(functional, captured, lambda, var("v", call(ref(lambda), sam, s("bad")))));
        lambdaBody.c("returnType", n("StringType"));
        error("Lambda signature", () -> run(functional, captured, lambda));
        lambdaBody.c("returnType", n("IntType"));
        functional.c("methods", sam, method("second", null));
        error("requires one abstract method", () -> run(functional));
        functional.c("methods", sam);
        N concreteDefault = method("defaultValue", i(8));
        functional.c("methods", sam, concreteDefault);
        eq(run(functional, captured, lambda, var("v", call(ref(lambda), concreteDefault))).get("v"), "8");
        // A local captured binding remains available after the creating function returns.
        N local = param("local"); N arg = param("arg");
        N factoryBody = n("LambdaBody").c("params", arg).c("returnType", n("IntType")).c("expressionBody", add(ref(local), ref(arg)));
        N factory = n("FunctionDeclaration").p("name", "factory").c("params", local).c("returnType", type("InterfaceType", functional))
                .c("expressionBody", n("LambdaExpression").c("type", type("InterfaceType", functional)).c("implementation", factoryBody));
        N made = var("made", n("FunctionCall").t(factory).c("arguments", i(10)));
        eq(run(functional, factory, made, var("v", call(ref(made), sam, i(4)))).get("v"), "14");
        error("this outside", () -> run(box, var("v", self(box))));
        System.out.println("PASS: " + assertions + " object runtime assertions");
    }
}
