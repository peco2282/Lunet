package lunet.runtime;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 命令列から呼ぶ実行時関数。public static で、引数と結果が int・double・Value だけのものが RT 命令の対象です。
 * VM と JVM への変換の両方が同じ関数を使います。
 */
public final class VmRuntime {
    private VmRuntime() {}

    /** One function for the RT instruction; the result kind is V when there is none. */
    record Helper(String name, String params, String result, Method method) {
        @Override public String toString() { return name + "(" + params + ")" + result; }
    }

    static final List<Helper> HELPERS = helpers();
    private static final Map<String, Integer> NUMBERS = new HashMap<>();
    static {
        for (int i = 0; i < HELPERS.size(); i++) NUMBERS.put(HELPERS.get(i).name, i);
    }

    private static List<Helper> helpers() {
        List<Helper> result = new ArrayList<>();
        for (Method method : VmRuntime.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers()) || !Modifier.isStatic(method.getModifiers())) continue;
            StringBuilder kinds = new StringBuilder();
            for (Class<?> type : method.getParameterTypes()) kinds.append(kind(type));
            String outcome = kind(method.getReturnType());
            if (kinds.indexOf("?") < 0 && !outcome.equals("?")) result.add(new Helper(method.getName(), kinds.toString(), outcome, method));
        }
        // the order reflection gives is not fixed
        result.sort(Comparator.comparing(Helper::name));
        return List.copyOf(result);
    }

    private static String kind(Class<?> type) {
        if (type == long.class) return "I";
        if (type == boolean.class) return "B";
        if (type == double.class) return "D";
        if (type == void.class) return "V";
        return type == Value.class ? "R" : "?";
    }

    static int helper(String name) {
        Integer number = NUMBERS.get(name);
        if (number == null) throw new IllegalStateException("No runtime function " + name);
        return number;
    }

    /** What a running program needs besides its instructions. */
    public static final class Context {
        final VmProgram program;
        final NativeFunction[] natives;
        final Consumer<String> output;

        Context(VmProgram program, NativeLibrary library, Consumer<String> output) {
            this.program = program;
            this.output = output;
            natives = new NativeFunction[program.natives.size()];
            for (int i = 0; i < natives.length; i++) {
                natives[i] = library.find(program.natives.get(i));
                if (natives[i] == null) throw new RuntimeError("Unknown native function: " + program.natives.get(i));
            }
        }
    }

    // ---- values without contents ----

    private static final Value NULL = new Value.NullValue(TypeInference.named("AnyType"));
    private static final Value UNIT = new Value.UnitValue();
    private static final Value TRUE = new Value.BoolValue(true), FALSE = new Value.BoolValue(false);

    public static Value nothing() { return NULL; }
    public static Value unit() { return UNIT; }
    public static boolean absent(Value value) { return value instanceof Value.NullValue; }

    // ---- boxing ----

    public static Value boxInt(long value) { return new Value.IntValue(value); }
    public static Value boxBool(long value) { return value != 0 ? TRUE : FALSE; }
    public static Value boxDouble(double value) { return new Value.DoubleValue(value); }

    public static long unboxInt(Value value) {
        if (value instanceof Value.IntValue number) return number.value();
        throw new RuntimeError("Expected Int");
    }
    public static boolean unboxBool(Value value) {
        if (value instanceof Value.BoolValue bool) return bool.value();
        throw new RuntimeError("Expected Bool");
    }
    public static double unboxDouble(Value value) {
        if (value instanceof Value.DoubleValue number) return number.value();
        throw new RuntimeError("Expected Double");
    }

    // ---- numbers ----

    public static long divide(long left, long right) {
        if (right == -1) return Math.negateExact(left);
        if (right == 0) throw new RuntimeError("Division by zero");
        return left / right;
    }
    public static long remainder(long left, long right) {
        if (right == 0) throw new RuntimeError("Remainder by zero");
        return left % right;
    }
    public static long negate(long value) {
        if (value == Long.MIN_VALUE) throw new RuntimeError("Integer overflow");
        return -value;
    }
    public static long absInt(long value) {
        if (value == Long.MIN_VALUE) throw new RuntimeError("Integer overflow in abs");
        return Math.abs(value);
    }
    public static long signInt(long value) { return Long.signum(value); }
    public static long maxInt(long left, long right) { return Math.max(left, right); }
    public static long minInt(long left, long right) { return Math.min(left, right); }

    /** Sums and products carry an overflow along, so it is enough to look at the result of a whole expression. */
    public static double finite(double value) {
        if (Math.abs(value) <= Double.MAX_VALUE) return value + 0.0;
        throw new RuntimeError("Double overflow");
    }
    /** The same for a result that cannot be a negative zero, or where that makes no difference. */
    public static double bounded(double value) {
        if (Math.abs(value) <= Double.MAX_VALUE) return value;
        throw new RuntimeError("Double overflow");
    }
    public static double divideDouble(double left, double right) {
        if (right == 0) throw new RuntimeError("Division by zero");
        return left / right;
    }
    public static double remainderDouble(double left, double right) {
        if (right == 0) throw new RuntimeError("Remainder by zero");
        return left % right;
    }
    public static double absDouble(double value) { return Math.abs(value); }
    public static double sqrt(double value) { return Interpreter.squareRoot(value); }
    public static double exp(double value) { return finite(Math.exp(value)); }
    public static double log(double value) { return Interpreter.logarithm(value) + 0.0; }
    public static double sin(double value) { return Math.sin(value) + 0.0; }
    public static double cos(double value) { return Math.cos(value) + 0.0; }
    public static double pow(double base, double exponent) { return Interpreter.powerOf(base, exponent) + 0.0; }
    public static long powInt(long base, long exponent) { return Interpreter.powerOf(base, exponent); }
    public static long toInt(double value) { return whole(value < 0 ? Math.ceil(value) : Math.floor(value)); }
    public static long floor(double value) { return whole(Math.floor(value)); }
    public static long ceil(double value) { return whole(Math.ceil(value)); }
    public static long round(double value) { return whole(Math.floor(value + 0.5)); }
    private static long whole(double value) {
        if (!(value >= -9223372036854775808.0 && value < 9223372036854775808.0)) throw new RuntimeError("Int overflow");
        return (long) value;
    }

    // ---- variables that lambdas share ----

    public static Value cell() { return new VmObject.Cell(); }
    public static long cellInt(Value cell) { return ((VmObject.Cell) cell).i; }
    public static double cellDouble(Value cell) { return ((VmObject.Cell) cell).d; }
    public static Value cellValue(Value cell) { return ((VmObject.Cell) cell).r; }
    public static void setCellInt(Value cell, long value) { ((VmObject.Cell) cell).i = value; }
    public static void setCellDouble(Value cell, double value) { ((VmObject.Cell) cell).d = value; }
    public static void setCellValue(Value cell, Value value) { ((VmObject.Cell) cell).r = value; }

    // ---- tasks ----

    public static Value start(Value function) { return VmTasks.start(function); }
    public static Value await(Value task) { return VmTasks.await(task); }
    public static void cancel(Value task) { VmTasks.cancel(task); }
    public static long taskCount() { return VmTasks.count(); }
    public static void joinTasks(long first, long failing) { VmTasks.joinFrom((int) first, failing != 0); }
    public static void poll() { VmTasks.poll(); }
    public static void quiet(long change) { VmTasks.quiet((int) change); }
    /** Not for programs: where the generated code finds its global variables when there are tasks. */
    public static Object globals() { return VmTasks.current().globals; }

    // ---- text ----

    private static String text(Value value) {
        if (value instanceof Value.StringValue string) return string.value();
        throw new RuntimeError("Expected String");
    }
    private static Value text(String value) { return new Value.StringValue(value); }

    public static Value concat(Value left, Value right) { return string(left).concat(string(right)); }
    public static long textLength(Value value) { return string(value).points(); }
    public static Value character(Value value, long index) { return string(value).at(index); }
    private static Value.StringValue string(Value value) {
        if (value instanceof Value.StringValue string) return string;
        throw new RuntimeError("Expected String");
    }
    public static boolean startsWith(Value value, Value part) { return text(value).startsWith(text(part)); }
    public static boolean endsWith(Value value, Value part) { return text(value).endsWith(text(part)); }
    public static boolean containsText(Value value, Value part) { return text(value).contains(text(part)); }
    public static boolean isBlank(Value value) { return text(value).isBlank(); }

    public static Value showInt(long value) { return text(Long.toString(value)); }
    public static Value showBool(long value) { return text(value != 0 ? "true" : "false"); }
    public static Value showDouble(double value) { return text(Double.toString(value)); }
    public static Value show(Value value) { return value instanceof Value.StringValue ? value : text(Value.display(value)); }

    public static Value buffer() { return new VmObject.Buffer(); }
    public static void addTextInt(Value buffer, long value) { add(buffer, Long.toString(value)); }
    public static void addTextBool(Value buffer, long value) { add(buffer, value != 0 ? "true" : "false"); }
    public static void addTextDouble(Value buffer, double value) { add(buffer, Double.toString(value)); }
    public static void addText(Value buffer, Value value) { add(buffer, Value.display(value)); }
    private static void add(Value buffer, String piece) {
        StringBuilder text = ((VmObject.Buffer) buffer).text;
        if (text.length() + (long) piece.length() > 1_000_000) throw new RuntimeError("String template is too long");
        text.append(piece);
    }
    public static Value bufferText(Value buffer) { return text(((VmObject.Buffer) buffer).text.toString()); }

    // ---- ranges ----

    public static Value range(long start, long end) { return new Value.RangeValue(start, end); }
    private static Value.RangeValue range(Value value) {
        if (value instanceof Value.RangeValue range) return range;
        throw new RuntimeError("Expected a range");
    }
    public static long rangeStart(Value value) { return range(value).start(); }
    public static long rangeEnd(Value value) { return range(value).end(); }

    public static long rangeSize(long start, long end) {
        if (end <= start) return 0;
        long size = end - start;
        if (size < 0) throw new RuntimeError("Int overflow");
        if (size > Interpreter.MAX_ARRAY) throw new RuntimeError("Array is too long");
        return size;
    }
    public static boolean within(long value, long start, long end) { return value >= start && value < end; }
    public static boolean bothTrue(long left, long right) { return (left & right) != 0; }
    public static boolean eitherTrue(long left, long right) { return (left | right) != 0; }

    // ---- arrays ----

    private static Value.ArrayValue array(Value value) {
        if (value instanceof Value.ArrayValue array) return array;
        throw new RuntimeError("Expected Array");
    }
    private static RuntimeError outside() { return new RuntimeError("Array index out of bounds"); }

    public static long length(Value value) { return array(value).size; }

    // Where the array fills its storage, which is usual, the test of the index is the one Java makes itself, and the
    // JIT can move it out of a loop. The rest is in methods of its own, so that these stay small.

    public static long getInt(Value value, long index) {
        Value.ArrayValue array = array(value);
        long[] ints = array.ints;
        if (ints != null && ints.length == array.size && index >= 0 && index < ints.length) return ints[(int) index];
        return slowInt(array, index);
    }
    private static long slowInt(Value.ArrayValue array, long index) {
        if (index < 0 || index >= array.size) throw outside();
        return array.ints != null ? array.ints[(int) index] : unboxInt(array.items[(int) index]);
    }
    public static double getDouble(Value value, long index) {
        Value.ArrayValue array = array(value);
        double[] doubles = array.doubles;
        if (doubles != null && doubles.length == array.size && index >= 0 && index < doubles.length) return doubles[(int) index];
        return slowDouble(array, index);
    }
    private static double slowDouble(Value.ArrayValue array, long index) {
        if (index < 0 || index >= array.size) throw outside();
        return array.doubles != null ? array.doubles[(int) index] : unboxDouble(array.items[(int) index]);
    }

    /**
     * The element at base + offset. The offset is known to be above -2,000,000,000, so a sum that overflows is never an
     * index of an array, and the overflow only has to be told from a wrong index afterwards.
     */
    public static long getIntAt(Value value, long base, long offset) {
        Value.ArrayValue array = array(value);
        long[] ints = array.ints;
        long index = base + offset;
        if (ints != null && ints.length == array.size && index >= 0 && index < ints.length) return ints[(int) index];
        return slowInt(array, Math.addExact(base, offset));
    }
    public static double getDoubleAt(Value value, long base, long offset) {
        Value.ArrayValue array = array(value);
        double[] doubles = array.doubles;
        long index = base + offset;
        if (doubles != null && doubles.length == array.size && index >= 0 && index < doubles.length) return doubles[(int) index];
        return slowDouble(array, Math.addExact(base, offset));
    }
    /** A product in an index: unlike multiplyExact, the JIT can move this out of a loop. */
    public static long product(long left, long right) {
        long high = Math.multiplyHigh(left, right), exact = left * right;
        if (high != (exact >> 63)) throw new RuntimeError("Int overflow");
        return exact;
    }

    /** Fails like `updated` does, before its new element is evaluated. */
    public static void checkIndex(Value value, long index) { target(value, index); }

    /** The row to change in place: a copy that is put into the matrix, unless it already is one made for this mark. */
    public static Value ownRow(Value matrix, long index, Value mark) { return ownRow(matrix, index, (Object) mark); }
    private static Value ownRow(Value matrix, long index, Object mark) {
        Value[] rows = array(matrix).items;
        Value.ArrayValue row = array(rows[(int) index]);
        if (row.owner == mark) return row;
        row = row.copy();
        row.owner = mark;
        rows[(int) index] = row;
        return row;
    }

    /** The owner of arrays that only one field sees, and of rows that only such an array holds. */
    private static final Object FIELD = new Object();
    /** The array of a field, to change in place: a copy, unless it already is one that nothing else has seen. */
    public static Value claim(Value value) {
        Value.ArrayValue array = array(value);
        if (array.owner == FIELD) return array;
        array = array.copy();
        if (array.items != null) for (Value item : array.items) if (item instanceof Value.ArrayValue row && row.owner == FIELD) row.owner = null;
        array.owner = FIELD;
        return array;
    }
    public static Value claimRow(Value matrix, long index) { return ownRow(matrix, index, FIELD); }
    /** What is read from a field may be seen from elsewhere from now on. */
    public static Value share(Value value) {
        if (value instanceof Value.ArrayValue array && array.owner == FIELD) array.owner = null;
        return value;
    }

    /** An array of numbers that a loop is going to change in place. */
    public static Value own(Value value, long owned) { return owned != 0 ? value : array(value).copy(); }
    public static void setInt(Value value, long index, long element) {
        Value.ArrayValue array = array(value);
        long[] ints = array.ints;
        if (ints != null && ints.length == array.size && index >= 0 && index < ints.length) ints[(int) index] = element;
        else if (target(value, index).ints != null) ints[(int) index] = element;
        else array.items[(int) index] = boxInt(element);
    }
    public static void setDouble(Value value, long index, double element) {
        Value.ArrayValue array = array(value);
        double[] doubles = array.doubles;
        if (doubles != null && doubles.length == array.size && index >= 0 && index < doubles.length) doubles[(int) index] = element;
        else if (target(value, index).doubles != null) doubles[(int) index] = element;
        else array.items[(int) index] = boxDouble(element);
    }

    public static boolean getBool(Value value, long index) {
        Value.ArrayValue array = array(value);
        if (index < 0 || index >= array.size) throw outside();
        return unboxBool(array.items[(int) index]);
    }
    public static Value get(Value value, long index) {
        Value.ArrayValue array = array(value);
        if (index < 0 || index >= array.size) throw outside();
        return array.items != null ? array.items[(int) index] : array.get((int) index);
    }
    /** `value[position]` of an array or a String, with an Int or a range. */
    public static Value at(Value value, Value position) { return Interpreter.access(value, position); }

    public static Value append(Value value, Value element) {
        Value.ArrayValue array = array(value);
        if (array.size >= Interpreter.MAX_ARRAY) throw new RuntimeError("Array is too long");
        Value.ArrayValue longer = array.append(element);
        if (array.owner == FIELD) longer.owner = FIELD;
        return longer;
    }
    public static Value join(Value left, Value right) {
        Value.ArrayValue first = array(left), second = array(right);
        if ((long) first.size + second.size > Interpreter.MAX_ARRAY) throw new RuntimeError("Array is too long");
        return Value.ArrayValue.concat(List.of(first, second));
    }

    private static RuntimeError outside(long index) { return new RuntimeError("Array index out of bounds: " + index); }
    private static Value.ArrayValue target(Value value, long index) {
        Value.ArrayValue array = array(value);
        if (index < 0 || index >= array.size) throw outside(index);
        return array;
    }
    /** `updated`; when nothing else can see the array, owned is 1 and it is changed in place. */
    public static Value updateInt(Value value, long index, long element, long owned) {
        Value.ArrayValue array = target(value, index);
        if (owned != 0 && array.ints != null) {
            array.overwrite((int) index, element);
            return array;
        }
        return array.updated((int) index, boxInt(element));
    }
    public static Value updateDouble(Value value, long index, double element, long owned) {
        Value.ArrayValue array = target(value, index);
        if (owned != 0 && array.doubles != null) {
            array.overwrite((int) index, element);
            return array;
        }
        return array.updated((int) index, boxDouble(element));
    }
    public static Value update(Value value, long index, Value element, long owned) {
        Value.ArrayValue array = target(value, index);
        if (owned != 0) {
            // in generic code the numbers of an array of numbers arrive boxed
            if (array.items != null) array.overwrite((int) index, element);
            else if (array.ints != null && element instanceof Value.IntValue number) array.overwrite((int) index, number.value());
            else if (array.doubles != null && element instanceof Value.DoubleValue number) array.overwrite((int) index, number.value());
            else return array.updated((int) index, element);
            return array;
        }
        return array.updated((int) index, element);
    }

    /** The same for operands of which some are results that nothing else uses: bit 0 for the left one, bit 1 for the right one. */
    public static Value elementwiseReusing(Value left, Value right, long operator, long free) {
        if (vector(left) && vector(right)) {
            Value room = (free & 1) != 0 && left instanceof Value.ArrayValue ? left : (free & 2) != 0 ? right : null;
            Value fast = NumberArrays.elementwise(left, right, OPERATORS[(int) operator], room instanceof Value.ArrayValue array ? array : null);
            if (fast != null) return fast;
        }
        return elementwise(left, right, operator);
    }
    private static boolean vector(Value value) {
        return value instanceof Value.DoubleValue || value instanceof Value.IntValue
                || value instanceof Value.ArrayValue array && array.items == null && array.size > 0;
    }

    private static final String[] OPERATORS = {"+", "-", "*", "/", "%", "==", "!=", "<", "<=", ">", ">=", "&", "|", "**"};
    static int operator(String text) {
        for (int i = 0; i < OPERATORS.length; i++) if (OPERATORS[i].equals(text)) return i;
        throw new IllegalStateException("No operator " + text);
    }
    public static Value elementwise(Value left, Value right, long operator) {
        return EMBEDDED.get().combine(left, right, OPERATORS[(int) operator]);
    }

    public static long intsSum(Value value) {
        long total = 0;
        for (int i = 0, n = array(value).size; i < n; i++) total = Math.addExact(total, getInt(value, i));
        return total;
    }
    public static long intsMin(Value value) {
        long best = getInt(filled(value, "min"), 0);
        for (int i = 1, n = array(value).size; i < n; i++) best = Math.min(best, getInt(value, i));
        return best;
    }
    public static long intsMax(Value value) {
        long best = getInt(filled(value, "max"), 0);
        for (int i = 1, n = array(value).size; i < n; i++) best = Math.max(best, getInt(value, i));
        return best;
    }
    public static double doublesSum(Value value) {
        double total = 0;
        for (int i = 0, n = array(value).size; i < n; i++) total += getDouble(value, i);
        return finite(total);
    }
    public static double doublesMin(Value value) {
        double best = getDouble(filled(value, "min"), 0);
        for (int i = 1, n = array(value).size; i < n; i++) best = Math.min(best, getDouble(value, i));
        return best;
    }
    public static double doublesMax(Value value) {
        double best = getDouble(filled(value, "max"), 0);
        for (int i = 1, n = array(value).size; i < n; i++) best = Math.max(best, getDouble(value, i));
        return best;
    }
    private static Value filled(Value value, String operation) {
        if (array(value).size == 0) throw new RuntimeError("Cannot reduce empty array with " + operation);
        return value;
    }

    /** What `x op= y` does when only running tells whether x is a number or an array. */
    public static Value combine(Value left, Value right, long operator) {
        if (left instanceof Value.StringValue && OPERATORS[(int) operator].equals("+")) return concat(left, right);
        if (left instanceof Value.IntValue && right instanceof Value.IntValue) {
            long a = unboxInt(left), b = unboxInt(right);
            return boxInt(switch (OPERATORS[(int) operator]) {
                case "+" -> Math.addExact(a, b);
                case "-" -> Math.subtractExact(a, b);
                case "*" -> Math.multiplyExact(a, b);
                case "/" -> divide(a, b);
                default -> remainder(a, b);
            });
        }
        if (left instanceof Value.DoubleValue && right instanceof Value.DoubleValue) {
            double a = unboxDouble(left), b = unboxDouble(right);
            return boxDouble(finite(switch (OPERATORS[(int) operator]) {
                case "+" -> a + b;
                case "-" -> a - b;
                case "*" -> a * b;
                case "/" -> divideDouble(a, b);
                default -> remainderDouble(a, b);
            }));
        }
        return elementwise(left, right, operator);
    }

    public static Value builder(long expected) { return new VmObject.Builder((int) Math.min(expected, Interpreter.MAX_ARRAY)); }
    public static void addInt(Value builder, long value) { ((VmObject.Builder) builder).add(value); }
    public static void addBool(Value builder, long value) { ((VmObject.Builder) builder).add(boxBool(value)); }
    public static void addDouble(Value builder, double value) { ((VmObject.Builder) builder).add(value); }
    public static void addValue(Value builder, Value value) { ((VmObject.Builder) builder).add(value); }
    public static Value built(Value builder) { return ((VmObject.Builder) builder).finish(); }
    /** For a literal whose element types could not be checked before running. */
    public static Value builtAlike(Value builder) {
        Value.ArrayValue array = ((VmObject.Builder) builder).finish();
        Interpreter.checkArrayElementTypes(array.values(), 0);
        return array;
    }

    /** Whether an array or a range has the item. */
    public static boolean contains(Value item, Value container) {
        if (container instanceof Value.RangeValue range) {
            long number = unboxInt(item);
            return number >= range.start() && number < range.end();
        }
        Value.ArrayValue array = array(container);
        if (array.size == 0) return false;
        if (scalar(item) && scalar(array.get(0)) && item.getClass() != array.get(0).getClass()) {
            throw new RuntimeError("Membership type mismatch");
        }
        return array.indexOf(item, VmRuntime::equal) >= 0;
    }
    /** The first position of an equal element, or -1. */
    public static long position(Value container, Value item) { return array(container).indexOf(item, VmRuntime::equal); }
    private static boolean scalar(Value value) {
        return value instanceof Value.IntValue || value instanceof Value.DoubleValue || value instanceof Value.StringValue
                || value instanceof Value.BoolValue;
    }

    // ---- comparing ----

    public static boolean equal(Value left, Value right) {
        if (left instanceof Value.StringValue a && right instanceof Value.StringValue b) return a.equals(b);
        if (left instanceof Value.NullValue || right instanceof Value.NullValue) {
            return left instanceof Value.NullValue && right instanceof Value.NullValue;
        }
        if (left instanceof Value.ArrayValue a && right instanceof Value.ArrayValue b) {
            if (a.size != b.size) return false;
            for (int i = 0; i < a.size; i++) if (!equal(a.get(i), b.get(i))) return false;
            return true;
        }
        if (left instanceof VmObject object && object.type.kind >= VmProgram.LAMBDA && right.getClass() == left.getClass()) {
            throw new RuntimeError("Comparison does not support this kind of value");
        }
        return left.equals(right);
    }

    /** Below, at or above zero, as the left side comes before, with or after the right one. */
    public static long order(Value left, Value right) {
        if (left instanceof Value.IntValue a && right instanceof Value.IntValue b) return Long.compare(a.value(), b.value());
        if (left instanceof Value.DoubleValue a && right instanceof Value.DoubleValue b) return Double.compare(a.value(), b.value());
        return text(left).compareTo(text(right));
    }

    // ---- Result ----

    public static Value success(Value value) { return new Value.ResultValue(true, value); }
    public static Value failure(Value value) { return new Value.ResultValue(false, value); }
    private static Value.ResultValue result(Value value) {
        if (value instanceof Value.ResultValue result) return result;
        throw new RuntimeError("Expected a Result");
    }
    public static boolean succeeded(Value value) { return result(value).success(); }
    public static Value payload(Value value) { return result(value).value(); }

    // ---- not for the RT instruction: these need more than numbers and values ----

    static final ThreadLocal<Interpreter> EMBEDDED = ThreadLocal.withInitial(Interpreter::embedded);

    /** Hands the constants of a program to its class initializers. */
    public static Object constant(int number) { return VmTranslator.constant(number); }

    public static void count(Value[] arguments, int expected) {
        if (arguments.length != expected) throw new RuntimeError("Function value argument count mismatch");
    }

    public static Value eval(Context context, int site, Value[] operands) {
        return EMBEDDED.get().evaluateSite(context.program.sites.get(site), operands);
    }

    public static Value callNative(Context context, int number, Value[] arguments) {
        return context.natives[number].call(List.of(arguments));
    }

    public static void print(Context context, Value value) {
        String text = Value.display(value);
        synchronized (context) { context.output.accept(text); }
    }

    public static Value call(Value function, Value[] arguments) {
        if (!(function instanceof VmObject object)) throw new RuntimeError("Expected function value");
        return switch (arguments.length) {
            case 0 -> object.call0();
            case 1 -> object.call1(arguments[0]);
            case 2 -> object.call2(arguments[0], arguments[1]);
            case 3 -> object.call3(arguments[0], arguments[1], arguments[2]);
            default -> object.callN(arguments);
        };
    }

    static boolean is(Context context, Value value, int test) { return is(context, value, context.program.tests.get(test)); }

    public static boolean isKind(Context context, Value value, int test) { return is(context, value, test); }

    private static boolean is(Context context, Value value, VmProgram.Test test) {
        return switch (test.kind()) {
            case 'I' -> value instanceof Value.IntValue;
            case 'D' -> value instanceof Value.DoubleValue;
            case 'B' -> value instanceof Value.BoolValue;
            case 'S' -> value instanceof Value.StringValue;
            case 'U' -> value instanceof Value.UnitValue;
            case 'G' -> value instanceof Value.RangeValue;
            case '*' -> !(value instanceof Value.NullValue);
            case 'N' -> value instanceof VmObject object && object.type.isa(test.declaration());
            case '?' -> value instanceof Value.NullValue || is(context, value, test.inner());
            case 'A' -> {
                if (!(value instanceof Value.ArrayValue array)) yield false;
                // numbers are kept unboxed, so one of them speaks for all
                int count = array.items == null ? Math.min(1, array.size) : array.size;
                for (int i = 0; i < count; i++) if (!is(context, array.get(i), test.inner())) yield false;
                yield true;
            }
            case 'T' -> value instanceof Value.TaskValue;
            case 'E' -> value instanceof Value.ResultValue result
                    && is(context, result.value(), result.success() ? test.inner() : context.program.tests.get(test.declaration()));
            default -> false;
        };
    }

    public static RuntimeException failure(Context context, int message) {
        return new RuntimeError(context.program.strings.get(message));
    }
    public static Value caught(Throwable error) { return new VmObject.Caught(error); }
    public static Throwable thrown(Value value) { return ((VmObject.Caught) value).error; }
    static void rethrow(Value value) {
        Throwable error = thrown(value);
        if (error instanceof Error serious) throw serious;
        throw (RuntimeException) error;
    }
    static int tag(Value value) { return ((VmObject) value).type.tag; }
    public static RuntimeException uninitialized(Context context, int global) {
        return new RuntimeError("Variable is not initialized: " + context.program.globalNames.get(global));
    }
    public static RuntimeException unimplemented() { return new RuntimeError("Method does not belong to receiver"); }

    // ---- running ----

    /** Runs translated to JVM bytecode, or on the VM where that is not possible or not wanted. */
    public static void run(VmProgram program, NativeLibrary natives, Consumer<String> output, boolean translate) {
        Context context = new Context(program, natives, output);
        if (program.tasks()) {
            VmTasks.Engine engine = translate ? VmTranslator.link(context) : null;
            if (engine == null) engine = new VmMachine(context);
            VmTasks.run(program, engine, (Runnable) engine);
            return;
        }
        Runnable main = translate ? VmTranslator.link(context) : null;
        if (main == null) main = new VmMachine(context);
        Interpreter.onDeepStack(main);
    }

    /** The error to report for whatever stopped the program at the given place. */
    static RuntimeError explain(Throwable problem, VmProgram.Function function, int pc) {
        RuntimeError error;
        if (problem instanceof RuntimeError known) error = known;
        else if (problem instanceof StackOverflowError) error = new RuntimeError("Evaluation depth limit exceeded");
        else if (problem instanceof ArithmeticException) error = new RuntimeError("Int overflow");
        else if (problem instanceof ArrayIndexOutOfBoundsException) error = outside();
        else if (problem instanceof OutOfMemoryError) error = new RuntimeError("Out of memory");
        else if (problem instanceof RuntimeException other) throw other;
        else throw (Error) problem;
        if (function != null) error.locate(function.place(pc));
        return error;
    }
}
