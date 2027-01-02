package lunet.runtime;

/** An object of a compiled program: a record, a class instance, an enum value, a lambda or a function value. */
public abstract non-sealed class VmObject implements Value, Cloneable {
    public final VmProgram.Type type;

    protected VmObject(VmProgram.Type type) { this.type = type; }

    /** A field as a value, in declaration order with inherited fields first. */
    public abstract Value field(int index);

    /** Changes a field that is not an Int, Bool or Double, in a copy for another thread. */
    public abstract void set(int index, Value value);

    VmObject duplicate() {
        try {
            return (VmObject) clone();
        } catch (CloneNotSupportedException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // a function value answers the one for its number of parameters
    public Value call0() { throw notCallable(); }
    public Value call1(Value a) { throw notCallable(); }
    public Value call2(Value a, Value b) { throw notCallable(); }
    public Value call3(Value a, Value b, Value c) { throw notCallable(); }
    public Value callN(Value[] arguments) { throw notCallable(); }

    private static RuntimeError notCallable() { return new RuntimeError("Function value argument count mismatch"); }

    /** Records and enum values are equal by their contents, everything else only to itself. */
    @Override public final boolean equals(Object other) {
        if (this == other) return true;
        if (!type.structural() || !(other instanceof VmObject object) || object.type.identity() != type.identity()) return false;
        for (int i = 0; i < type.fields.length(); i++) if (!VmRuntime.equal(field(i), object.field(i))) return false;
        return true;
    }

    @Override public final int hashCode() {
        return type.structural() ? ArrayIndex.hash(this) : System.identityHashCode(this);
    }

    String display() {
        StringBuilder text = new StringBuilder();
        switch (type.kind) {
            case VmProgram.CLASS -> { return "<" + type.name + " instance>"; }
            case VmProgram.LAMBDA -> { return "<" + type.name + " lambda>"; }
            case VmProgram.FUNCTION -> { return "<function>"; }
            case VmProgram.ENUM -> { if (type.fields.isEmpty()) return type.name; }
            default -> { }
        }
        text.append(type.name).append('(');
        for (int i = 0; i < type.fields.length(); i++) {
            if (i > 0) text.append(", ");
            text.append(Value.display(field(i)));
        }
        return text.append(')').toString();
    }

    /** A variable that a lambda changes or sees changing. */
    public static final class Cell implements Value {
        public long i;
        public double d;
        public Value r;
    }

    /** Text under construction. */
    public static final class Buffer implements Value {
        final StringBuilder text = new StringBuilder();
    }

    /** An array under construction. */
    public static final class Builder implements Value {
        private long[] ints;
        private double[] doubles;
        private Value[] items;
        private int size;
        private final int expected;
        Builder(int expected) { this.expected = Math.min(Math.max(expected, 8), Interpreter.MAX_ARRAY); }

        private int grown(int length) {
            if (length >= Interpreter.MAX_ARRAY) throw new RuntimeError("Array is too long");
            return Math.min(length + (length >> 1) + 1, Interpreter.MAX_ARRAY);
        }
        void add(long value) {
            if (ints == null) ints = new long[expected];
            if (size == ints.length) ints = java.util.Arrays.copyOf(ints, grown(size));
            ints[size++] = value;
        }
        void add(double value) {
            if (doubles == null) doubles = new double[expected];
            if (size == doubles.length) doubles = java.util.Arrays.copyOf(doubles, grown(size));
            doubles[size++] = value;
        }
        void add(Value value) {
            if (items == null) items = new Value[expected];
            if (size == items.length) items = java.util.Arrays.copyOf(items, grown(size));
            items[size++] = value;
        }
        ArrayValue finish() {
            if (ints != null) return ArrayValue.prefix(ints, null, null, size);
            if (doubles != null) return ArrayValue.prefix(null, doubles, null, size);
            if (size > 0 && (items[0] instanceof IntValue || items[0] instanceof DoubleValue)) {
                return new ArrayValue(java.util.Arrays.asList(items).subList(0, size));
            }
            return ArrayValue.prefix(null, null, items == null ? new Value[0] : items, size);
        }
    }

    /** An error on its way through a deferred block. */
    public static final class Caught implements Value {
        final Throwable error;
        Caught(Throwable error) { this.error = error; }
    }
}
