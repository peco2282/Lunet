package lunet.runtime;

import java.util.Map;
import java.util.*;

/** Call-local inference from declared expression types. Never evaluates an expression. */
final class TypeInference {
    private final ParentMap parents;
    /** Receiver class arguments, visible while the method's own parameters are inferred. */
    private Map<Node, Node> fixed = Map.of();
    private TypeInference(ParentMap parents) { this.parents = parents; }

    private record Type(String kind, String role, Node nested, Node target) implements Node {
        public String property(String name) { return null; }
        public List<Node> children(String name) {
            return role != null && role.equals(name) && nested != null ? List.of(nested) : List.of();
        }
    }
    private static Node scalar(String kind) { return new Type(kind, null, null, null); }
    static Node named(String kind) { return scalar(kind); }
    private record ResultTypeNode(List<Node> arguments) implements Node {
        public String kind() { return "ResultType"; }
        public String property(String name) { return null; }
        public Node target() { return null; }
        public List<Node> children(String name) { return "typeArguments".equals(name) ? arguments : List.of(); }
    }
    static Node result(Node value, Node error) { return new ResultTypeNode(List.of(value, error)); }
    static Node nullableAny() { return wrapper("NullableType", "baseType", scalar("AnyType")); }
    private static Node wrapper(String kind, String role, Node nested) {
        return new Type(kind, role, nested, null);
    }

    static Map<Node, Node> arguments(Node call, Environment caller, ParentMap parents) {
        return new TypeInference(parents).arguments(call, caller, 0);
    }

    /** Construction without explicit type arguments: Box(1) infers T from the field types, like a generic call. */
    static Node constructionType(Node construction, Node type, List<Node> fields, Environment caller, ParentMap parents) {
        Node declaration = type.target();
        if (declaration == null || declaration.children("typeParameters").isEmpty() || !type.children("typeArguments").isEmpty()) return type;
        if (declaration.child("superType") != null) {
            throw new RuntimeError("Cannot infer type arguments of an inheriting class; provide explicit type arguments");
        }
        Node signature = new Signature(declaration, fields);
        Map<Node, Node> inferred = new TypeInference(parents).arguments(new Construction(construction, signature), caller, 0);
        List<Node> arguments = new ArrayList<>();
        for (Node parameter : declaration.children("typeParameters")) arguments.add(inferred.get(parameter));
        return TypeArguments.instantiate(type.kind(), declaration, arguments);
    }

    private record Signature(Node declaration, List<Node> fields) implements Node {
        public String kind() { return "FunctionDeclaration"; }
        public Node target() { return null; }
        public String property(String name) { return null; }
        public List<Node> children(String name) {
            return "typeParameters".equals(name) ? declaration.children(name) : "params".equals(name) ? fields : List.of();
        }
    }

    private record Construction(Node construction, Node target) implements Node {
        public String kind() { return "FunctionCall"; }
        public String property(String name) { return null; }
        public List<Node> children(String name) { return "arguments".equals(name) ? construction.children(name) : List.of(); }
    }

    /** Type arguments of a generic method; the receiver's bindings are already known. */
    static Map<Node, Node> methodArguments(Node call, Map<Node, Node> receiver, Environment caller, ParentMap parents) {
        TypeInference inference = new TypeInference(parents);
        inference.fixed = receiver;
        return inference.arguments(call, caller, 0);
    }

    /**
     * What some of the arguments and, where they leave something open, the expected result tell about the type
     * parameters. Null among the values stands for one that is not known yet.
     */
    static Map<Node, Node> known(List<Node> parameters, List<Node> formals, List<Node> values, Node pattern, Node expected,
            Map<Node, Node> receiver, Environment caller, ParentMap parents) {
        TypeInference inference = new TypeInference(parents);
        inference.fixed = receiver;
        Map<Node, Node> inferred = new IdentityHashMap<>();
        for (int i = 0; i < formals.size(); i++) {
            if (values.get(i) == null) continue;
            Node type = ((SourceNode) values.get(i)).type;
            inference.match(formals.get(i), type != null ? type : inference.expression(values.get(i), caller, 1), parameters, inferred, caller, 1);
        }
        if (inferred.size() < parameters.size() && pattern != null && expected != null) {
            if ("NullableType".equals(expected.kind()) && !"NullableType".equals(pattern.kind())) expected = expected.child("baseType");
            inference.match(pattern, expected, parameters, inferred, caller, 1);
        }
        return inferred;
    }

    static Node typeOf(Node expression, Environment caller, ParentMap parents, int depth) {
        return new TypeInference(parents).expression(expression, caller, depth);
    }

    private Map<Node, Node> arguments(Node call, Environment caller, int depth) {
        limit(depth);
        Node function = call.target();
        if (function == null) throw new RuntimeError("Unresolved generic function");
        List<Node> parameters = function.children("typeParameters");
        if (!call.children("typeArguments").isEmpty()) {
            return TypeArguments.bind(parameters, call.children("typeArguments"), caller);
        }
        if (parameters.isEmpty()) throw new RuntimeError("Target has no type parameters");
        List<Node> formals = function.children("params");
        // aligned with the parameters; an omitted parameter with a default is null
        List<Node> values = inParameterOrder(call.children("arguments"), formals);
        Map<Node, Node> inferred = new IdentityHashMap<>();
        List<Integer> postponed = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            Node value = values.get(i);
            if (value == null) continue;
            if ("FunctionLambdaExpression".equals(value.kind()) && value.child("type") == null
                    && value.child("implementation") != null
                    && value.child("implementation").children("params").stream().anyMatch(p -> p.child("typeAnnotation") == null)) {
                postponed.add(i);
            } else {
                match(formals.get(i).child("typeAnnotation"), expression(value, caller, depth + 1),
                        parameters, inferred, caller, depth + 1);
            }
        }
        while (!postponed.isEmpty()) {
            boolean progress = false;
            for (var iterator = postponed.iterator(); iterator.hasNext();) {
                int index = iterator.next();
                Node lambda = values.get(index), pattern = formals.get(index).child("typeAnnotation");
                Node context = lambdaContext(pattern, lambda, parameters, inferred, caller, depth + 1);
                if (context == null) continue;
                Environment argumentEnvironment = new Environment(caller);
                argumentEnvironment.bindContextualTypes(Map.of(lambda, context));
                match(pattern, FunctionTypes.signature(lambda, argumentEnvironment, parents, depth + 1),
                        parameters, inferred, caller, depth + 1);
                iterator.remove(); progress = true;
            }
            if (!progress) throw new RuntimeError("Cannot infer lambda parameter type; add annotations or explicit type arguments");
        }
        // what the arguments leave open may be fixed by the type the result is expected to have
        if (inferred.size() < parameters.size() && Set.of("FunctionCall", "GenericFunctionCall").contains(call.kind())) {
            Node expected = expectedResult(call, caller);
            Node pattern = function.child("returnType");
            if (expected != null && pattern != null) {
                if ("NullableType".equals(expected.kind()) && !"NullableType".equals(pattern.kind())) expected = expected.child("baseType");
                match(pattern, expected, parameters, inferred, caller, depth + 1);
            }
        }
        List<Node> actual = new ArrayList<>();
        for (Node parameter : parameters) {
            Node type = inferred.get(parameter);
            if (type == null) throw new RuntimeError("Cannot infer type argument; provide explicit type arguments");
            actual.add(type);
        }
        return TypeArguments.bind(parameters, actual, caller);
    }

    /** The declared type of wherever a call's value goes: a variable, assignment, parameter or result. */
    private Node expectedResult(Node call, Environment caller) {
        Node parent = parents.get(call);
        if (parent == null) return null;
        Node type = null;
        if (Set.of("VariableDeclaration", "MutableVariableDeclaration").contains(parent.kind()) && parent.child("value") == call) {
            type = parent.child("typeAnnotation");
        } else if ("ReturnStatement".equals(parent.kind())) {
            Node owner = ObjectSupport.returnsFrom(parent, parents);
            if (owner != null) type = owner.child("returnType");
        } else if (ObjectSupport.callable(parent) && parent.child("expressionBody") == call) type = parent.child("returnType");
        else if ("AssignmentStatement".equals(parent.kind()) && parent.child("value") == call) {
            Node target = parent.child("target");
            if (target != null && target.target() != null) type = target.target().child("typeAnnotation");
        } else if ("NamedArgument".equals(parent.kind())) {
            if (parent.target() != null && argumentOfPlainCall(parents.get(parent))) type = parent.target().child("typeAnnotation");
        } else if (argumentOfPlainCall(parent)) {
            int position = parent.children("arguments").indexOf(call);
            List<Node> formals = parent.target().children("params");
            if (position >= 0 && position < formals.size()) type = formals.get(position).child("typeAnnotation");
        }
        return type == null ? null : caller.resolveType(type);
    }

    /** A callee with its own type parameters cannot say what its arguments are expected to be. */
    private static boolean argumentOfPlainCall(Node call) {
        return call != null && "FunctionCall".equals(call.kind()) && call.target() != null
                && call.target().children("typeParameters").isEmpty();
    }

    /** Aligns positional-then-named arguments with the parameters, without evaluating them. */
    private static List<Node> inParameterOrder(List<Node> arguments, List<Node> formals) {
        if (arguments.size() > formals.size()) throw new RuntimeError("Generic value argument count mismatch");
        Node[] ordered = new Node[formals.size()];
        boolean named = false;
        for (int i = 0; i < arguments.size(); i++) {
            Node argument = arguments.get(i);
            int position = i;
            if ("NamedArgument".equals(argument.kind())) {
                named = true;
                position = formals.indexOf(argument.target());
                argument = argument.child("value");
            } else if (named) {
                throw new RuntimeError("Positional argument after named argument");
            }
            if (position < 0 || argument == null || ordered[position] != null) {
                throw new RuntimeError("Duplicate or unknown named argument");
            }
            ordered[position] = argument;
        }
        for (int i = 0; i < ordered.length; i++) {
            if (ordered[i] == null && formals.get(i).child("defaultValue") == null) {
                throw new RuntimeError("Generic value argument count mismatch");
            }
        }
        return Arrays.asList(ordered);
    }

    private Node lambdaContext(Node pattern, Node lambda, List<Node> parameters,
                                      Map<Node, Node> inferred, Environment caller, int depth) {
        limit(depth);
        if (pattern == null) return null;
        if ("NullableType".equals(pattern.kind())) pattern = pattern.child("baseType");
        if (pattern != null && "TypeParameterType".equals(pattern.kind())) pattern = partial(pattern, parameters, inferred, caller, depth + 1);
        if (pattern == null || !"FunctionType".equals(pattern.kind())) return null;
        Node implementation = lambda.child("implementation");
        List<Node> inputs = new ArrayList<>(), formalInputs = pattern.children("parameterTypes");
        if (formalInputs.size() != implementation.children("params").size()) throw new RuntimeError("Function lambda parameter count mismatch");
        for (int i = 0; i < formalInputs.size(); i++) {
            Node type = partial(formalInputs.get(i), parameters, inferred, caller, depth + 1);
            if (type == null) type = caller.resolveType(implementation.children("params").get(i).child("typeAnnotation"));
            if (type == null) return null;
            inputs.add(type);
        }
        Node result = partial(pattern.child("returnType"), parameters, inferred, caller, depth + 1);
        if (result == null) {
            if (implementation.child("expressionBody") == null && implementation.child("returnType") == null) return null;
            result = wrapper("NullableType", "baseType", scalar("AnyType"));
        }
        return FunctionTypes.of(inputs, result);
    }

    private Node partial(Node type, List<Node> parameters, Map<Node, Node> inferred, Environment caller, int depth) {
        limit(depth);
        if (type == null) return null;
        if ("TypeParameterType".equals(type.kind())) {
            if (fixed.containsKey(type.target())) return fixed.get(type.target());
            if (!parameters.contains(type.target())) throw new RuntimeError("Foreign type parameter in signature");
            Node value = inferred.get(type.target());
            return value == null ? null : caller.resolveType(value);
        }
        if ("ArrayType".equals(type.kind()) || "NullableType".equals(type.kind())) {
            String role = "ArrayType".equals(type.kind()) ? "elementType" : "baseType";
            Node child = partial(type.child(role), parameters, inferred, caller, depth + 1);
            if (child == null) return null;
            if ("NullableType".equals(type.kind()) && "NullableType".equals(child.kind())) return child;
            return wrapper(type.kind(), role, child);
        }
        if ("FunctionType".equals(type.kind())) {
            List<Node> inputs = new ArrayList<>();
            for (Node input : type.children("parameterTypes")) {
                Node child = partial(input, parameters, inferred, caller, depth + 1);
                if (child == null) return null;
                inputs.add(child);
            }
            Node result = partial(type.child("returnType"), parameters, inferred, caller, depth + 1);
            return result == null ? null : FunctionTypes.of(inputs, result);
        }
        return type;
    }

    private void match(Node pattern, Node actual, List<Node> parameters,
                              Map<Node, Node> inferred, Environment caller, int depth) {
        limit(depth);
        if (pattern == null) throw new RuntimeError("Missing generic parameter type");
        if (actual == null) return; // An empty array contributes no element constraint.
        if ("TypeParameterType".equals(pattern.kind())) {
            if (fixed.containsKey(pattern.target())) return; // checked against the substituted type later
            if (!parameters.contains(pattern.target())) throw new RuntimeError("Foreign type parameter in signature");
            if (incomplete(actual, 0)) return;
            Node previous = inferred.putIfAbsent(pattern.target(), actual);
            if (previous != null && !ObjectSupport.sameType(caller.resolveType(previous), caller.resolveType(actual))) {
                throw new RuntimeError("Conflicting inferred type arguments");
            }
            return;
        }
        if ("FunctionType".equals(pattern.kind()) && "FunctionType".equals(actual.kind())) {
            List<Node> formalInputs = pattern.children("parameterTypes"), actualInputs = actual.children("parameterTypes");
            if (formalInputs.size() != actualInputs.size()) throw new RuntimeError("Function type argument count mismatch");
            for (int i = 0; i < formalInputs.size(); i++) {
                match(formalInputs.get(i), actualInputs.get(i), parameters, inferred, caller, depth + 1);
            }
            match(pattern.child("returnType"), actual.child("returnType"), parameters, inferred, caller, depth + 1);
        } else if ("NullableType".equals(pattern.kind())) {
            match(pattern.child("baseType"), "NullableType".equals(actual.kind()) ? actual.child("baseType") : actual,
                    parameters, inferred, caller, depth + 1);
        } else if ("ArrayType".equals(pattern.kind()) && "ArrayType".equals(actual.kind())) {
            match(pattern.child("elementType"), actual.child("elementType"), parameters, inferred, caller, depth + 1);
        } else if ("ResultType".equals(pattern.kind()) && "ResultType".equals(actual.kind())) {
            List<Node> formalArguments = pattern.children("typeArguments"), actualArguments = actual.children("typeArguments");
            for (int i = 0; i < Math.min(formalArguments.size(), actualArguments.size()); i++) {
                if ("NothingType".equals(actualArguments.get(i).kind())) continue;
                match(formalArguments.get(i), actualArguments.get(i), parameters, inferred, caller, depth + 1);
            }
        } else if ("EnumType".equals(pattern.kind()) && "EnumType".equals(actual.kind()) && pattern.target() == actual.target()) {
            List<Node> formalArguments = pattern.children("typeArguments"), actualArguments = actual.children("typeArguments");
            for (int i = 0; i < Math.min(formalArguments.size(), actualArguments.size()); i++) {
                match(formalArguments.get(i), actualArguments.get(i), parameters, inferred, caller, depth + 1);
            }
        } else if (("RecordType".equals(pattern.kind()) || "ClassType".equals(pattern.kind())) && pattern.kind().equals(actual.kind())
                && actual.target() != null && ObjectSupport.lineage(actual.target()).contains(pattern.target())
                || "InterfaceType".equals(pattern.kind()) && actual.target() != null
                && (actual.target() == pattern.target() || ObjectSupport.interfaces(actual.target()).contains(pattern.target()))) {
            List<Node> formalArguments = pattern.children("typeArguments"), actualArguments = actual.children("typeArguments");
            if (actual.target() != pattern.target()) {
                actualArguments = ObjectSupport.argumentsFor(actual.target(),
                        actualArguments.stream().map(caller::resolveType).toList(), pattern.target());
            }
            for (int i = 0; i < Math.min(formalArguments.size(), actualArguments.size()); i++) {
                match(formalArguments.get(i), actualArguments.get(i), parameters, inferred, caller, depth + 1);
            }
        }
        // Closed portions of the signature are checked by the normal call evaluator.
    }

    /** An element of an empty array, for example, has no type to go on with. */
    static Node known(Node type) {
        if (type == null) throw new RuntimeError("Cannot infer expression type; provide explicit type arguments");
        return type;
    }

    private static int dimensions(Node type) {
        int count = 0;
        for (; type != null && "ArrayType".equals(type.kind()) && count < 64; type = type.child("elementType")) count++;
        return count;
    }

    private Node expression(Node expression, Environment caller, int depth) {
        limit(depth);
        if (expression == null) throw new RuntimeError("Missing expression for type inference");
        return switch (expression.kind()) {
            case "MaskExpression", "MaskNot" -> expression.child("resultType");
            case "StringChars" -> wrapper("ArrayType", "elementType", scalar("StringType"));
            case "ArrayFlatten", "ArrayReshape", "ArrayAggregate", "ArraySelect", "ArrayColumn", "ArrayExtra" -> expression.child("resultType");
            case "IntLiteral" -> scalar("IntType");
            case "LongLiteral" -> scalar("LongType");
            case "StringLiteral", "StringTemplate" -> scalar("StringType");
            case "DoubleLiteral" -> scalar("DoubleType");
            case "UnitLiteral" -> scalar("UnitType");
            case "NumberOperation" -> {
                if (expression.child("resultType") != null) yield expression.child("resultType");
                String operation = expression.property("operation");
                if (operation.equals("toLong")) yield scalar("LongType");
                Node operand = known(caller.resolveType(expression(expression.child("operand"), caller, depth + 1)));
                if ("LongType".equals(operand.kind())) {
                    yield scalar(operation.equals("toDouble") ? "DoubleType" : operation.equals("abs") ? "LongType" : "IntType");
                }
                yield scalar(Set.of("toInt", "floor", "ceil", "round").contains(operation) ? "IntType" : "DoubleType");
            }
            case "ComparisonExpression" -> expression.child("resultType") != null
                    ? expression.child("resultType") : scalar("BoolType");
            case "BoolLiteral", "StringComparisonExpression", "BoolComparisonExpression",
                 "LogicalBinaryExpression", "LogicalNotExpression", "TypeTestExpression", "InExpression",
                 "NullCheckExpression" -> scalar("BoolType");
            case "VariableReference" -> {
                Node declaration = expression.target();
                if (declaration == null) throw new RuntimeError("Unresolved variable in type inference");
                Node narrowed = refinedType(expression);
                Node annotation = narrowed != NON_NULL && narrowed != null ? narrowed : declaration.child("typeAnnotation");
                if (annotation == null && "Parameter".equals(declaration.kind())) {
                    annotation = FunctionTypes.parameterType(declaration, caller, parents, depth + 1);
                }
                Node declared = annotation != null ? annotation : expression(declaration.child("value"), caller, depth + 1);
                // `x != null` (or the failure of `x == null`) removes the nullable wrapper.
                yield narrowed == NON_NULL && declared != null && "NullableType".equals(declared.kind()) ? declared.child("baseType") : declared;
            }
            case "ClassConstruction", "RecordConstruction" -> {
                Node type = caller.resolveType(expression.child("type"));
                Node declaration = type == null ? null : type.target();
                if (declaration == null || declaration.children("typeParameters").isEmpty() || !type.children("typeArguments").isEmpty()) yield type;
                List<Node> fields = "ClassConstruction".equals(expression.kind()) ? ObjectSupport.fields(declaration) : declaration.children("fields");
                yield constructionType(expression, type, fields, caller, parents);
            }
            case "CheckedCastExpression", "NullLiteral", "LambdaExpression" -> expression.child("type");
            case "FunctionCall", "PipelineCall", "MethodCall" -> {
                if (expression.target() == null) throw new RuntimeError("Unresolved call in type inference");
                if (!"MethodCall".equals(expression.kind()) && !expression.target().children("typeParameters").isEmpty()) {
                    Environment instantiated = new Environment(caller);
                    instantiated.bindTypes(arguments(expression, caller, depth + 1));
                    yield instantiated.resolveType(expression.target().child("returnType"));
                }
                if ("MethodCall".equals(expression.kind()) && !expression.target().children("typeParameters").isEmpty()) {
                    yield methodResult(expression, caller, depth);
                }
                if ("MethodCall".equals(expression.kind())) yield memberType(expression, expression.target().child("returnType"), caller, depth);
                yield expression.target().child("returnType");
            }
            case "GenericFunctionCall" -> {
                Environment instantiated = new Environment(caller);
                instantiated.bindTypes(arguments(expression, caller, depth + 1));
                yield instantiated.resolveType(expression.target().child("returnType"));
            }
            case "SafeMethodCall" -> {
                if (expression.target() == null) throw new RuntimeError("Unresolved safe method call");
                Node result = !expression.target().children("typeParameters").isEmpty()
                        ? methodResult(expression, caller, depth)
                        : caller.resolveType(memberType(expression, expression.target().child("returnType"), caller, depth));
                yield result != null && !"NullableType".equals(result.kind())
                        ? wrapper("NullableType", "baseType", result) : result;
            }
            case "FunctionLambdaExpression" -> FunctionTypes.signature(expression, caller, parents, depth + 1);
            case "FunctionReference" -> FunctionTypes.reference(expression.target());
            case "MethodReference", "SafeMethodReference" -> methodReferenceType(expression, caller, depth);
            case "UnboundMethodReference" -> unboundReferenceType(expression, caller, depth);
            case "EnumValue", "EnumMatch" -> caller.resolveType(expression.child("type"));
            case "FunctionValueCall", "SafeFunctionValueCall" -> {
                Node function = caller.resolveType(expression(expression.child("function"), caller, depth + 1));
                boolean safe = "SafeFunctionValueCall".equals(expression.kind());
                if (safe && function != null && "NullableType".equals(function.kind())) function = function.child("baseType");
                if (function == null || !"FunctionType".equals(function.kind())) throw new RuntimeError("Expected function type");
                Node result = function.child("returnType");
                yield safe && result != null && !"NullableType".equals(result.kind())
                        ? wrapper("NullableType", "baseType", result) : result;
            }
            case "ArrayLiteral" -> {
                Node element = null;
                for (Node value : expression.children("elements")) {
                    Node next = expression(value, caller, depth + 1);
                    if (element == null) element = next;
                    else if (!ObjectSupport.sameType(caller.resolveType(element), caller.resolveType(next))) {
                        Node before = caller.resolveType(element), after = caller.resolveType(next);
                        // elements of other kinds must have the same type when the program runs
                        element = expression instanceof SourceNode && result(before) && result(after) ? common(before, after) : null;
                        if (element == null) throw new RuntimeError("Conflicting array element types during inference");
                    }
                }
                yield wrapper("ArrayType", "elementType", element);
            }
            case "BinaryExpression" -> {
                Node left = expression(expression.child("left"), caller, depth + 1);
                String kind = known(caller.resolveType(left)).kind();
                if (expression.property("broadcast") != null) {
                    // the operand with more dimensions gives the shape
                    Node right = expression(expression.child("right"), caller, depth + 1);
                    if (dimensions(caller.resolveType(right)) > dimensions(caller.resolveType(left))) yield right;
                }
                if ("ArrayType".equals(kind)) yield left;
                yield "DoubleType".equals(kind) || "LongType".equals(kind) ? left : scalar("IntType");
            }
            case "RemainderExpression", "NegateExpression" -> {
                Node first = expression(expression.child("NegateExpression".equals(expression.kind()) ? "operand" : "left"),
                        caller, depth + 1);
                String kind = known(caller.resolveType(first)).kind();
                if ("ArrayType".equals(kind)) yield first;
                yield scalar("DoubleType".equals(kind) ? "DoubleType" : "LongType".equals(kind) ? "LongType" : "IntType");
            }
            case "ArrayNumeric" -> expression.child("resultType");
            case "ArrayReduction" -> scalar(expression.property("element") != null ? expression.property("element") : "IntType");
            case "ArrayLength", "ArraySize", "ArrayIndexOf", "StringLength", "IntAbsolute", "IntSign" -> scalar("IntType");
            case "StringTrim", "StringLowercase", "StringUppercase", "ToStringExpression",
                 "StringConcatenation", "StringRemovePrefix", "StringRemoveSuffix", "StringRepeat", "ArrayJoin" -> scalar("StringType");
            case "StringSplit" -> wrapper("ArrayType", "elementType", scalar("StringType"));
            case "StringIsBlank", "StringStartsWith", "StringEndsWith", "StringContains" -> scalar("BoolType");
            case "ArrayMap" -> {
                Node function = known(expression(expression.child("function"), caller, depth + 1));
                yield wrapper("ArrayType", "elementType", function.child("returnType"));
            }
            case "ArrayAny", "ArrayAll" -> scalar("BoolType");
            case "ArrayFold" -> expression(expression.child("initial"), caller, depth + 1);
            case "ArrayFind" -> {
                Node array = known(caller.resolveType(expression(expression.child("array"), caller, depth + 1)));
                Node element = array.child("elementType");
                yield element != null && "NullableType".equals(element.kind()) ? element : wrapper("NullableType", "baseType", element);
            }
            case "ArrayReverse", "ArrayDistinct", "ArraySorted", "ArrayFilter", "ArrayAppend", "ArrayConcat", "ArrayUpdated", "ArraySlice", "ArrayTranspose" -> expression(operand(expression), caller, depth + 1);
            case "ArrayAccess" -> {
                Node array = known(caller.resolveType(expression(operand(expression), caller, depth + 1)));
                if ("StringType".equals(array.kind())) yield scalar("StringType");
                if (!"ArrayType".equals(array.kind())) throw new RuntimeError("Expected array during type inference");
                Node index = expression.child("index");
                // a range index keeps the array
                if ("RangeExpression".equals(index.kind()) || "IntRangeType".equals(
                        known(caller.resolveType(expression(index, caller, depth + 1))).kind())) yield array;
                yield array.child("elementType");
            }
            case "LetExpression" -> expression(expression.child("expression"), caller, depth + 1);
            case "ConditionalExpression", "IfExpression" -> {
                Node left = expression(expression.child("trueValue"), caller, depth + 1);
                Node right = expression(expression.child("falseValue"), caller, depth + 1);
                Node first = caller.resolveType(left), second = caller.resolveType(right);
                if (ObjectSupport.sameType(first, second)) yield left;
                if (first != null && second != null && expression instanceof SourceNode) {
                    Node both = common(first, second);
                    if (both != null) yield both;
                }
                if (first != null && second != null) {
                    if (TypeRelations.subtype(second, first)) yield left;
                    if (TypeRelations.subtype(first, second)) yield right;
                }
                throw new RuntimeError("Conflicting conditional result types during inference");
            }
            case "AwaitExpression", "ResultMatchExpression", "CollectExpression", "TaskScopeExpression" -> expression.child("resultType");
            case "RecordUpdateExpression" -> expression(expression.child("receiver"), caller, depth + 1);
            case "ThisExpression" -> expression.child("type");
            case "ElvisExpression" -> {
                Node left = caller.resolveType(expression(expression.child("left"), caller, depth + 1));
                if (left == null || !"NullableType".equals(left.kind())) throw new RuntimeError("Elvis requires nullable input");
                yield left.child("baseType");
            }
            case "SuccessExpression", "FailureExpression" -> {
                // the side a constructor does not determine is Nothing, which fits every type
                Node payload = known(expression(expression.child("value"), caller, depth + 1));
                Node nothing = scalar("NothingType");
                boolean success = "SuccessExpression".equals(expression.kind());
                yield result(success ? payload : nothing, success ? nothing : payload);
            }
            case "ResultMap", "ResultMapError", "ResultFlatMap", "ResultUnwrapOr" -> {
                Node operand = caller.resolveType(expression(expression.child("operand"), caller, depth + 1));
                if (operand == null || !"ResultType".equals(operand.kind()) || operand.children("typeArguments").size() != 2) {
                    throw new RuntimeError("Result operations need a Result<T, E> type");
                }
                Node value = operand.children("typeArguments").get(0), error = operand.children("typeArguments").get(1);
                if ("ResultUnwrapOr".equals(expression.kind())) {
                    yield "NothingType".equals(value.kind()) ? expression(expression.child("value"), caller, depth + 1) : value;
                }
                Node function = expression.child("function");
                Node answer = caller.resolveType("FunctionLambdaExpression".equals(function.kind())
                        ? FunctionTypes.signature(function, caller, parents, depth + 1).child("returnType")
                        : known(expression(function, caller, depth + 1)).child("returnType"));
                if (!"ResultFlatMap".equals(expression.kind())) known(answer);
                yield switch (expression.kind()) {
                    case "ResultMap" -> result(answer, error);
                    case "ResultMapError" -> result(value, answer);
                    // the failure stays as it was when the function does not tell it
                    default -> answer != null && "ResultType".equals(answer.kind()) && answer.children("typeArguments").size() == 2
                            && "NothingType".equals(answer.children("typeArguments").get(1).kind())
                            ? result(answer.children("typeArguments").get(0), error) : answer;
                };
            }
            case "TryExpression" -> {
                Node operand = caller.resolveType(expression(expression.child("operand"), caller, depth + 1));
                if (operand == null || !"ResultType".equals(operand.kind()) || operand.children("typeArguments").size() != 2) {
                    throw new RuntimeError("Cannot infer the type of ?; the operand needs a Result<T, E> type");
                }
                yield operand.children("typeArguments").get(0);
            }
            case "AsyncExpression" -> scalar("TaskType");
            case "RangeExpression" -> scalar("IntRangeType");
            case "RecordFieldAccess" -> {
                if (expression.target() == null) throw new RuntimeError("Unresolved field in type inference");
                Node declared = memberType(expression, expression.target().child("typeAnnotation"), caller, depth);
                Node narrowed = refinedType(expression);
                if (narrowed == null) yield declared;
                if (narrowed != NON_NULL) yield narrowed;
                yield declared != null && "NullableType".equals(declared.kind()) ? declared.child("baseType") : declared;
            }
            case "SafeFieldAccess" -> {
                if (expression.target() == null) throw new RuntimeError("Unresolved field in type inference");
                Node field = memberType(expression, expression.target().child("typeAnnotation"), caller, depth);
                yield field != null && "NullableType".equals(field.kind()) ? field : wrapper("NullableType", "baseType", field);
            }
            default -> throw new RuntimeError("Cannot infer expression type; provide explicit type arguments: " + expression.kind());
        };
    }

    /**
     * Method type arguments of a method reference: explicit ones, or inferred from the expected function type.
     * {@code skip} is the number of leading expected parameters that are not method parameters (an unbound receiver).
     */
    static Map<Node, Node> referenceArguments(Node reference, Map<Node, Node> classBindings, Environment caller,
                                              ParentMap parents, int skip, int depth) {
        Node method = reference.target();
        List<Node> parameters = method.children("typeParameters"), explicit = reference.children("typeArguments");
        if (!explicit.isEmpty()) {
            if (explicit.size() != parameters.size()) {
                throw new RuntimeError(parameters.isEmpty() ? "Method has no type parameters" : "Method reference type argument count mismatch");
            }
            return TypeArguments.bind(parameters, explicit, caller);
        }
        if (parameters.isEmpty()) return Map.of();
        Node expected = FunctionTypes.expected(reference, caller, parents, depth + 1);
        List<Node> formals = method.children("params");
        if (expected == null || expected.children("parameterTypes").size() != formals.size() + skip) {
            throw new RuntimeError("Generic method references require explicit type arguments or an expected function type");
        }
        TypeInference inference = new TypeInference(parents);
        inference.fixed = classBindings;
        Map<Node, Node> inferred = new IdentityHashMap<>();
        for (int i = 0; i < formals.size(); i++) {
            inference.match(formals.get(i).child("typeAnnotation"), expected.children("parameterTypes").get(i + skip),
                    parameters, inferred, caller, depth + 1);
        }
        // the result type only fills what the parameters left open, so an unspecified result cannot conflict
        if (inferred.size() < parameters.size()) {
            inference.match(method.child("returnType"), expected.child("returnType"), parameters, inferred, caller, depth + 1);
        }
        List<Node> actual = new ArrayList<>();
        for (Node parameter : parameters) {
            Node type = inferred.get(parameter);
            if (type == null) throw new RuntimeError("Cannot infer type argument; provide explicit type arguments");
            actual.add(type);
        }
        return TypeArguments.bind(parameters, actual, caller);
    }

    /** The function type of a bound method: declared parameter and result types with the receiver's class and the method's type arguments. */
    private Node methodReferenceType(Node reference, Environment caller, int depth) {
        boolean safe = "SafeMethodReference".equals(reference.kind());
        if (reference.target() == null) throw new RuntimeError("Unresolved method reference");
        if (reference.child("receiver") == null) throw new RuntimeError("Missing method reference receiver");
        Node receiver = caller.resolveType(expression(reference.child("receiver"), caller, depth + 1));
        if (receiver != null && "NullableType".equals(receiver.kind())) {
            if (!safe) throw new RuntimeError("Method reference requires a non-null receiver");
            receiver = receiver.child("baseType");
        }
        if (receiver == null || receiver.target() == null) throw new RuntimeError("Cannot infer method reference receiver");
        Node function = referenceSignature(reference, receiver, List.of(), caller, depth);
        return safe ? wrapper("NullableType", "baseType", function) : function;
    }

    /** {@code ::Type.method}: the receiver becomes the first parameter of the function type. */
    private Node unboundReferenceType(Node reference, Environment caller, int depth) {
        if (reference.target() == null) throw new RuntimeError("Unresolved method reference");
        Node owner = caller.resolveType(reference.child("type"));
        if (owner == null || owner.target() == null) throw new RuntimeError("Unbound method reference requires a class, record or interface type");
        return referenceSignature(reference, owner, List.of(owner), caller, depth);
    }

    private Node referenceSignature(Node reference, Node receiver, List<Node> leading, Environment caller, int depth) {
        Node method = reference.target();
        Map<Node, Node> bindings = new IdentityHashMap<>(bindings(receiver.target(),
                receiver.children("typeArguments").stream().map(caller::resolveType).toList()));
        bindings.putAll(referenceArguments(reference, bindings, caller, parents, leading.size(), depth));
        Environment instantiated = new Environment(caller);
        instantiated.bindTypes(bindings);
        List<Node> types = new ArrayList<>(leading);
        for (Node parameter : method.children("params")) {
            if (parameter.child("defaultValue") != null) throw new RuntimeError("Methods with defaults cannot be referenced as values");
            if (parameter.child("typeAnnotation") == null) throw new RuntimeError("Missing parameter type");
            types.add(instantiated.resolveType(parameter.child("typeAnnotation")));
        }
        if (method.child("returnType") == null) throw new RuntimeError("Missing return type");
        return FunctionTypes.of(types, instantiated.resolveType(method.child("returnType")));
    }

    private Node methodResult(Node call, Environment caller, int depth) {
        Node receiver = caller.resolveType(expression(call.child("receiver"), caller, depth + 1));
        if (receiver != null && "NullableType".equals(receiver.kind())) receiver = receiver.child("baseType");
        if (receiver == null || receiver.target() == null) throw new RuntimeError("Cannot infer generic method receiver");
        Map<Node, Node> bindings = new IdentityHashMap<>(bindings(receiver.target(),
                receiver.children("typeArguments").stream().map(caller::resolveType).toList()));
        bindings.putAll(methodArguments(call, bindings, caller, parents));
        Environment instantiated = new Environment(caller);
        instantiated.bindTypes(bindings);
        return instantiated.resolveType(call.target().child("returnType"));
    }

    /**
     * Inside generic code a receiver's arguments may still be type parameters, as in {@code this}; they are
     * substituted as they are, since bounds were checked where the parameters were declared.
     */
    static Map<Node, Node> bindings(Node declaration, List<Node> arguments) {
        List<Node> parameters = declaration.children("typeParameters");
        if (parameters.size() == arguments.size()
                && arguments.stream().anyMatch(a -> TypeArguments.mentionsTypeParameter(a, 0))) {
            Map<Node, Node> result = new java.util.IdentityHashMap<>();
            Environment environment = new Environment(null);
            List<Node> lineage = ObjectSupport.lineage(declaration);
            java.util.Collections.reverse(lineage);
            for (Node each : lineage) {
                pair(result, each, arguments);
                environment.bindTypes(result);
                for (Node type : each.children("interfaces")) {
                    pair(result, type.target(), type.children("typeArguments").stream().map(environment::resolveType).toList());
                }
                Node parent = each.child("superType");
                if (parent != null) arguments = parent.children("typeArguments").stream().map(environment::resolveType).toList();
            }
            return result;
        }
        return ObjectSupport.bindings(declaration, arguments);
    }

    private static void pair(Map<Node, Node> bindings, Node declaration, List<Node> arguments) {
        List<Node> parameters = declaration.children("typeParameters");
        if (parameters.size() != arguments.size()) throw new RuntimeError("Record type argument count mismatch");
        for (int i = 0; i < parameters.size(); i++) bindings.put(parameters.get(i), arguments.get(i));
    }

    /** Substitutes a generic record's type arguments, taken from the receiver's declared type, into a field type. */
    private Node memberType(Node access, Node declared, Environment caller, int depth) {
        if (access.child("receiver") == null) return declared;
        Node record = parents.get(access.target());
        if (record == null || !("RecordDeclaration".equals(record.kind()) || ObjectSupport.isClass(record)
                || ObjectSupport.isInterface(record))
                || record.children("typeParameters").isEmpty()) return declared;
        Node receiver = caller.resolveType(expression(access.child("receiver"), caller, depth + 1));
        if (receiver != null && "NullableType".equals(receiver.kind())) receiver = receiver.child("baseType");
        if (receiver == null || !("RecordType".equals(receiver.kind()) || "ClassType".equals(receiver.kind())
                || "InterfaceType".equals(receiver.kind())) || receiver.target() == null
                || !ObjectSupport.lineage(receiver.target()).contains(record)
                && !ObjectSupport.interfaces(receiver.target()).contains(record)) {
            throw new RuntimeError("Cannot infer generic record field type; provide explicit type arguments");
        }
        Environment instantiated = new Environment(caller);
        instantiated.bindTypes(bindings(receiver.target(),
                receiver.children("typeArguments").stream().map(caller::resolveType).toList()));
        return instantiated.resolveType(declared);
    }

    /** Marks "the declared type without its nullable wrapper" as the narrowed result. */
    private static final Node NON_NULL = new Node() {
        public String kind() { return "NonNull"; }
        public String property(String name) { return null; }
        public java.util.List<Node> children(String role) { return java.util.List.of(); }
        public Node target() { return null; }
    };

    /** Same stable-declaration and branch facts as the MPS variable-reference rule. */
    private Node refinedType(Node reference) {
        Node target = "VariableReference".equals(reference.kind()) ? reference.target() : pathRoot(reference);
        if (target == null || !Set.of("VariableDeclaration", "MutableVariableDeclaration", "Parameter", "ThisExpression")
                .contains(target.kind())) return null;
        // A var is narrowed only where nothing assigns it between the check and the use. One that a function or a
        // lambda assigns is not narrowed at all, because any call may do that.
        List<Node> assignments = "MutableVariableDeclaration".equals(target.kind()) ? parents.assignments(target) : List.of();
        boolean flowVar = !assignments.isEmpty();
        Boolean called = null;
        boolean lambdaCrossed = false, deferCrossed = false;
        boolean nonNull;
        Node child = reference;
        for (int depth = 0; depth < 128; depth++) {
            Node owner = parents.get(child);
            if (owner == null) return null;
            if ("LambdaBody".equals(owner.kind())) lambdaCrossed = true;
            if ("DeferStatement".equals(child.kind())) deferCrossed = true;
            nonNull = false;
            Node tested = null;
            Deque<Node> positive = new ArrayDeque<>(), negative = new ArrayDeque<>();
            if ("Block".equals(owner.kind()) || "File".equals(owner.kind())) {
                List<Node> statements = owner.children("statements");
                int clear = statements.indexOf(child);
                previous:
                for (int i = clear - 1; i >= 0; i--) {
                    Node previous = statements.get(i);
                    boolean given = flowVar && gives(previous, target);
                    if (!given && !"WhenStatement".equals(previous.kind()) && !"IfStatement".equals(previous.kind())) continue;
                    // what it told holds only when nothing between it and here assigns the variable
                    if (flowVar) while (clear > (given ? i + 1 : i)) if (assignedWithin(statements.get(--clear), assignments)) break previous;
                    if (given) {
                        enqueue(positive, previous);
                        break;
                    }
                    if ("WhenStatement".equals(previous.kind())) {
                        // The leading branches that exit tell what held when the statement completed.
                        for (Node branch : previous.children("branches")) {
                            if (!exits(branch.child("body"))) break;
                            enqueue(negative, branch.child("condition"));
                        }
                        continue;
                    }
                    if (exits(previous.child("body"))) enqueue(negative, previous.child("condition"));
                    if (exits(previous.child("elseBody"))) enqueue(positive, previous.child("condition"));
                }
            }
            if ("WhenBranch".equals(owner.kind()) && child == owner.child("body")) enqueue(positive, owner.child("condition"));
            if ("WhenStatement".equals(owner.kind())) {
                List<Node> branches = owner.children("branches");
                int position = branches.indexOf(child);
                int excluded = position >= 0 ? position : child == owner.child("elseBody") ? branches.size() : 0;
                for (int i = 0; i < excluded; i++) enqueue(negative, branches.get(i).child("condition"));
            }
            if ("WhileStatement".equals(owner.kind()) && child == owner.child("body")) enqueue(positive, owner.child("condition"));
            if ("IfStatement".equals(owner.kind())) {
                if (child == owner.child("body")) enqueue(positive, owner.child("condition"));
                if (child == owner.child("elseBody")) enqueue(negative, owner.child("condition"));
            } else if (Set.of("ConditionalExpression", "IfExpression").contains(owner.kind())) {
                if (child == owner.child("trueValue")) enqueue(positive, owner.child("condition"));
                if (child == owner.child("falseValue")) enqueue(negative, owner.child("condition"));
            } else if ("LogicalBinaryExpression".equals(owner.kind()) && child == owner.child("right")) {
                if ("&&".equals(owner.property("operator"))) enqueue(positive, owner.child("left"));
                if ("||".equals(owner.property("operator"))) enqueue(negative, owner.child("left"));
            }
            if (flowVar && !(positive.isEmpty() && negative.isEmpty())) {
                if (called == null) called = assignments.stream().anyMatch(each -> assignedByCall(each, target));
                if (called) return null;
                // a deferred block runs after everything else in the block it belongs to
                if (lambdaCrossed || (deferCrossed ? assignedWithin(owner, assignments)
                        : !undisturbed(child, reference, assignments))) { positive.clear(); negative.clear(); }
            }
            while (!positive.isEmpty() || !negative.isEmpty()) {
                boolean truth = !positive.isEmpty();
                Node condition = (truth ? positive : negative).removeFirst();
                Node present = presentOperand(condition, truth);
                if (present != null && proves(present, reference)) nonNull = true;
                if (truth && "TypeTestExpression".equals(condition.kind())) {
                    Node operand = condition.child("operand");
                    if (operand != null && samePath(reference, operand) && condition.child("type") != null
                            && (tested == null || narrower(condition.child("type"), tested))) tested = condition.child("type");
                } else if ("LogicalNotExpression".equals(condition.kind())) {
                    enqueue(truth ? negative : positive, condition.child("operand"));
                } else if ("LogicalBinaryExpression".equals(condition.kind())
                        && (truth ? "&&" : "||").equals(condition.property("operator"))) {
                    enqueue(truth ? positive : negative, condition.child("left"));
                    enqueue(truth ? positive : negative, condition.child("right"));
                }
            }
            if (tested != null) return tested;
            if (nonNull) return NON_NULL;
            child = owner;
        }
        throw new RuntimeError("Flow type inference nesting limit exceeded");
    }

    /** Whether the statement leaves something other than null in the variable. Only the checker of .ln knows. */
    private static boolean gives(Node statement, Node variable) {
        if (!(statement instanceof SourceNode) || statement.child("target") == null || statement.child("target").target() != variable) return false;
        if ("NullCoalescingAssignment".equals(statement.kind())) return true;
        if (!"AssignmentStatement".equals(statement.kind())) return false;
        Node type = ((SourceNode) statement).node("value").type;
        return type != null && !"NullableType".equals(type.kind());
    }

    /** Of two tests that both hold, the narrower type says more: `a is Any && a is Int`. */
    private static boolean narrower(Node type, Node than) {
        try {
            return TypeRelations.subtype(type, than);
        } catch (RuntimeError undecided) {
            return false;
        }
    }

    /** The expression this condition, known to be true or false, proves to be non-null. */
    private static Node presentOperand(Node condition, boolean truth) {
        switch (condition.kind()) {
            case "AssignmentStatement", "NullCoalescingAssignment" -> {
                return condition.child("target");
            }
            case "NullCheckExpression" -> {
                return "!=".equals(condition.property("operator")) == truth ? condition.child("operand") : null;
            }
            case "TypeTestExpression" -> {
                Node type = condition.child("type");
                return truth && type != null && !"NullableType".equals(type.kind()) ? condition.child("operand") : null;
            }
            case "ComparisonExpression" -> {
                String operator = condition.property("operator");
                if (!(truth && "==".equals(operator) || !truth && "!=".equals(operator))) return null;
                if (literal(condition.child("right"))) return condition.child("left");
                return literal(condition.child("left")) ? condition.child("right") : null;
            }
            default -> {
                return null;
            }
        }
    }

    private static boolean literal(Node node) {
        return node != null && Set.of("IntLiteral", "StringLiteral", "BoolLiteral", "DoubleLiteral").contains(node.kind());
    }

    /**
     * The variable a field path starts from, when every field on the path is immutable; only such a path keeps its
     * value between a check and a later read.
     */
    private static Node pathRoot(Node access) {
        for (int depth = 0; access != null && depth < 128; depth++) {
            if ("VariableReference".equals(access.kind())) return access.target();
            // this never changes, so it can start a path like a val
            if ("ThisExpression".equals(access.kind())) return access;
            if (!"RecordFieldAccess".equals(access.kind()) || access.target() == null
                    || "MutableField".equals(access.target().kind())) return null;
            access = access.child("receiver");
        }
        return null;
    }

    /** Whether {@code candidate} reads the same variable or the same field path as {@code subject}. */
    private static boolean samePath(Node subject, Node candidate) {
        for (int depth = 0; subject != null && candidate != null && depth < 128; depth++) {
            if ("VariableReference".equals(subject.kind())) {
                return "VariableReference".equals(candidate.kind()) && candidate.target() == subject.target();
            }
            if ("ThisExpression".equals(subject.kind())) return "ThisExpression".equals(candidate.kind());
            if (!Set.of("RecordFieldAccess", "SafeFieldAccess").contains(candidate.kind())
                    || candidate.target() != subject.target()) return false;
            subject = subject.child("receiver");
            candidate = candidate.child("receiver");
        }
        return false;
    }

    /** A present result of a safe navigation chain proves that every receiver in the chain is present. */
    private static boolean proves(Node present, Node subject) {
        for (int depth = 0; present != null && depth < 128; depth++) {
            if (samePath(subject, present)) return true;
            switch (present.kind()) {
                case "SafeFieldAccess", "SafeMethodCall", "SafeMethodReference" -> present = present.child("receiver");
                case "SafeFunctionValueCall" -> present = present.child("function");
                // `text?.length`, which the checker writes as `text != null ? text.length : null`
                case "LetExpression" -> present = present.child("variable").child("value");
                case "ConditionalExpression" -> {
                    Node check = present.child("condition"), otherwise = present.child("falseValue");
                    if (check == null || otherwise == null || !"NullCheckExpression".equals(check.kind())
                            || !"!=".equals(check.property("operator")) || !"NullLiteral".equals(otherwise.kind())) return false;
                    present = check.child("operand");
                }
                default -> {
                    return false;
                }
            }
        }
        return false;
    }

    private static boolean result(Node type) { return type != null && "ResultType".equals(type.kind()); }

    private static Node common(Node first, Node second) {
        return common(first, second, (wide, narrow) -> ObjectSupport.sameType(wide, narrow) || TypeRelations.subtype(narrow, wide));
    }

    /** The type that holds the values of both, or null: the sides of a Result that are still open take the other's. */
    static Node common(Node first, Node second, java.util.function.BiPredicate<Node, Node> holds) {
        Node left = "NullableType".equals(first.kind()) ? first.child("baseType") : first;
        Node right = "NullableType".equals(second.kind()) ? second.child("baseType") : second;
        if ("NothingType".equals(first.kind())) return second;
        if ("NothingType".equals(second.kind())) return first;
        if (left != null && right != null && "ResultType".equals(left.kind()) && "ResultType".equals(right.kind())
                && left.children("typeArguments").size() == 2 && right.children("typeArguments").size() == 2) {
            SourceNode result = new SourceNode("ResultType");
            for (int i = 0; i < 2; i++) {
                Node side = common(left.children("typeArguments").get(i), right.children("typeArguments").get(i), holds);
                if (side == null) return null;
                result.add("typeArguments", side);
            }
            return left != first || right != second ? new SourceNode("NullableType").add("baseType", result) : result;
        }
        // the one that can hold the other, such as T? for T and T?
        return holds.test(first, second) ? first : holds.test(second, first) ? second : null;
    }

    /** Whether nothing after the statement with this block runs once the block did; in source files a yield may leave too. */
    private boolean exits(Node block) {
        if (endsWithReturn(block)) return true;
        if (!(block instanceof SourceNode) || !endsWithReturn(block, true)) return false;
        Node owner = block;
        while (owner != null && !Set.of("TaskScopeExpression", "CollectExpression").contains(owner.kind())) owner = parents.get(owner);
        return owner != null && "TaskScopeExpression".equals(owner.kind());
    }

    private static void enqueue(Deque<Node> queue, Node node) {
        if (node != null) queue.addLast(node);
    }

    /** Every path through the block ends in a return. Iterative to match the MPS rule. */
    static boolean endsWithReturn(Node block) { return endsWithReturn(block, false); }

    /** With yields, a yield leaves as well: the block belongs to a taskScope or a case of match. */
    static boolean endsWithReturn(Node block, boolean yields) {
        Deque<Node> blocks = new ArrayDeque<>();
        enqueue(blocks, block);
        if (blocks.isEmpty()) return false;
        for (int visited = 0; !blocks.isEmpty(); visited++) {
            if (visited >= 10_000) throw new RuntimeError("Flow type inference nesting limit exceeded");
            Node current = blocks.removeLast();
            if (!"Block".equals(current.kind())) return false;
            List<Node> statements = current.children("statements");
            if (statements.isEmpty()) return false;
            Node last = statements.get(statements.size() - 1);
            if (Set.of("ReturnStatement", "BreakStatement", "ContinueStatement").contains(last.kind())
                    || yields && "YieldStatement".equals(last.kind())) continue;
            List<Node> exits = new ArrayList<>();
            if ("IfStatement".equals(last.kind())) {
                exits.add(last.child("body"));
                exits.add(last.child("elseBody"));
            } else if ("WhenStatement".equals(last.kind())) {
                exits.add(last.child("elseBody"));
                for (Node branch : last.children("branches")) exits.add(branch.child("body"));
            } else if ("MatchStatement".equals(last.kind())) {
                if (last.child("elseBody") != null) exits.add(last.child("elseBody"));
                for (Node matchCase : last.children("cases")) exits.add(matchCase.child("body"));
            } else {
                return false;
            }
            for (Node exit : exits) {
                if (exit == null) return false;
                blocks.addLast(exit);
            }
        }
        return true;
    }

    private boolean within(Node node, Node region) {
        for (int steps = 0; node != null && steps < 256; steps++, node = parents.get(node)) if (node == region) return true;
        return false;
    }

    private boolean assignedWithin(Node region, List<Node> assignments) {
        return assignments.stream().anyMatch(each -> within(each, region));
    }

    /** Whether no assignment in the region may happen between the beginning of the region and the use in it. */
    private boolean undisturbed(Node region, Node use, List<Node> assignments) {
        for (Node assignment : assignments) {
            if (!within(assignment, region)) continue;
            Node below = use, common = use;
            // the innermost node with both of them, and the part of it that holds the use
            while (!within(assignment, common)) {
                below = common;
                common = parents.get(common);
            }
            // an enclosing loop comes back to the use after the assignment, but not to what it goes through
            boolean once = "ForStatement".equals(common.kind()) && below == common.child("iterable");
            for (Node at = common; ; at = parents.get(at)) {
                if (Set.of("WhileStatement", "DoWhileStatement", "ForStatement").contains(at.kind()) && !(once && at == common)) return false;
                if (at == region) break;
            }
            // the value is computed before it is assigned; a condition comes first, and only one branch follows
            if (common == assignment || once || BRANCHING.contains(common.kind())) continue;
            if (!"Block".equals(common.kind())) return false;
            for (Node statement : common.children("statements")) {
                if (statement == below) break;
                if (within(assignment, statement)) return false;
            }
        }
        return true;
    }

    private static final Set<String> BRANCHING = Set.of("IfStatement", "WhenStatement", "WhenBranch", "MatchStatement", "EnumCase",
            "ConditionalExpression", "IfExpression");

    private boolean assignedByCall(Node assignment, Node declaration) {
        Node home = parents.get(declaration);
        for (Node at = assignment; at != null && at != home; at = parents.get(at)) if (ObjectSupport.callable(at)) return true;
        return false;
    }

    private static Node operand(Node expression) {
        Node array = expression.child("array");
        return array != null ? array : expression.child("operand");
    }

    static boolean incomplete(Node type, int depth) {
        limit(depth);
        if (type == null) return true;
        return switch (type.kind()) {
            case "FunctionType" -> type.children("parameterTypes").stream().anyMatch(t -> incomplete(t, depth + 1))
                    || incomplete(type.child("returnType"), depth + 1);
            case "ArrayType" -> incomplete(type.child("elementType"), depth + 1);
            case "NullableType" -> incomplete(type.child("baseType"), depth + 1);
            default -> false;
        };
    }

    private static void limit(int depth) {
        if (depth >= 128) throw new RuntimeError("Type inference nesting limit exceeded");
    }
}
