package lunet.runtime;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        // inside generic code a type parameter stands for itself
        binder.root.bindTypes(typeParameters);
        binder.declarations(declarations);
        // statements cannot be checked against broken declarations
        binder.stop();
        for (SourceNode file : files) {
            binder.file = file.property("source");
            for (Node statement : file.children("statements")) binder.check((SourceNode) statement, binder.root);
        }
        binder.stop();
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
        try {
            statement(node, env);
        } catch (RuntimeError problem) {
            returnType = outerReturn;
            yieldType = outerYield;
            generic = outerGeneric;
            // a type that could not be told is usually a consequence of an earlier mistake
            if (!errors.isEmpty() && String.valueOf(problem.getMessage()).contains("Cannot tell")) return;
            report(file, problem);
        }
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
                if (!value.kind.endsWith("Call") && !value.kind.equals("TryExpression")) {
                    throw error(value, "The result is not used; assign or print it");
                }
            }
            case "AssertStatement" -> condition(node.node("condition"), "assert", env);
            case "ReturnStatement" -> {
                SourceNode value = node.node("value");
                require(value, returnType, expression(value, returnType, env), "Return value");
            }
            case "YieldStatement" -> {
                if (yieldType == null) throw error(node, "yield is only allowed inside collect or taskScope");
                SourceNode value = node.node("value");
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

    private void condition(SourceNode condition, String keyword, Environment env) {
        require(condition, scalar("BoolType"), expression(condition, scalar("BoolType"), env), "Condition of " + keyword);
    }

    private void assignment(SourceNode node, Environment env) {
        SourceNode declaration = (SourceNode) node.node("target").target();
        Node declared = declaredType(declaration, env);
        SourceNode value = node.node("value");
        if (node.property("operator") == null) {
            require(value, declared, expression(value, declared, env), "Value of '" + declaration.property("name") + "'");
        } else {
            compound(node, declared, value, env);
        }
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
        node.target = field;
        Node type = memberType(base, field.child("typeAnnotation"));
        if (node.kind.equals("NullCoalescingFieldAssignment")) {
            if (type != null && !"NullableType".equals(type.kind())) throw error(node, "??= needs a nullable field");
            type = type == null ? null : type.child("baseType");
        }
        SourceNode value = node.node("value");
        if (node.property("operator") != null) compound(node, type, value, env);
        else require(value, type, expression(value, type, env), "Value of field '" + name + "'");
    }

    private void forStatement(SourceNode node, Environment env) {
        SourceNode iterable = node.node("iterable");
        Node type = widen(expression(iterable, null, env));
        Node element = null;
        if (type != null) {
            if ("ArrayType".equals(type.kind())) element = type.child("elementType");
            else if ("IntRangeType".equals(type.kind())) element = scalar("IntType");
            else if ("StringType".equals(type.kind())) {
                // `for c in text` walks the characters
                SourceNode text = node.node("iterable");
                SourceNode chars = new SourceNode("StringChars");
                chars.line = text.line;
                chars.column = text.column;
                chars.add("operand", text);
                node.set("iterable", chars);
                parents.put(text, chars);
                parents.put(chars, node);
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
            require(body, returnType, expression(body, returnType, env), "Body of '" + node.property("name") + "'");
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
    private static boolean returns(Node node) {
        return switch (node.kind()) {
            case "ReturnStatement" -> true;
            case "Block" -> node.children("statements").stream().anyMatch(SourceBinder::returns);
            case "IfStatement" -> node.child("elseBody") != null
                    && returns(node.child("body")) && returns(node.child("elseBody"));
            case "WhenStatement" -> returns(node.child("elseBody"))
                    && node.children("branches").stream().allMatch(b -> returns(b.child("body")));
            // without an else every case is there
            case "MatchStatement" -> node.children("cases").stream().allMatch(c -> returns(c.child("body")))
                    && (node.child("elseBody") == null || returns(node.child("elseBody")));
            case "DoWhileStatement" -> returns(node.child("body"));
            case "WhileStatement" -> "BoolLiteral".equals(node.child("condition").kind())
                    && "true".equals(node.child("condition").property("value")) && !breaks(node.child("body"));
            default -> false;
        };
    }

    /** Whether a break leaves the loop whose body this is; a nested loop keeps its own breaks. */
    private static boolean breaks(Node node) {
        if (node == null) return false;
        return switch (node.kind()) {
            case "BreakStatement" -> true;
            case "Block" -> node.children("statements").stream().anyMatch(SourceBinder::breaks);
            case "IfStatement" -> breaks(node.child("body")) || breaks(node.child("elseBody"));
            case "WhenStatement" -> breaks(node.child("elseBody"))
                    || node.children("branches").stream().anyMatch(b -> breaks(b.child("body")));
            case "MatchStatement" -> breaks(node.child("elseBody"))
                    || node.children("cases").stream().anyMatch(c -> breaks(c.child("body")));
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
        switch (node.kind) {
            case "Member" -> {
                return member(node, env);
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
                    else if (!"ArrayType".equals(container.kind())) {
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
                Node right = expression(node.node("right"), base, env);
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
                return call(node, env);
            }
            case "RecordConstruction", "ClassConstruction" -> {
                return construction(node, env);
            }
            case "EnumValue" -> {
                return enumValue(node, expected, env);
            }
            case "EnumMatch" -> {
                return match(node, expected, env);
            }
            case "LambdaExpression" -> {
                return interfaceLambda(node, env);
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
                Node operand = expression(node.node("operand"), null, env);
                if (operand != null && !"ResultType".equals(operand.kind())) throw error(node, "? needs a Result, not " + name(operand));
                if (returnType != null && !"ResultType".equals(returnType.kind())) {
                    throw error(node, "? needs a function returning Result");
                }
                return typeOf(node, env);
            }
            case "RecordUpdateExpression" -> {
                return recordUpdate(node, env);
            }
            case "ArrayAccess" -> {
                Node array = widen(expression(node.node("array"), null, env));
                SourceNode index = node.node("index");
                Node position = widen(expression(index, null, env));
                boolean range = position != null && "IntRangeType".equals(position.kind());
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
        Node array = expected == null ? null : strip(expected);
        Node element = array != null && "ArrayType".equals(array.kind()) ? array.child("elementType") : null;
        List<Node> found = new ArrayList<>();
        for (Node value : node.children("elements")) {
            Node type = expression((SourceNode) value, element, env);
            require(value, element, type, "Array element");
            if (type != null && SCALARS.contains(type.kind())) found.add(type);
        }
        if (element != null) return array;
        if (found.stream().map(Node::kind).distinct().count() > 1) throw error(node, "Array elements have different types");
        return typeOf(node, env);
    }

    private Node arithmetic(SourceNode node, Environment env) {
        SourceNode leftNode = node.node("left"), rightNode = node.node("right");
        Node left = expression(leftNode, null, env), right = expression(rightNode, null, env);
        String operator = node.kind.equals("RemainderExpression") ? "%"
                : node.kind.equals("StringConcatenation") ? "+" : node.property("operator");
        boolean text = node.kind.equals("StringConcatenation") || (operator.equals("+")
                && (left != null && "StringType".equals(left.kind()) || right != null && "StringType".equals(right.kind())));
        if (text) {
            node.kind = "StringConcatenation";
            node.properties.remove("operator");
            require(leftNode, scalar("StringType"), left, "Left side of +");
            require(rightNode, scalar("StringType"), right, "Right side of +");
            return scalar("StringType");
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
    private static final Set<String> STATISTICS = Set.of("mean", "variance", "std", "median");

    /** The array members whose result type depends on the shape of the array. */
    private Node shaped(SourceNode node, SourceNode receiver, Node type, Environment env) {
        String name = node.property("name");
        List<Node> values = node.children("arguments");
        if (node.property("call") == null) throw error(node, "Call '" + name + "' with ()");
        boolean aggregate = AGGREGATES.contains(name);
        int arity = name.equals("reshape") ? 2 : name.equals("flatten") ? 0
                : aggregate ? Math.min(values.size(), 1) : 1;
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
            result = STATISTICS.contains(name) ? new SourceNode("DoubleType") : element;
            if (arity == 1) {
                if (depth != 2) throw error(node, name + " takes an axis only for a matrix, not " + name(type));
                node.add("value", values.get(0));
                require(values.get(0), scalar("IntType"), expression((SourceNode) values.get(0), scalar("IntType"), env),
                        "Axis of " + name);
                result = nested(result, 1);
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
            node.add("start", values.get(0));
            node.add("end", values.get(1));
            for (Node size : values) {
                require(size, scalar("IntType"), expression((SourceNode) size, scalar("IntType"), env), "Size of " + name);
            }
            result = nested(element, 2);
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
        Node left = expression(first, expected, env);
        Node right = expression(second, expected != null ? expected : left, env);
        if (expected != null) {
            require(first, expected, left, "First branch");
            require(second, expected, right, "Second branch");
            return expected;
        }
        if (left == null || right == null) return left != null ? left : right;
        // the branch that can hold the other, such as T? for T and T?
        if (assignable(left, right)) return left;
        if (assignable(right, left)) return right;
        throw error(node, "Branches have different types: " + name(left) + " and " + name(right));
    }

    private Node call(SourceNode node, Environment env) {
        Node function = node.target();
        List<Node> parameters = function.children("params"), arguments = node.children("arguments");
        String name = function.property("name");
        Node[] matched = new Node[parameters.size()];
        int next = 0;
        boolean named = false;
        for (Node argument : arguments) {
            int at = next++;
            SourceNode value = (SourceNode) argument;
            if ("NamedArgument".equals(argument.kind())) {
                named = true;
                at = -1;
                for (int i = 0; i < parameters.size(); i++) {
                    if (parameters.get(i).property("name").equals(argument.property("name"))) at = i;
                }
                if (at < 0) throw error(argument, "'" + name + "' has no parameter " + argument.property("name"));
                value.target = parameters.get(at);
                value = value.node("value");
            } else if (named) {
                throw error(argument, "A positional argument cannot follow a named one");
            }
            if (at >= parameters.size()) throw error(node, argumentCount(name, parameters.size(), arguments.size()));
            if (matched[at] != null) throw error(argument, "Argument given twice: " + parameters.get(at).property("name"));
            matched[at] = value;
        }
        for (int i = 0; i < matched.length; i++) {
            if (matched[i] == null && parameters.get(i).child("defaultValue") == null) {
                throw error(node, argumentCount(name, parameters.size(), arguments.size()));
            }
        }
        boolean isGeneric = !function.children("typeParameters").isEmpty();
        if (!isGeneric && !node.children("typeArguments").isEmpty()) throw error(node, "'" + name + "' is not generic");
        Map<Node, Node> bindings = null;
        if (isGeneric) {
            // arguments that do not depend on the type arguments are completed first, so inference can read them
            if (node.children("typeArguments").isEmpty()) {
                for (Node value : matched) {
                    if (value != null && !openLambda(value)) expression((SourceNode) value, null, env);
                }
            }
            bindings = strict(node, () -> TypeInference.arguments(node, env, parents));
        }
        for (int i = 0; i < matched.length; i++) {
            if (matched[i] == null) continue;
            SourceNode value = (SourceNode) matched[i];
            Node declared = parameters.get(i).child("typeAnnotation");
            Node type = isGeneric ? substitute(bindings, declared, env) : declared;
            boolean completed = isGeneric && node.children("typeArguments").isEmpty() && !openLambda(value);
            Node actual = completed ? typeOf(value, env) : expression(value, type, env);
            require(value, type, actual, "Argument " + (i + 1) + " of '" + name + "'");
        }
        Node result = function.child("returnType");
        return isGeneric ? substitute(bindings, result, env) : result;
    }

    private static boolean openLambda(Node node) {
        return "FunctionLambdaExpression".equals(node.kind()) && node.child("implementation").children("params").stream()
                .anyMatch(p -> p.child("typeAnnotation") == null);
    }

    private static String argumentCount(String name, int expected, int actual) {
        return "Wrong argument count for '" + name + "': expected " + expected + ", got " + actual;
    }

    private Node construction(SourceNode node, Environment env) {
        Node type = node.child("type");
        Node declaration = type.target();
        if ("AbstractClassDeclaration".equals(declaration.kind())) throw error(node, "Cannot create an abstract class");
        List<Node> fields = declaration.kind().equals("RecordDeclaration") ? declaration.children("fields")
                : ObjectSupport.fields(declaration);
        List<Node> arguments = node.children("arguments");
        if (fields.size() != arguments.size()) {
            throw error(node, argumentCount(declaration.property("name"), fields.size(), arguments.size()));
        }
        boolean infer = !declaration.children("typeParameters").isEmpty() && type.children("typeArguments").isEmpty();
        Node result = type;
        if (infer) {
            for (Node value : arguments) expression((SourceNode) value, null, env);
            result = strict(node, () -> TypeInference.constructionType(node, type, fields, env, parents));
        }
        for (int i = 0; i < arguments.size(); i++) {
            SourceNode value = (SourceNode) arguments.get(i);
            Node declared = fields.get(i).child("typeAnnotation");
            Node expected = result == null ? null : memberType(result, declared);
            Node actual = infer ? typeOf(value, env) : expression(value, expected, env);
            require(value, expected, actual, "Field '" + fields.get(i).property("name") + "'");
        }
        return result;
    }

    private Node enumValue(SourceNode node, Node expected, Environment env) {
        SourceNode type = node.node("type");
        Node declaration = type.target();
        Node entry = entry(declaration, node);
        node.target = entry;
        if (!declaration.children("typeParameters").isEmpty() && type.children("typeArguments").isEmpty()) {
            Node wanted = expected == null ? null : strip(expected);
            if (wanted == null || !"EnumType".equals(wanted.kind()) || wanted.target() != declaration) {
                throw error(node, "Write the type arguments: " + declaration.property("name") + "<...>." + node.property("name"));
            }
            for (Node argument : wanted.children("typeArguments")) {
                SourceNode copy = SourceNode.copy(argument);
                type.add("typeArguments", copy);
                parents.put(copy, type);
            }
        }
        List<Node> fields = entry.children("fields"), arguments = node.children("arguments");
        if (fields.size() != arguments.size()) {
            throw error(node, argumentCount(node.property("name"), fields.size(), arguments.size()));
        }
        for (int i = 0; i < arguments.size(); i++) {
            SourceNode value = (SourceNode) arguments.get(i);
            Node declared = memberType(type, fields.get(i).child("typeAnnotation"));
            require(value, declared, expression(value, declared, env), "Value " + (i + 1) + " of " + node.property("name"));
        }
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
        Node result = node.child("type") != null ? node.child("type") : expected;
        enumCases(node, type);
        for (Node item : node.children("cases")) {
            SourceNode matchCase = (SourceNode) item;
            SourceNode value = matchCase.node("value");
            Node actual = expression(value, result, env);
            require(value, result, actual, "Case " + matchCase.property("name"));
            if (result == null) result = actual;
        }
        SourceNode otherwise = node.node("elseValue");
        if (otherwise != null) {
            require(otherwise, result, expression(otherwise, result, env), "else of match");
        }
        if (result == null) throw error(node, "Write the result type: match value as T { ... }");
        if (node.child("type") == null) {
            SourceNode copy = SourceNode.copy(result);
            node.add("type", copy);
            parents.put(copy, node);
        }
        return result;
    }

    /** Finds the entries that the cases name, and gives their bindings types. */
    private void enumCases(SourceNode node, Node type) {
        Node declaration = type.target();
        Set<Node> covered = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Node item : node.children("cases")) {
            SourceNode matchCase = (SourceNode) item;
            Node entry = entry(declaration, matchCase);
            matchCase.target = entry;
            if (!covered.add(entry)) throw error(matchCase, "Duplicate case: " + matchCase.property("name"));
            List<Node> bindings = matchCase.children("bindings"), fields = entry.children("fields");
            if (!bindings.isEmpty() && bindings.size() != fields.size()) {
                throw error(matchCase, argumentCount(matchCase.property("name"), fields.size(), bindings.size()));
            }
            for (int i = 0; i < bindings.size(); i++) {
                SourceNode binding = (SourceNode) bindings.get(i);
                Node field = memberType(type, fields.get(i).child("typeAnnotation"));
                Node written = binding.child("typeAnnotation");
                if (written == null && field != null) {
                    SourceNode copy = SourceNode.copy(field);
                    binding.add("typeAnnotation", copy);
                    parents.put(copy, binding);
                } else if (field != null && !ObjectSupport.sameType(written, field)) {
                    throw error(binding, "'" + binding.property("name") + "' is " + name(field) + ", not " + name(written));
                }
            }
        }
        if (node.child("elseValue") != null || node.child("elseBody") != null) return;
        for (Node entry : declaration.children("entries")) {
            if (!covered.contains(entry)) throw error(node, "match is not exhaustive: missing " + entry.property("name"));
        }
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
        Node result = node.child("type") != null ? node.child("type") : expected;
        Map<String, SourceNode> cases = new LinkedHashMap<>();
        for (Node item : node.children("cases")) {
            String name = item.property("name");
            if (!(name.equals("Success") || name.equals("Failure")) || cases.put(name, (SourceNode) item) != null) {
                throw error(item, "A Result match has one Success and one Failure case");
            }
        }
        if (cases.size() != 2 || node.child("elseValue") != null) throw error(node, "A Result match needs Success and Failure");
        List<SourceNode> handlers = new ArrayList<>();
        for (String name : List.of("Success", "Failure")) {
            SourceNode matchCase = cases.get(name);
            if (matchCase.children("bindings").size() != 1) throw error(matchCase, name + " binds one value");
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
            Node actual = expression(value, result, env);
            require(value, result, actual, "Case " + name);
            if (result == null) result = actual;
            handlers.add(handler);
        }
        if (result == null) throw error(node, "Write the result type: match value as T { ... }");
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

    private Node interfaceLambda(SourceNode node, Environment env) {
        Node type = node.child("type");
        Node declaration = type.target();
        Node contract = strict(node, () -> ObjectSupport.sam(declaration));
        SourceNode implementation = node.node("implementation");
        Environment local = new Environment(env);
        Map<Node, Node> contextual = new IdentityHashMap<>();
        List<Node> parameters = implementation.children("params"), expected = contract.children("params");
        if (parameters.size() != expected.size()) {
            throw error(node, argumentCount(declaration.property("name"), expected.size(), parameters.size()));
        }
        for (int i = 0; i < parameters.size(); i++) {
            Node wanted = memberType(type, expected.get(i).child("typeAnnotation"));
            Node written = parameters.get(i).child("typeAnnotation");
            if (written != null) require(parameters.get(i), written, wanted, "Lambda parameter");
            else if (wanted != null) contextual.put(parameters.get(i), wanted);
            ((SourceNode) parameters.get(i)).type = written != null ? written : wanted;
        }
        local.bindContextualTypes(contextual);
        lambdaBody(implementation, memberType(type, contract.child("returnType")), local);
        return type;
    }

    private void lambdaBody(SourceNode implementation, Node result, Environment env) {
        Node outerReturn = returnType, outerYield = yieldType;
        Node declared = implementation.child("returnType");
        returnType = declared != null ? declared : result;
        yieldType = null;
        SourceNode body = implementation.node("expressionBody");
        if (body != null) {
            require(body, returnType, expression(body, returnType, env), "Lambda body");
        } else {
            SourceNode block = implementation.node("body");
            block(block, env);
            if (!returns(block)) {
                if (returnType == null || !"UnitType".equals(returnType.kind())) {
                    throw error(implementation, "Lambda may finish without return");
                }
                SourceNode end = new SourceNode("ReturnStatement").add("value", new SourceNode("UnitLiteral"));
                block.add("statements", end);
                parents.put(end, block);
                parents.put(end.node("value"), end);
            }
        }
        returnType = outerReturn;
        yieldType = outerYield;
    }

    private Node functionLambda(SourceNode node, Node expected, Environment env) {
        SourceNode implementation = node.node("implementation");
        Environment context = new Environment(env);
        if (expected != null && "FunctionType".equals(strip(expected).kind())) {
            context.bindContextualTypes(Map.of(node, expected));
        }
        Node wanted = strict(node, () -> FunctionTypes.expected(node, context, parents, 0));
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
        Environment context = new Environment(env);
        if (expected != null) context.bindContextualTypes(Map.of(node, expected));
        return strict(node, () -> TypeInference.typeOf(node, context, parents, 0));
    }

    private Node recordUpdate(SourceNode node, Environment env) {
        Node type = expression(node.node("receiver"), null, env);
        if (type == null || !"RecordType".equals(type.kind())) throw error(node, "with needs a record value");
        for (Node item : node.children("updates")) {
            SourceNode update = (SourceNode) item;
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

    private Node member(SourceNode node, Environment env) {
        SourceNode receiver = node.node("receiver");
        Node type = expression(receiver, null, env);
        String name = node.property("name");
        boolean safe = node.property("safe") != null, called = node.property("call") != null;
        // an empty literal says it is an array, though not of what
        if (type == null && receiver.kind.equals("ArrayLiteral")) type = new SourceNode("ArrayType");
        if (type == null) throw error(node, "Cannot tell the type of the value before '." + name + "'; add a type annotation");
        if ("NullableType".equals(type.kind()) && !safe) {
            throw error(node, "The value before '." + name + "' may be null; use ?. or check for null first");
        }
        Node base = strip(type);
        for (Node candidate : owners(base)) {
            Node field = field(candidate.target(), name);
            if (field != null) {
                if (called) return fieldCall(node, receiver, candidate, field, safe, env);
                node.kind = safe ? "SafeFieldAccess" : "RecordFieldAccess";
                node.target = field;
                Node declared = typeOf(node, env);
                return declared;
            }
            Node method = method(candidate.target(), name);
            if (method != null) {
                if (!called) throw error(node, "Call '" + name + "' with (), or refer to it with ::");
                return methodCall(node, candidate, method, safe, env);
            }
        }
        if (safe) throw error(node, "?. works on fields and methods of records, classes and interfaces");
        Node bounded = widen(base);
        if (bounded == null) throw error(node, name(base) + " has no member '" + name + "'");
        return builtIn(node, receiver, bounded, env);
    }

    /** The nominal types whose members a value of this type has. */
    private static List<Node> owners(Node type) {
        if (NOMINAL.contains(type.kind())) return List.of(type);
        List<Node> result = new ArrayList<>();
        if ("TypeParameterType".equals(type.kind()) && type.target().child("upperBound") != null) {
            for (Node part : TypeArguments.boundParts(type.target().child("upperBound"), 0)) {
                Node bound = strip(part);
                if (NOMINAL.contains(bound.kind())) result.add(bound);
            }
        }
        return result;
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

    private Node methodCall(SourceNode node, Node owner, Node method, boolean safe, Environment env) {
        node.kind = safe ? "SafeMethodCall" : "MethodCall";
        node.target = method;
        List<Node> parameters = method.children("params"), arguments = node.children("arguments");
        String name = method.property("name");
        if (parameters.size() != arguments.size()) throw error(node, argumentCount(name, parameters.size(), arguments.size()));
        Map<Node, Node> bindings = bindings(owner);
        boolean isGeneric = !method.children("typeParameters").isEmpty();
        if (isGeneric) {
            if (node.children("typeArguments").isEmpty()) {
                for (Node value : arguments) if (!openLambda(value)) expression((SourceNode) value, null, env);
            }
            Map<Node, Node> known = bindings == null ? Map.of() : bindings;
            Map<Node, Node> inferred = strict(node, () -> TypeInference.methodArguments(node, known, env, parents));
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
            boolean completed = isGeneric && node.children("typeArguments").isEmpty() && !openLambda(value);
            require(value, declared, completed ? typeOf(value, env) : expression(value, declared, env),
                    "Argument " + (i + 1) + " of '" + name + "'");
        }
        Node result = substitute(bindings, method.child("returnType"), env);
        return safe && result != null ? nullable(result) : result;
    }

    private static final Set<String> EXTRAS = Set.of("cumsum", "product", "argmax", "argmin", "count", "contains",
            "take", "drop", "reduce", "sortedBy");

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
                    node.add("function", value);
                    expression(value, null, env);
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
                node.add("function", value);
                Node function = expression(value, null, env);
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
        return resultType(node, scalar(name.equals("reversed") ? "StringType"
                : name.equals("toDouble") ? "DoubleType" : "IntType"));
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
        if (type.kind().equals("StringType") && Set.of("indexOf", "reversed", "toInt", "toDouble").contains(name)) {
            return stringMember(node, receiver, env);
        }
        if (type.kind().equals("ArrayType") && name.equals("columns")) return columns(node, receiver, type, env);
        if (type.kind().equals("ArrayType") && (EXTRAS.contains(name) || name.equals("join")
                && type.child("elementType") != null && !"StringType".equals(type.child("elementType").kind()))) {
            return extra(node, receiver, type, env);
        }
        int arguments = node.children("arguments").size();
        boolean called = node.property("call") != null;
        List<Node> values = node.children("arguments");
        if (type.kind().equals("ArrayType") && (Set.of("flatten", "reshape", "select", "column", "variance", "std",
                "median").contains(name) || AGGREGATES.contains(name) && (arguments > 0 || rank(type) > 1))) {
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
        if (kind == null) throw error(node, name(type) + " has no member '" + name + "'");
        if (!called && !name.equals("length") && !name.equals("size")) throw error(node, "Call '" + name + "' with ()");
        if (arguments != arity) throw error(node, argumentCount(name, arity, arguments));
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
                node.add("index", values.get(0));
                require(values.get(0), wanted, expression((SourceNode) values.get(0), wanted, env), "Index of " + name);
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
                node.add("other", values.get(0));
                require(values.get(0), type, expression((SourceNode) values.get(0), type, env), "Argument of dot");
                result = vector ? element : type;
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
            node.add("function", values.get(1));
            expression((SourceNode) values.get(0), null, env);
            expression((SourceNode) values.get(1), null, env);
        } else if (arity == 1) {
            node.add("function", values.get(0));
            expression((SourceNode) values.get(0), null, env);
        }
        if (Set.of("sum", "min", "max").contains(name)) require(receiver, TypeInferenceTypes.array(reduced != null ? "DoubleType" : "IntType"), type, name);
        return typeOf(node, env);
    }

    // ---- types ----

    /** The type a variable was declared with, or the one its value gives it. */
    private Node declaredType(SourceNode declaration, Environment env) {
        Node annotation = declaration.child("typeAnnotation");
        if (annotation != null) return annotation;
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
            if (generic) return null;
            throw error(node, problem.getMessage());
        }
    }

    private static Map<Node, Node> bindings(Node type) {
        try {
            return ObjectSupport.bindings(type.target(), type.children("typeArguments"));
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
        if (owner.target() == null || owner.target().children("typeParameters").isEmpty()) return declared;
        List<Node> parameters = owner.target().children("typeParameters"), arguments = owner.children("typeArguments");
        if (parameters.size() != arguments.size()) return null;
        Map<Node, Node> bindings = new IdentityHashMap<>();
        for (int i = 0; i < parameters.size(); i++) bindings.put(parameters.get(i), arguments.get(i));
        return substitute(bindings, declared, root);
    }

    private boolean assignable(Node expected, Node actual) {
        if (expected == null || actual == null) return true;
        if (TypeArguments.mentionsTypeParameter(expected, 0) || TypeArguments.mentionsTypeParameter(actual, 0)) return true;
        try {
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
        List<Node> parts = TypeArguments.boundParts(type.target().child("upperBound"), 0);
        return parts.isEmpty() ? null : strip(parts.get(0));
    }

    private static boolean isDouble(Node type) {
        return type != null && "DoubleType".equals(type.kind());
    }

    private static Node strip(Node type) {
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
        if (kind.equals("NullableType")) return name(type.child("baseType")) + "?";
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
