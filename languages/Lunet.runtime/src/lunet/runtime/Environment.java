package lunet.runtime;

import java.util.IdentityHashMap;
import java.util.Map;

public final class Environment {
    Environment snapshot(IdentityHashMap<Environment, Environment> copies) {
        return snapshot(copies, new IdentityHashMap<>());
    }
    Environment snapshot(IdentityHashMap<Environment, Environment> copies, IdentityHashMap<Value, Value> valuesCopied) {
        return snapshot(copies, valuesCopied, 0);
    }
    private Environment snapshot(IdentityHashMap<Environment, Environment> copies, IdentityHashMap<Value, Value> valuesCopied, int depth) {
        Environment existing = copies.get(this);
        if (existing != null) return existing;
        if (depth > 128) throw new RuntimeError("Snapshot nesting limit exceeded");
        Environment copy = new Environment(null);
        copies.put(this, copy);
        copy.typeArguments = typeArguments;
        copy.contextualTypes = contextualTypes;
        copy.parent = parent == null ? null : parent.snapshot(copies, valuesCopied, depth + 1);
        for (Map.Entry<Node, Value> entry : values.entrySet()) copy.values.put(entry.getKey(), snapshotValue(entry.getValue(), copies, valuesCopied, depth + 1));
        copy.receiver = receiver == null ? null : snapshotValue(receiver, copies, valuesCopied, depth + 1);
        return copy;
    }
    private static Value snapshotValue(Value value, IdentityHashMap<Environment, Environment> envs, IdentityHashMap<Value, Value> copies, int depth) {
        if (copies.containsKey(value)) return copies.get(value);
        if (depth > 128) throw new RuntimeError("Snapshot nesting limit exceeded");
        if (value instanceof Value.ObjectValue object) {
            Value.ObjectValue copy = new Value.ObjectValue(object.declaration);
            copy.typeArguments = object.typeArguments;
            copies.put(value, copy);
            object.fields.forEach((field, item) -> copy.fields.put(field, snapshotValue(item, envs, copies, depth + 1)));
            return copy;
        }
        if (value instanceof Value.FunctionValue function) {
            Value.FunctionValue copy = new Value.FunctionValue(function.type, function.implementation, null);
            copy.methodBindings = function.methodBindings;
            copies.put(value, copy);
            copy.captured = function.captured.snapshot(envs, copies, depth + 1);
            return copy;
        }
        if (value instanceof Value.LambdaValue lambda) {
            Value.LambdaValue copy = new Value.LambdaValue(lambda.declaration, lambda.implementation, null);
            copy.typeArguments = lambda.typeArguments;
            copies.put(value, copy);
            copy.captured = lambda.captured.snapshot(envs, copies, depth + 1);
            return copy;
        }
        Value copy = value;
        if (value instanceof Value.ArrayValue array) copy = array.items == null ? array.detached() : new Value.ArrayValue(array.values().stream().map(v -> snapshotValue(v, envs, copies, depth + 1)).toList());
        if (value instanceof Value.EnumValue constant) copy = new Value.EnumValue(constant.declaration(), constant.entry(), constant.typeArguments(), constant.fields().stream().map(v -> snapshotValue(v, envs, copies, depth + 1)).toList());
        if (value instanceof Value.RecordValue record) copy = new Value.RecordValue(record.declaration(), record.typeArguments(), record.fields().stream().map(v -> snapshotValue(v, envs, copies, depth + 1)).toList());
        if (value instanceof Value.ResultValue result) copy = new Value.ResultValue(result.success(), snapshotValue(result.value(), envs, copies, depth + 1));
        copies.put(value, copy);
        return copy;
    }
    private Environment parent;
    private Map<Node, Node> typeArguments = Map.of();
    private Map<Node, Node> contextualTypes = Map.of();
    void bindContextualTypes(Map<Node, Node> types) {
        contextualTypes = java.util.Collections.unmodifiableMap(new IdentityHashMap<>(types));
    }
    Node contextualType(Node node) {
        for (Environment scope = this; scope != null; scope = scope.parent) {
            Node type = scope.contextualTypes.get(node);
            if (type != null) return type;
        }
        return null;
    }
    void bindTypes(Map<Node, Node> arguments) { typeArguments = arguments; }
    Node resolveType(Node type) {
        return TypeArguments.resolve(type, this, 0);
    }
    Node resolveTypeParameter(Node type) {
        if (type == null || !"TypeParameterType".equals(type.kind())) return type;
        Node declaration = type.target();
        if (declaration == null) throw new RuntimeError("Unresolved type parameter");
        for (Environment environment = this; environment != null; environment = environment.parent) {
            Node actual = environment.typeArguments.get(declaration);
            if (actual != null) return actual;
        }
        throw new RuntimeError("Type parameter is outside its instantiation scope");
    }
    private Value receiver;
    void bindReceiver(Value value) { receiver = value; }
    Value receiver() {
        if (receiver != null) return receiver;
        if (parent != null) return parent.receiver();
        throw new RuntimeError("this outside method");
    }
    private final Map<Node, Value> values = new IdentityHashMap<>();

    public Environment(Environment parent) {
        this.parent = parent;
    }

    public void define(Node declaration, Value value) {
        if (declaration == null || value == null) throw new RuntimeError("Missing binding");
        if (values.containsKey(declaration)) throw new RuntimeError("Binding already initialized");
        values.put(declaration, value);
    }

    public void assign(Node declaration, Value value) {
        if (declaration == null || value == null) throw new RuntimeError("Missing binding");
        if (values.containsKey(declaration)) {
            values.put(declaration, value);
            return;
        }
        if (parent != null) {
            parent.assign(declaration, value);
            return;
        }
        throw new RuntimeError("Variable is not initialized: " + declaration.property("name"));
    }

    public Value get(Node declaration) {
        if (declaration == null) throw new RuntimeError("Unresolved variable reference");
        if (values.containsKey(declaration)) return values.get(declaration);
        if (parent != null) return parent.get(declaration);
        throw new RuntimeError("Variable is not initialized: " + declaration.property("name"));
    }
}
