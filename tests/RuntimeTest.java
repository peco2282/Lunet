import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lunet.runtime.Interpreter;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SavedModel;
import lunet.runtime.Value;

public final class RuntimeTest {
    private static int assertions;

    private static final class N implements Node {
        private final String kind;
        private final Map<String, String> props = new HashMap<>();
        private final Map<String, List<Node>> kids = new HashMap<>();
        private Node target;
        N(String kind) { this.kind = kind; }
        N p(String key, String value) { props.put(key, value); return this; }
        N c(String role, Node... nodes) { kids.put(role, new ArrayList<>(List.of(nodes))); return this; }
        N t(Node node) { target = node; return this; }
        public String kind() { return kind; }
        public String property(String key) { return props.get(key); }
        public List<Node> children(String role) { return kids.getOrDefault(role, List.of()); }
        public Node target() { return target; }
    }

    private static N n(String kind) { return new N(kind); }
    private static N integer(int value) { return n("IntLiteral").p("value", "" + value); }
    private static N bool(boolean value) { return n("BoolLiteral").p("value", "" + value); }
    private static N string(String value) { return n("StringLiteral").p("value", value); }
    private static N ref(Node target) { return n("VariableReference").t(target); }
    private static N variable(String name, Node value) { return n("VariableDeclaration").p("name", name).c("value", value); }
    private static N block(Node... statements) { return n("Block").c("statements", statements); }
    private static N file(Node... statements) { return n("File").c("statements", statements); }
    private static N ret(Node value) { return n("ReturnStatement").c("value", value); }
    private static N call(Node function, Node... args) { return n("FunctionCall").t(function).c("arguments", args); }
    private static N named(Node parameter, Node value) { return n("NamedArgument").t(parameter).c("value", value); }
    private static N binary(String kind, String operator, Node left, Node right) {
        return n(kind).p("operator", operator).c("left", left).c("right", right);
    }
    private static N arithmetic(String operator, Node left, Node right) {
        return binary("BinaryExpression", operator, left, right);
    }
    private static N array(Node... values) { return n("ArrayLiteral").c("elements", values); }
    private static N access(Node array, Node index) { return n("ArrayAccess").c("array", array).c("index", index); }
    private static N length(Node array) { return n("ArrayLength").c("array", array); }
    private static N range(Node start, Node end) { return n("RangeExpression").c("start", start).c("end", end); }
    private static N function(String name, Node body, Node... params) {
        return n("FunctionDeclaration").p("name", name).c("params", params)
                .c("returnType", n("IntType")).c("body", body);
    }
    private static N expressionFunction(String name, Node expression, Node parameter) {
        return n("FunctionDeclaration").p("name", name).c("params", parameter)
                .c("returnType", n("IntType")).c("expressionBody", expression);
    }
    private static N parameter(String name) {
        return n("Parameter").p("name", name).c("typeAnnotation", n("IntType"));
    }
    private static Map<String, Value> run(Node... statements) { return new Interpreter().executeFile(file(statements)); }
    private static void equal(Object actual, Object expected) {
        assertions++;
        if (actual instanceof Value value && expected instanceof String) actual = Value.display(value);
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private static void error(String message, Runnable action) {
        assertions++;
        try { action.run(); }
        catch (RuntimeError error) {
            if (!error.getMessage().contains(message)) throw new AssertionError(error);
            return;
        }
        throw new AssertionError("Expected RuntimeError: " + message);
    }

    public static void main(String[] args) {
        // IntRange remains a distinct value type through declarations, calls, and containers.
        N typedRange = variable("r", range(integer(1), integer(4))).c("typeAnnotation", n("IntRangeType"));
        equal(run(typedRange, variable("inside", n("InExpression").c("left", integer(2)).c("right", ref(typedRange))))
                .get("inside"), "true");
        error("Type mismatch", () -> run(variable("r", integer(1)).c("typeAnnotation", n("IntRangeType"))));
        N rangeArgument = n("Parameter").p("name", "r").c("typeAnnotation", n("IntRangeType"));
        N rangeIdentity = function("rangeIdentity", block(ret(ref(rangeArgument))), rangeArgument).c("returnType", n("IntRangeType"));
        equal(run(rangeIdentity, variable("v", call(rangeIdentity, range(integer(-1), integer(2))))).get("v"), "-1..<2");
        error("Type mismatch", () -> run(rangeIdentity, variable("v", call(rangeIdentity, integer(1)))));
        N badRange = function("badRange", block(ret(integer(1)))).c("returnType", n("IntRangeType"));
        error("Type mismatch", () -> run(badRange, variable("v", call(badRange))));
        equal(run(variable("v", n("TypeTestExpression").c("operand", range(integer(0), integer(2)))
                .c("type", n("IntRangeType")))).get("v"), "true");
        equal(run(variable("v", n("TypeTestExpression").c("operand", integer(2)).c("type", n("IntRangeType")))).get("v"), "false");
        equal(run(variable("v", n("CheckedCastExpression").c("operand", range(integer(0), integer(2)))
                .c("type", n("IntRangeType")))).get("v"), "0..<2");
        equal(run(variable("v", array(range(integer(0), integer(1)))).c("typeAnnotation",
                n("ArrayType").c("elementType", n("IntRangeType")))).get("v"), "[0..<1]");
        equal(run(variable("v", n("NullLiteral").c("type", n("NullableType").c("baseType", n("IntRangeType"))))
                .c("typeAnnotation", n("NullableType").c("baseType", n("IntRangeType")))).get("v"), "null");
        // A loop's stored initializer is ignored; the element (and optional annotation) supplies its type.
        N wordBinding = variable("word", arithmetic("/", integer(1), integer(0))).c("typeAnnotation", n("StringType"));
        N wordLoop = n("ForStatement").c("variable", wordBinding).c("iterable", array(string("first"), string("second")))
                .c("body", block(ret(ref(wordBinding))));
        N firstWord = function("firstWord", block(wordLoop, ret(string("empty")))).c("returnType", n("StringType"));
        equal(run(firstWord, variable("v", call(firstWord))).get("v"), "first");
        N wrongBinding = variable("word", integer(0)).c("typeAnnotation", n("IntType"));
        error("Type mismatch", () -> run(n("ForStatement").c("variable", wrongBinding)
                .c("iterable", array(string("bad"))).c("body", block())));
        N boolBinding = variable("flag", integer(0));
        N firstFlag = function("firstFlag", block(n("ForStatement").c("variable", boolBinding)
                .c("iterable", array(bool(true))).c("body", block(ret(ref(boolBinding)))), ret(bool(false))))
                .c("returnType", n("BoolType"));
        equal(run(firstFlag, variable("v", call(firstFlag))).get("v"), "true");
        N rangeBinding = variable("i", string("unused"));
        N firstFromRange = function("firstFromRange", block(n("ForStatement").c("variable", rangeBinding)
                .c("iterable", call(rangeIdentity, range(integer(2), integer(4))))
                .c("body", block(ret(ref(rangeBinding)))), ret(integer(-1))));
        equal(run(rangeIdentity, firstFromRange, variable("v", call(firstFromRange))).get("v"), "2");
        error("Expected Array or range", () -> run(n("ForStatement").c("variable", variable("i", integer(0)))
                .c("iterable", integer(1)).c("body", block())));
        error("Membership requires", () -> run(variable("v", n("InExpression").c("left", integer(1)).c("right", integer(2)))));
        error("Expected Int", () -> run(variable("v", n("InExpression").c("left", string("bad"))
                .c("right", range(integer(0), integer(2))))));
        equal(run(variable("v", n("InExpression").c("left", string("a")).c("right", array(string("a"), string("b")))))
                .get("v"), "true");
        equal(run(variable("v", n("InExpression").c("left", integer(Integer.MAX_VALUE))
                .c("right", range(integer(Integer.MAX_VALUE - 1), integer(Integer.MAX_VALUE))))).get("v"), "false");
        N boundaryBinding = variable("i", integer(0));
        List<String> boundaryOutput = new ArrayList<>();
        new Interpreter(boundaryOutput::add).executeFile(file(n("ForStatement").c("variable", boundaryBinding)
                .c("iterable", range(integer(Integer.MAX_VALUE - 1), integer(Integer.MAX_VALUE)))
                .c("body", block(n("PrintStatement").c("value", ref(boundaryBinding))))));
        equal(boundaryOutput, List.of("2147483646"));
        equal(run(n("ForStatement").c("variable", variable("i", integer(0)))
                .c("iterable", range(integer(4), integer(2)))
                .c("body", block(n("PrintStatement").c("value", arithmetic("/", integer(1), integer(0)))))).size(), 0);
        error("Execution step limit", () -> new Interpreter(20, 128).executeFile(file(n("ForStatement")
                .c("variable", variable("i", integer(0))).c("iterable", range(integer(0), integer(Integer.MAX_VALUE)))
                .c("body", block()))));
        for (String missing : List.of("variable", "iterable", "body")) {
            N incompleteLoop = n("ForStatement").c("variable", variable("i", integer(0)))
                    .c("iterable", range(integer(0), integer(1))).c("body", block());
            incompleteLoop.kids.remove(missing);
            error("Missing", () -> run(incompleteLoop));
        }
        N scopedBinding = variable("scoped", integer(0));
        N scopedLoop = n("ForStatement").c("variable", scopedBinding).c("iterable", range(integer(0), integer(1))).c("body", block());
        error("outside lexical scope", () -> run(scopedLoop, variable("escaped", ref(scopedBinding))));
        error("outside lexical scope", () -> run(n("ForStatement").c("variable", scopedBinding)
                .c("iterable", array(ref(scopedBinding))).c("body", block())));
        // Phase 1.2a: runtime contract for the newly constrained array receivers.
        for (String kind : List.of("ArrayLength", "ArrayReduction", "ArrayReverse", "ArrayDistinct", "ArraySorted")) {
            error("Expected Array", () -> run(variable("v", n(kind).p("operation", "sum").c("array", integer(1)))));
            error("Missing", () -> run(variable("v", n(kind).p("operation", "sum"))));
        }
        for (String operation : List.of("sum", "min", "max")) {
            error("Expected Int", () -> run(variable("v", n("ArrayReduction").p("operation", operation)
                    .c("array", array(string("bad"))))));
            error("Expected Int", () -> run(variable("v", n("ArrayReduction").p("operation", operation)
                    .c("array", array(bool(true))))));
        }
        equal(run(variable("v", n("ArrayReduction").p("operation", "sum").c("array", array()))).get("v"), "0");
        for (String operation : List.of("min", "max")) {
            error("Cannot reduce empty array", () -> run(variable("v", n("ArrayReduction").p("operation", operation).c("array", array()))));
        }
        error("overflow", () -> run(variable("v", n("ArrayReduction").p("operation", "sum")
                .c("array", array(integer(Integer.MAX_VALUE), integer(1))))));
        equal(run(variable("v", n("ArrayReverse").c("array", array(bool(true), bool(false))))).get("v"), "[false, true]");
        equal(run(variable("v", n("ArrayDistinct").c("array", array(bool(true), bool(false), bool(true))))).get("v"), "[true, false]");
        equal(run(variable("v", length(array(array(), array(integer(1)))))).get("v"), "2");
        error("sorted requires", () -> run(variable("v", n("ArraySorted").c("array", array(array(integer(1)))))));
        error("sorted requires", () -> run(variable("v", n("ArraySorted").c("array",
                array(n("NullLiteral").c("type", n("NullableType").c("baseType", n("StringType"))))))));
        equal(run(variable("v", n("ArraySorted").c("array", array()))).get("v"), "[]");
        // Phase 1 array inference examples: execute the corresponding ASTs independently of MPS.
        equal(run(variable("v", access(array(string("a"), string("b")), integer(1)))).get("v"), "b");
        equal(run(variable("v", access(array(bool(true)), integer(0)))).get("v"), new Value.BoolValue(true));
        equal(run(variable("v", access(access(array(array(integer(9))), integer(0)), integer(0)))).get("v"), new Value.IntValue(9));
        N typedEmpty = variable("empty", array()).c("typeAnnotation", n("ArrayType").c("elementType", n("StringType")));
        equal(run(typedEmpty).get("empty"), "[]");
        N arrayReturn = function("arrayReturn", block(ret(array(integer(3), integer(4)))))
                .c("returnType", n("ArrayType").c("elementType", n("IntType")));
        equal(run(arrayReturn, variable("v", access(call(arrayReturn), integer(1)))).get("v"), new Value.IntValue(4));
        equal(run(variable("v", arithmetic("*", arithmetic("+", array(integer(1)), array(integer(2))), integer(4)))).get("v"), "[12]");
        equal(run(variable("v", arithmetic("+", array(), integer(1)))).get("v"), "[]");
        equal(run(variable("v", arithmetic("-", array(integer(4)), array(integer(7))))).get("v"), "[-3]");
        equal(run(variable("v", arithmetic("/", array(integer(-7)), array(integer(2))))).get("v"), "[-3]");
        error("Array arithmetic requires", () -> run(variable("v", arithmetic("+", integer(1), array(integer(2))))));
        error("Expected Array", () -> run(variable("v", access(integer(1), integer(0)))));
        error("Missing", () -> run(variable("v", n("ArrayAccess").c("index", integer(0)))));
        error("Missing", () -> run(variable("v", n("ArrayAccess").c("array", array(integer(1))))));
        // Array element compatibility: scalar, empty, nested, nullable and function values.
        equal(run(variable("v", array())).get("v"), "[]");
        equal(run(variable("v", array(integer(Integer.MIN_VALUE), integer(Integer.MAX_VALUE)))).get("v"), "[-2147483648, 2147483647]");
        equal(run(variable("v", array(string("a"), string("b")))).get("v"), "[a, b]");
        equal(run(variable("v", array(bool(true), bool(false)))).get("v"), "[true, false]");
        error("different types", () -> run(variable("v", array(integer(1), string("bad")))));
        error("different types", () -> run(variable("v", array(integer(1), bool(true)))));
        equal(run(variable("v", array(array(integer(1)), array(integer(2), integer(3))))).get("v"), "[[1], [2, 3]]");
        error("different types", () -> run(variable("v", array(array(integer(1)), array(string("bad"))))));
        equal(run(variable("v", array(n("NullLiteral").c("type", n("NullableType").c("baseType", n("IntType"))),
                n("NullLiteral").c("type", n("NullableType").c("baseType", n("IntType")))))).get("v"), "[null, null]");
        equal(run(variable("v", array(array(), array(integer(1)), array(integer(2))))).get("v"), "[[], [1], [2]]");
        error("different types", () -> run(variable("v", array(array(), array(integer(1)), array(string("bad"))))));
        error("different types", () -> run(variable("v", array(array(array()), array(array(integer(1))), array(array(bool(true)))))));
        N nullableElement = variable("nullableElement", integer(1))
                .c("typeAnnotation", n("NullableType").c("baseType", n("IntType")));
        N nullInt = n("NullLiteral").c("type", n("NullableType").c("baseType", n("IntType")));
        equal(run(nullableElement, variable("v", array(nullInt, ref(nullableElement)))).get("v"), "[null, 1]");
        equal(run(nullableElement, variable("v", array(ref(nullableElement), nullInt))).get("v"), "[1, null]");
        equal(run(nullableElement, variable("v", n("InExpression").c("left", ref(nullableElement))
                .c("right", array(nullInt, ref(nullableElement))))).get("v"), "true");
        equal(run(nullableElement, variable("v", n("InExpression").c("left",
                n("NullLiteral").c("type", n("NullableType").c("baseType", n("IntType"))))
                .c("right", array(ref(nullableElement), nullInt)))).get("v"), "true");
        error("different types", () -> run(variable("v", array(nullInt, string("bad")))));
        error("different types", () -> run(variable("v", array(nullInt,
                n("NullLiteral").c("type", n("NullableType").c("baseType", n("StringType")))))));
        N nullRow = n("NullLiteral").c("type", n("NullableType")
                .c("baseType", n("ArrayType").c("elementType", n("IntType"))));
        equal(run(variable("v", array(array(integer(2)), nullRow))).get("v"), "[[2], null]");
        error("different types", () -> run(variable("v", array(nullRow, array(string("bad"))))));
        error("Repeated nullable", () -> run(variable("v", n("NullLiteral").c("type", n("NullableType")
                .c("baseType", n("NullableType").c("baseType", n("IntType")))))));
        error("Missing array element type", () -> run(variable("v", array()).c("typeAnnotation", n("ArrayType"))));
        N arrayElementFunction = function("arrayElement", block(ret(integer(7))));
        equal(run(arrayElementFunction, variable("v", array(call(arrayElementFunction), integer(8)))).get("v"), "[7, 8]");
        N a = parameter("a");
        N b = parameter("b");
        N sum = variable("sum", arithmetic("+", ref(a), ref(b)));
        N add = function("add", block(sum, ret(ref(sum))), a, b);
        N x = variable("x", integer(10));
        N y = variable("y", integer(20));
        equal(run(add, x, y, variable("result", call(add, ref(x), ref(y)))).get("result"), new Value.IntValue(30));
        equal(run(variable("result", call(add, integer(10), integer(20))), add).get("result"), new Value.IntValue(30));
        error("argument count", () -> run(add, variable("bad", call(add, integer(1)))));
        error("Type mismatch", () -> run(add, variable("bad", call(add, bool(true), integer(1)))));
        error("function target", () -> run(variable("bad", call(add, integer(1), integer(2)))));

        N outer = variable("value", integer(7));
        N reader = function("reader", block(ret(ref(outer))));
        N shadow = variable("value", integer(99));
        N wrapper = function("wrapper", block(shadow, ret(call(reader))));
        equal(run(outer, reader, wrapper, variable("result", call(wrapper))).get("result"), new Value.IntValue(7));
        N shadowReader = function("shadowReader", block(shadow, ret(ref(shadow))));
        equal(run(outer, shadowReader, variable("result", call(shadowReader))).get("result"), new Value.IntValue(99));
        N hiddenLink = function("hidden", block(shadow, ret(ref(outer))));
        error("lexical scope", () -> run(outer, hiddenLink, variable("bad", call(hiddenLink))));
        N future = variable("future", integer(5));
        N early = function("early", block(ret(ref(future))));
        error("lexical scope", () -> run(early, future, variable("bad", call(early))));
        error("lexical scope", () -> run(variable("bad", ref(future)), future));
        N self = n("VariableDeclaration").p("name", "self");
        self.c("value", ref(self));
        error("lexical scope", () -> run(self));
        N local = variable("local", integer(1));
        error("lexical scope", () -> run(block(local), variable("bad", ref(local))));

        N conditional = function("conditional", block(n("IfStatement").c("condition", bool(false))
                .c("body", block(ret(integer(10)))).c("elseBody", block(block(ret(integer(20))))), ret(integer(0))));
        equal(run(conditional, variable("result", call(conditional))).get("result"), new Value.IntValue(20));
        N thenFunction = function("then", block(n("IfStatement").c("condition", bool(true))
                .c("body", block(ret(integer(10)))), ret(integer(0))));
        equal(run(thenFunction, variable("result", call(thenFunction))).get("result"), new Value.IntValue(10));
        N param = parameter("v");
        N localParamShadow = variable("v", integer(3));
        N paramShadow = function("paramShadow", block(localParamShadow, ret(ref(localParamShadow))), param);
        equal(run(paramShadow, variable("result", call(paramShadow, integer(2)))).get("result"), new Value.IntValue(3));

        for (String op : List.of("&&", "||")) {
            boolean left = "||".equals(op);
            Node bad = arithmetic("/", integer(1), integer(0));
            equal(run(variable("result", binary("LogicalBinaryExpression", op, bool(left), bad))).get("result"),
                    new Value.BoolValue(left));
        }
        equal(run(variable("result", n("NegateExpression").c("operand", n("NegateExpression").c("operand", n("NegateExpression").c("operand", integer(5)))))).get("result"), new Value.IntValue(-5));
        error("Integer overflow", () -> run(variable("bad", n("NegateExpression").c("operand", integer(Integer.MIN_VALUE)))));
        error("Missing expression", () -> run(variable("bad", n("NegateExpression"))));
        equal(run(variable("result", n("LogicalNotExpression").c("operand", bool(true)))).get("result"), new Value.BoolValue(false));
        error("Expected Bool", () -> run(variable("bad", binary("LogicalBinaryExpression", "&&", bool(true), integer(1)))));
        for (String op : List.of("==", "!=", "<", "<=", ">", ">=")) {
            boolean expected = List.of("!=", "<", "<=").contains(op);
            equal(run(variable("result", binary("ComparisonExpression", op, integer(1), integer(2)))).get("result"), new Value.BoolValue(expected));
        }
        equal(run(variable("sameString", binary("ComparisonExpression", "==", string("Lunet"), string("Lunet")))).get("sameString"), new Value.BoolValue(true));
        equal(run(variable("differentString", binary("ComparisonExpression", "!=", string("Lunet"), string("Java")))).get("differentString"), new Value.BoolValue(true));
        equal(run(variable("sameBool", binary("ComparisonExpression", "==", bool(true), bool(true)))).get("sameBool"), new Value.BoolValue(true));
        equal(run(variable("differentBool", binary("ComparisonExpression", "!=", bool(true), bool(false)))).get("differentBool"), new Value.BoolValue(true));
        error("String comparison", () -> run(variable("bad", binary("ComparisonExpression", "<", string("a"), string("b")))));
        error("Expected Int", () -> run(variable("bad", binary("ComparisonExpression", "==", string("a"), bool(true)))));
        equal(run(variable("s", n("StringLiteral").p("value", "Lunet"))).get("s"), new Value.StringValue("Lunet"));
        equal(run(variable("b", bool(false))).get("b"), new Value.BoolValue(false));
        equal(run(variable("i", arithmetic("-", integer(5), integer(3)))).get("i"), new Value.IntValue(2));
        equal(run(variable("i", arithmetic("*", integer(5), integer(3)))).get("i"), new Value.IntValue(15));
        equal(run(variable("i", arithmetic("/", integer(-7), integer(2)))).get("i"), new Value.IntValue(-3));
        error("Division by zero", () -> run(variable("bad", arithmetic("/", integer(1), integer(0)))));
        error("overflow", () -> run(variable("bad", arithmetic("+", integer(Integer.MAX_VALUE), integer(1)))));
        error("overflow", () -> run(variable("bad", arithmetic("/", integer(Integer.MIN_VALUE), integer(-1)))));
        error("Expected Int", () -> run(variable("bad", arithmetic("+", bool(true), integer(1)))));
        error("Missing expression", () -> run(n("VariableDeclaration").p("name", "bad")));
        error("lexical scope", () -> run(variable("bad", ref(null))));
        error("Expected Bool", () -> run(n("IfStatement").c("condition", integer(1))));
        error("Return outside", () -> run(ret(integer(1))));
        N noReturn = function("noReturn", block());
        error("without return", () -> run(noReturn, variable("bad", call(noReturn))));
        N wrongReturn = function("wrongReturn", block(ret(bool(true))));
        error("Type mismatch", () -> run(wrongReturn, variable("bad", call(wrongReturn))));
        error("Type mismatch", () -> run(variable("bad", bool(false)).c("typeAnnotation", n("IntType"))));
        error("duplicate declaration", () -> run(block(variable("d", integer(1)), variable("d", integer(2)))));
        N duplicateParams = function("duplicateParams", block(ret(integer(1))), parameter("a"), parameter("a"));
        error("duplicate declaration", () -> run(duplicateParams));
        N missingType = n("Parameter").p("name", "a");
        N incomplete = function("incomplete", block(ret(integer(1))), missingType);
        error("Missing type", () -> run(incomplete, variable("bad", call(incomplete, integer(1)))));
        N missingReturn = function("missingReturn", block(ret(integer(1)))).c("returnType");
        error("Missing type", () -> run(missingReturn, variable("bad", call(missingReturn))));
        error("Missing expression", () -> run(n("IfStatement")));
        error("Missing expression", () -> run(n("ReturnStatement")));
        error("Missing expression", () -> run(variable("bad", n("LogicalNotExpression"))));
        error("Missing expression", () -> run(variable("bad", n("BinaryExpression").p("operator", "+").c("left", integer(1)))));

        N count = parameter("n");
        N recursive = function("factorial", block(), count);
        recursive.c("body", block(n("IfStatement")
                .c("condition", binary("ComparisonExpression", "<=", ref(count), integer(1)))
                .c("body", block(ret(integer(1)))) ,
                ret(arithmetic("*", ref(count), call(recursive, arithmetic("-", ref(count), integer(1)))))));
        equal(run(recursive, variable("result", call(recursive, integer(5)))).get("result"), new Value.IntValue(120));
        N loop = function("loop", block());
        loop.c("body", block(ret(call(loop))));
        error("depth limit", () -> run(loop, variable("bad", call(loop))));
        error("step limit", () -> new Interpreter(1, 20).executeFile(file(variable("bad", integer(1)))));
        N cycle = block();
        cycle.c("statements", cycle);
        error("Cyclic", () -> run(cycle));

        equal(run(variable("a", array(integer(1), integer(2), integer(3))),
                variable("b", access(array(integer(4), integer(5)), integer(1)))).get("b"), new Value.IntValue(5));
        equal(run(variable("size", length(array(integer(1), integer(2), integer(3))))).get("size"), new Value.IntValue(3));
        equal(run(variable("scaled", arithmetic("*", array(integer(1), integer(2)), integer(3)))).get("scaled"),
                new Value.ArrayValue(List.of(new Value.IntValue(3), new Value.IntValue(6))));
        equal(run(variable("summed", arithmetic("+", array(integer(1), integer(2)), array(integer(3), integer(4))))).get("summed"),
                new Value.ArrayValue(List.of(new Value.IntValue(4), new Value.IntValue(6))));
        error("Array index", () -> run(variable("bad", access(array(integer(1)), integer(1)))));
        error("Array index", () -> run(variable("bad", access(array(integer(1)), integer(-1)))));
        error("Expected Int", () -> run(variable("bad", access(array(integer(1)), bool(true)))));
        error("different types", () -> run(variable("bad", array(integer(1), string("x")))));
        equal(run(variable("empty", array())).get("empty"), new Value.ArrayValue(List.of()));
        error("Array lengths", () -> run(variable("bad", arithmetic("+", array(integer(1)), array(integer(1), integer(2))))));
        for (String operator : new String[] {"+", "-", "*", "/"}) {
            error("Array lengths", () -> run(variable("bad", arithmetic(operator, array(), array(integer(1))))));
            error("Array lengths", () -> run(variable("bad", arithmetic(operator, array(integer(1)), array()))));
        }
        error("Expected Int", () -> run(variable("bad", arithmetic("+", array(string("a")), integer(1)))));
        error("Expected Int", () -> run(variable("bad", arithmetic("+", array(bool(true)), integer(1)))));
        error("Division by zero", () -> run(variable("bad", arithmetic("/", array(integer(4)), integer(0)))));
        error("overflow", () -> run(variable("bad", arithmetic("+", array(integer(Integer.MAX_VALUE)), integer(1)))));
        N loopVariable = variable("i", integer(0));
        N loopBody = block(variable("last", ref(loopVariable)));
        N loopStatement = n("ForStatement").c("variable", loopVariable)
                .c("iterable", range(integer(0), integer(3))).c("body", loopBody);
        equal(run(loopStatement, variable("after", integer(1))).get("after"), new Value.IntValue(1));
        N firstRangeVariable = variable("i", integer(0));
        N firstRange = n("ForStatement").c("variable", firstRangeVariable)
                .c("iterable", range(integer(0), integer(3))).c("body", block(ret(ref(firstRangeVariable))));
        N firstRangeFunction = function("firstRange", block(firstRange, ret(integer(-1))));
        equal(run(firstRangeFunction, variable("result", call(firstRangeFunction))).get("result"), new Value.IntValue(0));
        N firstArrayVariable = variable("item", integer(0));
        N firstArray = n("ForStatement").c("variable", firstArrayVariable)
                .c("iterable", array(integer(4), integer(5))).c("body", block(ret(ref(firstArrayVariable))));
        N firstArrayFunction = function("firstArray", block(firstArray, ret(integer(-1))));
        equal(run(firstArrayFunction, variable("result", call(firstArrayFunction))).get("result"), new Value.IntValue(4));
        N emptyRangeVariable = variable("i", integer(0));
        N emptyRange = n("ForStatement").c("variable", emptyRangeVariable)
                .c("iterable", range(integer(3), integer(3))).c("body", block(ret(integer(0))));
        N emptyRangeFunction = function("emptyRange", block(emptyRange, ret(integer(9))));
        equal(run(emptyRangeFunction, variable("result", call(emptyRangeFunction))).get("result"), new Value.IntValue(9));

        N defaultParameter = parameter("b").c("defaultValue", integer(2));
        N namedA = parameter("a");
        N namedSum = function("namedSum", block(ret(arithmetic("+", ref(namedA), ref(defaultParameter)))),
                namedA, defaultParameter);
        equal(run(namedSum, variable("result", call(namedSum, named(namedA, integer(5))))).get("result"),
                new Value.IntValue(7));
        equal(run(namedSum, variable("result", call(namedSum, named(defaultParameter, integer(4)), named(namedA, integer(5))))).get("result"),
                new Value.IntValue(9));
        error("Duplicate", () -> run(namedSum, variable("bad", call(namedSum, named(namedA, integer(1)), named(namedA, integer(2))))));
        error("Missing required", () -> run(namedSum, variable("bad", call(namedSum))));
        error("unknown named", () -> run(namedSum, variable("bad", call(namedSum, named(parameter("unknown"), integer(1))))));
        error("Positional argument", () -> run(namedSum,
                variable("bad", call(namedSum, named(defaultParameter, integer(4)), integer(5)))));
        N invalidDefault = parameter("value").c("defaultValue", bool(true));
        N invalidDefaultFunction = function("invalidDefault", block(ret(ref(invalidDefault))), invalidDefault);
        error("Type mismatch", () -> run(invalidDefaultFunction,
                variable("bad", call(invalidDefaultFunction))));
        N shortParameter = parameter("x");
        N twice = expressionFunction("twice", arithmetic("*", ref(shortParameter), integer(2)), shortParameter);
        equal(run(twice, variable("result", call(twice, integer(6)))).get("result"), new Value.IntValue(12));

        List<String> printed = new ArrayList<>();
        N printedParameter = parameter("value");
        N printer = function("printer", block(n("PrintStatement").c("value", ref(printedParameter)),
                ret(ref(printedParameter))), printedParameter);
        new Interpreter(printed::add).executeFile(file(
                n("PrintStatement").c("value", integer(1)),
                n("IfStatement").c("condition", bool(true))
                        .c("body", block(n("PrintStatement").c("value", integer(2)))),
                printer,
                variable("printedResult", call(printer, integer(5))),
                n("PrintStatement").c("value", range(integer(0), integer(3))),
                n("AssertStatement").c("condition", bool(true))));
        equal(printed, List.of("1", "2", "5", "0..<3"));
        error("Assertion failed", () -> run(n("AssertStatement").c("condition", bool(false))));
        error("Expected Bool", () -> run(n("AssertStatement").c("condition", integer(1))));
        error("Missing expression", () -> run(n("AssertStatement")));
        error("Missing expression", () -> run(n("PrintStatement")));
        N concat = n("StringConcatenation").c("left", string("Hello, ")).c("right", string("Lunet"));
        equal(run(variable("greeting", concat)).get("greeting"), new Value.StringValue("Hello, Lunet"));
        error("String concatenation", () -> run(variable("bad", n("StringConcatenation")
                .c("left", string("x")).c("right", integer(1)))));
        error("Missing expression", () -> run(variable("bad", n("StringConcatenation")
                .c("left", string("x")))));

        N typeTestInt = n("TypeTestExpression").c("operand", integer(7)).c("type", n("IntType"));
        equal(run(variable("isInt", typeTestInt)).get("isInt"), new Value.BoolValue(true));
        equal(run(variable("isString", n("TypeTestExpression").c("operand", string("x"))
                .c("type", n("IntType")))).get("isString"), new Value.BoolValue(false));
        equal(run(variable("isBool", n("TypeTestExpression").c("operand", bool(true))
                .c("type", n("BoolType")))).get("isBool"), new Value.BoolValue(true));
        equal(run(variable("isArray", n("TypeTestExpression").c("operand", array(integer(1), integer(2)))
                .c("type", n("ArrayType").c("elementType", n("IntType"))))).get("isArray"),
                new Value.BoolValue(true));
        equal(run(variable("wrongArray", n("TypeTestExpression").c("operand", array(integer(1)))
                .c("type", n("ArrayType").c("elementType", n("StringType"))))).get("wrongArray"),
                new Value.BoolValue(false));
        error("Missing type test type", () -> run(variable("bad", n("TypeTestExpression")
                .c("operand", integer(1)))));
        error("Missing array element type", () -> run(variable("bad", n("TypeTestExpression")
                .c("operand", array(integer(1))).c("type", n("ArrayType")))));
        error("Unsupported type test", () -> run(variable("bad", n("TypeTestExpression")
                .c("operand", integer(1)).c("type", n("UnknownType")))));

        List<String> whenOutput = new ArrayList<>();
        new Interpreter(whenOutput::add).executeFile(file(n("WhenStatement")
                .c("branches", n("WhenBranch").c("condition", bool(false))
                                .c("body", block(n("PrintStatement").c("value", string("first")))),
                        n("WhenBranch").c("condition", bool(true))
                                .c("body", block(n("PrintStatement").c("value", string("second")))),
                        n("WhenBranch").c("condition", bool(true))
                                .c("body", block(n("PrintStatement").c("value", string("third")))))
                .c("elseBody", block(n("PrintStatement").c("value", string("else"))))));
        equal(whenOutput, List.of("second"));
        List<String> elseOutput = new ArrayList<>();
        new Interpreter(elseOutput::add).executeFile(file(n("WhenStatement")
                .c("branches", n("WhenBranch").c("condition", bool(false)).c("body", block()))
                .c("elseBody", block(n("PrintStatement").c("value", string("else"))))));
        equal(elseOutput, List.of("else"));
        error("Expected Bool", () -> run(n("WhenStatement")
                .c("branches", n("WhenBranch").c("condition", integer(1)).c("body", block()))
                .c("elseBody", block())));
        error("Missing Block", () -> run(n("WhenStatement").c("elseBody", block()).c("branches",
                n("WhenBranch").c("condition", bool(true)))));
        error("Missing when else body", () -> run(n("WhenStatement").c("branches")));

        equal(run(variable("chosen", n("ConditionalExpression").c("condition", bool(true))
                .c("trueValue", integer(11)).c("falseValue", integer(22)))).get("chosen"),
                new Value.IntValue(11));
        equal(run(variable("chosen", n("ConditionalExpression").c("condition", bool(false))
                .c("trueValue", integer(11)).c("falseValue", integer(22)))).get("chosen"),
                new Value.IntValue(22));
        N badBranch = expressionFunction("badBranch", arithmetic("/", integer(1), integer(0)), parameter("unused"));
        equal(run(badBranch, variable("chosen", n("ConditionalExpression").c("condition", bool(true))
                .c("trueValue", integer(11)).c("falseValue", call(badBranch, integer(0))))).get("chosen"),
                new Value.IntValue(11));
        error("Expected Bool", () -> run(variable("bad", n("ConditionalExpression")
                .c("condition", integer(1)).c("trueValue", integer(2)).c("falseValue", integer(3)))));
        error("Missing expression", () -> run(variable("bad", n("ConditionalExpression")
                .c("condition", bool(false)).c("trueValue", integer(2)))));

        N nullableString = n("NullableType").c("baseType", n("StringType"));
        N nullableItem = variable("item", integer(0))
                .c("typeAnnotation", n("NullableType").c("baseType", n("IntType")));
        N nullableLoop = n("ForStatement").c("variable", nullableItem)
                .c("iterable", array(integer(4)))
                .c("body", block(ret(n("ElvisExpression").c("left", ref(nullableItem)).c("right", integer(0)))));
        N nullableFirst = function("nullableFirst", block(nullableLoop, ret(integer(-1))));
        equal(run(nullableFirst, variable("v", call(nullableFirst))).get("v"), "4");
        nullableLoop.c("iterable", range(integer(2), integer(4)));
        equal(run(nullableFirst, variable("v", call(nullableFirst))).get("v"), "2");
        nullableLoop.c("iterable", array(string("bad")));
        error("Type mismatch", () -> run(nullableFirst, variable("v", call(nullableFirst))));
        nullableLoop.c("iterable", array());
        equal(run(nullableFirst, variable("v", call(nullableFirst))).get("v"), "-1");
        N emptyParameter = parameter("items").c("typeAnnotation", n("NullableType")
                .c("baseType", n("ArrayType").c("elementType", n("IntType"))));
        N emptyIdentity = function("emptyIdentity", block(ret(ref(emptyParameter))), emptyParameter)
                .c("returnType", n("NullableType").c("baseType", n("ArrayType").c("elementType", n("IntType"))));
        equal(run(emptyIdentity, variable("v", call(emptyIdentity, array()))).get("v"), "[]");
        error("Type mismatch", () -> run(emptyIdentity, variable("v", call(emptyIdentity, array(string("bad"))))));
        N promotedParameter = parameter("maybe").c("typeAnnotation", n("NullableType").c("baseType", n("IntType")))
                .c("defaultValue", integer(6));
        N promotedFunction = function("promote", block(ret(ref(promotedParameter))), promotedParameter)
                .c("returnType", n("NullableType").c("baseType", n("IntType")));
        equal(run(promotedFunction, variable("v", call(promotedFunction, integer(5)))).get("v"), "5");
        equal(run(promotedFunction, variable("v", call(promotedFunction))).get("v"), "6");
        equal(run(promotedFunction, variable("v", call(promotedFunction, named(promotedParameter, integer(7))))).get("v"), "7");
        error("Type mismatch", () -> run(promotedFunction, variable("v", call(promotedFunction, string("bad")))));
        N promotedReturn = function("promotedReturn", block(ret(integer(8))))
                .c("returnType", n("NullableType").c("baseType", n("IntType")));
        equal(run(promotedReturn, variable("v", call(promotedReturn))).get("v"), "8");
        N promotedExpression = n("FunctionDeclaration").p("name", "promotedExpression")
                .c("returnType", n("NullableType").c("baseType", n("IntType"))).c("expressionBody", integer(9));
        equal(run(promotedExpression, variable("v", call(promotedExpression))).get("v"), "9");
        N promotedSlot = n("MutableVariableDeclaration").p("name", "slot")
                .c("typeAnnotation", n("NullableType").c("baseType", n("IntType"))).c("value", integer(1));
        equal(run(promotedSlot, n("AssignmentStatement").c("target", ref(promotedSlot)).c("value", integer(2))).get("slot"), "2");
        error("Type mismatch", () -> run(promotedSlot, n("AssignmentStatement").c("target", ref(promotedSlot)).c("value", string("bad"))));
        N total = n("MutableVariableDeclaration").p("name", "total").c("value", integer(17));
        for (String[] step : new String[][] {{"+=", "3", "20"}, {"-=", "3", "14"}, {"*=", "3", "51"}, {"/=", "3", "5"}, {"%=", "3", "2"}}) {
            equal(run(total, n("AssignmentStatement").p("operator", step[0]).c("target", ref(total))
                    .c("value", integer(Integer.parseInt(step[1])))).get("total"), new Value.IntValue(Integer.parseInt(step[2])));
        }
        error("Division by zero", () -> run(total, n("AssignmentStatement").p("operator", "/=").c("target", ref(total)).c("value", integer(0))));
        error("Remainder by zero", () -> run(total, n("AssignmentStatement").p("operator", "%=").c("target", ref(total)).c("value", integer(0))));
        error("Int overflow", () -> run(total, n("AssignmentStatement").p("operator", "*=").c("target", ref(total)).c("value", integer(Integer.MAX_VALUE))));
        error("Expected Int", () -> run(total, n("AssignmentStatement").p("operator", "+=").c("target", ref(total)).c("value", string("a"))));
        equal(run(variable("v", n("ElvisExpression").c("left", integer(9))
                .c("right", arithmetic("/", integer(1), integer(0))))).get("v"), "9");
        equal(run(variable("v", n("ElvisExpression").c("left", n("NullLiteral")
                .c("type", n("NullableType").c("baseType", n("ArrayType").c("elementType", n("IntType")))))
                .c("right", array(integer(2), integer(3))))).get("v"), "[2, 3]");
        error("Type mismatch", () -> run(variable("v", n("ElvisExpression").c("left", n("NullLiteral")
                .c("type", n("NullableType").c("baseType", n("ArrayType").c("elementType", n("IntType")))))
                .c("right", array(string("bad"))))));
        error("Missing null base type", () -> run(variable("v", n("NullLiteral").c("type", n("NullableType")))));
        error("Missing expression", () -> run(variable("v", n("ElvisExpression").c("right", integer(1)))));
        N typedNull = n("NullLiteral").c("type", n("NullableType").c("baseType", n("StringType")));
        N maybe = n("VariableDeclaration").p("name", "maybe").c("typeAnnotation", nullableString)
                .c("value", typedNull);
        equal(run(maybe, variable("result", n("ElvisExpression").c("left", ref(maybe))
                .c("right", string("fallback")))).get("result"), new Value.StringValue("fallback"));
        equal(run(maybe).get("maybe") instanceof Value.NullValue, true);
        equal(run(maybe, variable("isNullableString", n("TypeTestExpression")
                .c("operand", ref(maybe))
                .c("type", n("NullableType").c("baseType", n("StringType")))))
                .get("isNullableString"), new Value.BoolValue(true));
        N present = n("VariableDeclaration").p("name", "present")
                .c("typeAnnotation", n("NullableType").c("baseType", n("IntType")))
                .c("value", integer(12));
        equal(run(present, variable("result", n("ElvisExpression").c("left", ref(present))
                .c("right", arithmetic("/", integer(1), integer(0))))).get("result"),
                new Value.IntValue(12));
        error("Type mismatch", () -> run(maybe, variable("bad", n("ElvisExpression")
                .c("left", ref(maybe)).c("right", integer(1)))));
        error("Elvis fallback must be non-null", () -> run(maybe, variable("bad", n("ElvisExpression")
                .c("left", ref(maybe)).c("right", n("NullLiteral")
                        .c("type", n("NullableType").c("baseType", n("StringType")))))));
        error("Missing null type", () -> run(variable("bad", n("NullLiteral"))));
        error("Null type must be nullable", () -> run(variable("bad", n("NullLiteral")
                .c("type", n("StringType")))));
        error("Type mismatch", () -> run(n("VariableDeclaration").p("name", "bad")
                .c("typeAnnotation", n("StringType"))
                .c("value", n("NullLiteral").c("type", n("NullableType")
                        .c("baseType", n("StringType"))))));

        equal(run(variable("included", n("InExpression").c("left", integer(2))
                .c("right", array(integer(1), integer(2))))).get("included"), new Value.BoolValue(true));
        equal(run(variable("excluded", n("InExpression").c("left", integer(4))
                .c("right", array(integer(1), integer(2))))).get("excluded"), new Value.BoolValue(false));
        equal(run(variable("emptyMembership", n("InExpression").c("left", integer(4))
                .c("right", array()))).get("emptyMembership"), new Value.BoolValue(false));
        equal(run(variable("rangeMembership", n("InExpression").c("left", integer(2))
                .c("right", range(integer(0), integer(3))))).get("rangeMembership"), new Value.BoolValue(true));
        equal(run(variable("rangeEnd", n("InExpression").c("left", integer(3))
                .c("right", range(integer(0), integer(3))))).get("rangeEnd"), new Value.BoolValue(false));
        error("Membership type mismatch", () -> run(variable("bad", n("InExpression")
                .c("left", string("x")).c("right", array(integer(1))))));
        error("Expected Int", () -> run(variable("bad", n("InExpression")
                .c("left", string("x")).c("right", range(integer(0), integer(3))))));
        error("Membership requires", () -> run(variable("bad", n("InExpression")
                .c("left", integer(1)).c("right", integer(2)))));
        error("Loop control outside loop", () -> run(n("BreakStatement")));
        error("Loop control outside loop", () -> run(n("ContinueStatement")));
        N hugeIndex = variable("i", integer(0));
        N hugeLoop = n("ForStatement").c("variable", hugeIndex)
                .c("iterable", range(integer(Integer.MIN_VALUE), integer(Integer.MAX_VALUE)))
                .c("body", block(n("BreakStatement")));
        equal(run(hugeLoop, variable("afterBreak", integer(1))).get("afterBreak"), new Value.IntValue(1));
        N skippedIndex = variable("j", integer(0));
        List<String> skippedOutput = new ArrayList<>();
        new Interpreter(skippedOutput::add).executeFile(file(n("ForStatement").c("variable", skippedIndex)
                .c("iterable", range(integer(0), integer(3)))
                .c("body", block(n("IfStatement")
                                .c("condition", binary("ComparisonExpression", "==", ref(skippedIndex), integer(1)))
                                .c("body", block(n("ContinueStatement"))),
                        n("PrintStatement").c("value", ref(skippedIndex))))));
        equal(skippedOutput, List.of("0", "2"));
        N whileCounter = n("MutableVariableDeclaration").p("name", "whileCounter").c("value", integer(0));
        N increment = n("AssignmentStatement").c("target", ref(whileCounter))
                .c("value", arithmetic("+", ref(whileCounter), integer(1)));
        List<String> whileOutput = new ArrayList<>();
        new Interpreter(whileOutput::add).executeFile(file(whileCounter,
                n("WhileStatement")
                        .c("condition", binary("ComparisonExpression", "<", ref(whileCounter), integer(5)))
                        .c("body", block(increment,
                                n("IfStatement").c("condition", binary("ComparisonExpression", "==",
                                        ref(whileCounter), integer(2))).c("body", block(n("ContinueStatement"))),
                                n("IfStatement").c("condition", binary("ComparisonExpression", "==",
                                        ref(whileCounter), integer(4))).c("body", block(n("BreakStatement"))),
                                n("PrintStatement").c("value", ref(whileCounter))))));
        equal(whileOutput, List.of("1", "3"));
        N outerLoopIndex = variable("outer", integer(0));
        N innerLoopIndex = variable("inner", integer(0));
        List<String> nestedOutput = new ArrayList<>();
        new Interpreter(nestedOutput::add).executeFile(file(n("ForStatement")
                .c("variable", outerLoopIndex).c("iterable", range(integer(0), integer(2)))
                .c("body", block(n("ForStatement").c("variable", innerLoopIndex)
                                .c("iterable", range(integer(0), integer(3)))
                                .c("body", block(n("BreakStatement"))),
                        n("PrintStatement").c("value", ref(outerLoopIndex))))));
        equal(nestedOutput, List.of("0", "1"));
        N invalidBreak = function("invalidBreak", block(n("BreakStatement"), ret(integer(0))));
        N outerIndex = variable("k", integer(0));
        error("Loop control outside loop", () -> run(invalidBreak, n("ForStatement")
                .c("variable", outerIndex).c("iterable", range(integer(0), integer(2)))
                .c("body", block(variable("bad", call(invalidBreak))))));

        List<String> sandboxOutput = new ArrayList<>();
        List<String> doOutput = new ArrayList<>();
        new Interpreter(doOutput::add).executeFile(file(n("DoWhileStatement")
                .c("condition", bool(false)).c("body", block(n("PrintStatement").c("value", string("once"))))));
        equal(doOutput, List.of("once"));
        run(n("DoWhileStatement").c("condition", bool(true)).c("body", block(n("BreakStatement"))));
        error("Expected Bool", () -> run(n("DoWhileStatement").c("condition", integer(1)).c("body", block())));
        N asyncSource = n("MutableVariableDeclaration").p("name", "source").c("value", integer(10));
        N asyncTask = variable("task", n("AsyncExpression").c("operand", ref(asyncSource)));
        Map<String, Value> asyncResult = run(asyncSource, asyncTask,
                n("AssignmentStatement").c("target", ref(asyncSource)).c("value", integer(20)),
                variable("answer", n("AwaitExpression").c("operand", ref(asyncTask)).c("resultType", n("IntType"))));
        equal(asyncResult.get("answer"), new Value.IntValue(10));
        equal(asyncResult.get("source"), new Value.IntValue(20));
        N wrongTask = variable("task", n("AsyncExpression").c("operand", integer(42)));
        error("Type mismatch", () -> run(wrongTask, variable("bad", n("AwaitExpression")
                .c("operand", ref(wrongTask)).c("resultType", n("StringType")))));
        error("Expected Task", () -> run(variable("bad", n("AwaitExpression")
                .c("operand", integer(1)).c("resultType", n("IntType")))));
        error("Division by zero", () -> run(variable("unobserved", n("AsyncExpression")
                .c("operand", arithmetic("/", integer(1), integer(0))))));
        error("Nested async", () -> run(variable("nested", n("AsyncExpression")
                .c("operand", n("AsyncExpression").c("operand", integer(1))))));
        N cancelTask = variable("task", n("AsyncExpression").c("operand", integer(1)));
        run(cancelTask, n("CancelStatement").c("operand", ref(cancelTask)));
        List<String> taskCleanup = new ArrayList<>();
        N taskFunction = function("cleanupTask", block(
                n("DeferStatement").c("body", block(n("PrintStatement").c("value", string("task cleanup")))),
                ret(arithmetic("/", integer(1), integer(0)))));
        error("Division by zero", () -> new Interpreter(taskCleanup::add).executeFile(file(taskFunction,
                variable("job", n("AsyncExpression").c("operand", call(taskFunction))))));
        equal(taskCleanup, List.of("task cleanup"));
        Thread callerThread = Thread.currentThread();
        java.util.concurrent.atomic.AtomicBoolean onWorker = new java.util.concurrent.atomic.AtomicBoolean();
        N workerProbe = function("workerProbe", block(n("PrintStatement").c("value", string("probe")), ret(integer(1))));
        new Interpreter(message -> onWorker.set(Thread.currentThread() != callerThread))
                .executeFile(file(workerProbe, variable("job", n("AsyncExpression").c("operand", call(workerProbe)))));
        equal(onWorker.get(), true);
        List<String> cleanup = new ArrayList<>();
        N deferredFunction = function("deferredFunction", block(
                n("DeferStatement").c("body", block(n("PrintStatement").c("value", string("first")))),
                n("DeferStatement").c("body", block(n("PrintStatement").c("value", string("second")))),
                ret(integer(8))));
        equal(new Interpreter(cleanup::add).executeFile(file(deferredFunction,
                variable("v", call(deferredFunction)))).get("v"), new Value.IntValue(8));
        equal(cleanup, List.of("second", "first"));
        cleanup.clear();
        error("Assertion failed", () -> new Interpreter(cleanup::add).executeFile(file(block(
                n("DeferStatement").c("body", block(n("PrintStatement").c("value", string("cleanup")))),
                n("AssertStatement").c("condition", bool(false))))));
        equal(cleanup, List.of("cleanup"));
        error("Control flow cannot escape defer", () -> run(block(n("DeferStatement").c("body", block(ret(integer(1)))))));
        error("Missing defer body", () -> run(block(n("DeferStatement"))));
        cleanup.clear();
        N failingCleanup = block(
                n("DeferStatement").c("body", block(n("PrintStatement").c("value", string("last")))),
                n("DeferStatement").c("body", block(n("AssertStatement").c("condition", bool(false)))));
        error("Assertion failed", () -> new Interpreter(cleanup::add).executeFile(file(failingCleanup)));
        equal(cleanup, List.of("last"));
        equal(run(variable("v", n("IfExpression").c("condition", bool(true))
                .c("trueValue", string("yes")).c("falseValue", string("no")))).get("v"), new Value.StringValue("yes"));
        equal(run(variable("v", n("IfExpression").c("condition", bool(false))
                .c("trueValue", arithmetic("/", integer(1), integer(0))).c("falseValue", integer(7)))).get("v"), new Value.IntValue(7));
        error("Expected Bool", () -> run(variable("v", n("IfExpression").c("condition", integer(1))
                .c("trueValue", integer(2)).c("falseValue", integer(3)))));
        error("Missing expression", () -> run(variable("v", n("IfExpression").c("condition", bool(false))
                .c("trueValue", integer(2)))));
        for (String kind : List.of("StringStartsWith", "StringEndsWith", "StringContains")) {
            equal(run(variable("v", n(kind).c("left", string("abc")).c("right", string("")))).get("v"), new Value.BoolValue(true));
            equal(run(variable("v", n(kind).c("left", string("abc")).c("right", string("z")))).get("v"), new Value.BoolValue(false));
        }
        equal(run(variable("v", n("StringRemovePrefix").c("left", string("abcabc")).c("right", string("abc")))).get("v"), new Value.StringValue("abc"));
        equal(run(variable("v", n("StringRemoveSuffix").c("left", string("abcabc")).c("right", string("abc")))).get("v"), new Value.StringValue("abc"));
        equal(run(variable("v", n("StringRemoveSuffix").c("left", string("abc")).c("right", string("x")))).get("v"), new Value.StringValue("abc"));
        equal(run(variable("v", n("RemainderExpression").c("left", integer(-17)).c("right", integer(5)))).get("v"), new Value.IntValue(-2));
        equal(run(variable("v", n("RemainderExpression").c("left", integer(Integer.MIN_VALUE)).c("right", integer(-1)))).get("v"), new Value.IntValue(0));
        error("Remainder by zero", () -> run(variable("v", n("RemainderExpression").c("left", integer(1)).c("right", integer(0)))));
        error("String operands", () -> run(variable("v", n("StringContains").c("left", integer(1)).c("right", string("x")))));
        equal(run(variable("v", n("StringTrim").c("operand", string("  text  ")))).get("v"), new Value.StringValue("text"));
        equal(run(variable("v", n("StringLength").c("operand", string("a\uD83D\uDE00")))).get("v"), new Value.IntValue(2));
        equal(run(variable("v", n("StringIsBlank").c("operand", string(" \t\n")))).get("v"), new Value.BoolValue(true));
        equal(run(variable("v", n("StringLowercase").c("operand", string("HELLO")))).get("v"), new Value.StringValue("hello"));
        equal(run(variable("v", n("StringUppercase").c("operand", string("hello")))).get("v"), new Value.StringValue("HELLO"));
        equal(run(variable("v", n("IntAbsolute").c("operand", integer(-42)))).get("v"), new Value.IntValue(42));
        equal(run(variable("v", n("IntSign").c("operand", integer(-42)))).get("v"), new Value.IntValue(-1));
        equal(run(variable("v", n("ToStringExpression").c("operand", integer(42)))).get("v"), new Value.StringValue("42"));
        error("overflow", () -> run(variable("v", n("IntAbsolute").c("operand", integer(Integer.MIN_VALUE)))));
        error("Expected String", () -> run(variable("v", n("StringTrim").c("operand", integer(1)))));
        error("Missing expression", () -> run(variable("v", n("IntSign"))));
        equal(run(variable("unique", n("ArrayDistinct").c("array", array(integer(3), integer(1), integer(3)))))
                .get("unique"), new Value.ArrayValue(List.of(new Value.IntValue(3), new Value.IntValue(1))));
        equal(run(variable("ordered", n("ArraySorted").c("array", array(integer(3), integer(-1), integer(2)))))
                .get("ordered"), new Value.ArrayValue(List.of(new Value.IntValue(-1), new Value.IntValue(2), new Value.IntValue(3))));
        equal(run(variable("words", n("ArraySorted").c("array", array(string("z"), string("a")))))
                .get("words"), new Value.ArrayValue(List.of(new Value.StringValue("a"), new Value.StringValue("z"))));
        equal(run(variable("empty", n("ArrayDistinct").c("array", array()))).get("empty"), new Value.ArrayValue(List.of()));
        error("sorted requires", () -> run(variable("bad", n("ArraySorted").c("array", array(bool(true))))));
        error("Expected Array", () -> run(variable("bad", n("ArrayDistinct").c("array", integer(1)))));
        // Comprehensions preserve lexical bindings, validate elements, and nest independently.
        N ci = variable("item", integer(0));
        N comprehension = n("CollectExpression").c("resultType", n("ArrayType").c("elementType", n("IntType")))
                .c("body", block(n("ForStatement").c("variable", ci).c("iterable", array(integer(1), integer(2), integer(3)))
                        .c("body", block(n("IfStatement").c("condition", binary("ComparisonExpression", ">", ref(ci), integer(1)))
                                .c("body", block(n("YieldStatement").c("value", arithmetic("*", ref(ci), ref(ci)))))))));
        equal(run(variable("v", comprehension)).get("v"), "[4, 9]");
        equal(run(variable("v", n("CollectExpression").c("resultType", n("ArrayType").c("elementType", n("IntType")))
                .c("body", block()))).get("v"), "[]");
        error("Type mismatch", () -> run(variable("v", n("CollectExpression")
                .c("resultType", n("ArrayType").c("elementType", n("IntType")))
                .c("body", block(n("YieldStatement").c("value", string("bad")))))));
        error("yield outside", () -> run(n("YieldStatement").c("value", integer(1))));
        N innerCollect = n("CollectExpression").c("resultType", n("ArrayType").c("elementType", n("IntType")))
                .c("body", block(n("YieldStatement").c("value", integer(8))));
        N nestedCollected = variable("nested", innerCollect);
        equal(run(variable("v", n("CollectExpression").c("resultType", n("ArrayType").c("elementType", n("IntType")))
                .c("body", block(nestedCollected, n("YieldStatement").c("value", access(ref(nestedCollected), integer(0)))))))
                .get("v"), "[8]");
        N pp = parameter("value");
        N twicePipe = expressionFunction("twicePipe", arithmetic("*", ref(pp), integer(2)), pp);
        equal(run(twicePipe, variable("v", n("PipelineCall").t(twicePipe).c("arguments",
                n("PipelineCall").t(twicePipe).c("arguments", integer(3))))).get("v"), new Value.IntValue(12));
        error("Pipeline requires", () -> run(twicePipe, variable("v", n("PipelineCall").t(twicePipe))));
        error("Type mismatch", () -> run(twicePipe, variable("v", n("PipelineCall").t(twicePipe).c("arguments", string("bad")))));
        N capture = variable("capture", integer(4));
        N successParam = parameter("payload");
        N successHandler = expressionFunction("success", arithmetic("+", ref(successParam), ref(capture)), successParam);
        N failureParam = parameter("reason");
        N failureHandler = expressionFunction("failure", integer(-1), failureParam);
        N match = n("ResultMatchExpression").c("value", n("SuccessExpression").c("value", integer(7)))
                .c("successHandler", successHandler).c("failureHandler", failureHandler).c("resultType", n("IntType"));
        equal(run(capture, variable("v", match)).get("v"), new Value.IntValue(11));
        match.c("value", n("FailureExpression").c("value", integer(9)));
        equal(run(capture, variable("v", match)).get("v"), new Value.IntValue(-1));
        match.c("value", n("SuccessExpression").c("value", string("bad")));
        error("Type mismatch", () -> run(capture, variable("v", match)));
        match.c("value", integer(1));
        error("match requires Result", () -> run(capture, variable("v", match)));
        equal(run(variable("v", n("SuccessExpression").c("value", integer(7))).c("typeAnnotation", n("ResultType")))
                .get("v"), "Success(7)");
        N updateField = n("RecordField").p("name", "x").c("typeAnnotation", n("IntType"));
        N updateRecord = n("RecordDeclaration").p("name", "Item").c("fields", updateField);
        N original = variable("original", n("RecordConstruction").c("type", n("RecordType").t(updateRecord)).c("arguments", integer(10)));
        N update = n("RecordFieldUpdate").t(updateField).c("value", integer(99));
        N copyExpr = n("RecordUpdateExpression").c("receiver", ref(original)).c("updates", update);
        Map<String, Value> copies = run(updateRecord, original, variable("copy", copyExpr));
        equal(copies.get("original"), "Item(10)");
        equal(copies.get("copy"), "Item(99)");
        N otherField = n("RecordField").p("name", "x").c("typeAnnotation", n("IntType"));
        N otherRecord = n("RecordDeclaration").p("name", "OtherItem").c("fields", otherField);
        error("Field does not belong", () -> run(updateRecord, otherRecord, original,
                variable("bad", n("RecordFieldAccess").t(otherField).c("receiver", ref(original)))));
        error("Field does not belong", () -> run(updateRecord, otherRecord, original,
                variable("bad", n("RecordUpdateExpression").c("receiver", ref(original))
                        .c("updates", n("RecordFieldUpdate").t(otherField).c("value", integer(1))))));
        equal(run(updateRecord, original, variable("v", n("RecordFieldAccess").t(updateField)
                .c("receiver", n("RecordUpdateExpression").c("receiver", ref(original))
                        .c("updates", n("RecordFieldUpdate").t(updateField).c("value", integer(8)))))).get("v"), "8");
        equal(run(updateRecord, original, variable("v", n("RecordUpdateExpression")
                .c("receiver", ref(original)))).get("v"), "Item(10)");
        copyExpr.c("updates", update, n("RecordFieldUpdate").t(updateField).c("value", integer(2)));
        error("Duplicate field update", () -> run(updateRecord, original, variable("copy", copyExpr)));
        copyExpr.c("updates", n("RecordFieldUpdate").t(n("RecordField")).c("value", integer(2)));
        error("Field does not belong", () -> run(updateRecord, original, variable("copy", copyExpr)));
        copyExpr.c("updates", n("RecordFieldUpdate").t(updateField).c("value", string("bad")));
        error("Type mismatch", () -> run(updateRecord, original, variable("copy", copyExpr)));
        List<String> scopeOutput = new ArrayList<>();
        N scopeWorker = function("scopeWorker", block(n("PrintStatement").c("value", string("child")), ret(integer(1))));
        N scope = n("TaskScopeExpression").c("resultType", n("IntType")).c("body", block(
                variable("task", n("AsyncExpression").c("operand", call(scopeWorker))),
                n("YieldStatement").c("value", integer(42))));
        equal(new Interpreter(scopeOutput::add).executeFile(file(scopeWorker, variable("v", scope),
                n("PrintStatement").c("value", string("after")))).get("v"), new Value.IntValue(42));
        equal(scopeOutput, List.of("child", "after"));
        error("without yield", () -> run(variable("v", n("TaskScopeExpression").c("resultType", n("IntType")).c("body", block()))));
        error("Division by zero", () -> run(variable("v", n("TaskScopeExpression").c("resultType", n("IntType"))
                .c("body", block(variable("job", n("AsyncExpression").c("operand", arithmetic("/", integer(1), integer(0)))),
                        n("YieldStatement").c("value", integer(1)))))));
        error("Control flow cannot escape defer", () -> run(variable("v", n("TaskScopeExpression").c("resultType", n("IntType"))
                .c("body", block(n("DeferStatement").c("body", block(n("YieldStatement").c("value", integer(1)))),
                        n("YieldStatement").c("value", integer(2)))))));
        Map<String, Value> sandbox = new Interpreter(sandboxOutput::add)
                .executeFile(SavedModel.load(Path.of(args[0]), "main"));
        equal(sandboxOutput, List.of("Point(10, 20)", "6", "Hello, Lunet", "Hello, Lunet", "record", "0", "2"));
        equal(sandbox.get("collectedSquares"), "[4, 9]");
        equal(sandbox.get("pipedNumber"), "42");
        equal(sandbox.get("successMessage"), "7");
        equal(sandbox.get("failureMessage"), "bad input");
        equal(sandbox.get("movedPoint"), "Point(99, 20)");
        equal(sandbox.get("point"), "Point(10, 20)");
        equal(sandbox.get("scopedSquares"), "193");
        equal(sandbox.get("pointIsPoint"), new Value.BoolValue(true));
        equal(sandbox.get("pointIsInt"), new Value.BoolValue(false));
        equal(sandbox.get("numbersAreInts"), new Value.BoolValue(true));
        equal(sandbox.get("pointKind"), new Value.StringValue("record"));
        equal(sandbox.get("selectedNumber"), new Value.IntValue(42));
        equal(sandbox.get("maybeName") instanceof Value.NullValue, true);
        equal(sandbox.get("displayedName"), new Value.StringValue("guest"));
        equal(sandbox.get("hasTwo"), new Value.BoolValue(true));
        equal(sandbox.get("ifLabel"), new Value.StringValue("record"));
        equal(sandbox.get("backgroundResult"), new Value.IntValue(42));
        equal(sandbox.get("parallelSquares"), new Value.IntValue(193));
        equal(sandbox.get("cleanNumbers"), new Value.ArrayValue(List.of(new Value.IntValue(1), new Value.IntValue(2), new Value.IntValue(3))));
        equal(sandbox.get("insideRange"), new Value.BoolValue(true));
        equal(sandbox.get("welcomeMessage"), new Value.StringValue("Hello, Lunet"));
        equal(sandbox.get("x"), new Value.IntValue(10));
        equal(sandbox.get("expression"), new Value.IntValue(5000));
        equal(sandbox.get("y"), new Value.IntValue(30));
        equal(sandbox.get("disabled"), new Value.BoolValue(false));
        equal(sandbox.get("result"), new Value.IntValue(30));
        equal(sandbox.get("ready"), new Value.BoolValue(true));
        equal(sandbox.get("answerFromDefault"), "42");
        equal(sandbox.get("answerFromArgument"), "7");
        equal(sandbox.get("factorialOfFive"), "120");
        equal(sandbox.get("typedSuccess"), "Success(9)");
        equal(sandbox.get("cancelExampleTask"), "<task>");
        equal(sandbox.get("returnedBeforeCleanup"), "7");
        equal(sandbox.get("cleanupLifoResult"), "21");
        equal(sandbox.get("arrayWithEmptyRows"), "[[], [1], [2]]");
        equal(sandbox.get("arrayWithUnevenRows"), "[[1], [2, 3]]");
        equal(sandbox.get("nestedArrayWithEmptyRows"), "[[[]], [[1]], [[2]]]");
        equal(sandbox.get("phase1Names"), "[a, b]");
        equal(sandbox.get("phase1FirstName"), "a");
        equal(sandbox.get("phase1EmptyNames"), "[]");
        equal(sandbox.get("phase1NestedElement"), "2");
        equal(sandbox.get("phase1Scaled"), "[8, 12]");
        equal(sandbox.get("phase1EmptyScaled"), "[]");
        equal(sandbox.get("phase1FromFunction"), "4");
        equal(sandbox.get("phase1FirstFlag"), "true");
        equal(sandbox.get("phase12Words"), "[pear, apple, pear]");
        equal(sandbox.get("phase12SortedWords"), "[apple, pear]");
        equal(sandbox.get("phase12ReverseWords"), "[pear, apple]");
        equal(sandbox.get("phase12WordCount"), "2");
        equal(sandbox.get("phase12FunctionSum"), "7");
        equal(sandbox.get("phase12Minimum"), "-3");
        equal(sandbox.get("phase12Maximum"), "2");
        equal(sandbox.get("phase12EmptySum"), "0");
        equal(sandbox.get("phase12DistinctFlags"), "[true, false]");
        equal(sandbox.get("phase12bRange"), "1..<4");
        equal(sandbox.get("phase12bFirstRange"), "1");
        equal(sandbox.get("phase12bRangeContains"), "true");
        equal(sandbox.get("phase12bRangeExcludesEnd"), "false");
        equal(sandbox.get("phase12bWord"), "pear");
        equal(sandbox.get("phase12bRow"), "[1]");
        equal(sandbox.get("phase12bHasWord"), "true");
        equal(sandbox.get("phase12bEmptyRange"), "-1");
        equal(sandbox.get("phase12bIsRange"), "true");
        equal(sandbox.get("phase14dEmpty"), "[]");
        equal(sandbox.get("phase14dEmptyLoopResult"), "-1");
        equal(sandbox.get("phase14dEmptyArgument"), "[]");
        equal(sandbox.get("phase14dFunctionLoopResult"), "-2");
        equal(sandbox.get("phase1NullableValues"), "[3, null]");
        equal(sandbox.get("phase1HasNullableValue"), "true");
        equal(sandbox.get("phase1HasNull"), "true");
        equal(sandbox.get("phase1NullableRows"), "[[1, 2], null]");
        equal(sandbox.get("phase1NullablePoints"), "[Point(10, 20), null]");
        equal(sandbox.get("compareEqual"), "false");
        equal(sandbox.get("compareNotEqual"), "true");
        equal(sandbox.get("compareLess"), "true");
        equal(sandbox.get("compareLessEqual"), "true");
        equal(sandbox.get("compareGreater"), "false");
        equal(sandbox.get("compareGreaterEqual"), "false");
        equal(sandbox.get("logicalOr"), "true");
        error("Expected one File", () -> SavedModel.load(Path.of(args[0]), "absent"));
        System.out.println("PASS: " + assertions + " runtime assertions; Sandbox x=10, expression=5000, y=30");
    }
}
