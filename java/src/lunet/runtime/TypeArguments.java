package lunet.runtime;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit function instantiation. Declaration nodes are never rewritten. */
final class TypeArguments {
    private TypeArguments() {}

    /** Rebuild only changed wrappers, retaining nominal declaration identity. */
    static Node resolve(Node type, Environment environment, int depth) {
        if (type == null) return null;
        if (depth >= 128) throw new RuntimeError("Type substitution nesting limit exceeded");
        if ("TypeParameterType".equals(type.kind())) return environment.resolveTypeParameter(type);
        if ("FunctionType".equals(type.kind())) {
            java.util.ArrayList<Node> parameters = new java.util.ArrayList<>();
            for (Node parameter : type.children("parameterTypes")) parameters.add(resolve(parameter, environment, depth + 1));
            return FunctionTypes.of(parameters, resolve(type.child("returnType"), environment, depth + 1));
        }
        if (("RecordType".equals(type.kind()) || "ClassType".equals(type.kind()) || "InterfaceType".equals(type.kind())
                || "EnumType".equals(type.kind()) || "ResultType".equals(type.kind())) && !type.children("typeArguments").isEmpty()) {
            java.util.ArrayList<Node> arguments = new java.util.ArrayList<>();
            boolean changed = false;
            for (Node argument : type.children("typeArguments")) {
                Node resolved = resolve(argument, environment, depth + 1);
                changed |= resolved != argument;
                arguments.add(resolved);
            }
            return changed ? new Instantiated(type.kind(), type.target(), List.copyOf(arguments)) : type;
        }
        String role = switch (type.kind()) {
            case "ArrayType" -> "elementType";
            case "NullableType" -> "baseType";
            default -> null;
        };
        if (role == null) return type;
        Node child = type.child(role);
        if (child == null) throw new RuntimeError("Missing type argument");
        if ("NullableType".equals(type.kind()) && "NullableType".equals(child.kind())) {
            throw new RuntimeError("Repeated nullable wrapper is not supported");
        }
        Node resolved = resolve(child, environment, depth + 1);
        // T? instantiated with U? means U?, without changing the source signature.
        if ("NullableType".equals(type.kind()) && "NullableType".equals(resolved.kind())) return resolved;
        return child == resolved ? type : new Wrapper(type.kind(), role, resolved);
    }

    private record Wrapper(String kind, String role, Node nested) implements Node {
        public String property(String name) { return null; }
        public List<Node> children(String name) { return role.equals(name) ? List.of(nested) : List.of(); }
        public Node target() { return null; }
    }

    static Node instantiate(String kind, Node target, List<Node> arguments) {
        return new Instantiated(kind, target, List.copyOf(arguments));
    }

    private record Instantiated(String kind, Node target, List<Node> arguments) implements Node {
        public String property(String name) { return null; }
        public List<Node> children(String name) { return "typeArguments".equals(name) ? arguments : List.of(); }
    }

    /** Type parameter bindings of a record instantiation; empty for an ordinary record. */
    static Map<Node, Node> recordBindings(Node declaration, List<Node> arguments, Environment environment) {
        List<Node> parameters = declaration.children("typeParameters");
        if (parameters.size() != arguments.size()) throw new RuntimeError("Record type argument count mismatch");
        return parameters.isEmpty() ? Map.of() : bind(parameters, arguments, environment);
    }

    static boolean isTypeParameter(Node node) {
        return node != null && Set.of("TypeParameter", "OutTypeParameter", "InTypeParameter").contains(node.kind());
    }

    /** Declaration-site variance: 1 for out, -1 for in, 0 for invariant. */
    static int variance(Node parameter) {
        return "OutTypeParameter".equals(parameter.kind()) ? 1 : "InTypeParameter".equals(parameter.kind()) ? -1 : 0;
    }

    static Map<Node, Node> bind(List<Node> parameters, List<Node> arguments, Environment caller) {
        if (parameters.isEmpty() || parameters.size() != arguments.size()) {
            throw new RuntimeError("Generic type argument count mismatch");
        }
        Map<Node, Node> result = new IdentityHashMap<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < parameters.size(); i++) {
            Node parameter = parameters.get(i);
            String name = parameter.property("name");
            if (!isTypeParameter(parameter) || name == null || name.isBlank()
                    || !names.add(name) || result.containsKey(parameter)) {
                throw new RuntimeError("Missing or duplicate type parameter");
            }
            Node actual = caller.resolveType(arguments.get(i));
            // inside a generic declaration a type parameter itself can be passed on
            if (!mentionsTypeParameter(actual, 0)) requireClosed(actual, 0);
            result.put(parameter, actual);
        }
        // Bounds may mention any parameter of the same declaration (also themselves), so they are
        // instantiated only after every argument is known; an intersection bound requires every part.
        Environment instantiated = new Environment(null);
        instantiated.bindTypes(Collections.unmodifiableMap(result));
        for (int i = 0; i < parameters.size(); i++) {
            Node parameter = parameters.get(i);
            Node bound = parameter.child("upperBound");
            if (bound == null) continue;
            Node actual = result.get(parameter);
            for (Node part : boundParts(bound, 0)) checkBound(instantiated.resolveType(part), actual);
            // a forwarded type parameter must carry a bound that guarantees the required one
            if (!unrestricted(bound) && "TypeParameterType".equals(arguments.get(i).kind())) {
                Node forwarded = arguments.get(i).target();
                for (Node part : boundParts(bound, 0)) {
                    if (mentionsTypeParameter(part, 0)) continue;
                    if (forwarded == null || forwarded.child("upperBound") == null || !guarantees(forwarded.child("upperBound"), part)) {
                        if ("AnyType".equals(part.kind())) throw new RuntimeError("Type argument violates non-null Any bound");
                        throw new RuntimeError("Type argument violates upper bound");
                    }
                }
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /** The conjuncts of a bound: `A & B & C` is a right-nested IntersectionType. */
    static List<Node> boundParts(Node bound, int depth) {
        if (depth >= 128) throw new RuntimeError("Bound nesting limit exceeded");
        if (bound == null) return List.of();
        if (!"IntersectionType".equals(bound.kind())) return List.of(bound);
        java.util.ArrayList<Node> parts = new java.util.ArrayList<>();
        for (String role : List.of("left", "right")) {
            Node part = bound.child(role);
            if (part == null) throw new RuntimeError("Incomplete intersection bound");
            parts.addAll(boundParts(part, depth + 1));
        }
        return parts;
    }

    static boolean mentionsTypeParameter(Node type, int depth) {
        if (type == null) return false;
        if (depth >= 128) throw new RuntimeError("Type nesting limit exceeded");
        if ("TypeParameterType".equals(type.kind())) return true;
        for (String role : List.of("elementType", "baseType", "returnType", "typeArguments", "parameterTypes", "left", "right")) {
            for (Node child : type.children(role)) if (mentionsTypeParameter(child, depth + 1)) return true;
        }
        return false;
    }

    /** Some part of the forwarded parameter's own bound already implies the required part. */
    private static boolean guarantees(Node forwardedBound, Node required) {
        for (Node part : boundParts(forwardedBound, 0)) {
            if (!mentionsTypeParameter(part, 0) && TypeRelations.subtype(part, required)) return true;
        }
        return false;
    }

    private static boolean unrestricted(Node bound) {
        return "NullableType".equals(bound.kind()) && bound.child("baseType") != null
                && "AnyType".equals(bound.child("baseType").kind());
    }

    /** Compare declared types before evaluating any value arguments. */
    private static void checkBound(Node bound, Node actual) {
        if (bound == null) return;
        boolean open = mentionsTypeParameter(bound, 0) || mentionsTypeParameter(actual, 0);
        if (!(open ? TypeRelations.openSubtype(actual, bound) : TypeRelations.subtype(actual, bound))) {
            if ("AnyType".equals(bound.kind())) throw new RuntimeError("Type argument violates non-null Any bound");
            throw new RuntimeError("Type argument violates upper bound");
        }
    }

    static void requireClosed(Node type, int depth) {
        if (type == null) throw new RuntimeError("Missing type argument");
        if (depth >= 128) throw new RuntimeError("Type argument nesting limit exceeded");
        switch (type.kind()) {
            case "TypeParameterType" -> throw new RuntimeError("Unresolved type parameter after substitution");
            case "FunctionType" -> {
                for (Node parameter : type.children("parameterTypes")) requireClosed(parameter, depth + 1);
                requireClosed(type.child("returnType"), depth + 1);
            }
            case "ArrayType" -> requireClosed(type.child("elementType"), depth + 1);
            case "NullableType" -> {
                Node base = type.child("baseType");
                if (base != null && "NullableType".equals(base.kind())) throw new RuntimeError("Repeated nullable wrapper is not supported");
                requireClosed(base, depth + 1);
            }
            case "EnumType" -> {
                if (type.target() == null || !"EnumDeclaration".equals(type.target().kind())) throw new RuntimeError("Invalid enum type argument target");
                if (type.target().children("typeParameters").size() != type.children("typeArguments").size()) {
                    throw new RuntimeError("Type argument count mismatch");
                }
                for (Node argument : type.children("typeArguments")) requireClosed(argument, depth + 1);
            }
            case "RecordType", "ClassType", "InterfaceType" -> {
                if (type.target() == null) throw new RuntimeError("Unresolved type argument");
                boolean valid = switch (type.kind()) {
                    case "ClassType" -> ObjectSupport.isClass(type.target());
                    case "InterfaceType" -> ObjectSupport.isInterface(type.target());
                    default -> "RecordDeclaration".equals(type.target().kind());
                };
                if (!valid) throw new RuntimeError("Invalid nominal type argument target");
                if (type.target().children("typeParameters").size() != type.children("typeArguments").size()) {
                    throw new RuntimeError("Type argument count mismatch");
                }
                for (Node argument : type.children("typeArguments")) requireClosed(argument, depth + 1);
            }
            case "IntType", "StringType", "BoolType", "AnyType", "IntRangeType", "TaskType", "NothingType", "DoubleType", "UnitType", "LongType" -> { }
            case "ResultType" -> {
                for (Node argument : type.children("typeArguments")) requireClosed(argument, depth + 1);
            }
            default -> throw new RuntimeError("Unsupported type argument: " + type.kind());
        }
    }
}
