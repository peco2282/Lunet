package lunet.runtime;

import java.util.*;

/** Nominal declarations and explicit override links; never resolves a call by name. */
final class ObjectSupport {
    static boolean isClass(Node n) {
        return n != null && Set.of("ClassDeclaration", "AbstractClassDeclaration").contains(n.kind());
    }
    static boolean isInterface(Node n) {
        return n != null && Set.of("InterfaceDeclaration", "FunctionalInterfaceDeclaration").contains(n.kind());
    }
    static boolean callable(Node n) {
        return n != null && Set.of("FunctionDeclaration", "NativeFunctionDeclaration", "LambdaBody", "MethodDeclaration", "AbstractMethodDeclaration").contains(n.kind());
    }
    /** The function that a return below the node leaves. A Result match takes the value of a case without calling one. */
    static Node returnsFrom(Node node, ParentMap parents) {
        for (Node owner = parents.get(node); owner != null; owner = parents.get(owner)) {
            if (callable(owner) && !matchCase(owner, parents)) return owner;
        }
        return null;
    }
    static boolean matchCase(Node owner, ParentMap parents) {
        if (!"FunctionDeclaration".equals(owner.kind()) || owner.child("expressionBody") == null) return false;
        Node parent = parents.get(owner);
        return parent != null && Set.of("ResultMatchExpression", "EnumMatch").contains(parent.kind());
    }
    static boolean concrete(Node method) {
        return !"AbstractMethodDeclaration".equals(method.kind())
                && (method.child("body") != null || method.child("expressionBody") != null);
    }
    static List<Node> lineage(Node owner) {
        List<Node> result = new ArrayList<>();
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        while (owner != null) {
            if (!seen.add(owner) || result.size() >= 128) throw new RuntimeError("Cyclic or too deep class inheritance");
            result.add(owner);
            Node parent = owner.child("superType");
            if (parent == null) break;
            if (!isClass(owner) || !"ClassType".equals(parent.kind()) || !isClass(parent.target())) {
                throw new RuntimeError("Invalid superclass");
            }
            owner = parent.target();
        }
        Collections.reverse(result);
        return result;
    }
    /** Type parameters of a type, its ancestors, and their interfaces bound to closed arguments; checks counts and bounds. */
    static Map<Node, Node> bindings(Node declaration, List<Node> arguments) {
        lineage(declaration);
        Environment environment = new Environment(null);
        Map<Node, Node> result = new IdentityHashMap<>();
        while (true) {
            result.putAll(TypeArguments.recordBindings(declaration, arguments, environment));
            environment.bindTypes(result);
            for (Node type : declaration.children("interfaces")) {
                if (!isInterface(type.target())) throw new RuntimeError("Invalid interface type");
                TypeArguments.recordBindings(type.target(), type.children("typeArguments"), environment)
                        .forEach((parameter, argument) -> bindOnce(result, parameter, argument));
            }
            Node parent = declaration.child("superType");
            if (parent == null) return result;
            declaration = parent.target();
            arguments = parent.children("typeArguments");
        }
    }
    private static void bindOnce(Map<Node, Node> bindings, Node parameter, Node argument) {
        Node previous = bindings.put(parameter, argument);
        if (previous != null && !sameType(previous, argument)) throw new RuntimeError("Conflicting interface type arguments");
    }
    /** The arguments an instantiation of declaration gives to one of its ancestors. */
    static List<Node> argumentsFor(Node declaration, List<Node> arguments, Node ancestor) {
        Map<Node, Node> bound = bindings(declaration, arguments);
        return ancestor.children("typeParameters").stream().map(bound::get).toList();
    }
    /** Ancestor parameters expressed in the class's own parameters, for declaration checks. */
    private static Environment open(Node declaration) {
        lineage(declaration);
        Environment environment = new Environment(null);
        Map<Node, Node> result = new IdentityHashMap<>();
        for (Node parameter : declaration.children("typeParameters")) result.put(parameter, new OpenParameter(parameter));
        environment.bindTypes(result);
        for (Node owner = declaration; owner != null; ) {
            for (Node type : owner.children("interfaces")) openParent(type, environment, result);
            Node parent = owner.child("superType");
            if (parent != null) openParent(parent, environment, result);
            owner = parent == null ? null : parent.target();
        }
        return environment;
    }
    private static void openParent(Node parent, Environment environment, Map<Node, Node> result) {
            List<Node> parameters = parent.target().children("typeParameters");
            List<Node> arguments = parent.children("typeArguments");
            if (parameters.size() != arguments.size()) throw new RuntimeError("Supertype argument count mismatch");
            List<Node> resolved = arguments.stream().map(environment::resolveType).toList();
            for (int i = 0; i < parameters.size(); i++) bindOnce(result, parameters.get(i), resolved.get(i));
    }
    private record OpenParameter(Node target) implements Node {
        public String kind() { return "TypeParameterType"; }
        public String property(String name) { return null; }
        public List<Node> children(String name) { return List.of(); }
    }
    static List<Node> fields(Node owner) {
        List<Node> fields = new ArrayList<>();
        for (Node declaration : lineage(owner)) fields.addAll(declaration.children("fields"));
        return fields;
    }
    static List<Node> interfaces(Node owner) {
        List<Node> result = new ArrayList<>();
        for (Node declaration : lineage(owner)) {
            for (Node type : declaration.children("interfaces")) {
                if (!"InterfaceType".equals(type.kind()) || !isInterface(type.target())) throw new RuntimeError("Invalid interface type");
                if (!result.contains(type.target())) result.add(type.target());
            }
        }
        return result;
    }
    static Node slot(Node method) {
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (method == null) throw new RuntimeError("Missing method target");
        while (method.target() != null) {
            if (!seen.add(method) || seen.size() > 128) throw new RuntimeError("Cyclic override link");
            method = method.target();
        }
        return method;
    }
    static Map<Node, Node> methods(Node owner) {
        Map<Node, Node> slots = new IdentityHashMap<>();
        Set<Node> accessible = Collections.newSetFromMap(new IdentityHashMap<>());
        Environment environment = open(owner);
        for (Node declaration : lineage(owner)) {
            for (Node type : declaration.children("interfaces")) {
                Node iface = type.target();
                if (!isInterface(iface)) throw new RuntimeError("Invalid interface type");
                for (Node method : iface.children("methods")) {
                    slots.putIfAbsent(method, method);
                    accessible.add(method);
                }
            }
            for (Node method : declaration.children("methods")) {
                if (method.target() != null) {
                    if (!accessible.contains(method.target())) throw new RuntimeError("Override target is not inherited");
                    if (!Objects.equals(method.property("name"), method.target().property("name"))
                            || !signature(method, method.target(), environment)) throw new RuntimeError("Override signature mismatch");
                }
                slots.put(slot(method), method);
                accessible.add(method);
            }
        }
        Set<String> names = new HashSet<>();
        for (Node method : slots.values()) {
            if (!names.add(method.property("name"))) throw new RuntimeError("Ambiguous method name; explicit override required");
        }
        return slots;
    }
    /** out parameters appear only in output positions, in parameters only in input positions. */
    static void checkVariance(Node owner) {
        if (owner.children("typeParameters").stream().allMatch(p -> TypeArguments.variance(p) == 0)) return;
        for (Node field : owner.children("fields")) variancePosition(owner, field.child("typeAnnotation"), "MutableField".equals(field.kind()) ? 0 : 1, 0);
        for (Node method : owner.children("methods")) {
            variancePosition(owner, method.child("returnType"), 1, 0);
            for (Node parameter : method.children("params")) variancePosition(owner, parameter.child("typeAnnotation"), -1, 0);
        }
        if (owner.child("superType") != null) variancePosition(owner, owner.child("superType"), 1, 0);
        for (Node type : owner.children("interfaces")) variancePosition(owner, type, 1, 0);
    }
    private static void variancePosition(Node owner, Node type, int polarity, int depth) {
        if (type == null) return;
        if (depth >= 128) throw new RuntimeError("Type nesting limit exceeded");
        switch (type.kind()) {
            case "TypeParameterType" -> {
                Node parameter = type.target();
                if (parameter != null && owner.children("typeParameters").contains(parameter)) {
                    int variance = TypeArguments.variance(parameter);
                    if (variance != 0 && variance != polarity) {
                        throw new RuntimeError("Variance violation: " + (variance > 0 ? "out" : "in") + " type parameter "
                                + parameter.property("name") + " used in an incompatible position");
                    }
                }
            }
            case "NullableType" -> variancePosition(owner, type.child("baseType"), polarity, depth + 1);
            case "ArrayType" -> variancePosition(owner, type.child("elementType"), 0, depth + 1);
            case "FunctionType" -> {
                for (Node parameter : type.children("parameterTypes")) variancePosition(owner, parameter, -polarity, depth + 1);
                variancePosition(owner, type.child("returnType"), polarity, depth + 1);
            }
            case "ClassType", "RecordType", "InterfaceType" -> {
                if (type.target() == null) return;
                List<Node> parameters = type.target().children("typeParameters"), arguments = type.children("typeArguments");
                for (int i = 0; i < arguments.size() && i < parameters.size(); i++) {
                    int variance = TypeArguments.variance(parameters.get(i));
                    variancePosition(owner, arguments.get(i), variance > 0 ? polarity : variance < 0 ? -polarity : 0, depth + 1);
                }
            }
            default -> { }
        }
    }
    static boolean signature(Node a, Node b, Environment environment) {
        if (!sameType(environment.resolveType(a.child("returnType")), environment.resolveType(b.child("returnType")))) return false;
        List<Node> ap = a.children("params"), bp = b.children("params");
        if (ap.size() != bp.size()) return false;
        for (int i = 0; i < ap.size(); i++) {
            if (!sameType(environment.resolveType(ap.get(i).child("typeAnnotation")),
                    environment.resolveType(bp.get(i).child("typeAnnotation")))) return false;
        }
        return true;
    }
    /** A SAM supplies omitted annotations; explicit annotations remain invariant. */
    static boolean lambdaSignature(Node contract, Node implementation) {
        return lambdaSignature(contract, implementation, Map.of());
    }
    /** The contract's types are first instantiated with the lambda's own type arguments. */
    static boolean lambdaSignature(Node contract, Node implementation, Map<Node, Node> bindings) {
        if (contract.child("returnType") == null) return false;
        Environment instantiated = new Environment(null);
        instantiated.bindTypes(bindings);
        if (implementation.child("returnType") != null
                && !sameType(instantiated.resolveType(contract.child("returnType")), implementation.child("returnType"))) return false;
        List<Node> expected = contract.children("params"), actual = implementation.children("params");
        if (expected.size() != actual.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            Node type = expected.get(i).child("typeAnnotation");
            if (type == null || (actual.get(i).child("typeAnnotation") != null
                    && !sameType(instantiated.resolveType(type), actual.get(i).child("typeAnnotation")))) return false;
        }
        return true;
    }
    /** Parameter type a lambda's contract gives, instantiated with the lambda's written type arguments. */
    static Node lambdaParameterType(Node lambda, int index, Environment env) {
        Node written = lambda.child("type");
        Node contract = sam(written.target());
        if (index < 0 || index >= contract.children("params").size()) return null;
        Node type = contract.children("params").get(index).child("typeAnnotation");
        if (type == null || written.target().children("typeParameters").isEmpty()) return type;
        Environment instantiated = new Environment(null);
        instantiated.bindTypes(bindings(written.target(), env.resolveType(written).children("typeArguments")));
        return instantiated.resolveType(type);
    }
    /** Arguments of one declaration conform when each follows the parameter's variance. */
    static boolean conforms(Node declaration, List<Node> actual, List<Node> expected) {
        List<Node> parameters = declaration.children("typeParameters");
        if (actual.size() != expected.size() || actual.size() != parameters.size()) return sameTypes(actual, expected);
        for (int i = 0; i < actual.size(); i++) {
            int variance = TypeArguments.variance(parameters.get(i));
            boolean ok = variance == 0 ? sameType(actual.get(i), expected.get(i))
                    : variance > 0 ? TypeRelations.subtype(actual.get(i), expected.get(i))
                    : TypeRelations.subtype(expected.get(i), actual.get(i));
            if (!ok) return false;
        }
        return true;
    }
    static boolean sameTypes(java.util.List<Node> a, java.util.List<Node> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!sameType(a.get(i), b.get(i))) return false;
        return true;
    }

    static boolean sameType(Node a, Node b) { return sameType(a, b, 0); }
    private static boolean sameType(Node a, Node b, int depth) {
        if (a == null || b == null || depth > 128 || !a.kind().equals(b.kind())) return false;
        return switch (a.kind()) {
            case "TypeParameterType" -> a.target() != null && a.target() == b.target();
            case "ClassType", "RecordType", "InterfaceType", "EnumType" -> a.target() != null && a.target() == b.target() && sameTypes(a.children("typeArguments"), b.children("typeArguments"));
            case "FunctionType" -> {
                List<Node> left = a.children("parameterTypes"), right = b.children("parameterTypes");
                boolean equal = left.size() == right.size();
                for (int i = 0; equal && i < left.size(); i++) equal = sameType(left.get(i), right.get(i), depth + 1);
                yield equal && sameType(a.child("returnType"), b.child("returnType"), depth + 1);
            }
            case "ArrayType" -> sameType(a.child("elementType"), b.child("elementType"), depth + 1);
            case "NullableType" -> sameType(a.child("baseType"), b.child("baseType"), depth + 1);
            case "AnyType", "IntType", "IntRangeType", "StringType", "BoolType", "TaskType", "NothingType", "DoubleType", "UnitType", "LongType" -> true;
            case "ResultType" -> sameTypes(a.children("typeArguments"), b.children("typeArguments"));
            default -> false;
        };
    }
    static Node declaration(Value value) {
        if (value instanceof Value.ObjectValue object) return object.declaration;
        if (value instanceof Value.RecordValue record) return record.declaration();
        return null;
    }
    static boolean matches(Node type, Value value) {
        if (type.target() == null) return false;
        if ("InterfaceType".equals(type.kind()) && value instanceof Value.LambdaValue lambda) {
            if (lambda.declaration != type.target()) return false;
            return type.target().children("typeParameters").isEmpty()
                    || conforms(type.target(), lambda.typeArguments, type.children("typeArguments"));
        }
        Node owner = declaration(value);
        if (owner == null) return false;
        if (!"ClassType".equals(type.kind())) {
            if (!interfaces(owner).contains(type.target())) return false;
            if (type.target().children("typeParameters").isEmpty()) return true;
            List<Node> own = value instanceof Value.ObjectValue object ? object.typeArguments
                    : value instanceof Value.RecordValue record ? record.typeArguments() : List.of();
            return conforms(type.target(), argumentsFor(owner, own, type.target()), type.children("typeArguments"));
        }
        if (!type.target().children("typeParameters").isEmpty()) {
            // Type arguments stay invariant after being lifted to the expected ancestor.
            return value instanceof Value.ObjectValue object && lineage(owner).contains(type.target())
                    && conforms(type.target(), argumentsFor(owner, object.typeArguments, type.target()), type.children("typeArguments"));
        }
        return isClass(owner) && lineage(owner).contains(type.target());
    }
    static Node sam(Node declaration) {
        if (declaration == null || !"FunctionalInterfaceDeclaration".equals(declaration.kind())) {
            throw new RuntimeError("Lambda requires functional interface");
        }
        List<Node> abstractMethods = declaration.children("methods").stream().filter(m -> !concrete(m)).toList();
        if (abstractMethods.size() != 1) throw new RuntimeError("Functional interface requires one abstract method");
        return abstractMethods.get(0);
    }
    static void validate(Set<Node> declarations) {
        for (Node owner : declarations) {
            for (Node ancestor : lineage(owner)) if (!declarations.contains(ancestor)) throw new RuntimeError("Out-of-file superclass");
            for (Node iface : interfaces(owner)) if (!declarations.contains(iface)) throw new RuntimeError("Out-of-file interface");
            if (isInterface(owner) && (owner.child("superType") != null || !owner.children("fields").isEmpty())) {
                throw new RuntimeError("Interface cannot have constructor fields or superclass");
            }
            Set<String> fields = new HashSet<>();
            for (Node field : fields(owner)) {
                if (!Set.of("RecordField", "MutableField").contains(field.kind()) || field.property("name") == null
                        || !fields.add(field.property("name")) || field.child("typeAnnotation") == null) throw new RuntimeError("Invalid or duplicate field");
                if ("RecordDeclaration".equals(owner.kind()) && "MutableField".equals(field.kind())) throw new RuntimeError("Record fields must be immutable");
            }
            Set<String> names = new HashSet<>();
            for (Node method : owner.children("methods")) {
                if (!Set.of("MethodDeclaration", "AbstractMethodDeclaration").contains(method.kind())
                        || method.property("name") == null || method.property("name").isEmpty()
                        || !names.add(method.property("name"))) throw new RuntimeError("Invalid or duplicate method");
                if (method.child("returnType") == null) throw new RuntimeError("Missing method return type");
                if (!method.children("typeParameters").isEmpty()
                        && (method.target() != null || "AbstractMethodDeclaration".equals(method.kind()))) {
                    throw new RuntimeError("Generic methods cannot be abstract or override");
                }
                if (method.target() != null && !method.target().children("typeParameters").isEmpty()) {
                    throw new RuntimeError("Generic methods cannot be abstract or override");
                }
                if ("AbstractMethodDeclaration".equals(method.kind()) && (method.child("body") != null || method.child("expressionBody") != null)) {
                    throw new RuntimeError("Abstract method cannot have a body");
                }
                if (method.child("body") != null && method.child("expressionBody") != null) throw new RuntimeError("Multiple method bodies");
                for (Node param : method.children("params")) {
                    if (!"Parameter".equals(param.kind()) || param.child("typeAnnotation") == null || param.child("defaultValue") != null) {
                        throw new RuntimeError("Method parameters require types and do not support defaults");
                    }
                }
            }
            checkVariance(owner);
            Map<Node, Node> methods = methods(owner);
            if (!isInterface(owner) && !"AbstractClassDeclaration".equals(owner.kind()) && methods.values().stream().anyMatch(m -> !concrete(m))) {
                throw new RuntimeError("Unimplemented abstract method");
            }
            if ("FunctionalInterfaceDeclaration".equals(owner.kind())) sam(owner);
        }
    }
}
