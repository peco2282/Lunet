package lunet.runtime;

import java.util.List;

public sealed interface Value permits Value.IntValue, Value.StringValue, Value.BoolValue,
        Value.ArrayValue, Value.RangeValue, Value.RecordValue, Value.NullValue, Value.TaskValue, Value.ResultValue,
        Value.ObjectValue, Value.LambdaValue, Value.FunctionValue, Value.EnumValue, Value.DoubleValue, Value.UnitValue,
        VmObject, VmObject.Cell, VmObject.Buffer, VmObject.Builder, VmObject.Caught {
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
        if (value instanceof VmObject object) return object.display();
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
    /** Text. It may end inside a buffer that a longer text continues, so that adding to a long one does not copy it. */
    final class StringValue implements Value {
        private static final int LONG = 256;
        private static final StringValue[] ASCII = new StringValue[128];
        static {
            for (char c = 0; c < ASCII.length; c++) ASCII[c] = new StringValue(String.valueOf(c));
        }

        /** null until somebody asks, when only the buffer has the text. */
        private String value;
        private final StringBuilder buffer;
        private final int length;
        /** How many characters, counting a surrogate pair as one; -1 until somebody asks. */
        private int points = -1;

        public StringValue(String value) {
            if (value == null) throw new RuntimeError("Missing string value");
            this.value = value;
            buffer = null;
            length = value.length();
        }

        private StringValue(StringBuilder buffer, int points) {
            this.buffer = buffer;
            this.points = points;
            length = buffer.length();
        }

        static StringValue character(int point) {
            return point < ASCII.length ? ASCII[point] : new StringValue(Character.toString(point));
        }

        public String value() {
            String text = value;
            if (text == null) value = text = buffer.substring(0, length);
            return text;
        }

        int points() {
            int known = points;
            if (known < 0) points = known = value().codePointCount(0, length);
            return known;
        }

        /** Only for a program that runs on one thread, since the buffer is shared. */
        StringValue concat(StringValue other) {
            if (other.length == 0) return this;
            if (length + (long) other.length < LONG) return new StringValue(value().concat(other.value()));
            int count = points() + other.points();
            StringBuilder text = buffer;
            if (text == null || text.length() != length) {
                text = new StringBuilder(Math.max(length, length + other.length)).append(value());
            }
            if (length > 0 && Character.isHighSurrogate(text.charAt(length - 1)) && Character.isLowSurrogate(other.value().charAt(0))) count--;
            return new StringValue(text.append(other.value()), count);
        }

        /** One character, which takes no search when there are no surrogate pairs. */
        StringValue at(int index) {
            if (index < 0 || index >= points()) throw new RuntimeError("String index out of bounds: " + index);
            if (points == length) return character(value == null ? buffer.charAt(index) : value.charAt(index));
            return character(value().codePointAt(value.offsetByCodePoints(0, index)));
        }

        @Override public boolean equals(Object other) {
            return this == other || other instanceof StringValue text && length == text.length && value().equals(text.value());
        }
        @Override public int hashCode() { return value().hashCode(); }
        @Override public String toString() { return value(); }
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

    /**
     * An immutable array. Ints and Doubles are kept unboxed. Appending may write into the spare room behind this
     * array, which no other array can see, so building one element at a time does not copy every time.
     */
    final class ArrayValue implements Value {
        /** Exactly one of these is set; only the first {@link #size} elements belong to this array. */
        final int[] ints;
        final double[] doubles;
        final Value[] items;
        final int size;
        private final Shared shared;
        /** Set by a compiled program on a row that only the matrix variable with this mark can see. */
        Object owner;

        /** What arrays that share their storage know about it. */
        private static final class Shared {
            int used;
            Node checkedType;
            int checkedCount;
            int uniformCount;
            long scanned;
            ArrayIndex index;
            Shared(int used) { this.used = used; }
        }

        private ArrayValue(int[] ints, double[] doubles, Value[] items, int size, Shared shared) {
            this.ints = ints;
            this.doubles = doubles;
            this.items = items;
            this.size = size;
            this.shared = shared;
        }

        public ArrayValue(List<Value> values) {
            if (values == null) throw new RuntimeError("Missing array element");
            if (values instanceof View view) {
                ArrayValue same = view.array();
                ints = same.ints; doubles = same.doubles; items = same.items; size = same.size; shared = same.shared;
                return;
            }
            Value[] copy = values.toArray(new Value[0]);
            boolean whole = copy.length > 0, real = whole;
            for (Value value : copy) {
                if (value == null) throw new RuntimeError("Missing array element");
                whole &= value instanceof IntValue;
                real &= value instanceof DoubleValue;
            }
            size = copy.length;
            shared = new Shared(size);
            ints = whole ? new int[size] : null;
            doubles = real ? new double[size] : null;
            items = whole || real ? null : copy;
            for (int i = 0; i < size; i++) {
                if (whole) ints[i] = ((IntValue) copy[i]).value();
                else if (real) doubles[i] = ((DoubleValue) copy[i]).value();
            }
        }

        /** Takes over the given storage; the caller must not change it afterwards. */
        static ArrayValue of(int[] values) { return new ArrayValue(values, null, null, values.length, new Shared(values.length)); }

        /** As above; every number has to be finite, which is checked, and none may be a negative zero. */
        static ArrayValue of(double[] values) {
            for (double value : values) if (!Double.isFinite(value)) throw new RuntimeError("Double overflow");
            return new ArrayValue(null, values, null, values.length, new Shared(values.length));
        }

        /** The first elements of storage that is handed over; the numbers are known to be finite. */
        static ArrayValue prefix(int[] ints, double[] doubles, Value[] items, int size) {
            return new ArrayValue(ints, doubles, items, size, new Shared(size));
        }

        static ArrayValue of(Value[] values) { return new ArrayValue(null, null, values, values.length, new Shared(values.length)); }

        /** For another thread: the same elements without the shared bookkeeping. */
        ArrayValue detached() { return new ArrayValue(ints, doubles, items, size, new Shared(Integer.MAX_VALUE)); }

        int size() { return size; }

        Value get(int index) {
            java.util.Objects.checkIndex(index, size);
            if (ints != null) return new IntValue(ints[index]);
            return doubles != null ? new DoubleValue(doubles[index]) : items[index];
        }

        public List<Value> values() { return new View(this); }

        private Value[] boxed(int capacity) {
            Value[] copy = new Value[capacity];
            if (items != null) System.arraycopy(items, 0, copy, 0, size);
            else for (int i = 0; i < size; i++) copy[i] = get(i);
            return copy;
        }

        ArrayValue append(Value value) {
            if (ints != null && value instanceof IntValue || doubles != null && value instanceof DoubleValue || items != null && size > 0) {
                int length = ints != null ? ints.length : doubles != null ? doubles.length : items.length;
                int[] whole = ints;
                double[] real = doubles;
                Value[] any = items;
                Shared room = shared;
                if (shared.used != size || size == length) {
                    int capacity = Math.max(8, size + (size >> 1) + 1);
                    if (whole != null) whole = grow(whole, size, capacity);
                    else if (real != null) real = grow(real, size, capacity);
                    else any = boxed(capacity);
                    // everything known about these elements stays true for a longer array with the same beginning
                    if (shared.used != size) room = new Shared(size);
                }
                if (whole != null) whole[size] = ((IntValue) value).value();
                else if (real != null) real[size] = ((DoubleValue) value).value();
                else any[size] = value;
                room.used = size + 1;
                return new ArrayValue(whole, real, any, size + 1, room);
            }
            Value[] copy = boxed(size + 1);
            copy[size] = value;
            return new ArrayValue(java.util.Arrays.asList(copy));
        }

        private static int[] grow(int[] values, int size, int capacity) {
            int[] copy = new int[capacity];
            System.arraycopy(values, 0, copy, 0, size);
            return copy;
        }

        private static double[] grow(double[] values, int size, int capacity) {
            double[] copy = new double[capacity];
            System.arraycopy(values, 0, copy, 0, size);
            return copy;
        }

        ArrayValue updated(int index, Value value) {
            java.util.Objects.checkIndex(index, size);
            if (ints != null && value instanceof IntValue number) {
                int[] copy = java.util.Arrays.copyOf(ints, size);
                copy[index] = number.value();
                return of(copy);
            }
            if (doubles != null && value instanceof DoubleValue number) {
                double[] copy = java.util.Arrays.copyOf(doubles, size);
                copy[index] = number.value();
                return new ArrayValue(null, copy, null, size, new Shared(size));
            }
            Value[] copy = boxed(size);
            copy[index] = value;
            return items != null ? of(copy) : new ArrayValue(java.util.Arrays.asList(copy));
        }

        /**
         * Changes this array itself. Only compiled programs do so, for a copy that nothing else has seen since it was
         * made, so nothing remembered about the elements can be out of date.
         */
        ArrayValue reversed() {
            if (ints != null) {
                int[] out = new int[size];
                for (int i = 0; i < size; i++) out[i] = ints[size - 1 - i];
                return prefix(out, null, null, size);
            }
            if (doubles != null) {
                double[] out = new double[size];
                for (int i = 0; i < size; i++) out[i] = doubles[size - 1 - i];
                return prefix(null, out, null, size);
            }
            Value[] out = new Value[size];
            for (int i = 0; i < size; i++) out[i] = items[size - 1 - i];
            return prefix(null, null, out, size);
        }

        ArrayValue copy() {
            return prefix(ints == null ? null : java.util.Arrays.copyOf(ints, size),
                    doubles == null ? null : java.util.Arrays.copyOf(doubles, size),
                    items == null ? null : java.util.Arrays.copyOf(items, size), size);
        }
        void overwrite(int index, int value) { ints[index] = value; }
        void overwrite(int index, double value) { doubles[index] = value; }
        void overwrite(int index, Value value) { items[index] = value; }

        ArrayValue slice(int from, int to) {
            java.util.Objects.checkFromToIndex(from, to, size);
            if (from == 0 && to == size) return this;
            if (ints != null) return of(java.util.Arrays.copyOfRange(ints, from, to));
            if (doubles != null) return new ArrayValue(null, java.util.Arrays.copyOfRange(doubles, from, to), null, to - from, new Shared(to - from));
            return of(java.util.Arrays.copyOfRange(items, from, to));
        }

        /** The parts one after another. */
        static ArrayValue concat(List<ArrayValue> parts) {
            int total = 0;
            boolean whole = true, real = true;
            for (ArrayValue part : parts) {
                total += part.size;
                if (part.size == 0) continue;
                whole &= part.ints != null;
                real &= part.doubles != null;
            }
            int at = 0;
            if (total > 0 && whole) {
                int[] all = new int[total];
                for (ArrayValue part : parts) if (part.size > 0) { System.arraycopy(part.ints, 0, all, at, part.size); at += part.size; }
                return of(all);
            }
            if (total > 0 && real) {
                double[] all = new double[total];
                for (ArrayValue part : parts) if (part.size > 0) { System.arraycopy(part.doubles, 0, all, at, part.size); at += part.size; }
                return new ArrayValue(null, all, null, total, new Shared(total));
            }
            Value[] all = new Value[total];
            for (ArrayValue part : parts) {
                for (int i = 0; i < part.size; i++) all[at + i] = part.get(i);
                at += part.size;
            }
            return of(all);
        }

        /** Whether every element passes; an answer for one type is remembered, since elements never change. */
        boolean conforms(Node type, java.util.function.Predicate<Value> test) {
            if (size == 0) return true;
            // whether an Int or a Double fits a type does not depend on which number it is
            if (items == null) return test.test(get(0));
            boolean known = shared.checkedType == type
                    || shared.checkedType != null && ObjectSupport.sameType(shared.checkedType, type);
            for (int i = known ? shared.checkedCount : 0; i < size; i++) if (!test.test(items[i])) return false;
            if (!known || shared.checkedCount < size) {
                shared.checkedType = type;
                shared.checkedCount = size;
            }
            return true;
        }

        /** Whether every element is alike the first one, by a test that never changes its answer. */
        boolean uniform(java.util.function.BiPredicate<Value, Value> alike) {
            if (items == null || size == 0) return true;
            for (int i = shared.uniformCount; i < size; i++) if (!alike.test(items[0], items[i])) return false;
            shared.uniformCount = Math.max(shared.uniformCount, size);
            return true;
        }

        /**
         * The first position of an equal element, or -1. After some searches an index is built, and arrays made by
         * appending keep using it. {@code same} must hold only for values that {@link ArrayIndex#hash} treats alike.
         */
        int indexOf(Value wanted, java.util.function.BiPredicate<Value, Value> same) {
            if (ArrayIndex.supports(wanted)) {
                if (shared.index != null || shared.scanned > 4L * size + 64) {
                    if (shared.index == null) shared.index = new ArrayIndex();
                    return shared.index.find(this, wanted, same);
                }
                shared.scanned += size;
            }
            if (ints != null) {
                if (wanted instanceof IntValue number) for (int i = 0; i < size; i++) if (ints[i] == number.value()) return i;
                return -1;
            }
            for (int i = 0; i < size; i++) if (same.test(get(i), wanted)) return i;
            return -1;
        }

        @Override public boolean equals(Object other) {
            return other instanceof ArrayValue array && values().equals(array.values());
        }
        @Override public int hashCode() { return values().hashCode(); }
        @Override public String toString() { return "ArrayValue[values=" + values() + "]"; }

        private static final class View extends java.util.AbstractList<Value> implements java.util.RandomAccess {
            private final ArrayValue array;
            View(ArrayValue array) { this.array = array; }
            ArrayValue array() { return array; }
            @Override public Value get(int index) { return array.get(index); }
            @Override public int size() { return array.size; }
            @Override public List<Value> subList(int from, int to) { return array.slice(from, to).values(); }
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
