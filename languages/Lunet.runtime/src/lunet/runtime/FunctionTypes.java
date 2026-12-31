package lunet.runtime;

import java.util.*;

/** Structural function signatures; declaration and captured-environment identities stay intact. */
final class FunctionTypes {
    private FunctionTypes() {}

    private record Signature(List<Node> parameters, Node result) implements Node {
        Signature { parameters = List.copyOf(parameters); }
        public String kind() { return "FunctionType"; }
        public String property(String name) { return null; }
        public Node target() { return null; }
        public List<Node> children(String role) {
            return switch (role) {
                case "parameterTypes" -> parameters;
                case "returnType" -> result == null ? List.of() : List.of(result);
                default -> List.of();
            };
        }
    }

    static Node of(List<Node> parameters, Node result) { return new Signature(parameters, result); }

    /** The type of a reference to a plain function: its declared parameter and result types. */
    static Node reference(Node function) {
        if (!function.children("typeParameters").isEmpty()) throw new RuntimeError("Generic functions cannot be referenced as values");
        List<Node> types = new ArrayList<>();
        for (Node parameter : function.children("params")) {
            if (parameter.child("defaultValue") != null) throw new RuntimeError("Functions with defaults cannot be referenced as values");
            if (parameter.child("typeAnnotation") == null) throw new RuntimeError("Missing parameter type");
            types.add(parameter.child("typeAnnotation"));
        }
        if (function.child("returnType") == null) throw new RuntimeError("Missing return type");
        Node signature = of(types, function.child("returnType"));
        TypeArguments.requireClosed(signature, 0);
        return signature;
    }

    static Node signature(Node lambda, Environment env, Map<Node, Node> parents, int depth) {
        limit(depth);
        Node implementation = lambda.child("implementation");
        if (implementation == null) throw new RuntimeError("Missing function lambda implementation");
        Node expected = expected(lambda, env, parents, depth + 1);
        if (expected != null && !"FunctionType".equals(expected.kind())) {
            throw new RuntimeError("Function lambda requires a function type");
        }
        List<Node> params = implementation.children("params"), types = new ArrayList<>();
        if (expected != null && expected.children("parameterTypes").size() != params.size()) {
            throw new RuntimeError("Function lambda parameter count mismatch");
        }
        for (int i = 0; i < params.size(); i++) {
            Node annotation = params.get(i).child("typeAnnotation");
            if (annotation == null && expected != null) annotation = expected.children("parameterTypes").get(i);
            if (annotation == null) throw new RuntimeError("Cannot infer lambda parameter type; add a function type or annotation");
            types.add(env.resolveType(annotation));
        }
        Environment signatureEnvironment = new Environment(env);
        Map<Node, Node> parameterTypes = new IdentityHashMap<>();
        for (int i = 0; i < params.size(); i++) parameterTypes.put(params.get(i), types.get(i));
        signatureEnvironment.bindContextualTypes(parameterTypes);
        Node result = implementation.child("returnType");
        if (result == null && implementation.child("expressionBody") != null) {
            result = TypeInference.typeOf(implementation.child("expressionBody"), signatureEnvironment, parents, depth + 1);
            if (expected != null && TypeInference.incomplete(result, depth + 1)) result = expected.child("returnType");
        }
        if (result == null && expected != null) result = expected.child("returnType");
        if (result == null) throw new RuntimeError("Cannot infer block lambda return type; add a function type or annotation");
        Node signature = of(types, env.resolveType(result));
        TypeArguments.requireClosed(signature, 0);
        if (expected != null && !TypeRelations.subtype(signature, expected)) {
            throw new RuntimeError("Function lambda signature mismatch");
        }
        return signature;
    }

    static Node expected(Node lambda, Environment env, Map<Node, Node> parents, int depth) {
        limit(depth);
        // the "type" child of an unbound method reference names the receiver, not the expected function type
        Node type = lambda.kind().endsWith("MethodReference") ? null : lambda.child("type");
        if (type != null) return env.resolveType(type);
        type = env.contextualType(lambda);
        if (type != null) {
            type = env.resolveType(type);
            if ("NullableType".equals(type.kind())) type = type.child("baseType");
            return type != null && "FunctionType".equals(type.kind()) ? type : null;
        }
        Node parent = parents.get(lambda);
        if (parent == null) return null;
        if (Set.of("VariableDeclaration", "MutableVariableDeclaration").contains(parent.kind())
                && parent.child("value") == lambda) type = parent.child("typeAnnotation");
        else if (Set.of("FunctionCall", "MethodCall", "SafeMethodCall", "GenericFunctionCall").contains(parent.kind()) && parent.target() != null) {
            if (!parent.target().children("typeParameters").isEmpty() && parent.children("typeArguments").isEmpty()) return null;
            int index = parent.children("arguments").indexOf(lambda);
            if (index >= 0 && index < parent.target().children("params").size()) {
                type = parent.target().children("params").get(index).child("typeAnnotation");
                if (!parent.children("typeArguments").isEmpty()) {
                    Environment instantiated = new Environment(env);
                    instantiated.bindTypes(TypeArguments.bind(parent.target().children("typeParameters"), parent.children("typeArguments"), env));
                    return instantiated.resolveType(type);
                }
            }
        } else if (Set.of("FunctionValueCall", "SafeFunctionValueCall").contains(parent.kind())) {
            Node function = env.resolveType(TypeInference.typeOf(parent.child("function"), env, parents, depth + 1));
            if ("SafeFunctionValueCall".equals(parent.kind()) && function != null && "NullableType".equals(function.kind())) {
                function = function.child("baseType");
            }
            int index = parent.children("arguments").indexOf(lambda);
            if (function != null && "FunctionType".equals(function.kind()) && index >= 0
                    && index < function.children("parameterTypes").size()) type = function.children("parameterTypes").get(index);
        } else if (Set.of("ResultMap", "ResultMapError", "ResultFlatMap").contains(parent.kind())
                && parent.child("function") == lambda) {
            Node operand = env.resolveType(TypeInference.typeOf(parent.child("operand"), env, parents, depth + 1));
            if (operand != null && "ResultType".equals(operand.kind()) && operand.children("typeArguments").size() == 2) {
                Node input = operand.children("typeArguments").get("ResultMapError".equals(parent.kind()) ? 1 : 0);
                // the body decides the result type
                return of(List.of(env.resolveType(input)), TypeInference.nullableAny());
            }
        } else if (Set.of("ArrayMap", "ArrayFilter", "ArrayAny", "ArrayAll", "ArrayFind", "ArrayFold", "ArrayExtra")
                .contains(parent.kind()) && parent.child("function") == lambda) {
            Node array = env.resolveType(TypeInference.typeOf(parent.child("array"), env, parents, depth + 1));
            Node element = array == null ? null : array.child("elementType");
            if (element != null) {
                if ("ArrayFold".equals(parent.kind())) {
                    Node accumulator = env.resolveType(TypeInference.typeOf(parent.child("initial"), env, parents, depth + 1));
                    return of(List.of(accumulator, env.resolveType(element)), accumulator);
                }
                String operation = "ArrayExtra".equals(parent.kind()) ? parent.property("operation") : null;
                if ("reduce".equals(operation)) {
                    Node item = env.resolveType(element);
                    return of(List.of(item, item), item);
                }
                // map and sortedBy infer their result from the body; the others require Bool
                Node result = "ArrayMap".equals(parent.kind()) || "sortedBy".equals(operation)
                        ? TypeInference.nullableAny() : TypeInference.named("BoolType");
                return of(List.of(env.resolveType(element)), result);
            }
        } else if ("ReturnStatement".equals(parent.kind())) {
            for (Node owner = parents.get(parent); owner != null; owner = parents.get(owner)) {
                if (ObjectSupport.callable(owner)) { type = owner.child("returnType"); break; }
            }
        } else if (ObjectSupport.callable(parent) && parent.child("expressionBody") == lambda) type = parent.child("returnType");
        if (type != null && "NullableType".equals(type.kind())) type = type.child("baseType");
        type = env.resolveType(type);
        return type != null && "FunctionType".equals(type.kind()) ? type : null;
    }

    static Node parameterType(Node parameter, Environment env, Map<Node, Node> parents, int depth) {
        limit(depth);
        Node contextual = env.contextualType(parameter);
        if (contextual != null) return contextual;
        Node body = parents.get(parameter), lambda = body == null ? null : parents.get(body);
        if (lambda == null) return null;
        int index = body.children("params").indexOf(parameter);
        if (index < 0) return null;
        if ("FunctionLambdaExpression".equals(lambda.kind())) {
            Node expected = expected(lambda, env, parents, depth + 1);
            if (expected != null && "FunctionType".equals(expected.kind()) && index < expected.children("parameterTypes").size()) {
                return expected.children("parameterTypes").get(index);
            }
        } else if ("LambdaExpression".equals(lambda.kind()) && lambda.child("type") != null) {
            return ObjectSupport.lambdaParameterType(lambda, index, env);
        }
        return null;
    }

    private static void limit(int depth) {
        if (depth >= 128) throw new RuntimeError("Function type inference nesting limit exceeded");
    }
}
