package lunet.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * .ln の AST を実行前に仕上げます。左辺の型で決まるメンバー参照などを解決し、型を検査します。
 * 型の計算はインタプリタと同じ TypeInference を使います。型が分からない箇所は通し、実行時の検査に任せます。
 * MPS の型規則とは別の実装です。
 */
final class SourceBinder {
    private static final Set<String> SCALARS = Set.of("IntType", "StringType", "BoolType", "DoubleType");
    private static final Set<String> NOMINAL = Set.of("RecordType", "ClassType", "InterfaceType");

    private final ParentMap parents = new ParentMap();
    private final Environment root = new Environment(null);
    /** The declared result of the enclosing function or lambda; null when unknown. */
    private Node returnType;
    private Node yieldType;
    /** Inside a generic declaration, type arguments stay open and inference is not decisive. */
    private boolean generic;

    private static final int MAX_ERRORS = 20;
    /** One message per mistake found so far; checking goes on with the next statement. */
    private final List<String> errors = new ArrayList<>();
    /** The file whose statements are being checked. */
    private String file;

    private SourceBinder() {}

    static void bind(List<SourceNode> files) {
        SourceBinder binder = new SourceBinder();
        Map<Node, Node> typeParameters = new IdentityHashMap<>();
        List<SourceNode> declarations = new ArrayList<>();
        for (SourceNode file : files) {
            try {
                binder.index(file, null, 0, typeParameters);
            } catch (RuntimeError problem) {
                throw SourceParser.inFile(file.property("source"), problem);
            }
            for (Node statement : file.children("statements")) {
                if (ObjectSupport.isClass(statement) || ObjectSupport.isInterface(statement)
                        || "RecordDeclaration".equals(statement.kind())) declarations.add((SourceNode) statement);
            }
        }
        for (SourceNode file : files) {
            for (Node statement : file.children("statements")) binder.sources.put(statement, file.property("source"));
        }
        // inside generic code a type parameter stands for itself
        binder.root.bindTypes(typeParameters);
        for (SourceNode file : files) binder.typeArguments(file, null, file.property("source"));
        binder.stop();
        binder.declarations(declarations);
        // statements cannot be checked against broken declarations
        binder.stop();
        for (SourceNode file : files) {
            for (Node statement : file.children("statements")) {
                if (untyped(statement)) binder.infer((SourceNode) statement);
            }
        }
        for (SourceNode file : files) {
            binder.file = file.property("source");
            for (Node statement : file.children("statements")) {
                if (!variable(statement) || binder.inferred.add(statement)) binder.check((SourceNode) statement, binder.root);
            }
        }
        binder.stop();
    }

    /** The forms that find missing type arguments from the values or the expected type. */
    private static final Set<String> INFERRING = Set.of("RecordConstruction", "ClassConstruction", "EnumValue",
            "LambdaExpression", "UnboundMethodReference");

    /** Checks the number and the bounds of the type arguments of every written type. */
    private void typeArguments(SourceNode node, Node parent, String source) {
        List<Node> arguments = node.children("typeArguments");
        String wrong = null;
        if ("ResultType".equals(node.kind())) {
            if (arguments.size() != 2) wrong = typeArgumentCount("Result", 2, arguments.size());
        } else if (node.target != null && Set.of("RecordType", "ClassType", "InterfaceType", "EnumType").contains(node.kind())) {
            List<Node> parameters = node.target.children("typeParameters");
            boolean omitted = arguments.isEmpty() && parent != null && INFERRING.contains(parent.kind()) && parent.child("type") == node;
            if (arguments.size() != parameters.size()) {
                if (!omitted) wrong = typeArgumentCount(node.target.property("name"), parameters.size(), arguments.size());
            } else if (!arguments.isEmpty()) {
                try {
                    TypeArguments.bind(parameters, arguments, root);
                } catch (RuntimeError problem) {
                    wrong = problem.getMessage();
                }
            }
        }
        if (wrong != null) report(source, error(node, wrong));
        for (List<Node> children : node.children.values()) {
            for (Node child : children) typeArguments((SourceNode) child, node, source);
        }
    }

    private static String typeArgumentCount(String name, int expected, int actual) {
        return expected == 0 ? "'" + name + "' is not generic"
                : "'" + name + "' needs " + expected + " type argument" + (expected == 1 ? "" : "s") + ", not " + actual;
    }

    private void stop() {
        if (!errors.isEmpty()) throw new RuntimeError(String.join("\n", errors));
    }

    private void report(String source, RuntimeError problem) {
        String message = SourceParser.inFile(source, problem).getMessage();
        if (errors.size() < MAX_ERRORS && !errors.contains(message)) errors.add(message);
    }

    /** Checks one statement, keeping its mistake so that the rest can still be checked. */
    private void check(SourceNode node, Environment env) {
        Node outerReturn = returnType, outerYield = yieldType;
        boolean outerGeneric = generic;
        List<SourceNode> outerAnswers = answers, outerYielded = yielded;
        try {
            statement(node, env);
        } catch (RuntimeError problem) {
            answers = outerAnswers;
            yielded = outerYielded;
            returnType = outerReturn;
            yieldType = outerYield;
            generic = outerGeneric;
            mistake(problem);
        }
    }

    private void mistake(RuntimeError problem) {
        // a type that could not be told is usually a consequence of an earlier mistake
        String message = String.valueOf(problem.getMessage());
        if (!errors.isEmpty() && (message.contains("Cannot tell") || message.contains("Nothing here tells"))) return;
        report(file, problem);
    }

    // ---- result types that are not written ----

    /** The file of each declaration. */
    private final Map<Node, String> sources = new IdentityHashMap<>();
    /**
     * The functions whose bodies were checked, or are being checked, to find the type of their results, and the
     * variables of files, which such a function may need before their turn comes.
     */
    private final Set<Node> inferred = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Whether the function being checked has no result type yet; `answers` tells a lambda in it apart. */
    private boolean finding;

    /** `fn f(x: Int) = x + 1`: the parser only accepts this for a function with a value as its body. */
    private static boolean untyped(Node node) {
        return Set.of("FunctionDeclaration", "MethodDeclaration").contains(node.kind()) && node.child("returnType") == null;
    }

    private static boolean variable(Node node) {
        return Set.of("VariableDeclaration", "MutableVariableDeclaration").contains(node.kind());
    }

    /** Checks the function, which adds the type of its result, or a variable of a file. A mistake in it is reported here. */
    private void infer(SourceNode function) {
        if (!inferred.add(function)) return;
        Node outerReturn = returnType, outerYield = yieldType;
        boolean outerGeneric = generic, outerFinding = finding;
        List<SourceNode> outerAnswers = answers, outerYielded = yielded;
        String outerFile = file;
        boolean method = function.kind.equals("MethodDeclaration");
        Node owner = method ? parents.get(function) : function;
        file = sources.get(owner);
        generic = method && !owner.children("typeParameters").isEmpty();
        finding = !variable(function);
        answers = null;
        yielded = null;
        try {
            if (finding) checkFunction(function, root);
            else statement(function, root);
        } catch (RuntimeError problem) {
            mistake(problem);
        }
        returnType = outerReturn;
        yieldType = outerYield;
        generic = outerGeneric;
        answers = outerAnswers;
        yielded = outerYielded;
        file = outerFile;
        finding = outerFinding;
    }

    /** Checks a variable of a file before its turn if it does not say its type. */
    private void valueOf(Node declaration) {
        if (variable(declaration) && sources.containsKey(declaration) && declaration.child("typeAnnotation") == null) {
            infer((SourceNode) declaration);
        }
    }

    /** Finds the result type of the function that the node uses, or the type of the variable. */
    private void resultOf(Node function, Node use) {
        valueOf(function);
        if (!untyped(function)) return;
        boolean within = inferred.contains(function);
        infer((SourceNode) function);
        if (function.child("returnType") != null) return;
        String name = "'" + function.property("name") + "'";
        // after an earlier mistake nobody needs to hear that the type is not known
        throw error(use, within && errors.isEmpty() ? "Write the result type of " + name + "; finding it needs the type itself"
                : "Cannot tell the result type of " + name);
    }

    private void index(Node node, Node parent, int nesting, Map<Node, Node> typeParameters) {
        if (nesting > 128) throw error(node, "Code is nested too deeply");
        parents.put(node, parent);
        if (TypeArguments.isTypeParameter(node)) {
            SourceNode self = new SourceNode("TypeParameterType").to(node);
            typeParameters.put(node, self);
        }
        for (List<Node> children : ((SourceNode) node).children.values()) {
            for (Node child : children) index(child, node, nesting + 1, typeParameters);
        }
    }

    private void declarations(List<SourceNode> declarations) {
        for (SourceNode declaration : declarations) {
            try {
                for (Node method : declaration.children("methods")) {
                    if (method.property("override") == null) continue;
                    SourceNode overridden = (SourceNode) method;
                    overridden.target = inheritedMethod(declaration, method.property("name"));
                    if (overridden.target == null) throw error(method, "Nothing to override: " + method.property("name"));
                }
            } catch (RuntimeError problem) {
                report(parents.get(declaration).property("source"), problem);
            }
        }
        // the rules for declarations do not depend on a result type that is not written, except for variance
        List<SourceNode> open = new ArrayList<>();
        for (SourceNode declaration : declarations) {
            for (Node method : declaration.children("methods")) if (untyped(method)) open.add((SourceNode) method);
        }
        for (SourceNode method : open) method.add("returnType", new SourceNode("UnitType"));
        validate(declarations);
        for (SourceNode method : open) method.children.remove("returnType");
        if (open.isEmpty() || !errors.isEmpty()) return;
        for (SourceNode method : open) infer(method);
        if (errors.isEmpty()) validate(declarations);
    }

    private void validate(List<SourceNode> declarations) {
        Set<Node> all = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        all.addAll(declarations);
        for (SourceNode declaration : declarations) {
            try {
                ObjectSupport.validate(closure(declaration, all));
            } catch (RuntimeError problem) {
                report(parents.get(declaration).property("source"), error(declaration, problem.getMessage()));
            }
        }
    }

    /** The declaration to validate, with everything it inherits from. */
    private static Set<Node> closure(Node declaration, Set<Node> all) {
        // in a fixed order, so that the same mistake is reported each time
        Set<Node> result = new java.util.LinkedHashSet<>();
        result.add(declaration);
        for (Node ancestor : ObjectSupport.lineage(declaration)) if (all.contains(ancestor)) result.add(ancestor);
        for (Node contract : ObjectSupport.interfaces(declaration)) if (all.contains(contract)) result.add(contract);
        return result;
    }

    private static Node inheritedMethod(Node declaration, String name) {
        List<Node> lineage = ObjectSupport.lineage(declaration);
        for (int i = lineage.size() - 2; i >= 0; i--) {
            for (Node method : lineage.get(i).children("methods")) {
                if (name.equals(method.property("name"))) return method;
            }
        }
        for (Node contract : ObjectSupport.interfaces(declaration)) {
            for (Node method : contract.children("methods")) {
                if (name.equals(method.property("name"))) return method;
            }
        }
        return null;
    }

    // ---- statements ----

    private void statement(SourceNode node, Environment env) {
        switch (node.kind) {
            case "VariableDeclaration", "MutableVariableDeclaration" -> {
                Node annotation = node.child("typeAnnotation");
                SourceNode value = node.node("value");
                Node actual = expression(value, annotation, env);
                if (annotation != null) require(value, annotation, actual, "Value of '" + node.property("name") + "'");
            }
            case "AssignmentStatement" -> assignment(node, env);
            case "NullCoalescingAssignment" -> {
                SourceNode target = node.node("target");
                Node declared = declaredType((SourceNode) target.target(), env);
                if (declared != null && !"NullableType".equals(declared.kind())) {
                    throw error(node, "??= needs a nullable variable");
                }
                SourceNode value = node.node("value");
                Node base = declared == null ? null : declared.child("baseType");
                require(value, base, expression(value, base, env), "Right side of ??=");
            }
            case "FieldAssignment", "NullCoalescingFieldAssignment" -> fieldAssignment(node, env);
            case "PrintStatement" -> expression(node.node("value"), null, env);
            case "ExpressionStatement" -> {
                SourceNode value = node.node("value");
                expression(value, null, env);
                // a built-in member only computes a value, so dropping it is a mistake
                if (!value.kind.endsWith("Call") && !value.kind.equals("TryExpression") && !value.kind.equals("TaskScopeExpression")) {
                    throw error(value, "The result is not used; assign or print it");
                }
            }
            case "AssertStatement" -> condition(node.node("condition"), "assert", env);
            case "ReturnStatement" -> {
                SourceNode value = node.node("value");
                if (finding && answers == null) throw error(node, "Write the result type of a function that uses return");
                if (returnType == null) answer(value, env);
                else require(value, returnType, expression(value, returnType, env), "Return value");
            }
            case "YieldStatement" -> {
                SourceNode value = node.node("value");
                if (yieldType == null) {
                    if (yielded == null) throw error(node, "yield is only allowed inside collect, taskScope or a block in a case of match");
                    if (!bareNull(value)) expression(value, null, env);
                    yielded.add(value);
                    return;
                }
                require(value, yieldType, expression(value, yieldType, env), "Yielded value");
            }
            case "CancelStatement" -> requireKind(node.node("operand"), "TaskType", "Task", "cancel", env);
            case "DeferStatement" -> block(node.node("body"), env);
            case "Block" -> block(node, env);
            case "IfStatement" -> {
                condition(node.node("condition"), "if", env);
                block(node.node("body"), env);
                if (node.child("elseBody") != null) block(node.node("elseBody"), env);
            }
            case "IfValStatement" -> ifVal(node, env);
            case "WhenStatement" -> {
                for (Node branch : node.children("branches")) {
                    condition(((SourceNode) branch).node("condition"), "when", env);
                    block(((SourceNode) branch).node("body"), env);
                }
                block(node.node("elseBody"), env);
            }
            case "MatchStatement" -> matchStatement(node, env);
            case "WhileStatement", "DoWhileStatement" -> {
                condition(node.node("condition"), "while", env);
                block(node.node("body"), env);
            }
            case "ForStatement" -> forStatement(node, env);
            case "FunctionDeclaration" -> function(node, env);
            case "RecordDeclaration", "ClassDeclaration", "AbstractClassDeclaration", "InterfaceDeclaration",
                    "FunctionalInterfaceDeclaration" -> {
                boolean outer = generic;
                generic = !node.children("typeParameters").isEmpty();
                for (Node method : node.children("methods")) {
                    if (ObjectSupport.concrete(method)) function((SourceNode) method, env);
                }
                generic = outer;
            }
            case "EnumDeclaration", "NativeFunctionDeclaration", "ImportDeclaration", "BreakStatement",
                    "ContinueStatement" -> { }
            default -> throw error(node, "Unsupported statement: " + node.kind);
        }
    }

    private void block(SourceNode block, Environment env) {
        for (Node statement : block.children("statements")) check((SourceNode) statement, env);
    }

    /** `if val x = value` becomes a check of a variable against null, or a match when the value is a Result. */
    private void ifVal(SourceNode node, Environment env) {
        SourceNode value = node.node("value"), binding = node.node("variable"), body = node.node("body"), otherwise = node.node("elseBody");
        Node type = expression(value, null, env);
        if (type == null) throw error(value, "Cannot tell the type of this value; add a type annotation");
        if ("ResultType".equals(type.kind())) {
            binding.kind = "Parameter";
            SourceNode success = made("EnumCase", binding).with("name", "Success");
            place(success, "bindings", binding);
            place(success, "body", body);
            node.kind = "MatchStatement";
            node.with("result", "true");
            node.children.clear();
            place(node, "subject", value);
            place(node, "cases", success);
            place(node, "elseBody", otherwise != null ? otherwise : made("Block", node));
            resultBinding(success, type);
        } else if ("NullableType".equals(type.kind())) {
            SourceNode reference = made("VariableReference", binding).to(binding);
            SourceNode check = made("NullCheckExpression", binding).with("operator", "!=");
            SourceNode test = made("IfStatement", node);
            reference.type = type;
            check.type = scalar("BoolType");
            place(binding, "value", value);
            place(check, "operand", reference);
            place(test, "condition", check);
            place(test, "body", body);
            if (otherwise != null) place(test, "elseBody", otherwise);
            node.kind = "Block";
            node.children.clear();
            place(node, "statements", binding);
            place(node, "statements", test);
        } else throw error(value, "if val needs a value that may be null or a Result, not " + name(type));
        block(body, env);
        if (otherwise != null) block(otherwise, env);
    }

    /** A node that the checker writes, at the place of another. */
    private static SourceNode made(String kind, SourceNode at) {
        SourceNode result = new SourceNode(kind);
        result.line = at.line;
        result.column = at.column;
        return result;
    }

    private SourceNode place(SourceNode owner, String role, SourceNode child) {
        owner.add(role, child);
        parents.put(child, owner);
        return child;
    }

    private Node propagated(SourceNode node, Node operand, Environment env) {
        if (operand != null && !"ResultType".equals(operand.kind())) throw error(node, "? needs a Result, not " + name(operand));
        if (finding && answers == null) throw error(node, "Write the result type of a function that uses ?");
        if (returnType == null) {
            throw error(node, answers == null ? "? is only allowed inside a function; use match or unwrapOr here"
                    : "Write the result type of a lambda that uses ?");
        }
        if (!"ResultType".equals(returnType.kind())) throw error(node, "? needs a function returning Result");
        if (operand != null) {
            Node failure = operand.children("typeArguments").get(1), passed = returnType.children("typeArguments").get(1);
            if (!assignable(passed, failure)) {
                throw error(node, "? passes on a failure of " + name(failure) + ", but the function fails with " + name(passed));
            }
        }
        return typeOf(node, env);
    }

    /** `return`, `break`, `continue` or a block with them where a value of the expected type would stand. */
    private Node leaving(SourceNode node, Node expected, Environment env) {
        String untold = "Nothing here tells which type the value would have; write this as a statement";
        if (expected == null && waits(node)) throw error(node, untold);
        Node outer = yieldType;
        List<SourceNode> outerYielded = yielded;
        yieldType = expected;
        yielded = expected == null ? new ArrayList<>() : null;
        block(node.node("body"), env);
        if (!TypeInference.endsWithReturn(node.child("body"), true) && !returns(node.child("body"))) {
            throw error(node, "This block must end with a value, return, break or continue");
        }
        Node type = expected != null ? expected : agreed(yielded, "Yielded values", "write the type with match value as T { ... }");
        yieldType = outer;
        yielded = outerYielded;
        if (type == null) throw error(node, untold);
        return place(node, "resultType", SourceNode.copy(type));
    }

    /** Whether the value is null, or a block or condition that can give a bare null. */
    private static boolean absent(Node node) {
        if (leaves(node)) return absent(node.child("body"));
        if ("YieldStatement".equals(node.kind())) return absent(node.child("value"));
        if (Set.of("ConditionalExpression", "IfExpression").contains(node.kind())) return absent(node.child("trueValue")) || absent(node.child("falseValue"));
        for (String role : List.of("statements", "branches", "cases", "body", "elseBody")) {
            for (Node child : node.children(role)) if (absent(child)) return true;
        }
        return bareNull(node);
    }

    /** Whether a yield of the block, not of one inside it, gives a value whose type is known. */
    private static boolean tells(Node node) {
        if ("YieldStatement".equals(node.kind())) return !waits(node.child("value")) && !emptyArray(node.child("value"));
        for (String role : List.of("statements", "branches", "cases", "body", "elseBody")) {
            for (Node child : node.children(role)) if (tells(child)) return true;
        }
        return false;
    }

    /** The type that holds the values of both, or null. */
    private Node common(Node first, Node second) {
        if (first == null || second == null) return first == null ? second : first;
        return TypeInference.common(first, second, this::assignable);
    }

    /** Whether a side of the Result is still to be told by another branch. */
    private static boolean open(Node type) {
        return type != null && "ResultType".equals(strip(type).kind()) && strip(type).children("typeArguments").stream()
                .anyMatch(side -> "NothingType".equals(side.kind()) || open(side));
    }

    /** Completes a branch, which the type of those before it helps. Some decide their own type, which an open one would limit. */
    private Node typed(SourceNode value, Node type, Environment env) {
        boolean own = open(type) && !waits(value)
                && (leaves(value) || Set.of("ConditionalExpression", "IfExpression", "EnumMatch").contains(value.kind));
        return expression(value, own ? null : type, env);
    }

    /** The type of a branch together with that of the ones before it. */
    private Node branch(SourceNode value, Node type, String subject, Environment env) {
        Node actual = typed(value, type, env), result = common(type, actual);
        if (result == null || actual == null) require(value, type, actual, subject);
        return result;
    }

    private static boolean leaves(Node node) {
        return "TaskScopeExpression".equals(node.kind()) && node.child("resultType") == null;
    }

    private void condition(SourceNode condition, String keyword, Environment env) {
        require(condition, scalar("BoolType"), expression(condition, scalar("BoolType"), env), "Condition of " + keyword);
    }

    private void assignment(SourceNode node, Environment env) {
        SourceNode declaration = (SourceNode) node.node("target").target();
        Node declared = declaredType(declaration, env);
        if (indexed(node, env)) return;
        if (!"MutableVariableDeclaration".equals(declaration.kind)) {
            throw error(node, "Cannot assign to the elements of '" + declaration.property("name") + "'; declare it with var");
        }
        if (operated(node, declared, env)) node.properties.remove("operator");
        SourceNode value = node.node("value");
        if (node.property("operator") == null) {
            require(value, declared, expression(value, declared, env), "Value of '" + declaration.property("name").replace("?", "") + "'");
        } else {
            compound(node, declared, value, env);
        }
    }

    private static final Map<String, String> OPERATORS = Map.of("+", "plus", "-", "minus", "*", "times", "/", "div", "%", "rem", "**", "pow");

    /** Whether the type is declared in the program and has a method, or an extension, of that name. */
    private boolean has(SourceNode node, Node type, String name) {
        if (type == null || owners(type).isEmpty()) return false;
        for (Node owner : owners(type)) if (method(owner.target(), name) != null) return true;
        return extension(node, type, widen(type), name) != null;
    }

    /** Turns the node into `receiver.name(argument)`. */
    private Node asCall(SourceNode node, String name, SourceNode receiver, SourceNode argument, Node expected, Environment env) {
        node.kind = "Member";
        node.properties.clear();
        node.with("name", name).with("call", "true");
        node.children.clear();
        place(node, "receiver", receiver);
        if (argument != null) place(node, "arguments", argument);
        return expression(node, expected, env);
    }

    /** `map[key] = value` calls `set` of an object. The parser made `map = map.updated(key, value)` of it. */
    private boolean indexed(SourceNode node, Environment env) {
        SourceNode value = node.node("value");
        if (!value.kind.equals("Member") || !"late".equals(value.property("operator"))) return false;
        if (!has(value, expression(value.node("receiver"), null, env), "set")) return false;
        value.with("name", "set").properties.remove("operator");
        node.kind = "ExpressionStatement";
        node.properties.clear();
        node.target = null;
        node.children.clear();
        place(node, "value", value);
        expression(value, null, env);
        return true;
    }

    /** Spells `a += b` out as `a = a + b` if the type of `a` has a method for it. */
    private boolean operated(SourceNode node, Node declared, Environment env) {
        String operator = node.property("operator");
        if (operator == null) return false;
        operator = operator.substring(0, operator.length() - 1);
        if (!has(node, declared, OPERATORS.get(operator))) return false;
        SourceNode left, receiver = node.node("receiver");
        if (receiver == null) left = made("VariableReference", node).to(node.node("target").target());
        else {
            if (!Set.of("VariableReference", "ThisExpression").contains(receiver.kind)) return false;
            left = made("Member", node).with("name", node.property("name"));
            place(left, "receiver", SourceParser.again(receiver));
        }
        SourceNode value = made("BinaryExpression", node).with("operator", operator);
        place(value, "left", left);
        place(value, "right", node.node("value"));
        node.children.remove("value");
        place(node, "value", value);
        return true;
    }

    /** `+=` and the others, on a variable or a field of the declared type. */
    private void compound(SourceNode node, Node declared, SourceNode value, Environment env) {
        String operator = node.property("operator");
        if (isArray(declared)) {
            Node right = expression(value, null, env);
            if (isArray(right) && rank(right) > rank(declared)) {
                throw error(value, "Right side of " + operator + " has more dimensions than " + name(declared));
            }
            elementwise(node, node, declared, value, right, operator.substring(0, 1));
            return;
        }
        boolean text = operator.equals("+=") && declared != null && "StringType".equals(declared.kind());
        Node number = scalar(text ? "StringType" : isDouble(declared) ? "DoubleType" : "IntType");
        require(node, number, declared, "Left side of " + operator);
        require(value, number, expression(value, number, env), "Right side of " + operator);
    }

    private void fieldAssignment(SourceNode node, Environment env) {
        if (indexed(node, env)) return;
        Node receiver = expression(node.node("receiver"), null, env);
        String name = node.property("name");
        Node base = strip(receiver);
        if (receiver == null || base == null || !"ClassType".equals(base.kind())) {
            throw error(node, "Only a var field of a class can be assigned");
        }
        if ("NullableType".equals(receiver.kind())) throw error(node, "The object may be null");
        Node field = field(base.target(), name);
        if (field == null) throw error(node, base.target().property("name") + " has no field '" + name + "'");
        if (!"MutableField".equals(field.kind())) throw error(node, "Cannot assign the immutable field '" + name + "'");
        open(node, field);
        node.target = field;
        Node type = memberType(base, field.child("typeAnnotation"));
        if (node.kind.equals("NullCoalescingFieldAssignment")) {
            if (type != null && !"NullableType".equals(type.kind())) throw error(node, "??= needs a nullable field");
            type = type == null ? null : type.child("baseType");
        }
        if (operated(node, type, env)) node.properties.remove("operator");
        SourceNode value = node.node("value");
        if (node.property("operator") != null) compound(node, type, value, env);
        else require(value, type, expression(value, type, env), "Value of field '" + name + "'");
    }

    /**
     * `for i, x in xs` and `for i in a ..< b step s` become a loop that counts the rounds from 0. The values that it
     * needs are kept in variables before it, whose name no program can use.
     */
    private void countedFor(SourceNode node, Environment env) {
        SourceNode iterable = node.node("iterable"), index = node.node("index"), step = node.node("step");
        SourceNode variable = node.node("variable"), body = node.node("body");
        List<SourceNode> before = new ArrayList<>();
        SourceNode count;
        Function<SourceNode, SourceNode> item;
        if (iterable.kind.equals("RangeExpression")) {
            boolean closed = iterable.property("operator") != null;
            requireKind(iterable.node("start"), "IntType", "Int", "Start of a range", env);
            requireKind(iterable.node("end"), "IntType", "Int", "End of a range", env);
            if (step != null) requireKind(step, "IntType", "Int", "step", env);
            Long size = step == null ? Long.valueOf(1) : constant(step);
            if (size != null && size == 0) throw error(step, "step must not be 0");
            SourceNode at = step == null ? iterable : step;
            SourceNode start = kept("?start", iterable.node("start"), before), end = kept("?end", iterable.node("end"), before);
            SourceNode by = size == null ? kept("?step", step, before) : null;
            Supplier<SourceNode> each = () -> by == null ? number(size, at) : use(by, at);
            if (size != null) count = rounds(start, end, closed, size > 0, each, number(0, at), at);
            else {
                // dividing by the step finds out that it is 0
                count = choice(binary("ComparisonExpression", ">", use(by, at), number(0, at), at),
                        rounds(start, end, closed, true, each, number(0, at), at),
                        rounds(start, end, closed, false, each, binary("BinaryExpression", "/", number(0, at), use(by, at), at), at), at);
            }
            item = round -> binary("BinaryExpression", "+", use(start, at),
                    size != null && size == 1 ? round : binary("BinaryExpression", "*", round, each.get(), at), at);
        } else {
            if (step != null) throw error(iterable, "step needs a range such as 0 ..< n");
            Node type = widen(expression(iterable, null, env));
            if (type == null) throw error(iterable, "Cannot tell the type of this value; add a type annotation");
            if (type.kind().equals("IntRangeType")) iterable = rangeAsArray(iterable, iterable);
            else if (type.kind().equals("StringType")) iterable = characters(iterable);
            else if (!isArray(type)) throw error(iterable, "for needs an array or a range, not " + name(type));
            SourceNode all = kept("?items", iterable, before), at = iterable;
            count = made("Member", at).with("name", "length");
            place(count, "receiver", use(all, at));
            item = round -> {
                SourceNode result = made("ArrayAccess", at);
                place(result, "array", use(all, at));
                place(result, "index", round);
                return result;
            };
        }
        SourceNode round = index != null ? index : made("VariableDeclaration", variable).with("name", "?");
        place(variable, "value", item.apply(use(round, variable)));
        SourceNode range = made("RangeExpression", iterable), loop = made("ForStatement", node), inner = made("Block", body);
        place(range, "start", number(0, iterable));
        place(range, "end", count);
        place(loop, "variable", round);
        place(loop, "iterable", range);
        place(inner, "statements", variable);
        place(inner, "statements", body);
        place(loop, "body", inner);
        node.kind = "Block";
        node.children.clear();
        for (SourceNode each : before) place(node, "statements", each);
        place(node, "statements", loop);
        forStatement(loop, env);
    }

    /** How often a loop from start to end runs; `none` stands where it does not run at all. */
    private SourceNode rounds(SourceNode start, SourceNode end, boolean closed, boolean up, Supplier<SourceNode> step,
            SourceNode none, SourceNode at) {
        SourceNode first = use(up ? start : end, at), last = use(up ? end : start, at);
        SourceNode distance = binary("BinaryExpression", "-", use(end, at), use(start, at), at);
        if (!closed) distance = binary("BinaryExpression", up ? "-" : "+", distance, number(1, at), at);
        SourceNode more = binary("BinaryExpression", "/", distance, step.get(), at);
        return choice(binary("ComparisonExpression", closed ? "<=" : "<", first, last, at),
                binary("BinaryExpression", "+", more, number(1, at), at), none, at);
    }

    /** The value of a literal such as 2 or -2, or null. */
    private static Long constant(SourceNode node) {
        if (node.kind.equals("IntLiteral")) return Long.valueOf(node.property("value"));
        SourceNode operand = node.kind.equals("NegateExpression") ? node.node("operand") : null;
        return operand != null && operand.kind.equals("IntLiteral") ? Long.valueOf(-Long.parseLong(operand.property("value"))) : null;
    }

    /** A variable that keeps a value which is already checked. */
    private SourceNode kept(String name, SourceNode value, List<SourceNode> before) {
        SourceNode result = made("VariableDeclaration", value).with("name", name);
        place(result, "value", value);
        before.add(result);
        return result;
    }

    private static SourceNode use(SourceNode variable, SourceNode at) {
        return made("VariableReference", at).to(variable);
    }

    private SourceNode number(long value, SourceNode at) {
        if (value >= 0) return made("IntLiteral", at).with("value", Long.toString(value));
        SourceNode result = made("NegateExpression", at).with("broadcast", "true");
        place(result, "operand", number(-value, at));
        return result;
    }

    private SourceNode binary(String kind, String operator, SourceNode left, SourceNode right, SourceNode at) {
        SourceNode result = made(kind, at).with("operator", operator);
        if (kind.equals("BinaryExpression")) result.with("broadcast", "true");
        place(result, "left", left);
        place(result, "right", right);
        return result;
    }

    private SourceNode choice(SourceNode condition, SourceNode yes, SourceNode no, SourceNode at) {
        SourceNode result = made("ConditionalExpression", at);
        place(result, "condition", condition);
        place(result, "trueValue", yes);
        place(result, "falseValue", no);
        return result;
    }

    /** `for c in text` walks the characters. */
    private SourceNode characters(SourceNode text) {
        SourceNode result = made("StringChars", text);
        place(result, "operand", text);
        return result;
    }

    private void forStatement(SourceNode node, Environment env) {
        if (node.child("index") != null || node.child("step") != null) {
            countedFor(node, env);
            return;
        }
        SourceNode iterable = node.node("iterable");
        Node type = widen(expression(iterable, null, env));
        Node element = null;
        if (has(node, type, "toArray")) {
            SourceNode items = made("Member", iterable);
            type = widen(asCall(items, "toArray", iterable, null, null, env));
            node.children.remove("iterable");
            place(node, "iterable", items);
            iterable = items;
        }
        if (type != null) {
            if ("ArrayType".equals(type.kind())) element = type.child("elementType");
            else if ("IntRangeType".equals(type.kind())) element = scalar("IntType");
            else if ("StringType".equals(type.kind())) {
                SourceNode characters = characters(iterable);
                node.set("iterable", characters);
                parents.put(characters, node);
                element = scalar("StringType");
            }
            else throw error(iterable, "for needs an array or a range, not " + name(type));
        }
        SourceNode variable = node.node("variable");
        Node annotation = variable.child("typeAnnotation");
        if (annotation != null) require(variable, annotation, element, "Loop variable");
        else if (element != null) {
            SourceNode copy = SourceNode.copy(element);
            variable.add("typeAnnotation", copy);
            parents.put(copy, variable);
        }
        block(node.node("body"), env);
    }

    private void function(SourceNode node, Environment env) {
        if (!inferred.contains(node)) checkFunction(node, env);
    }

    private void checkFunction(SourceNode node, Environment env) {
        Node outerReturn = returnType, outerYield = yieldType;
        boolean outerGeneric = generic;
        generic |= !node.children("typeParameters").isEmpty();
        returnType = node.child("returnType");
        yieldType = null;
        for (Node parameter : node.children("params")) {
            SourceNode value = ((SourceNode) parameter).node("defaultValue");
            if (value != null) {
                Node declared = parameter.child("typeAnnotation");
                require(value, declared, expression(value, declared, env), "Default of '" + parameter.property("name") + "'");
            }
        }
        SourceNode body = node.node("expressionBody");
        if (body != null) {
            Node type = expression(body, returnType, env);
            if (returnType != null) require(body, returnType, type, subject(node.property("name")));
            else if (type == null || open(type)) {
                throw error(node, "Cannot tell the result type of '" + node.property("name") + "'; write it after the parameters");
            } else place(node, "returnType", SourceNode.copy(type));
        } else {
            block(node.node("body"), env);
            if (!returns(node.child("body"))) {
                throw error(node, "Function '" + node.property("name") + "' may finish without return");
            }
        }
        returnType = outerReturn;
        yieldType = outerYield;
        generic = outerGeneric;
    }

    /** Whether control can never fall past this statement or block. */
    static boolean returns(Node node) {
        return switch (node.kind()) {
            case "ReturnStatement", "YieldStatement" -> true;
            case "Block" -> node.children("statements").stream().anyMatch(SourceBinder::returns);
            case "IfStatement", "IfValStatement" -> node.child("elseBody") != null
                    && returns(node.child("body")) && returns(node.child("elseBody"));
            case "WhenStatement" -> returns(node.child("elseBody"))
                    && node.children("branches").stream().allMatch(b -> returns(b.child("body")));
            // without an else every case is there
            case "MatchStatement" -> node.children("cases").stream().allMatch(c -> returns(c.child("body")))
                    && (node.child("elseBody") == null || returns(node.child("elseBody")));
            case "DoWhileStatement" -> returns(node.child("body"));
            case "WhileStatement" -> "BoolLiteral".equals(node.child("condition").kind())
                    && "true".equals(node.child("condition").property("value")) && !breaks(node.child("body"), 0);
            default -> false;
        };
    }

    /** Whether a break leaves the loop whose body this is; a nested loop keeps its own breaks. */
    private static boolean breaks(Node node, int inner) {
        if (node == null) return false;
        return switch (node.kind()) {
            case "BreakStatement" -> (node.property("rank") == null ? 0 : Integer.parseInt(node.property("rank"))) >= inner;
            case "Block" -> node.children("statements").stream().anyMatch(each -> breaks(each, inner));
            case "IfStatement", "IfValStatement" -> breaks(node.child("body"), inner) || breaks(node.child("elseBody"), inner);
            case "WhenStatement" -> breaks(node.child("elseBody"), inner)
                    || node.children("branches").stream().anyMatch(b -> breaks(b.child("body"), inner));
            case "MatchStatement" -> breaks(node.child("elseBody"), inner)
                    || node.children("cases").stream().anyMatch(c -> breaks(c.child("body"), inner));
            case "ForStatement", "WhileStatement", "DoWhileStatement" -> breaks(node.child("body"), inner + 1);
            default -> false;
        };
    }

    // ---- expressions ----

    /** Completes the expression and returns its type, or null when it cannot be told before running. */
    private Node expression(SourceNode node, Node expected, Environment env) {
        Node type = completed(node, expected, env);
        node.type = type;
        return type;
    }

    /** `a .. b` becomes `a ..< b + 1`, once, so that everything after the checker knows only one sort of range. */
    private void includeEnd(SourceNode range) {
        SourceNode end = range.node("end"), one = new SourceNode("IntLiteral").with("value", "1");
        SourceNode next = new SourceNode("BinaryExpression").with("operator", "+").add("left", end).add("right", one);
        for (SourceNode made : List.of(one, next)) {
            made.line = range.line;
            made.column = range.column;
            made.type = scalar("IntType");
        }
        range.properties.remove("operator");
        range.set("end", next);
        parents.put(end, next);
        parents.put(one, next);
        parents.put(next, range);
    }

    private Node completed(SourceNode node, Node expected, Environment env) {
        if (node.target != null) resultOf(node.target, node);
        switch (node.kind) {
            case "Member" -> {
                return member(node, expected, env);
            }
            case "NullLiteral" -> {
                return nullLiteral(node, expected, env);
            }
            case "ArrayLiteral" -> {
                return arrayLiteral(node, expected, env);
            }
            case "BinaryExpression", "StringConcatenation", "RemainderExpression" -> {
                return arithmetic(node, env);
            }
            case "ComparisonExpression" -> {
                return comparison(node, env);
            }
            case "LogicalBinaryExpression" -> {
                for (String role : List.of("left", "right")) {
                    requireKind(node.node(role), "BoolType", "Bool", role.equals("left") ? "Left side of "
                            + node.property("operator") : "Right side of " + node.property("operator"), env);
                }
                return scalar("BoolType");
            }
            case "LogicalNotExpression" -> {
                SourceNode operand = node.node("operand");
                Node type = widen(expression(operand, scalar("BoolType"), env));
                if (isArray(type)) {
                    require(operand, nested(new SourceNode("BoolType"), rank(type)), type, "Operand of !");
                    node.kind = "MaskNot";
                    return resultType(node, type);
                }
                require(operand, scalar("BoolType"), type, "Operand of !");
                return scalar("BoolType");
            }
            case "NegateExpression" -> {
                SourceNode operand = node.node("operand");
                Node type = widen(expression(operand, null, env));
                if (isDouble(type)) return scalar("DoubleType");
                if (has(node, operand.type, "unaryMinus")) return asCall(node, "unaryMinus", operand, null, expected, env);
                if (isArray(type)) {
                    numericElement(node, type, "-");
                    return type;
                }
                require(operand, scalar("IntType"), type, "Operand of -");
                return scalar("IntType");
            }
            case "RangeExpression" -> {
                requireKind(node.node("start"), "IntType", "Int", "Start of a range", env);
                requireKind(node.node("end"), "IntType", "Int", "End of a range", env);
                if (node.property("operator") != null) includeEnd(node);
                return scalar("IntRangeType");
            }
            case "InExpression" -> {
                Node item = expression(node.node("left"), null, env);
                Node container = widen(expression(node.node("right"), null, env));
                if (container != null) {
                    if ("IntRangeType".equals(container.kind())) require(node.node("left"), scalar("IntType"), item, "Left side of in");
                    else if (has(node, node.node("right").type, "contains")) {
                        return asCall(node, "contains", node.node("right"), node.node("left"), expected, env);
                    } else if (!"ArrayType".equals(container.kind())) {
                        throw error(node, "in needs an array or a range, not " + name(container));
                    }
                }
                return scalar("BoolType");
            }
            case "ConditionalExpression", "IfExpression" -> {
                return conditional(node, expected, env);
            }
            case "ElvisExpression" -> {
                Node left = expression(node.node("left"), null, env);
                Node base = left == null ? expected : strip(left);
                // a variable or a field may only be known not to be null here
                if (emptyArray(node.node("left")) || left != null && !Set.of("NullableType", "TypeParameterType").contains(left.kind())
                        && !Set.of("VariableReference", "RecordFieldAccess", "IntLiteral", "DoubleLiteral", "StringLiteral", "BoolLiteral")
                                .contains(node.node("left").kind)) {
                    throw error(node, "The value before ?: is never null");
                }
                Node right = expression(node.node("right"), base, env);
                if (left != null && right != null && right.kind().equals("NullableType")) {
                    require(node.node("right"), nullable(base), right, "Right side of ?:");
                    return firstPresent(node, nullable(base));
                }
                require(node.node("right"), base, right, "Right side of ?:");
                return base != null ? base : right;
            }
            case "TypeTestExpression" -> {
                expression(node.node("operand"), null, env);
                return scalar("BoolType");
            }
            case "CheckedCastExpression" -> {
                expression(node.node("operand"), null, env);
                return node.child("type");
            }
            case "StringTemplate" -> {
                for (Node part : node.children("parts")) {
                    SourceNode value = ((SourceNode) part).node("expression");
                    if (value != null) expression(value, null, env);
                }
                return scalar("StringType");
            }
            case "FunctionCall", "PipelineCall", "GenericFunctionCall" -> {
                return call(node, expected, env);
            }
            case "RecordConstruction", "ClassConstruction" -> {
                return construction(node, expected, env);
            }
            case "EnumValue" -> {
                return enumValue(node, expected, env);
            }
            case "EnumMatch" -> {
                return match(node, expected, env);
            }
            case "LambdaExpression" -> {
                return interfaceLambda(node, expected, env);
            }
            case "FunctionLambdaExpression" -> {
                return functionLambda(node, expected, env);
            }
            case "FunctionValueCall", "SafeFunctionValueCall" -> {
                return valueCall(node, env);
            }
            case "MethodReference", "SafeMethodReference", "UnboundMethodReference" -> {
                return methodReference(node, expected, env);
            }
            case "SuccessExpression", "FailureExpression" -> {
                Node side = null;
                if (expected != null && "ResultType".equals(strip(expected).kind())
                        && strip(expected).children("typeArguments").size() == 2) {
                    side = strip(expected).children("typeArguments").get(node.kind.startsWith("Success") ? 0 : 1);
                    // another branch left this side open
                    if ("NothingType".equals(side.kind())) side = null;
                }
                SourceNode value = node.node("value");
                require(value, side, expression(value, side, env), "Value of " + node.kind.replace("Expression", ""));
                return typeOf(node, env);
            }
            case "AsyncExpression" -> {
                expression(node.node("operand"), null, env);
                return scalar("TaskType");
            }
            case "AwaitExpression" -> {
                requireKind(node.node("operand"), "TaskType", "Task", "await", env);
                return node.child("resultType");
            }
            case "CollectExpression", "TaskScopeExpression" -> {
                if (leaves(node)) return leaving(node, expected, env);
                Node result = node.child("resultType");
                boolean collect = node.kind.startsWith("Collect");
                if (collect && !"ArrayType".equals(result.kind())) throw error(node, "collect needs an Array type");
                Node outer = yieldType;
                yieldType = collect ? result.child("elementType") : result;
                block(node.node("body"), env);
                yieldType = outer;
                return result;
            }
            case "TryExpression" -> {
                return propagated(node, expression(node.node("operand"), null, env), env);
            }
            case "RecordUpdateExpression" -> {
                return recordUpdate(node, env);
            }
            case "ArrayAccess" -> {
                Node array = widen(expression(node.node("array"), null, env));
                SourceNode index = node.node("index");
                Node position = widen(expression(index, null, env));
                boolean range = position != null && "IntRangeType".equals(position.kind());
                if (node.property("rank") != null || listsAxes(index)) {
                    requireAxes(node, node.node("array").type, index, position);
                    if (listsAxes(index)) {
                        if (array == null) return null;
                        Node chosen = chosenAxes(node, array, index);
                        SourceNode source = node.node("array");
                        node.kind = "ArrayExtra";
                        node.with("operation", "axes").with("rank", Integer.toString(rank(chosen)));
                        node.children.clear();
                        node.add("array", source).add("value", index);
                        return resultType(node, chosen);
                    }
                    node.properties.remove("rank");
                }
                if (has(node, node.node("array").type, "get")) return asCall(node, "get", node.node("array"), index, expected, env);
                if (isArray(array) && selects(position)) {
                    boolean mask = chosen(node, array, position);
                    node.kind = mask ? "ArraySelect" : "ArrayExtra";
                    if (!mask) node.with("operation", "pick");
                    node.with("rank", Integer.toString(rank(position)));
                    SourceNode source = node.node("array");
                    node.children.clear();
                    node.add("array", source).add("value", index);
                    return resultType(node, nested(part(array, rank(position)), 1));
                }
                if (!range) require(index, scalar("IntType"), position, "Index");
                if (array == null) return null;
                if ("StringType".equals(array.kind())) return scalar("StringType");
                if (!"ArrayType".equals(array.kind())) throw error(node, "[] needs an array or a String, not " + name(array));
                return range ? array : array.child("elementType");
            }
            case "MaskExpression" -> {
                return mask(node, env);
            }
            default -> {
                for (List<Node> children : node.children.values()) {
                    for (Node child : children) {
                        if (!child.kind().endsWith("Type")) expression((SourceNode) child, null, env);
                    }
                }
                return typeOf(node, env);
            }
        }
    }

    private static boolean listsAxes(Node index) { return "ArrayLiteral".equals(index.kind()) && index.property("rank") != null; }

    /** `a[i, j]` is for arrays only, and every index before the last is one place, or written as a range. */
    private void requireAxes(Node node, Node array, Node index, Node position) {
        if (array != null && !isArray(widen(array))) throw error(node, "Several indexes need an array, not " + name(array));
        if (!listsAxes(index)) require(index, scalar("IntType"), position, "Index");
    }

    /** The type of `a[.., 0]`: every single place takes one dimension away. */
    private Node chosenAxes(Node node, Node array, Node list) {
        int axes = Integer.parseInt(list.property("rank")), kept = 0;
        Node part = array;
        for (int i = 0; i < axes; i++) {
            if (!isArray(part)) throw error(node, "Several indexes need an array, not " + name(part));
            part = part.child("elementType");
            if (part == null) throw error(node, "Cannot tell the element type; add a type annotation");
            if (!"1".equals(list.children("elements").get(3 * i).property("value"))) kept++;
        }
        return nested(part, kept);
    }

    /** The numbers as one array; `subject` is what each of them is called. */
    private Node listed(SourceNode node, List<Node> numbers, String subject, Environment env) {
        SourceNode list = made("ArrayLiteral", node).with("name", subject).with("rank", Integer.toString(numbers.size()));
        for (Node number : numbers) {
            list.add("elements", number);
            parents.put(number, list);
        }
        node.add("value", list);
        parents.put(list, node);
        return expression(list, nested(scalar("IntType"), 1), env);
    }

    /** Whether an index of this type stands for several elements: `a[a > 2]` or `a[[0, 2]]`. */
    private static boolean selects(Node index) {
        if (!isArray(index)) return false;
        Node element = index;
        while (isArray(element)) element = element.child("elementType");
        return element != null && ("BoolType".equals(element.kind()) || "IntType".equals(element.kind()) && rank(index) == 1);
    }

    /** Whether the index is a mask, which must not have more dimensions than the array. */
    private boolean chosen(Node node, Node array, Node index) {
        if (rank(index) > rank(array)) throw error(node, "The mask has more dimensions than " + name(array));
        Node element = index;
        while (isArray(element)) element = element.child("elementType");
        return "BoolType".equals(element.kind());
    }

    private static Node part(Node array, int depth) {
        for (int i = 0; i < depth; i++) array = array.child("elementType");
        return array;
    }

    /** `a[1 ..< 3] = …`, `a[a > 2] = …` and `a[[0, 2]] = …`, with one value for all or an array of them; null for one element. */
    private Node put(SourceNode node, SourceNode receiver, Node type, Environment env) {
        SourceNode index = (SourceNode) node.children("arguments").get(0), value = (SourceNode) node.children("arguments").get(1);
        Node position = widen(expression(index, null, env));
        boolean range = position != null && "IntRangeType".equals(position.kind());
        boolean several = listsAxes(index);
        if (several || node.property("rank") != null) requireAxes(node, type, index, position);
        node.properties.remove("rank");
        if (!range && !selects(position)) return null;
        int depth = several ? Integer.parseInt(index.property("rank")) : range ? 1 : rank(position);
        Node chosen = several ? chosenAxes(node, type, index) : null;
        if (range) index = rangeAsArray(node, index);
        else if (!several) chosen(node, type, position);
        Node part = part(type, depth);
        if (!several) chosen = nested(part, 1);
        int written = 0;
        for (Node at = value; at != null && "ArrayLiteral".equals(at.kind()); written++) {
            at = at.children("elements").isEmpty() ? null : at.children("elements").get(0);
        }
        Node found = expression(value, written > rank(part) ? chosen : part, env);
        boolean single = rank(found) <= rank(part);
        require(value, single ? part : chosen, found, "Elements of updated");
        node.kind = "ArrayExtra";
        node.properties.remove("operator");
        node.with("operation", several ? "putAxes" : "put").with("rank", Integer.toString(depth));
        if (single) node.with("broadcast", "true");
        node.children.clear();
        // the array is looked at last, after all that might change it
        node.add("index", index).add("value", value).add("array", receiver);
        return resultType(node, type);
    }

    private Node nullLiteral(SourceNode node, Node expected, Environment env) {
        Node written = node.child("type");
        if (written != null) {
            if (!"NullableType".equals(written.kind())) throw error(node, "null needs a nullable type");
            return written;
        }
        if (expected == null) throw error(node, "Write the type of this null: null as T?");
        if (!"NullableType".equals(expected.kind())) throw error(node, "Expected " + name(expected) + ", not null");
        SourceNode copy = SourceNode.copy(expected);
        node.add("type", copy);
        parents.put(copy, node);
        return copy;
    }

    private Node arrayLiteral(SourceNode node, Node expected, Environment env) {
        Node array = listsAxes(node) ? nested(scalar("IntType"), 1) : expected == null ? null : strip(expected);
        Node element = array != null && "ArrayType".equals(array.kind()) ? array.child("elementType") : null;
        List<Node> found = new ArrayList<>();
        for (Node value : node.children("elements")) {
            Node type = expression((SourceNode) value, element, env);
            require(value, element, type, listsAxes(node) ? node.property("name") : "Array element");
            if (type != null && SCALARS.contains(type.kind())) found.add(type);
        }
        if (element != null) return array;
        if (found.stream().map(Node::kind).distinct().count() > 1) throw error(node, "Array elements have different types");
        return typeOf(node, env);
    }

    private Node arithmetic(SourceNode node, Environment env) {
        SourceNode leftNode = node.node("left"), rightNode = node.node("right");
        Node left = expression(leftNode, null, env);
        String operator = node.kind.equals("RemainderExpression") ? "%"
                : node.kind.equals("StringConcatenation") ? "+" : node.property("operator");
        String method = OPERATORS.get(operator);
        if (has(node, left, method)) return asCall(node, method, leftNode, rightNode, null, env);
        Node right = expression(rightNode, null, env);
        // `2 * vector` with `fn Int.times(vector: Vector)`
        if (left != null && !isArray(left) && right != null && !owners(right).isEmpty() && extension(node, left, widen(left), method) != null) {
            return asCall(node, method, leftNode, rightNode, null, env);
        }
        boolean text = node.kind.equals("StringConcatenation") || (operator.equals("+")
                && (left != null && "StringType".equals(left.kind()) || right != null && "StringType".equals(right.kind())));
        if (text) {
            node.kind = "StringConcatenation";
            node.properties.remove("operator");
            require(leftNode, scalar("StringType"), left, "Left side of +");
            require(rightNode, scalar("StringType"), right, "Right side of +");
            return scalar("StringType");
        }
        if ("**".equals(operator) && right != null && right.kind().equals("IntType") && isDouble(innermost(left))) {
            // the only place where an Int becomes a Double by itself, since x ** 2 can mean nothing else
            SourceNode number = made("NumberOperation", rightNode).with("operation", "toDouble");
            place(number, "operand", rightNode);
            node.set("right", number);
            parents.put(number, node);
            rightNode = number;
            right = number.type = scalar("DoubleType");
        }
        if (node.kind.equals("BinaryExpression") && (isArray(left) || isArray(right))) {
            if (isArray(left)) return elementwise(node, leftNode, left, rightNode, right, operator);
            // the single value is on the left; unknown, it may be an array of another shape
            if (left != null) require(leftNode, numericElement(node, right, operator), left, "Left side of " + operator);
            return right;
        }
        // an unknown left side may be an array, so it decides nothing
        if (node.kind.equals("BinaryExpression") && left == null) return null;
        Node number = scalar(isDouble(left) ? "DoubleType" : "IntType");
        require(leftNode, number, left, "Left side of " + operator);
        require(rightNode, number, right, "Right side of " + operator);
        return number;
    }

    private static final Set<String> MATH = Set.of("abs", "sqrt", "exp", "log", "sin", "cos", "toInt", "floor", "ceil", "round");

    /** A number function applied to every element, keeping the shape. */
    private Node mathOnArray(SourceNode node, SourceNode receiver, Node type) {
        String name = node.property("name");
        if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
        if (!node.children("arguments").isEmpty()) {
            throw error(node, argumentCount(name, 0, node.children("arguments").size()));
        }
        Node element = numericElement(node, type, name);
        boolean whole = Set.of("toInt", "floor", "ceil", "round").contains(name);
        if (!name.equals("abs") && !"DoubleType".equals(element.kind())) {
            throw error(node, name + " needs Double elements, not " + name(type));
        }
        Node result = nested(new SourceNode(whole ? "IntType" : name.equals("abs") ? element.kind() : "DoubleType"), rank(type));
        node.kind = "NumberOperation";
        node.children.clear();
        node.add("operand", receiver);
        node.with("operation", name);
        return resultType(node, result);
    }

    private static final Set<String> AGGREGATES = Set.of("sum", "min", "max", "mean", "variance", "std", "median");
    /** Calculated along an axis when one is given; all but product take a single one. */
    private static final Set<String> ALONG = Set.of("product", "cumsum", "argmax", "argmin");
    private static final Set<String> STATISTICS = Set.of("mean", "variance", "std", "median");

    /** The array members whose result type depends on the shape of the array. */
    private Node shaped(SourceNode node, SourceNode receiver, Node type, Environment env) {
        String name = node.property("name");
        List<Node> values = node.children("arguments");
        if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
        boolean along = ALONG.contains(name), aggregate = along || AGGREGATES.contains(name);
        int dimensions = rank(type);
        if (name.equals("transpose") && dimensions < 2) throw error(node, "transpose needs a matrix, not " + name(type));
        int arity = name.equals("reshape") ? Math.max(values.size(), 1) : name.equals("flatten") ? 0
                : name.equals("transpose") ? values.isEmpty() ? 0 : dimensions : aggregate ? values.size() : 1;
        if (values.size() != arity) throw error(node, argumentCount(name, arity, values.size()));
        int depth = rank(type);
        Node element = type;
        while (isArray(element)) element = element.child("elementType");
        if (element == null) throw error(node, "Cannot tell the element type; add a type annotation");
        node.children.clear();
        node.add("array", receiver);
        node.with("rank", Integer.toString(depth));
        Node result;
        if (aggregate) {
            numericElement(node, type, name);
            node.kind = "ArrayAggregate";
            node.with("operation", name).with("element", element.kind());
            result = STATISTICS.contains(name) ? new SourceNode("DoubleType") : name.startsWith("arg") ? scalar("IntType") : element;
            if (arity > 0 && depth < 2) throw error(node, name + " takes an axis only for a matrix, not " + name(type));
            if (arity > 1 && along && !name.equals("product")) throw error(node, name + " takes one axis, not " + arity);
            if (arity > depth) throw error(node, name(type) + " has " + depth + " axes, not " + arity);
            if (arity > 1) {
                listed(node, values, "Axis of " + name, env);
                result = nested(result, depth - arity);
            } else if (arity == 1) {
                node.add("value", values.get(0));
                require(values.get(0), scalar("IntType"), expression((SourceNode) values.get(0), scalar("IntType"), env),
                        "Axis of " + name);
                result = name.equals("cumsum") ? type : nested(result, depth - 1);
            }
        } else if (name.equals("column")) {
            if (depth != 2) throw error(node, "column needs a matrix, not " + name(type));
            node.kind = "ArrayColumn";
            node.add("value", values.get(0));
            require(values.get(0), scalar("IntType"), expression((SourceNode) values.get(0), scalar("IntType"), env),
                    "Index of column");
            result = nested(element, 1);
        } else if (name.equals("flatten")) {
            node.kind = "ArrayFlatten";
            result = nested(element, 1);
        } else if (name.equals("reshape")) {
            node.kind = "ArrayReshape";
            listed(node, values, "Size of " + name, env);
            result = nested(element, arity);
        } else if (name.equals("transpose")) {
            node.kind = "ArrayExtra";
            node.with("operation", "permute");
            List<Node> order = values;
            if (values.isEmpty()) {
                order = new ArrayList<>();
                for (int axis = depth - 1; axis >= 0; axis--) order.add(made("IntLiteral", node).with("value", Integer.toString(axis)));
            }
            listed(node, order, "Axis of transpose", env);
            result = type;
        } else {
            SourceNode value = (SourceNode) values.get(0);
            node.add("value", value);
            node.kind = "ArraySelect";
            require(value, nested(new SourceNode("BoolType"), depth), expression(value, null, env), "Mask of select");
            result = nested(element, 1);
        }
        return resultType(node, result);
    }

    /** `element` inside `depth` levels of arrays. */
    private static Node nested(Node element, int depth) {
        if (depth == 0) return element;
        SourceNode type = SourceNode.copy(element);
        for (int i = 0; i < depth; i++) type = new SourceNode("ArrayType").add("elementType", type);
        return type;
    }

    /** Keeps the checked result type on the node, for the inference that runs later. */
    private Node resultType(SourceNode node, Node type) {
        SourceNode copy = SourceNode.copy(type);
        node.add("resultType", copy);
        parents.put(copy, node);
        return copy;
    }

    /** `array op value`: the value is one element, or an array of them with any number of dimensions. */
    private Node elementwise(SourceNode node, SourceNode leftNode, Node left, SourceNode rightNode, Node right,
            String operator) {
        Node element = numericElement(node, left, operator);
        if (right == null) return left;
        if (!isArray(right)) {
            require(rightNode, element, right, "Right side of " + operator);
            return left;
        }
        SourceNode wanted = new SourceNode(element.kind());
        for (int i = rank(right); i > 0; i--) wanted = new SourceNode("ArrayType").add("elementType", wanted);
        require(rightNode, wanted, right, "Right side of " + operator);
        return rank(right) > rank(left) ? right : left;
    }

    private static Node innermost(Node type) {
        while (isArray(type)) type = type.child("elementType");
        return type;
    }

    private static int rank(Node type) {
        int count = 0;
        for (; isArray(type); type = type.child("elementType")) count++;
        return count;
    }

    private Node numericElement(SourceNode node, Node array, String operator) {
        Node element = array;
        while (isArray(element)) element = element.child("elementType");
        if (element == null || !("IntType".equals(element.kind()) || "DoubleType".equals(element.kind()))) {
            throw error(node, operator + " needs an array of Int or Double, not " + name(array));
        }
        return element;
    }

    private static boolean isArray(Node type) {
        return type != null && "ArrayType".equals(type.kind());
    }

    private static SourceNode doubles(Node type) {
        return isArray(type) ? new SourceNode("ArrayType").add("elementType", doubles(type.child("elementType")))
                : new SourceNode("DoubleType");
    }

    /** `&` and `|` of Bools, element by element for arrays. */
    private Node mask(SourceNode node, Environment env) {
        String operator = node.property("operator");
        int depth = 0;
        for (String role : List.of("left", "right")) {
            SourceNode side = node.node(role);
            Node type = widen(expression(side, null, env));
            require(side, nested(new SourceNode("BoolType"), rank(type)), type,
                    (role.equals("left") ? "Left" : "Right") + " side of " + operator);
            depth = Math.max(depth, rank(type));
        }
        return resultType(node, nested(new SourceNode("BoolType"), depth));
    }

    private Node comparison(SourceNode node, Environment env) {
        SourceNode leftNode = node.node("left"), rightNode = node.node("right");
        String operator = node.property("operator");
        boolean equality = operator.equals("==") || operator.equals("!=");
        boolean leftNull = bareNull(leftNode), rightNull = bareNull(rightNode);
        if (equality && (leftNull || rightNull) && !(leftNull && rightNull)) {
            SourceNode operand = leftNull ? rightNode : leftNode;
            node.kind = "NullCheckExpression";
            node.children.clear();
            node.add("operand", operand);
            expression(operand, null, env);
            return scalar("BoolType");
        }
        Node first = expression(leftNode, null, env);
        if (!equality && has(node, first, "compareTo")) {
            SourceNode order = made("Member", node), zero = made("IntLiteral", node).with("value", "0");
            zero.type = scalar("IntType");
            Node found = asCall(order, "compareTo", leftNode, rightNode, null, env);
            require(node, scalar("IntType"), found, "Result of compareTo");
            node.children.clear();
            place(node, "left", order);
            place(node, "right", zero);
            return scalar("BoolType");
        }
        Node second = expression(rightNode, equality && !isArray(first) ? first : null, env);
        if (isArray(first) || isArray(second)) {
            // element by element: a Bool array of the shape NumPy would give
            SourceNode side = isArray(first) ? leftNode : rightNode;
            Node array = isArray(first) ? first : second, other = isArray(first) ? second : first;
            // any elements can be tested for equality; only numbers have an order
            Node element = array;
            while (isArray(element)) element = element.child("elementType");
            if (!equality) numericElement(side, array, operator);
            else if (element == null) throw error(side, "Cannot tell the element type; add a type annotation");
            int depth = Math.max(rank(array), rank(other));
            if (other != null) {
                require(isArray(first) ? rightNode : leftNode, nested(element, rank(other)), other,
                        (isArray(first) ? "Right" : "Left") + " side of " + operator);
            }
            return resultType(node, nested(new SourceNode("BoolType"), depth));
        }
        if (!equality) {
            Node ordered = scalar(isDouble(first) ? "DoubleType"
                    : first != null && "StringType".equals(first.kind()) ? "StringType" : "IntType");
            if ("StringType".equals(ordered.kind())) node.with("textOrder", "true");
            require(leftNode, ordered, first, "Left side of " + operator);
            require(rightNode, ordered, second, "Right side of " + operator);
            return scalar("BoolType");
        }
        Node left = first, right = second;
        for (Node side : java.util.Arrays.asList(left, right)) {
            if (side != null && "FunctionType".equals(strip(side).kind())) throw error(node, "Functions cannot be compared");
        }
        if (left != null && right != null && !assignable(strip(left), strip(right)) && !assignable(strip(right), strip(left))) {
            throw error(node, "Cannot compare " + name(left) + " with " + name(right));
        }
        return scalar("BoolType");
    }

    private static boolean bareNull(Node node) {
        return "NullLiteral".equals(node.kind()) && node.child("type") == null;
    }

    private Node conditional(SourceNode node, Node expected, Environment env) {
        condition(node.node("condition"), node.kind.equals("IfExpression") ? "if" : "?", env);
        SourceNode first = node.node("trueValue"), second = node.node("falseValue");
        if (expected == null) {
            // the branch that says less waits for the other; `null` makes the result nullable
            boolean swapped = waits(first) && !waits(second);
            Node known = expression(swapped ? second : first, null, env);
            SourceNode other = swapped ? first : second;
            if (known != null && (swapped || waits(other))) {
                Node wanted = absent(other) ? nullable(known) : known;
                return branch(other, wanted, swapped ? "First branch" : "Second branch", env);
            }
            if (swapped) return expression(first, null, env);
        }
        if (expected != null) {
            Node left = expression(first, expected, env), right = expression(second, expected, env);
            require(first, expected, left, "First branch");
            require(second, expected, right, "Second branch");
            return expected;
        }
        Node left = first.type, right = typed(second, left, env), result = common(left, right);
        if (result == null && left != null) throw error(node, "Branches have different types: " + name(left) + " and " + name(right));
        return result;
    }

    /** The arguments in the order of the parameters, or of the fields; null for one that is left out. */
    private SourceNode[] matched(SourceNode node, String name, List<Node> parameters) {
        List<Node> arguments = node.children("arguments");
        SourceNode[] matched = new SourceNode[parameters.size()];
        int own = !parameters.isEmpty() && parameters.get(0).property("name").equals("this") ? 1 : 0;
        int next = 0;
        boolean named = false;
        int hidden = hidden(parameters);
        for (Node argument : arguments) {
            while (next < parameters.size() && parameters.get(next).property("safe") != null) next++;
            int at = next++;
            SourceNode value = (SourceNode) argument;
            if ("NamedArgument".equals(argument.kind())) {
                named = true;
                at = -1;
                for (int i = 0; i < parameters.size(); i++) {
                    if (parameters.get(i).property("name").equals(argument.property("name"))
                            && parameters.get(i).property("safe") == null) at = i;
                }
                if (at < 0) throw error(argument, "'" + name + "' has no parameter " + argument.property("name"));
                value.target = parameters.get(at);
                value = value.node("value");
            } else if (named) {
                throw error(argument, "A positional argument cannot follow a named one");
            }
            if (at >= parameters.size()) throw error(node, argumentCount(name, parameters.size() - own - hidden, arguments.size() - own));
            if (matched[at] != null) throw error(argument, "Argument given twice: " + parameters.get(at).property("name"));
            matched[at] = value;
        }
        for (int i = 0; i < matched.length; i++) {
            if (matched[i] == null && parameters.get(i).child("defaultValue") == null && parameters.get(i).target() == null) {
                throw error(node, argumentCount(name, parameters.size() - own - hidden, arguments.size() - own));
            }
        }
        return matched;
    }

    /** How many fields have their value in the body of the class. */
    private static int hidden(List<Node> fields) {
        return (int) fields.stream().filter(field -> field.property("safe") != null).count();
    }

    /**
     * Puts the arguments in the order of the parameters or fields and adds the values of those left out.
     * Returns the arguments as they were written if that order matters and is another one, and otherwise null.
     */
    private List<SourceNode> arrange(SourceNode node, String name, List<Node> parameters) {
        List<Node> arguments = node.children("arguments");
        boolean named = arguments.stream().anyMatch(each -> each.kind().equals("NamedArgument"));
        if (!named && arguments.size() == parameters.size() && hidden(parameters) == 0) return null;
        SourceNode[] matched = matched(node, name, parameters);
        List<SourceNode> written = new ArrayList<>(), ordered = new ArrayList<>();
        for (Node argument : arguments) {
            SourceNode value = (SourceNode) argument;
            if (value.kind.equals("NamedArgument")) value = value.node("value");
            if (!steady(value)) written.add(value);
        }
        node.children.remove("arguments");
        for (int i = 0; i < matched.length; i++) {
            SourceNode value = matched[i];
            if (value == null) value = made("FunctionCall", node).to(parameters.get(i).target());
            else if (!steady(value)) ordered.add(value);
            place(node, "arguments", value);
        }
        return ordered.equals(written) ? null : written;
    }

    /** Whether it does not matter when the value is found. */
    private static boolean steady(Node node) {
        return node.kind().endsWith("Literal") && !node.kind().equals("ArrayLiteral") || node.kind().endsWith("LambdaExpression")
                || node.kind().equals("VariableReference") && !node.target().kind().equals("MutableVariableDeclaration");
    }

    /** Lets a finished call or construction find its values in the order in which they are written. */
    private void inOrder(SourceNode node, List<SourceNode> written, Node result, Environment env) {
        if (written == null || result == null) return;
        if (node.kind.equals("SafeMethodCall")) throw error(node, "After ?. the arguments must be in the order of the parameters");
        SourceNode call = made(node.kind, node).to(node.target);
        call.properties.putAll(node.properties);
        call.children.putAll(node.children);
        call.type = result;
        for (List<Node> children : call.children.values()) for (Node child : children) parents.put(child, call);
        SourceNode block = made("Block", node);
        if (call.child("receiver") != null) written.add(0, call.node("receiver"));
        for (SourceNode value : written) {
            SourceNode variable = made("VariableDeclaration", value).with("name", "?" + value.line + ":" + value.column);
            Node type = typeOf(value, env);
            SourceNode reference = made("VariableReference", value).to(variable);
            reference.type = type;
            for (List<Node> children : call.children.values()) children.replaceAll(each -> each == value ? reference : each);
            parents.put(reference, call);
            if (type != null) place(variable, "typeAnnotation", SourceNode.copy(type));
            place(variable, "value", value);
            place(block, "statements", variable);
        }
        SourceNode last = made("YieldStatement", node);
        place(last, "value", call);
        place(block, "statements", last);
        node.kind = "TaskScopeExpression";
        node.target = null;
        node.properties.clear();
        node.with("operator", "block");
        node.children.clear();
        place(node, "body", block);
        place(node, "resultType", SourceNode.copy(result));
    }

    /** The functions of default values have names like `?Point.x`. */
    private static String subject(String name) {
        return name.startsWith("?") ? "Default value of '" + name.substring(name.lastIndexOf('.') + 1) + "'" : "Body of '" + name + "'";
    }

    private static void unnamed(Node node) {
        for (Node argument : node.children("arguments")) {
            if (argument.kind().equals("NamedArgument")) throw error(argument, "Named arguments work only when calling a function by name");
        }
    }

    private Node call(SourceNode node, Node expected, Environment env) {
        Node function = node.target();
        List<Node> parameters = function.children("params");
        int own = isExtension(function) ? 1 : 0;
        String name = function.property("name").substring(own == 0 ? 0 : function.property("name").indexOf('.') + 1);
        SourceNode[] matched = matched(node, name, parameters);
        boolean isGeneric = !function.children("typeParameters").isEmpty();
        if (!isGeneric && !node.children("typeArguments").isEmpty()) throw error(node, "'" + name + "' is not generic");
        Map<Node, Node> bindings = null;
        if (isGeneric) {
            // arguments that do not depend on the type arguments are completed first, so inference can read them
            boolean explicit = !node.children("typeArguments").isEmpty();
            boolean[] done = explicit ? null : ready(matched, env);
            bindings = inferred(node, node, function.children("typeParameters"), parameters, matched, done,
                    function.child("returnType"), expected, Map.of(), env, () -> TypeInference.arguments(node, env, parents));
            if (!explicit && !node.children("typeArguments").isEmpty()) node.kind = "GenericFunctionCall";
        }
        for (int i = 0; i < matched.length; i++) {
            if (matched[i] == null) continue;
            SourceNode value = matched[i];
            Node declared = parameters.get(i).child("typeAnnotation");
            Node type = isGeneric ? substitute(bindings, declared, env) : declared;
            Node actual = complete.contains(value) ? typeOf(value, env) : expression(value, type, env);
            require(value, type, actual, own > i ? "Value before '." + name + "'" : "Argument " + (i + 1 - own) + " of '" + name + "'");
        }
        Node result = function.child("returnType");
        return isGeneric ? substitute(bindings, result, env) : result;
    }

    /** The arguments that were completed for inference and must not be completed again. */
    private final Set<Node> complete = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Completes the arguments that tell their type by themselves, and tells which ones do. */
    private boolean[] ready(SourceNode[] values, Environment env) {
        boolean[] result = new boolean[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = values[i] == null || !waits(values[i]) && !openLambda(values[i]);
            if (values[i] != null && complete.contains(values[i])) result[i] = true;
            else if (values[i] != null && result[i]) complete(values[i], null, env);
        }
        return result;
    }

    private void complete(SourceNode value, Node expected, Environment env) {
        expression(value, expected, env);
        complete.add(value);
    }

    /**
     * The type arguments of a call or construction. When the ordinary rule cannot tell them, the arguments that wait
     * for a type get one from the others and from the expected result; the type arguments are then written into the
     * holder, so that nothing later has to infer them again.
     */
    private Map<Node, Node> inferred(SourceNode node, SourceNode holder, List<Node> parameters, List<Node> declared, SourceNode[] values,
            boolean[] done, Node pattern, Node expected, Map<Node, Node> receiver, Environment env, Supplier<Map<Node, Node>> rule) {
        boolean waiting = false;
        if (done != null) for (int i = 0; i < done.length; i++) waiting |= !done[i] && (waits(values[i]) || openLambda(values[i]));
        RuntimeError problem = null;
        if (!waiting) {
            try {
                return rule.get();
            } catch (RuntimeError failure) {
                problem = failure;
            }
            if (done == null) {
                if (generic && !decisive(problem)) return null;
                throw error(node, problem.getMessage());
            }
        }
        List<Node> formals = declared.stream().map(each -> each.child("typeAnnotation")).toList();
        Map<Node, Node> found;
        for (;;) {
            List<Node> known = new ArrayList<>();
            // a lambda whose type is not known in a generic function tells nothing
            for (int i = 0; i < values.length; i++) known.add(done[i] && values[i] != null && (!openLambda(values[i]) || values[i].type != null) ? values[i] : null);
            try {
                found = TypeInference.known(parameters, formals, known, pattern, expected, receiver, env, parents);
            } catch (RuntimeError failure) {
                if (generic && problem != null && !decisive(problem)) return null;
                throw error(node, (problem == null ? failure : problem).getMessage());
            }
            int next = -1;
            Node wanted = null;
            for (int i = 0; i < values.length && next < 0; i++) {
                if (done[i]) continue;
                wanted = openLambda(values[i]) ? lambdaType(formals.get(i), parameters, found, receiver, env)
                        : settled(formals.get(i), parameters, found) ? substitute(joined(receiver, found), formals.get(i), env) : null;
                if (wanted != null) next = i;
            }
            if (next < 0) break;
            complete(values[next], wanted, env);
            done[next] = true;
        }
        for (int i = 0; i < values.length; i++) {
            if (done[i] || openLambda(values[i])) continue;
            complete(values[i], null, env);
        }
        if (found.size() < parameters.size()) {
            // inside a generic function the input of a lambda may have a type parameter as its type
            if (waiting) {
                try {
                    return rule.get();
                } catch (RuntimeError failure) {
                    problem = failure;
                }
            }
            if (generic && !decisive(problem)) return null;
            throw error(node, problem != null ? problem.getMessage() : "Cannot infer type argument; provide explicit type arguments");
        }
        List<Node> arguments = parameters.stream().map(found::get).toList();
        Map<Node, Node> bound = strict(node, () -> TypeArguments.bind(parameters, arguments, env));
        for (Node argument : arguments) place(holder, "typeArguments", SourceNode.copy(argument));
        return bound;
    }

    private static Map<Node, Node> joined(Map<Node, Node> first, Map<Node, Node> second) {
        Map<Node, Node> result = new IdentityHashMap<>(first);
        result.putAll(second);
        return result;
    }

    /** Whether every one of these type parameters in the type is known. */
    private static boolean settled(Node type, List<Node> parameters, Map<Node, Node> found) {
        for (Node parameter : parameters) if (!found.containsKey(parameter) && mentions(type, parameter)) return false;
        return true;
    }

    static boolean mentions(Node type, Node parameter) {
        if (type == null) return false;
        if ("TypeParameterType".equals(type.kind())) return type.target() == parameter;
        for (String role : List.of("elementType", "baseType", "typeArguments", "parameterTypes", "returnType", "left", "right")) {
            for (Node child : type.children(role)) if (mentions(child, parameter)) return true;
        }
        return false;
    }

    /** What a lambda without parameter types is expected to be, once its inputs are known. The body may tell the result. */
    private Node lambdaType(Node formal, List<Node> parameters, Map<Node, Node> found, Map<Node, Node> receiver, Environment env) {
        Node type = strip(formal);
        Map<Node, Node> all = joined(receiver, found);
        if ("InterfaceType".equals(type.kind()) && type.target() != null && "FunctionalInterfaceDeclaration".equals(type.target().kind())) {
            // the lambda becomes a value of the fun interface once its type arguments are known
            return settled(type, parameters, found) ? substitute(all, type, env) : null;
        }
        if (!"FunctionType".equals(type.kind())) return null;
        List<Node> inputs = new ArrayList<>();
        for (Node input : type.children("parameterTypes")) {
            if (!settled(input, parameters, found)) return null;
            inputs.add(substitute(all, input, env));
        }
        Node result = type.child("returnType");
        return FunctionTypes.of(inputs, settled(result, parameters, found) ? substitute(all, result, env) : TypeInference.nullableAny());
    }

    /** Whether the value says nothing, or not enough, about its type before something else does. */
    private static boolean waits(Node node) {
        return switch (node.kind()) {
            case "NullLiteral" -> bareNull(node);
            case "TaskScopeExpression" -> leaves(node) && !tells(node.child("body"));
            case "LambdaExpression", "EnumValue" -> !node.child("type").target().children("typeParameters").isEmpty()
                    && node.child("type").children("typeArguments").isEmpty();
            case "FunctionLambdaExpression" -> openLambda(node) && node.child("implementation").child("expressionBody") == null
                    && node.child("implementation").child("returnType") == null;
            case "ConditionalExpression", "IfExpression" -> waits(node.child("trueValue")) && waits(node.child("falseValue"));
            case "FunctionCall" -> {
                Node function = node.target();
                int given = node.children("arguments").size();
                List<Node> formals = function.children("params");
                for (Node parameter : function.children("typeParameters")) {
                    boolean told = false;
                    for (int i = 0; i < Math.min(given, formals.size()); i++) told |= mentions(formals.get(i).child("typeAnnotation"), parameter);
                    if (!told) yield true;
                }
                yield false;
            }
            default -> false;
        };
    }

    private static boolean openLambda(Node node) {
        return "FunctionLambdaExpression".equals(node.kind()) && node.child("implementation").children("params").stream()
                .anyMatch(p -> p.child("typeAnnotation") == null);
    }

    private static String argumentCount(String name, int expected, int actual) {
        return "Wrong argument count for '" + name + "': expected " + expected + ", got " + actual;
    }

    private Node construction(SourceNode node, Node expected, Environment env) {
        Node type = node.child("type");
        Node declaration = type.target();
        if ("AbstractClassDeclaration".equals(declaration.kind())) throw error(node, "Cannot create an abstract class");
        List<Node> fields = declaration.kind().equals("RecordDeclaration") ? declaration.children("fields")
                : ObjectSupport.fields(declaration);
        List<SourceNode> written = arrange(node, declaration.property("name"), fields);
        List<Node> arguments = node.children("arguments");
        boolean infer = !declaration.children("typeParameters").isEmpty() && type.children("typeArguments").isEmpty();
        Node result = type;
        SourceNode[] values = arguments.toArray(SourceNode[]::new);
        if (infer) {
            boolean[] done = ready(values, env);
            Node wanted = strip(expected);
            Map<Node, Node> bindings = inferred(node, (SourceNode) type, declaration.children("typeParameters"), fields, values, done,
                    itself(declaration, type.kind()), wanted != null && wanted.target() == declaration ? wanted : null, Map.of(), env, () -> {
                        Node found = TypeInference.constructionType(node, type, fields, env, parents);
                        return bindings(found);
                    });
            result = bindings == null ? null : type.children("typeArguments").isEmpty()
                    ? TypeArguments.instantiate(type.kind(), declaration, declaration.children("typeParameters").stream().map(bindings::get).toList()) : type;
        }
        for (int i = 0; i < arguments.size(); i++) {
            SourceNode value = (SourceNode) arguments.get(i);
            Node declared = fields.get(i).child("typeAnnotation");
            Node wanted = result == null ? null : memberType(result, declared);
            Node actual = complete.contains(value) ? typeOf(value, env) : expression(value, wanted, env);
            require(value, wanted, actual, "Field '" + fields.get(i).property("name") + "'");
        }
        inOrder(node, written, result, env);
        return result;
    }

    /** The type of a generic declaration with its own type parameters as the type arguments. */
    private static Node itself(Node declaration, String kind) {
        List<Node> arguments = new ArrayList<>();
        for (Node parameter : declaration.children("typeParameters")) arguments.add(new SourceNode("TypeParameterType").to(parameter));
        return TypeArguments.instantiate(kind, declaration, arguments);
    }

    /** Takes the type arguments left out from the expected type, if that is of the same declaration. */
    private void adopt(SourceNode type, Node expected, SourceNode node, String example) {
        if (type.target.children("typeParameters").isEmpty() || !type.children("typeArguments").isEmpty()) return;
        Node wanted = strip(expected);
        if (wanted == null || wanted.target() != type.target) throw error(node, "Write the type arguments: " + example);
        for (Node argument : wanted.children("typeArguments")) place(type, "typeArguments", SourceNode.copy(argument));
    }

    private Node enumValue(SourceNode node, Node expected, Environment env) {
        SourceNode type = node.node("type");
        Node declaration = type.target();
        Node entry = entry(declaration, node);
        node.target = entry;
        adopt(type, expected, node, declaration.property("name") + "<...>." + node.property("name"));
        List<Node> fields = entry.children("fields");
        List<SourceNode> written = arrange(node, node.property("name"), fields);
        List<Node> arguments = node.children("arguments");
        for (int i = 0; i < arguments.size(); i++) {
            SourceNode value = (SourceNode) arguments.get(i);
            Node declared = memberType(type, fields.get(i).child("typeAnnotation"));
            require(value, declared, expression(value, declared, env), "Value " + (i + 1) + " of " + node.property("name"));
        }
        inOrder(node, written, type, env);
        return type;
    }

    private static Node entry(Node declaration, Node use) {
        for (Node entry : declaration.children("entries")) {
            if (entry.property("name").equals(use.property("name"))) return entry;
        }
        throw error(use, declaration.property("name") + " has no case " + use.property("name"));
    }

    private Node match(SourceNode node, Node expected, Environment env) {
        SourceNode subject = node.node("subject");
        Node type = expression(subject, null, env);
        if (type == null) throw error(node, "Cannot tell what is matched; add a type annotation");
        if ("ResultType".equals(type.kind())) return resultMatch(node, type, expected, env);
        if (!"EnumType".equals(type.kind())) throw error(node, "match needs an enum or a Result, not " + name(type));
        Node given = node.child("type") != null ? node.child("type") : expected, result = given;
        enumCases(node, type);
        // cases such as `return` and `null` say too little about the type, so they wait for one that does
        List<SourceNode> waiting = new ArrayList<>();
        for (Node item : node.children("cases")) {
            SourceNode matchCase = (SourceNode) item;
            SourceNode value = matchCase.node("value");
            if (given == null && waits(value)) {
                waiting.add(value);
                continue;
            }
            result = choice(value, given, result, "Case " + matchCase.property("name"), env);
        }
        SourceNode otherwise = node.node("elseValue");
        if (otherwise != null && given == null && waits(otherwise)) waiting.add(otherwise);
        else if (otherwise != null) result = choice(otherwise, given, result, "else of match", env);
        if (result == null) throw error(node, "Write the result type: match value as T { ... }");
        result = answered(waiting, result, env);
        if (node.child("type") == null) {
            SourceNode copy = SourceNode.copy(result);
            node.add("type", copy);
            parents.put(copy, node);
        }
        return result;
    }

    /** Finds the entries that the cases name, and gives their bindings types. */
    /** Completes a case, whose type is given or is told by the cases together. */
    private Node choice(SourceNode value, Node given, Node result, String subject, Environment env) {
        if (given == null) return branch(value, result, subject, env);
        require(value, given, expression(value, given, env), subject);
        return given;
    }

    /** Completes the cases that waited for the type of the others; `null` makes it nullable. */
    private Node answered(List<SourceNode> waiting, Node type, Environment env) {
        Node result = waiting.stream().anyMatch(SourceBinder::absent) ? nullable(type) : type;
        for (SourceNode value : waiting) result = branch(value, result, "Case", env);
        return result;
    }

    private void enumCases(SourceNode node, Node type) {
        Node declaration = type.target();
        Set<Node> covered = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Node item : node.children("cases")) {
            SourceNode matchCase = (SourceNode) item;
            Node entry = entry(declaration, matchCase);
            matchCase.target = entry;
            pattern(matchCase, type);
            // after a case that takes every value, the same case is not reached again
            if (covered.contains(entry)) throw error(matchCase, "Duplicate case: " + matchCase.property("name"));
            if (irrefutable(matchCase)) covered.add(entry);
        }
        if (node.child("elseValue") != null || node.child("elseBody") != null) return;
        List<List<Node>> rows = new ArrayList<>();
        for (Node item : node.children("cases")) rows.add(List.of(item));
        String missing = missing(rows, java.util.Collections.singletonList(type));
        if (missing != null) throw error(node, "match is not exhaustive: missing " + missing);
    }

    /** Types a pattern and binds the values it takes out; a nested case needs an enum value. */
    private Node pattern(SourceNode each, Node type) {
        if (!"EnumType".equals(type.kind())) throw error(each, "A pattern needs an enum value, not " + name(type));
        Node entry = entry(type.target(), each);
        each.target = entry;
        List<Node> bindings = each.children("bindings"), fields = entry.children("fields");
        if (!bindings.isEmpty() && bindings.size() != fields.size()) {
            throw error(each, argumentCount(each.property("name"), fields.size(), bindings.size()));
        }
        for (int i = 0; i < bindings.size(); i++) {
            SourceNode binding = (SourceNode) bindings.get(i);
            Node field = memberType(type, fields.get(i).child("typeAnnotation"));
            if ("EnumCase".equals(binding.kind)) {
                if (field == null) throw error(binding, "Cannot tell the type of this value; add a type annotation");
                pattern(binding, field);
                continue;
            }
            Node written = binding.child("typeAnnotation");
            if (written == null && field != null) {
                SourceNode copy = SourceNode.copy(field);
                binding.add("typeAnnotation", copy);
                parents.put(copy, binding);
            } else if (field != null && !ObjectSupport.sameType(written, field)) {
                throw error(binding, "'" + binding.property("name") + "' is " + name(field) + ", not " + name(written));
            }
        }
        return entry;
    }

    /** A case of names and `_` only, which takes every value of its entry. */
    private static boolean irrefutable(Node matchCase) {
        return matchCase.children("bindings").stream().allMatch(binding -> "Parameter".equals(binding.kind()));
    }

    /**
     * The name of an entry that the rows of patterns leave out for the columns of types, or null when they cover
     * everything. The first column is split by the entries of its enum; a name or `_` takes every value.
     */
    private String missing(List<List<Node>> rows, List<Node> types) {
        if (types.isEmpty()) return rows.isEmpty() ? "" : null;
        List<Node> rest = types.subList(1, types.size());
        if (rows.stream().allMatch(row -> "Parameter".equals(row.get(0).kind()))) {
            return missing(rows.stream().map(row -> row.subList(1, row.size())).toList(), rest);
        }
        Node type = types.get(0);
        if (type == null || !"EnumType".equals(type.kind())) return "";
        for (Node entry : type.target().children("entries")) {
            List<Node> fields = entry.children("fields");
            List<List<Node>> subrows = new ArrayList<>();
            for (List<Node> row : rows) {
                Node head = row.get(0);
                List<Node> tail = row.subList(1, row.size());
                if ("Parameter".equals(head.kind()) || head.target() == entry && head.children("bindings").isEmpty()) {
                    List<Node> made = new ArrayList<>();
                    for (Node field : fields) made.add(new SourceNode("Parameter").with("name", "?"));
                    made.addAll(tail);
                    subrows.add(made);
                } else if (head.target() == entry) {
                    List<Node> made = new ArrayList<>(head.children("bindings"));
                    made.addAll(tail);
                    subrows.add(made);
                }
            }
            if (subrows.isEmpty()) return entry.property("name");
            List<Node> columns = new ArrayList<>();
            for (Node field : fields) columns.add(memberType(type, field.child("typeAnnotation")));
            columns.addAll(rest);
            String found = missing(subrows, columns);
            if (found != null) return found.isEmpty() ? entry.property("name") : found;
        }
        return null;
    }

    private void matchStatement(SourceNode node, Environment env) {
        Node type = expression(node.node("subject"), null, env);
        if (type == null) throw error(node, "Cannot tell what is matched; add a type annotation");
        if ("EnumType".equals(type.kind())) enumCases(node, type);
        else if ("ResultType".equals(type.kind())) {
            node.with("result", "true");
            Set<String> covered = new java.util.HashSet<>();
            for (Node item : node.children("cases")) {
                SourceNode matchCase = (SourceNode) item;
                String name = item.property("name");
                if (!(name.equals("Success") || name.equals("Failure")) || !covered.add(name)) {
                    throw error(item, "A Result match has one Success and one Failure case");
                }
                if (matchCase.children("bindings").size() > 1) throw error(matchCase, name + " binds one value");
                if (!matchCase.children("bindings").isEmpty()) resultBinding(matchCase, type);
            }
            if (covered.size() != 2 && node.child("elseBody") == null) throw error(node, "A Result match needs Success and Failure");
        } else throw error(node, "match needs an enum or a Result, not " + name(type));
        for (Node item : node.children("cases")) block(((SourceNode) item).node("body"), env);
        if (node.child("elseBody") != null) block(node.node("elseBody"), env);
    }

    private SourceNode resultBinding(SourceNode matchCase, Node type) {
        String name = matchCase.property("name");
        SourceNode parameter = matchCase.node("bindings");
        if ("EnumCase".equals(parameter.kind)) throw error(parameter, "A Result case binds a name; match the value inside");
        Node side = type.children("typeArguments").size() == 2
                ? type.children("typeArguments").get(name.equals("Success") ? 0 : 1) : null;
        if (parameter.child("typeAnnotation") == null) {
            if (side == null || "NothingType".equals(side.kind())) throw error(parameter, "Write the type of " + parameter.property("name"));
            SourceNode copy = SourceNode.copy(side);
            parameter.add("typeAnnotation", copy);
            parents.put(copy, parameter);
        } else {
            require(parameter, parameter.child("typeAnnotation"), side, "Value of " + name);
        }
        return parameter;
    }

    private Node resultMatch(SourceNode node, Node type, Node expected, Environment env) {
        Node given = node.child("type") != null ? node.child("type") : expected, result = given;
        Map<String, SourceNode> cases = new LinkedHashMap<>();
        for (Node item : node.children("cases")) {
            String name = item.property("name");
            if (!(name.equals("Success") || name.equals("Failure")) || cases.put(name, (SourceNode) item) != null) {
                throw error(item, "A Result match has one Success and one Failure case");
            }
        }
        if (cases.size() != 2 || node.child("elseValue") != null) throw error(node, "A Result match needs Success and Failure");
        List<SourceNode> handlers = new ArrayList<>(), waiting = new ArrayList<>();
        for (String name : List.of("Success", "Failure")) {
            SourceNode matchCase = cases.get(name);
            if (matchCase.children("bindings").size() > 1) throw error(matchCase, name + " binds one value");
            if (matchCase.child("bindings") == null) {
                // the case does not use the value
                SourceNode unused = made("Parameter", matchCase).with("name", "?");
                matchCase.add("bindings", unused);
                parents.put(unused, matchCase);
            }
            SourceNode parameter = resultBinding(matchCase, type);
            SourceNode value = matchCase.node("value");
            SourceNode handler = new SourceNode("FunctionDeclaration").with("name", name);
            handler.line = matchCase.line;
            handler.column = matchCase.column;
            parents.put(handler, node);
            handler.add("params", parameter);
            parents.put(parameter, handler);
            handler.add("expressionBody", value);
            parents.put(value, handler);
            handlers.add(handler);
            if (given == null && waits(value)) {
                waiting.add(value);
                continue;
            }
            result = choice(value, given, result, "Case " + name, env);
        }
        if (result == null) throw error(node, "Write the result type: match value as T { ... }");
        result = answered(waiting, result, env);
        SourceNode subject = node.node("subject");
        node.kind = "ResultMatchExpression";
        node.children.clear();
        node.add("value", subject);
        node.add("successHandler", handlers.get(0));
        node.add("failureHandler", handlers.get(1));
        SourceNode resultType = SourceNode.copy(result);
        node.add("resultType", resultType);
        parents.put(resultType, node);
        for (SourceNode handler : handlers) {
            SourceNode copy = SourceNode.copy(result);
            handler.add("returnType", copy);
            parents.put(copy, handler);
        }
        return result;
    }

    private Node interfaceLambda(SourceNode node, Node expected, Environment env) {
        SourceNode type = node.node("type");
        Node declaration = type.target();
        adopt(type, expected, node, declaration.property("name") + "<...> { ... }");
        Node contract = strict(node, () -> ObjectSupport.sam(declaration));
        SourceNode implementation = node.node("implementation");
        Environment local = new Environment(env);
        Map<Node, Node> contextual = new IdentityHashMap<>();
        List<Node> formals = contract.children("params");
        // `{ … }` that does not use it may also implement a method without parameters
        if (formals.isEmpty() && "it".equals(implementation.property("operator"))) implementation.children.remove("params");
        List<Node> parameters = implementation.children("params");
        if (parameters.size() != formals.size()) {
            throw error(node, argumentCount(declaration.property("name"), formals.size(), parameters.size()));
        }
        for (int i = 0; i < parameters.size(); i++) {
            Node wanted = memberType(type, formals.get(i).child("typeAnnotation"));
            Node written = parameters.get(i).child("typeAnnotation");
            if (written != null) {
                // the parameter has to take what the interface gives it
                if (wanted != null && !assignable(written, wanted)) {
                    throw error(parameters.get(i), "Lambda parameter must be " + name(wanted) + ", not " + name(written));
                }
            } else if (wanted != null) contextual.put(parameters.get(i), wanted);
            ((SourceNode) parameters.get(i)).type = written != null ? written : wanted;
        }
        local.bindContextualTypes(contextual);
        Node result = memberType(type, contract.child("returnType")), declared = implementation.child("returnType");
        if (declared != null) require(implementation, result, declared, "Result of the lambda");
        lambdaBody(implementation, result, local);
        return type;
    }

    private void lambdaBody(SourceNode implementation, Node result, Environment env) {
        Node outerReturn = returnType, outerYield = yieldType;
        List<SourceNode> outerAnswers = answers, outerYielded = yielded;
        Node declared = implementation.child("returnType");
        returnType = declared != null ? declared : result;
        yieldType = null;
        yielded = null;
        answers = new ArrayList<>();
        SourceNode body = implementation.node("expressionBody");
        if (body != null) {
            require(body, returnType, expression(body, returnType, env), "Lambda body");
        } else {
            SourceNode block = implementation.node("body");
            block(block, env);
            if (!returns(block)) {
                if (returnType == null && answers.isEmpty()) returnType = place(implementation, "returnType", new SourceNode("UnitType"));
                if (returnType == null || !"UnitType".equals(returnType.kind())) {
                    throw error(implementation, "Lambda may finish without return");
                }
                SourceNode end = new SourceNode("ReturnStatement").add("value", new SourceNode("UnitLiteral"));
                block.add("statements", end);
                parents.put(end, block);
                parents.put(end.node("value"), end);
            }
            if (returnType == null) {
                Node found = agreed(answers, "Return values", "write the result type of the lambda");
                if (found != null) place(implementation, "returnType", SourceNode.copy(found));
            }
        }
        returnType = outerReturn;
        yieldType = outerYield;
        answers = outerAnswers;
        yielded = outerYielded;
    }

    /** The values yielded so far from a block whose type nothing tells. */
    private List<SourceNode> yielded;

    /** The values returned so far from a block lambda whose result type nothing tells. */
    private List<SourceNode> answers;

    private void answer(SourceNode value, Environment env) {
        if (!bareNull(value)) expression(value, null, env);
        answers.add(value);
    }

    /** The type that takes every value, or null when some type is not known. */
    private Node agreed(List<SourceNode> values, String subject, String advice) {
        Node result = null;
        boolean absent = false;
        for (SourceNode value : values) {
            if (bareNull(value)) {
                absent = true;
                continue;
            }
            if (value.type == null) return null;
            Node both = common(result, value.type);
            if (both == null) {
                throw error(value, subject + " have different types: " + name(result) + " and " + name(value.type) + "; " + advice);
            }
            result = both;
        }
        if (absent) result = nullable(result);
        for (SourceNode value : values) if (bareNull(value)) expression(value, result, root);
        return result;
    }

    private Node functionLambda(SourceNode node, Node expected, Environment env) {
        SourceNode implementation = node.node("implementation");
        // where a fun interface is expected, the lambda is a value of that interface (`xs.keep { it > 1 }`)
        Node hinted = strip(expected);
        if (node.child("type") == null && hinted != null && "InterfaceType".equals(hinted.kind()) && hinted.target() != null
                && "FunctionalInterfaceDeclaration".equals(hinted.target().kind())) {
            node.kind = "LambdaExpression";
            place(node, "type", SourceNode.copy(hinted));
            return interfaceLambda(node, hinted, env);
        }
        Environment context = new Environment(env);
        if (expected != null && "FunctionType".equals(strip(expected).kind())) {
            context.bindContextualTypes(Map.of(node, expected));
        }
        Node wanted = strict(node, () -> FunctionTypes.expected(node, context, parents, 0));
        if (wanted != null && wanted.children("parameterTypes").isEmpty() && "it".equals(implementation.property("operator"))) {
            implementation.children.remove("params");
        }
        List<Node> parameters = implementation.children("params");
        if (wanted != null && wanted.children("parameterTypes").size() != parameters.size()) {
            throw error(node, "Wrong parameter count for this function type");
        }
        Map<Node, Node> contextual = new IdentityHashMap<>();
        contextual.put(node, wanted == null ? TypeInference.named("AnyType") : wanted);
        for (int i = 0; i < parameters.size(); i++) {
            Node written = parameters.get(i).child("typeAnnotation");
            ((SourceNode) parameters.get(i)).type = written != null || wanted == null ? written
                    : wanted.children("parameterTypes").get(i);
            if (written == null) {
                if (wanted == null) throw error(parameters.get(i), "Write the type of " + parameters.get(i).property("name"));
                contextual.put(parameters.get(i), wanted.children("parameterTypes").get(i));
            }
        }
        Environment local = new Environment(env);
        local.bindContextualTypes(contextual);
        Node result = wanted == null ? null : wanted.child("returnType");
        // map and the Result operations leave the result to the body
        if (result != null && "NullableType".equals(result.kind()) && "AnyType".equals(result.child("baseType").kind())) result = null;
        lambdaBody(implementation, result, local);
        return strict(node, () -> FunctionTypes.signature(node, context, parents, 0));
    }

    private Node valueCall(SourceNode node, Environment env) {
        boolean safe = node.kind.startsWith("Safe");
        SourceNode function = node.node("function");
        Node type = widen(expression(function, null, env));
        if (type != null && "NullableType".equals(type.kind())) {
            if (!safe) throw error(node, "The function may be null; call it with ?()");
            type = type.child("baseType");
        }
        if (type != null && !"FunctionType".equals(type.kind())) throw error(node, name(type) + " cannot be called");
        List<Node> arguments = node.children("arguments");
        if (type != null && type.children("parameterTypes").size() != arguments.size()) {
            throw error(node, argumentCount("this function", type.children("parameterTypes").size(), arguments.size()));
        }
        for (int i = 0; i < arguments.size(); i++) {
            Node declared = type == null ? null : type.children("parameterTypes").get(i);
            require(arguments.get(i), declared, expression((SourceNode) arguments.get(i), declared, env),
                    "Argument " + (i + 1));
        }
        if (type == null) return null;
        Node result = type.child("returnType");
        return safe ? nullable(result) : result;
    }

    private Node methodReference(SourceNode node, Node expected, Environment env) {
        Node receiver;
        if (node.kind.equals("UnboundMethodReference")) {
            receiver = node.child("type");
        } else {
            receiver = expression(node.node("receiver"), null, env);
            if (receiver != null && "NullableType".equals(receiver.kind())) {
                if (!node.kind.startsWith("Safe")) throw error(node, "The receiver may be null; use ::value?.method");
                receiver = receiver.child("baseType");
            }
        }
        if (receiver == null || receiver.target() == null) throw error(node, "Cannot tell which method this refers to");
        Node method = method(receiver.target(), node.property("name"));
        if (method == null) {
            throw error(node, receiver.target().property("name") + " has no method '" + node.property("name") + "'");
        }
        node.target = method;
        resultOf(method, node);
        Environment context = new Environment(env);
        if (expected != null) context.bindContextualTypes(Map.of(node, expected));
        return strict(node, () -> TypeInference.typeOf(node, context, parents, 0));
    }

    private Node recordUpdate(SourceNode node, Environment env) {
        Node type = expression(node.node("receiver"), null, env);
        if (type == null || !"RecordType".equals(type.kind())) throw error(node, "with needs a record value");
        Set<String> given = new java.util.HashSet<>();
        for (Node item : node.children("updates")) {
            SourceNode update = (SourceNode) item;
            if (!given.add(update.property("name"))) throw error(update, "Field given twice: " + update.property("name"));
            Node field = field(type.target(), update.property("name"));
            if (field == null) throw error(update, "No field '" + update.property("name") + "'");
            update.target = field;
            Node declared = memberType(type, field.child("typeAnnotation"));
            SourceNode value = update.node("value");
            require(value, declared, expression(value, declared, env), "Field '" + update.property("name") + "'");
        }
        return type;
    }

    // ---- members ----

    /** One of the values that `val (a, b) = …` takes out of a record or an array; its name is like `0 of 2`. */
    private Node part(SourceNode node, Node type) {
        String[] place = node.property("name").split(" of ");
        int at = Integer.parseInt(place[0]), count = Integer.parseInt(place[1]);
        // a mistake is the same for each of the names
        Node whole = node.node("receiver").target;
        if (type == null) throw error(whole, "Cannot tell the type of the value to take apart");
        if (type.kind().equals("ArrayType")) {
            SourceNode index = made("IntLiteral", node).with("value", place[0]), array = node.node("receiver");
            node.kind = "ArrayAccess";
            node.children.clear();
            place(node, "array", array);
            place(node, "index", index);
            return type.child("elementType");
        }
        if (!type.kind().equals("RecordType")) throw error(whole, "Only a record or an array can be taken apart, not " + name(type));
        List<Node> fields = type.target().children("fields");
        if (fields.size() != count) throw error(whole, name(type) + " has " + fields.size() + (fields.size() == 1 ? " field" : " fields") + ", not " + count);
        node.kind = "RecordFieldAccess";
        node.target = fields.get(at);
        return memberType(type, fields.get(at).child("typeAnnotation"));
    }

    private Node member(SourceNode node, Node expected, Environment env) {
        SourceNode receiver = node.node("receiver");
        Node type = expression(receiver, null, env);
        String name = node.property("name");
        boolean safe = node.property("safe") != null, called = node.property("call") != null;
        if (name.contains(" of ")) return part(node, type);
        // an empty literal says it is an array, though not of what
        if (type == null && receiver.kind.equals("ArrayLiteral")) type = new SourceNode("ArrayType");
        if (type == null) throw error(node, "Cannot tell the type of the value before '." + name + "'; add a type annotation");
        if ("NullableType".equals(type.kind()) && !safe) {
            throw error(node, "The value before '." + name + "' may be null; use ?. or check for null first");
        }
        if (safe && "ResultType".equals(type.kind())) {
            // `f()?.name`: a failure leaves the function, as in `(f()?).name`
            SourceNode tried = made("TryExpression", node);
            place(tried, "operand", receiver);
            type = propagated(tried, type, env);
            tried.type = type;
            if (type == null) throw error(node, "Cannot tell the type of the value before '." + name + "'; add a type annotation");
            parents.put(tried, node);
            node.set("receiver", tried);
            receiver = tried;
            safe = "NullableType".equals(type.kind());
            if (!safe) node.properties.remove("safe");
        }
        Node base = strip(type);
        for (Node candidate : owners(base)) {
            Node field = field(candidate.target(), name);
            if (field != null) {
                open(node, field);
                unnamed(node);
                if (called) return fieldCall(node, receiver, candidate, field, safe, env);
                node.kind = safe ? "SafeFieldAccess" : "RecordFieldAccess";
                node.target = field;
                Node declared = typeOf(node, env);
                return declared;
            }
            Node method = method(candidate.target(), name);
            if (method != null) {
                open(node, method);
                if (!called) throw error(node, "Call '" + name + "' with (), or refer to it with ::");
                return methodCall(node, candidate, method, safe, expected, env);
            }
        }
        if (safe) return ifPresent(node, receiver, type, env);
        return outside(node, receiver, base, expected, env);
    }

    /** A private member is only there inside the type that declares it. */
    private void open(Node node, Node member) {
        if (member.property("hidden") == null) return;
        Node owner = parents.get(member);
        for (Node at = node; at != null; at = parents.get(at)) if (at == owner) return;
        throw error(node, "'" + member.property("name") + "' is private in " + owner.property("name"));
    }

    /** A member that is not declared in the type itself: an extension or a built-in one. */
    private Node outside(SourceNode node, SourceNode receiver, Node base, Node expected, Environment env) {
        Node bounded = widen(base);
        String name = node.property("name");
        Node extension = extension(node, base, bounded, name);
        if (extension != null) {
            if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
            if (base.kind().equals("IntRangeType")) receiver = rangeAsArray(node, receiver);
            return extensionCall(node, receiver, extension, expected, env);
        }
        if (name.equals("copy") && base.kind().equals("RecordType") && node.property("call") != null) return copied(node, receiver, env);
        unnamed(node);
        // everything has a text
        if (bounded == null && name.equals("toString")) bounded = base;
        if (bounded == null) throw error(node, name(base) + " has no member '" + name + "'");
        return builtIn(node, receiver, bounded, env);
    }

    /** `point.copy(x = 5)` is `point with { x = 5 }`. */
    private Node copied(SourceNode node, SourceNode receiver, Environment env) {
        List<Node> arguments = node.children("arguments");
        node.kind = "RecordUpdateExpression";
        node.properties.clear();
        node.children.clear();
        node.add("receiver", receiver);
        for (Node argument : arguments) {
            if (!argument.kind().equals("NamedArgument")) throw error(argument, "copy takes the fields to change, such as x = 1");
            SourceNode change = made("RecordFieldUpdate", (SourceNode) argument).with("name", argument.property("name"));
            place(change, "value", (SourceNode) argument.child("value"));
            place(node, "updates", change);
        }
        return recordUpdate(node, env);
    }

    /** The function `fn Array<T>.first<T>()` for `values.first()`, from the file itself or one that it imports. */
    private Node extension(Node node, Node base, Node bounded, String name) {
        Node file = node;
        while (parents.get(file) != null) file = parents.get(file);
        List<String> heads = new ArrayList<>();
        for (Node owner : owners(base)) {
            List<Node> line = ObjectSupport.lineage(owner.target());
            for (int i = line.size() - 1; i >= 0; i--) heads.add(line.get(i).property("name"));
            for (Node each : ObjectSupport.interfaces(owner.target())) heads.add(each.property("name"));
        }
        if (base.kind().equals("IntRangeType")) heads.add("Array");
        else if (bounded != null && bounded.target() == null) heads.add(bounded.kind().replace("Type", ""));
        else if (bounded != null && bounded.kind().equals("EnumType")) heads.add(bounded.target().property("name"));
        heads.add("*");
        for (String head : heads) {
            Node found = extensions(file).get(head + "." + name);
            if (found != null) return found;
        }
        return null;
    }

    private final Map<Node, Map<String, Node>> extensions = new IdentityHashMap<>();

    private Map<String, Node> extensions(Node file) {
        Map<String, Node> result = extensions.get(file);
        if (result != null) return result;
        result = new java.util.HashMap<>();
        for (Node statement : file.children("statements")) {
            if (statement.kind().equals("ImportDeclaration")) {
                for (Node each : statement.target().children("statements")) if (isExtension(each) && each.property("hidden") == null) result.putIfAbsent(each.property("name"), each);
            } else if (isExtension(statement)) result.put(statement.property("name"), statement);
        }
        extensions.put(file, result);
        return result;
    }

    /** Whether its first parameter is `this`. */
    private static boolean isExtension(Node function) {
        List<Node> parameters = function.children("params");
        return function.kind().endsWith("FunctionDeclaration") && !parameters.isEmpty() && parameters.get(0).property("name").equals("this");
    }

    private Node extensionCall(SourceNode node, SourceNode receiver, Node function, Node expected, Environment env) {
        resultOf(function, node);
        List<Node> arguments = node.children("arguments");
        node.kind = "FunctionCall";
        node.target = function;
        node.properties.clear();
        node.children.remove("receiver");
        node.children.remove("arguments");
        place(node, "arguments", receiver);
        for (Node argument : arguments) node.add("arguments", argument);
        complete.add(receiver);
        return call(node, expected, env);
    }

    /** `a ?: b` where `b` may be null as well becomes `a != null ? a : b`, reading `a` once. */
    private Node firstPresent(SourceNode node, Node type) {
        SourceNode left = node.node("left"), right = node.node("right");
        SourceNode variable = made("VariableDeclaration", left).with("name", "?");
        place(variable, "value", left);
        place(variable, "typeAnnotation", SourceNode.copy(type));
        SourceNode checked = made("VariableReference", left).to(variable), present = made("VariableReference", left).to(variable);
        checked.type = type;
        present.type = strip(type);
        SourceNode check = made("NullCheckExpression", node).with("operator", "!="), choice = made("ConditionalExpression", node);
        check.type = scalar("BoolType");
        place(check, "operand", checked);
        node.kind = "LetExpression";
        node.children.clear();
        place(node, "variable", variable);
        place(node, "expression", choice);
        place(choice, "condition", check);
        place(choice, "trueValue", present);
        place(choice, "falseValue", right);
        choice.type = type;
        return type;
    }

    /** `value?.length` on a built-in type becomes `value != null ? value.length : null`, reading the value once. */
    private Node ifPresent(SourceNode node, SourceNode receiver, Node type, Environment env) {
        SourceNode choice = node, variable = null;
        Node source = receiver.target;
        if (!"VariableReference".equals(receiver.kind) || "MutableVariableDeclaration".equals(source.kind())) {
            // no program can use this name
            variable = made("VariableDeclaration", receiver).with("name", "?");
            place(variable, "value", receiver);
            SourceNode annotation = SourceNode.copy(type);
            place(variable, "typeAnnotation", annotation);
            source = variable;
            choice = made("ConditionalExpression", node);
        }
        SourceNode checked = made("VariableReference", receiver).to(source), present = made("VariableReference", receiver).to(source);
        checked.type = type;
        present.type = strip(type);
        SourceNode check = made("NullCheckExpression", node).with("operator", "!=");
        check.type = scalar("BoolType");
        place(check, "operand", checked);
        SourceNode member = made("Member", node);
        member.properties.putAll(node.properties);
        member.properties.remove("safe");
        node.properties.clear();
        place(member, "receiver", present);
        for (String role : List.of("typeArguments", "arguments")) for (Node child : node.children(role)) place(member, role, (SourceNode) child);
        node.children.clear();
        choice.kind = "ConditionalExpression";
        place(choice, "condition", check);
        place(choice, "trueValue", member);
        if (variable != null) {
            node.kind = "LetExpression";
            place(node, "variable", variable);
            place(node, "expression", choice);
        }
        member.type = outside(member, present, strip(type), null, env);
        if (member.type == null) throw error(node, "Cannot tell the type of this value; check for null first");
        SourceNode absent = made("NullLiteral", node);
        place(absent, "type", SourceNode.copy(nullable(member.type)));
        absent.type = absent.child("type");
        place(choice, "falseValue", absent);
        choice.type = absent.type;
        return absent.type;
    }

    /** The nominal types whose members a value of this type has. */
    private static List<Node> owners(Node type) {
        if (NOMINAL.contains(type.kind())) return List.of(type);
        return TypeRelations.bounds(type).stream().filter(bound -> NOMINAL.contains(bound.kind())).toList();
    }

    private static Node field(Node declaration, String name) {
        if (ObjectSupport.isInterface(declaration)) return null;
        for (Node field : ObjectSupport.fields(declaration)) if (field.property("name").equals(name)) return field;
        return null;
    }

    private static Node method(Node declaration, String name) {
        if (ObjectSupport.isInterface(declaration)) {
            for (Node method : declaration.children("methods")) if (method.property("name").equals(name)) return method;
            return null;
        }
        for (Node method : ObjectSupport.methods(declaration).values()) if (method.property("name").equals(name)) return method;
        return null;
    }

    /** A field holding a function, called directly. */
    private Node fieldCall(SourceNode node, SourceNode receiver, Node owner, Node field, boolean safe, Environment env) {
        SourceNode access = new SourceNode(safe ? "SafeFieldAccess" : "RecordFieldAccess").to(field);
        access.line = node.line;
        access.column = node.column;
        access.add("receiver", receiver);
        parents.put(receiver, access);
        parents.put(access, node);
        List<Node> arguments = node.children("arguments");
        node.kind = safe ? "SafeFunctionValueCall" : "FunctionValueCall";
        node.children.clear();
        node.add("function", access);
        arguments.forEach(argument -> node.add("arguments", argument));
        // the receiver is already complete, so only the arguments remain
        Node type = typeOf(access, env);
        if (type != null && "NullableType".equals(type.kind())) type = type.child("baseType");
        if (type == null || !"FunctionType".equals(type.kind())) throw error(node, "'" + field.property("name") + "' cannot be called");
        for (int i = 0; i < arguments.size(); i++) {
            Node declared = type.children("parameterTypes").size() > i ? type.children("parameterTypes").get(i) : null;
            require(arguments.get(i), declared, expression((SourceNode) arguments.get(i), declared, env), "Argument " + (i + 1));
        }
        return safe ? nullable(type.child("returnType")) : type.child("returnType");
    }

    private Node methodCall(SourceNode node, Node owner, Node method, boolean safe, Node expected, Environment env) {
        node.kind = safe ? "SafeMethodCall" : "MethodCall";
        node.target = method;
        resultOf(method, node);
        List<Node> parameters = method.children("params");
        String name = method.property("name");
        List<SourceNode> written = arrange(node, name, parameters);
        List<Node> arguments = node.children("arguments");
        Map<Node, Node> bindings;
        try {
            bindings = TypeInference.bindings(owner.target(), owner.children("typeArguments"));
        } catch (RuntimeException open) {
            bindings = null;
        }
        boolean isGeneric = !method.children("typeParameters").isEmpty();
        if (isGeneric) {
            SourceNode[] values = arguments.toArray(SourceNode[]::new);
            boolean[] done = node.children("typeArguments").isEmpty() ? ready(values, env) : null;
            Map<Node, Node> known = bindings == null ? Map.of() : bindings;
            Map<Node, Node> inferred = inferred(node, node, method.children("typeParameters"), parameters, values, done,
                    method.child("returnType"), expected, known, env, () -> TypeInference.methodArguments(node, known, env, parents));
            if (inferred != null) {
                Map<Node, Node> all = new IdentityHashMap<>(known);
                all.putAll(inferred);
                bindings = all;
            } else bindings = null;
        } else if (!node.children("typeArguments").isEmpty()) {
            throw error(node, "'" + name + "' is not generic");
        }
        for (int i = 0; i < arguments.size(); i++) {
            SourceNode value = (SourceNode) arguments.get(i);
            Node declared = substitute(bindings, parameters.get(i).child("typeAnnotation"), env);
            require(value, declared, complete.contains(value) ? typeOf(value, env) : expression(value, declared, env),
                    "Argument " + (i + 1) + " of '" + name + "'");
        }
        Node result = substitute(bindings, method.child("returnType"), env);
        if (safe && result != null) result = nullable(result);
        inOrder(node, written, result, env);
        return result;
    }

    private static final Set<String> EXTRAS = Set.of("cumsum", "product", "argmax", "argmin", "count", "contains",
            "take", "drop", "reduce", "sortedBy");

    /** A function given to map and the like. A lambda takes its types from there, so only values and references are compared. */
    private Node callback(SourceNode node, SourceNode value, Environment env) {
        place(node, "function", value);
        Node type = expression(value, null, env);
        if (type != null && !"FunctionLambdaExpression".equals(value.kind())) {
            Node wanted = null;
            try {
                wanted = FunctionTypes.expected(value, env, parents, 0);
            } catch (RuntimeError unknown) {
                // nothing to compare with
            }
            if (wanted != null) require(value, wanted, type, "Argument of " + node.property("name"));
        }
        return type;
    }

    /** `cumsum`, `argmax`, `reduce` and the other members that share one node kind. */
    private Node extra(SourceNode node, SourceNode receiver, Node type, Environment env) {
        String name = node.property("name");
        List<Node> values = node.children("arguments");
        if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
        int arity = switch (name) {
            case "contains", "take", "drop", "reduce", "sortedBy", "pow", "format", "join" -> 1;
            case "count" -> Math.min(values.size(), 1);
            default -> 0;
        };
        if (values.size() != arity) throw error(node, argumentCount(name, arity, values.size()));
        Node element = type.child("elementType");
        node.kind = "ArrayExtra";
        node.with("operation", name);
        node.children.clear();
        node.add("array", receiver);
        SourceNode value = arity == 1 ? (SourceNode) values.get(0) : null;
        Node result;
        switch (name) {
            case "cumsum", "product", "argmax", "argmin" -> {
                if (element == null || !Set.of("IntType", "DoubleType").contains(element.kind())) {
                    throw error(node, name + " needs a one-dimensional array of numbers, not " + name(type));
                }
                result = name.equals("cumsum") ? type : name.equals("product") ? element : scalar("IntType");
            }
            case "count" -> {
                if (value == null) {
                    Node inner = type;
                    while (isArray(inner)) inner = inner.child("elementType");
                    if (inner == null || !"BoolType".equals(inner.kind())) {
                        throw error(node, "count() needs Bool elements; give a condition, or use length");
                    }
                    node.with("rank", Integer.toString(rank(type)));
                } else {
                    callback(node, value, env);
                }
                result = scalar("IntType");
            }
            case "contains" -> {
                node.add("value", value);
                require(value, element, expression(value, element, env), "Argument of " + name);
                result = scalar("BoolType");
            }
            case "take", "drop" -> {
                node.add("value", value);
                require(value, scalar("IntType"), expression(value, scalar("IntType"), env), "Argument of " + name);
                result = type;
            }
            case "reduce", "sortedBy" -> {
                Node function = callback(node, value, env);
                if (name.equals("sortedBy") && function != null && "FunctionType".equals(function.kind())) {
                    requireOrdered(node, function.child("returnType"), "sortedBy needs a key that can be ordered");
                }
                result = name.equals("reduce") ? element : type;
            }
            case "join" -> {
                node.add("value", value);
                require(value, scalar("StringType"), expression(value, scalar("StringType"), env), "Argument of " + name);
                result = scalar("StringType");
            }
            default -> throw error(node, name(type) + " has no member '" + name + "'");
        }
        if (result == null) throw error(node, "Cannot tell the element type; add a type annotation");
        return resultType(node, result);
    }

    /** Numbers and Strings have an order; a type that is not known yet is left to the run. */
    private void requireOrdered(SourceNode node, Node type, String message) {
        if (type != null && !Set.of("IntType", "DoubleType", "StringType", "TypeParameterType", "AnyType",
                "NullableType", "NothingType").contains(type.kind())) {
            throw error(node, message + ", not " + name(type));
        }
    }

    /** `pow(x)` on a Double or every element of a Double array, and `format(digits)` on a Double. */
    private Node numberMember(SourceNode node, SourceNode receiver, Node type, Environment env) {
        String name = node.property("name");
        List<Node> values = node.children("arguments");
        if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
        if (values.size() != 1) throw error(node, argumentCount(name, 1, values.size()));
        Node element = type;
        while (isArray(element)) element = element.child("elementType");
        if (element == null || !"DoubleType".equals(element.kind()) || name.equals("format") && isArray(type)) {
            throw error(node, name(type) + " has no member '" + name + "'");
        }
        SourceNode value = (SourceNode) values.get(0);
        Node wanted = scalar(name.equals("pow") ? "DoubleType" : "IntType");
        require(value, wanted, expression(value, wanted, env), "Argument of " + name);
        node.kind = "ArrayExtra";
        node.with("operation", name);
        node.children.clear();
        node.add("array", receiver);
        node.add("value", value);
        return resultType(node, name.equals("pow") ? type : scalar("StringType"));
    }

    private Node stringMember(SourceNode node, SourceNode receiver, Environment env) {
        String name = node.property("name");
        List<Node> values = node.children("arguments");
        if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
        int arity = name.equals("indexOf") ? 1 : 0;
        if (values.size() != arity) throw error(node, argumentCount(name, arity, values.size()));
        node.kind = "ArrayExtra";
        node.with("operation", name);
        node.children.clear();
        node.add("array", receiver);
        if (arity == 1) {
            SourceNode value = (SourceNode) values.get(0);
            node.add("value", value);
            require(value, scalar("StringType"), expression(value, scalar("StringType"), env), "Argument of " + name);
        }
        Node result = scalar(name.equals("reversed") ? "StringType" : name.startsWith("toDouble") ? "DoubleType" : "IntType");
        return resultType(node, name.endsWith("OrNull") ? nullable(result) : result);
    }

    /** `matrix.columns(1 ..< 3)`: those columns of every row. */
    private Node columns(SourceNode node, SourceNode receiver, Node type, Environment env) {
        List<Node> values = node.children("arguments");
        if (node.property("call") == null) throw error(node, "Call 'columns' with ()");
        if (values.size() != 1) throw error(node, argumentCount("columns", 1, values.size()));
        if (rank(type) != 2) throw error(node, "columns needs a matrix, not " + name(type));
        SourceNode value = (SourceNode) values.get(0);
        Node range = expression(value, null, env);
        if (range != null && !"IntRangeType".equals(range.kind())) {
            throw error(node, "columns needs a range such as 0 ..< 2, not " + name(range));
        }
        node.kind = "ArrayExtra";
        node.with("operation", "columns");
        node.children.clear();
        node.add("array", receiver);
        node.add("value", value);
        return resultType(node, type);
    }

    /** A range used as an array: `(0 ..< 5).map(…)`. */
    private SourceNode rangeAsArray(SourceNode node, SourceNode receiver) {
        SourceNode array = new SourceNode("ArrayExtra").with("operation", "toArray");
        array.line = node.line;
        array.column = node.column;
        array.add("array", receiver);
        parents.put(receiver, array);
        resultType(array, new SourceNode("ArrayType").add("elementType", new SourceNode("IntType")));
        parents.put(array, node);
        return array;
    }

    /** Members of the built-in types. */
    private Node builtIn(SourceNode node, SourceNode receiver, Node type, Environment env) {
        String name = node.property("name");
        if (type.kind().equals("IntRangeType") && !name.equals("toString")) {
            if (name.equals("toArray")) {
                if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
                if (!node.children("arguments").isEmpty()) {
                    throw error(node, argumentCount(name, 0, node.children("arguments").size()));
                }
                node.kind = "ArrayExtra";
                node.with("operation", name);
                node.children.clear();
                node.add("array", receiver);
                return resultType(node, new SourceNode("ArrayType").add("elementType", new SourceNode("IntType")));
            }
            receiver = rangeAsArray(node, receiver);
            type = receiver.child("resultType");
        }
        if (name.equals("pow") && (type.kind().equals("DoubleType") || type.kind().equals("ArrayType"))
                || name.equals("format") && type.kind().equals("DoubleType")) {
            return numberMember(node, receiver, type, env);
        }
        if (type.kind().equals("StringType") && Set.of("indexOf", "reversed", "toInt", "toDouble", "toIntOrNull", "toDoubleOrNull").contains(name)) {
            return stringMember(node, receiver, env);
        }
        if (type.kind().equals("ArrayType") && name.equals("columns")) return columns(node, receiver, type, env);
        if (type.kind().equals("ArrayType") && ALONG.contains(name)
                && (!node.children("arguments").isEmpty() || name.equals("product") && rank(type) > 1)) {
            return shaped(node, receiver, type, env);
        }
        if (type.kind().equals("ArrayType") && (EXTRAS.contains(name) || name.equals("join")
                && type.child("elementType") != null && !"StringType".equals(type.child("elementType").kind()))) {
            return extra(node, receiver, type, env);
        }
        int arguments = node.children("arguments").size();
        boolean called = node.property("call") != null;
        List<Node> values = node.children("arguments");
        if (type.kind().equals("ArrayType") && (Set.of("flatten", "reshape", "select", "column", "variance", "std",
                "median").contains(name) || AGGREGATES.contains(name) && (arguments > 0 || rank(type) > 1)
                || name.equals("transpose") && (arguments > 0 || rank(type) > 2))) {
            return shaped(node, receiver, type, env);
        }
        if (type.kind().equals("ArrayType") && MATH.contains(name)) return mathOnArray(node, receiver, type);
        String kind = null, role = "operand";
        int arity = 0;
        String owner = type.kind();
        if (name.equals("toString")) kind = "ToStringExpression";
        else if (owner.equals("StringType")) {
            kind = switch (name) {
                case "trim" -> "StringTrim";
                case "lowercase" -> "StringLowercase";
                case "uppercase" -> "StringUppercase";
                case "length" -> "StringLength";
                case "isBlank" -> "StringIsBlank";
                case "chars" -> "StringChars";
                default -> null;
            };
            if (kind == null) {
                kind = switch (name) {
                    case "startsWith" -> "StringStartsWith";
                    case "endsWith" -> "StringEndsWith";
                    case "contains" -> "StringContains";
                    case "removePrefix" -> "StringRemovePrefix";
                    case "removeSuffix" -> "StringRemoveSuffix";
                    case "repeat" -> "StringRepeat";
                    case "split" -> "StringSplit";
                    default -> null;
                };
                role = "left";
                arity = 1;
            }
        } else if (owner.equals("IntType")) {
            kind = name.equals("abs") ? "IntAbsolute" : name.equals("sign") ? "IntSign"
                    : name.equals("toDouble") ? "NumberOperation" : null;
        } else if (owner.equals("DoubleType")) {
            kind = MATH.contains(name) ? "NumberOperation" : null;
        } else if (owner.equals("ArrayType")) {
            role = "array";
            kind = switch (name) {
                case "length", "size" -> "ArrayLength";
                case "sum", "min", "max" -> "ArrayReduction";
                case "reversed" -> "ArrayReverse";
                case "distinct" -> "ArrayDistinct";
                case "sorted" -> "ArraySorted";
                case "map" -> "ArrayMap";
                case "filter" -> "ArrayFilter";
                case "any" -> "ArrayAny";
                case "all" -> "ArrayAll";
                case "find" -> "ArrayFind";
                case "fold" -> "ArrayFold";
                case "join" -> "ArrayJoin";
                case "append" -> "ArrayAppend";
                case "concat" -> "ArrayConcat";
                case "updated" -> "ArrayUpdated";
                case "slice" -> "ArraySlice";
                case "indexOf" -> "ArrayIndexOf";
                case "transpose" -> "ArrayTranspose";
                case "toDouble", "mean", "dot" -> "ArrayNumeric";
                default -> null;
            };
            if (Set.of("map", "filter", "any", "all", "find", "join").contains(name)) arity = 1;
            if (name.equals("append") || name.equals("concat") || name.equals("indexOf") || name.equals("dot")) arity = 1;
            if (name.equals("fold") || name.equals("updated") || name.equals("slice")) arity = 2;
            if (name.equals("join")) role = "left";
        } else if (owner.equals("ResultType")) {
            kind = switch (name) {
                case "map" -> "ResultMap";
                case "mapError" -> "ResultMapError";
                case "flatMap" -> "ResultFlatMap";
                case "unwrapOr" -> "ResultUnwrapOr";
                default -> null;
            };
            arity = 1;
        }
        if (kind == null && owner.equals("StringType") && name.equals("updated")) throw error(node, "A String cannot be changed; make a new one");
        if (kind == null) throw error(node, name(type) + " has no member '" + name + "'");
        if (!called && !name.equals("length") && !name.equals("size")) throw error(node, "Call '" + name + "' with ()");
        if (arguments != arity) throw error(node, argumentCount(name, arity, arguments));
        if (kind.equals("ArrayUpdated") && "late".equals(node.property("operator"))) {
            Node several = put(node, receiver, type, env);
            if (several != null) return several;
        }
        node.kind = kind;
        node.children.clear();
        node.add(role, receiver);
        if (kind.equals("NumberOperation")) node.with("operation", name);
        if (kind.equals("ArraySorted")) requireOrdered(node, type.child("elementType"), "sorted needs numbers or Strings");
        if (kind.equals("ArrayTranspose") && rank(type) < 2) throw error(node, "transpose needs a matrix, not " + name(type));
        Node reduced = kind.equals("ArrayReduction") && isDouble(type.child("elementType")) ? scalar("DoubleType") : null;
        if (kind.equals("ArrayReduction")) {
            node.with("operation", name);
            if (reduced != null) node.with("element", "DoubleType");
        }
        if (role.equals("left")) {
            node.add("right", values.get(0));
            Node wanted = scalar(kind.equals("StringRepeat") ? "IntType" : "StringType");
            require(values.get(0), wanted, expression((SourceNode) values.get(0), wanted, env), "Argument of " + name);
            if (kind.equals("ArrayJoin")) require(receiver, TypeInferenceTypes.array("StringType"), type, "join");
        } else if (kind.equals("ResultUnwrapOr")) {
            node.add("value", values.get(0));
            Node success = type.children("typeArguments").size() == 2 ? type.children("typeArguments").get(0) : null;
            if (success != null && "NothingType".equals(success.kind())) success = null;
            require(values.get(0), success, expression((SourceNode) values.get(0), success, env), "Fallback");
        } else if (kind.equals("ArrayAppend") || kind.equals("ArrayUpdated")) {
            Node element = type.child("elementType");
            if (kind.equals("ArrayUpdated")) {
                Node wanted = scalar("IntType");
                SourceNode index = (SourceNode) values.get(0);
                node.add("index", index);
                require(index, wanted, "late".equals(node.property("operator")) ? index.type : expression(index, wanted, env), "Index of " + name);
            }
            Node value = values.get(values.size() - 1);
            node.add("value", value);
            require(value, element, expression((SourceNode) value, element, env), "Element of " + name);
        } else if (kind.equals("ArrayNumeric")) {
            node.with("operation", name);
            Node element = numericElement(node, type, name);
            boolean vector = !isArray(type.child("elementType"));
            boolean matrix = !vector && !isArray(type.child("elementType").child("elementType"));
            Node result;
            if (name.equals("toDouble")) {
                if (!"IntType".equals(element.kind())) throw error(node, "toDouble needs Int elements, not " + name(type));
                result = doubles(type);
            } else if (name.equals("mean")) {
                if (!vector) throw error(node, "mean needs a one-dimensional array, not " + name(type));
                result = scalar("DoubleType");
            } else {
                if (!vector && !matrix) throw error(node, "dot needs vectors or matrices, not " + name(type));
                // vectors give their inner product, matrices their product, a matrix and a vector in either order a vector
                SourceNode value = (SourceNode) values.get(0);
                node.add("other", value);
                Node given = expression(value, null, env);
                int depth = vector ? 1 : 2;
                if (given == null) {
                    result = vector ? element : type;
                } else {
                    int otherDepth = rank(given);
                    if (otherDepth < 1 || otherDepth > 2 || !ObjectSupport.sameType(nested(element, otherDepth), given)) {
                        throw error(value, "Argument of dot must be " + name(type) + ", not " + name(given));
                    }
                    node.with("operation", depth == 2 && otherDepth == 2 ? "matmul" : depth == 2 ? "matvec" : otherDepth == 2 ? "vecmat" : "dot");
                    result = depth == otherDepth ? (vector ? element : type) : nested(element, 1);
                }
            }
            SourceNode copy = SourceNode.copy(result);
            node.add("resultType", copy);
            parents.put(copy, node);
        } else if (kind.equals("ArraySlice")) {
            Node wanted = scalar("IntType");
            node.add("start", values.get(0));
            node.add("end", values.get(1));
            for (Node bound : values) require(bound, wanted, expression((SourceNode) bound, wanted, env), "Bound of " + name);
        } else if (kind.equals("ArrayIndexOf")) {
            Node element = type.child("elementType");
            node.add("value", values.get(0));
            require(values.get(0), element, expression((SourceNode) values.get(0), element, env), "Argument of " + name);
        } else if (kind.equals("ArrayConcat")) {
            node.add("other", values.get(0));
            require(values.get(0), type, expression((SourceNode) values.get(0), type, env), "Argument of " + name);
        } else if (kind.equals("ArrayFold")) {
            node.add("initial", values.get(0));
            expression((SourceNode) values.get(0), null, env);
            callback(node, (SourceNode) values.get(1), env);
        } else if (arity == 1) {
            Node function = callback(node, (SourceNode) values.get(0), env);
            Node answer = function == null ? null : function.child("returnType");
            if (kind.equals("ResultFlatMap") && answer != null && !TypeArguments.mentionsTypeParameter(answer, 0)) {
                if (!"ResultType".equals(answer.kind())) {
                    throw error(values.get(0), "flatMap needs a function returning Result, not " + name(answer));
                }
                Node failure = type.children("typeArguments").get(1), passed = answer.children("typeArguments").get(1);
                if (!"NothingType".equals(passed.kind()) && !assignable(passed, failure)) {
                    throw error(values.get(0), "The function of flatMap must fail with " + name(failure) + ", not " + name(passed));
                }
            }
        }
        if (Set.of("sum", "min", "max").contains(name)) require(receiver, TypeInferenceTypes.array(reduced != null ? "DoubleType" : "IntType"), type, name);
        return typeOf(node, env);
    }

    // ---- types ----

    /** The type a variable was declared with, or the one its value gives it. */
    private Node declaredType(SourceNode declaration, Environment env) {
        Node annotation = declaration.child("typeAnnotation");
        if (annotation != null) return annotation;
        valueOf(declaration);
        SourceNode value = declaration.node("value");
        return value == null ? null : typeOf(value, env);
    }

    private Node typeOf(Node node, Environment env) {
        try {
            Node type = env.resolveType(TypeInference.typeOf(node, env, parents, 0));
            return complete(type, 0) ? type : null;
        } catch (RuntimeException unknown) {
            return null;
        }
    }

    private static boolean complete(Node type, int depth) {
        if (type == null || depth > 64) return false;
        return switch (type.kind()) {
            case "ArrayType" -> complete(type.child("elementType"), depth + 1);
            case "NullableType" -> complete(type.child("baseType"), depth + 1);
            default -> true;
        };
    }

    /** Reports what the runtime rules reject, unless open type parameters make it undecidable. */
    private <T> T strict(Node node, Supplier<T> rule) {
        try {
            return rule.get();
        } catch (RuntimeError problem) {
            if (generic && !decisive(problem)) return null;
            throw error(node, problem.getMessage());
        }
    }

    /** A failure that is certain even inside generic code: a type argument against its bound, or conflicting inference. */
    private static boolean decisive(RuntimeError problem) {
        return problem != null && (problem.getMessage().contains("violates") || problem.getMessage().contains("Conflicting"));
    }

    private static Map<Node, Node> bindings(Node type) {
        try {
            // inside generic code the arguments may still be type parameters
            return TypeInference.bindings(type.target(), type.children("typeArguments"));
        } catch (RuntimeException open) {
            return null;
        }
    }

    private Node substitute(Map<Node, Node> bindings, Node type, Environment env) {
        if (type == null) return null;
        if (bindings == null) return TypeArguments.mentionsTypeParameter(type, 0) ? null : type;
        try {
            Environment instantiated = new Environment(env);
            instantiated.bindTypes(bindings);
            return instantiated.resolveType(type);
        } catch (RuntimeError open) {
            return null;
        }
    }

    /** A member's declared type, seen through the type arguments of the value it belongs to. */
    private Node memberType(Node owner, Node declared) {
        if (owner.target() == null || declared == null || !TypeArguments.mentionsTypeParameter(declared, 0)) return declared;
        List<Node> parameters = owner.target().children("typeParameters"), arguments = owner.children("typeArguments");
        if (parameters.size() != arguments.size()) return null;
        // an inherited member is typed through the arguments the class gives its parent
        if (owner.target().child("superType") != null) {
            try {
                return substitute(TypeInference.bindings(owner.target(), arguments), declared, root);
            } catch (RuntimeException open) {
                return null;
            }
        }
        Map<Node, Node> bindings = new IdentityHashMap<>();
        for (int i = 0; i < parameters.size(); i++) bindings.put(parameters.get(i), arguments.get(i));
        return substitute(bindings, declared, root);
    }

    private boolean assignable(Node expected, Node actual) {
        if (expected == null || actual == null) return true;
        try {
            // inside generic code a type parameter T fits only T itself and its bounds
            if (TypeArguments.mentionsTypeParameter(expected, 0) || TypeArguments.mentionsTypeParameter(actual, 0)) {
                return TypeRelations.openSubtype(actual, expected);
            }
            return TypeRelations.subtype(actual, expected);
        } catch (RuntimeError undecided) {
            return true;
        }
    }

    private void require(Node node, Node expected, Node actual, String subject) {
        if (!assignable(expected, actual)) {
            throw error(node, subject + " must be " + name(expected) + ", not " + name(actual));
        }
        if (actual == null && emptyArray(node) && expected != null && !Set.of("ArrayType", "AnyType", "TypeParameterType", "IntersectionType")
                .contains(strip(expected).kind())) {
            throw error(node, subject + " must be " + name(expected) + ", not an empty array");
        }
    }

    /** Its type is not known, but it is certainly an array. */
    private static boolean emptyArray(Node node) { return "ArrayLiteral".equals(node.kind()) && node.children("elements").isEmpty(); }

    private void requireKind(SourceNode node, String kind, String label, String subject, Environment env) {
        Node actual = expression(node, scalar(kind), env);
        actual = widen(actual);
        if (actual != null && !kind.equals(actual.kind())) {
            throw error(node, subject + " must be " + label + ", not " + name(actual));
        }
        if (actual == null && emptyArray(node)) throw error(node, subject + " must be " + label + ", not an empty array");
    }

    private static Node scalar(String kind) {
        return TypeInference.named(kind);
    }

    /** A type parameter is used through its bound; without one nothing is known about it. */
    private static Node widen(Node type) {
        if (type == null || !"TypeParameterType".equals(type.kind())) return type;
        List<Node> parts = TypeRelations.bounds(type);
        return parts.isEmpty() ? null : parts.get(0);
    }

    private static boolean isDouble(Node type) {
        return type != null && "DoubleType".equals(type.kind());
    }

    static Node strip(Node type) {
        return type != null && "NullableType".equals(type.kind()) ? type.child("baseType") : type;
    }

    private static Node nullable(Node type) {
        if (type == null || "NullableType".equals(type.kind())) return type;
        SourceNode result = new SourceNode("NullableType");
        result.add("baseType", type);
        return result;
    }

    private static String name(Node type) {
        if (type == null) return "unknown";
        String kind = type.kind();
        if (kind.equals("NullableType")) {
            Node base = type.child("baseType");
            return base != null && "FunctionType".equals(base.kind()) ? "(" + name(base) + ")?" : name(base) + "?";
        }
        if (kind.equals("ArrayType")) return "Array<" + name(type.child("elementType")) + ">";
        if (kind.equals("FunctionType")) {
            return "(" + String.join(", ", type.children("parameterTypes").stream().map(SourceBinder::name).toList())
                    + ") -> " + name(type.child("returnType"));
        }
        String base = type.target() != null ? type.target().property("name") : kind.replace("Type", "");
        List<Node> arguments = type.children("typeArguments");
        return arguments.isEmpty() ? base
                : base + "<" + String.join(", ", arguments.stream().map(SourceBinder::name).toList()) + ">";
    }

    private static RuntimeError error(Node node, String message) {
        if (!(node instanceof SourceNode source) || source.line == 0) return new RuntimeError(message);
        return new RuntimeError("Line " + source.line + ", column " + source.column + ": " + message);
    }

    /** Built-in type shapes the checks compare against. */
    private static final class TypeInferenceTypes {
        static Node array(String element) {
            return new SourceNode("ArrayType").add("elementType", new SourceNode(element));
        }
    }
}
