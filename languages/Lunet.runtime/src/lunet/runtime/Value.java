package lunet.runtime;

import java.util.List;

public sealed interface Value permits Value.IntValue, Value.StringValue, Value.BoolValue,
        Value.ArrayValue, Value.RangeValue, Value.RecordValue, Value.NullValue, Value.TaskValue, Value.ResultValue,
        Value.ObjectValue, Value.LambdaValue, Value.FunctionValue, Value.EnumValue, Value.DoubleValue, Value.UnitValue {
    static String display(Value value) {
        if (value instanceof IntValue integer) return Integer.toString(integer.value());
        if (value instanceof DoubleValue number) return Double.toString(number.value());
        if (value instanceof UnitValue) return "()";
        if (value instanceof BoolValue bool) return Boolean.toString(bool.value());
        if (value instanceof StringValue string) return string.value();
        if (value instanceof NullValue) return "null";
        if (value instanceof TaskValue) return "<task>";
        if (value instanceof ObjectValue object) return "<" + object.declaration.property("name") + " instance>";
        if (value instanceof FunctionValue) return "<function>";
        if (value instanceof LambdaValue lambda) return "<" + lambda.declaration.property("name") + " lambda>";
        if (value instanceof ResultValue result) return (result.success() ? "Success(" : "Failure(") + display(result.value()) + ")";
        if (value instanceof ArrayValue array) {
            return array.values().stream().map(Value::display)
                    .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
        }
        if (value instanceof RecordValue record) {
            String name = record.declaration().property("name");
            return record.fields().stream().map(Value::display)
                    .collect(java.util.stream.Collectors.joining(", ", name + "(", ")"));
        }
        if (value instanceof RangeValue range) return range.start() + "..<" + range.end();
        if (value instanceof EnumValue constant) {
            String name = constant.declaration().property("name") + "." + constant.entry().property("name");
            return constant.fields().isEmpty() ? name
                    : constant.fields().stream().map(Value::display).collect(java.util.stream.Collectors.joining(", ", name + "(", ")"));
        }
        throw new RuntimeError("Cannot display value");
    }

    record IntValue(int value) implements Value {}
    /** Always finite, and there is no negative zero, so equals agrees with ==. */
    record DoubleValue(double value) implements Value {
        public DoubleValue {
            if (!Double.isFinite(value)) throw new RuntimeError("Double overflow");
            value = value + 0.0;
        }
    }
    /** The result of a function that returns nothing. */
    record UnitValue() implements Value {}
    /** One entry of an enum with the values of its fields, which are immutable. */
    record EnumValue(Node declaration, Node entry, java.util.List<Node> typeArguments, java.util.List<Value> fields) implements Value {
        public EnumValue {
            typeArguments = java.util.List.copyOf(typeArguments);
            fields = java.util.List.copyOf(fields);
        }
    }
    record StringValue(String value) implements Value {
        public StringValue {
            if (value == null) throw new RuntimeError("Missing string value");
        }
    }
    record BoolValue(boolean value) implements Value {}
    final class ObjectValue implements Value {
        final Node declaration;
        final java.util.Map<Node, Value> fields = new java.util.IdentityHashMap<>();
        java.util.List<Node> typeArguments = java.util.List.of();
        ObjectValue(Node declaration) { this.declaration = declaration; }
    }
    final class LambdaValue implements Value {
        final Node declaration;
        final Node implementation;
        Environment captured;
        java.util.List<Node> typeArguments = java.util.List.of();
        LambdaValue(Node declaration, Node implementation, Environment captured) {
            this.declaration = declaration; this.implementation = implementation; this.captured = captured;
        }
    }
    final class FunctionValue implements Value {
        final Node type;
        final Node implementation;
        Environment captured;
        /** Method type arguments of an unbound method reference, applied when it is called. */
        java.util.Map<Node, Node> methodBindings = java.util.Map.of();
        FunctionValue(Node type, Node implementation, Environment captured) {
            this.type = type; this.implementation = implementation; this.captured = captured;
        }
    }
    record ResultValue(boolean success, Value value) implements Value {
        public ResultValue { if (value == null) throw new RuntimeError("Missing result payload"); }
    }

    final class TaskValue implements Value {
        final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.Future<Value> future;
        volatile boolean observed;
        Value join() {
            boolean interrupted = Thread.interrupted();
            try {
                while (true) {
                    try { return await(); }
                    catch (RuntimeException failure) {
                        if (!Thread.interrupted()) throw failure;
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        Value await() {
            observed = true;
            try { return future.get(); }
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new RuntimeError("Interrupted while awaiting task");
            } catch (java.util.concurrent.ExecutionException failure) {
                if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
                throw new RuntimeError("Task failed: " + failure.getCause());
            }
        }
    }

    record NullValue(Node baseType) implements Value {
        public NullValue {
            if (baseType == null) throw new RuntimeError("Missing null base type");
        }
    }

    record ArrayValue(List<Value> values) implements Value {
        public ArrayValue {
            if (values == null || values.stream().anyMatch(value -> value == null)) {
                throw new RuntimeError("Missing array element");
            }
            values = List.copyOf(values);
        }
    }

    record RangeValue(int start, int end) implements Value {}

    record RecordValue(Node declaration, List<Node> typeArguments, List<Value> fields) implements Value {
        public RecordValue {
            typeArguments = List.copyOf(typeArguments);
            if (declaration == null || fields == null || fields.stream().anyMatch(value -> value == null)) {
                throw new RuntimeError("Invalid record value");
            }
            fields = List.copyOf(fields);
        }
    }
}
