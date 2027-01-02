package lunet.runtime;

import java.lang.reflect.InvocationTargetException;

import lunet.runtime.VmProgram.Function;
import lunet.runtime.VmProgram.Op;
import lunet.runtime.VmProgram.Type;

/**
 * 命令列をそのまま順に実行する VM です。JVM への変換（{@link VmTranslator}）ができないときの実行と、変換結果との比較に使います。
 */
final class VmMachine implements Runnable, VmTasks.Engine {
    private final VmRuntime.Context context;
    private final VmProgram program;
    private final long[] globalInts;
    private final double[] globalDoubles;
    private final Value[] globalValues;
    private final boolean[] initialized;
    private final Value[] texts;
    private final Item[] singles;
    /** The kinds behind each runtime function, so that a call does not look them up by name. */
    private final String[] helperParams = new String[VmRuntime.HELPERS.size()];
    private final char[] helperResults = new char[VmRuntime.HELPERS.size()];
    private final Fast[] fast = new Fast[VmRuntime.HELPERS.size()];

    /** Where a function leaves its result. */
    private long intResult;
    private double doubleResult;
    private Value valueResult;

    /** The runtime functions that loops call all the time go without reflection. */
    private enum Fast { getInt, getDouble, getBool, get, length, boxInt, boxDouble, boxBool, unboxInt, unboxDouble, unboxBool,
        updateInt, updateDouble, update, append, addInt, addDouble, addValue, equal, concat, contains, position, negate, sqrt }

    VmMachine(VmRuntime.Context context) {
        this.context = context;
        program = context.program;
        int count = program.globals.length();
        globalInts = new long[count];
        globalDoubles = new double[count];
        globalValues = new Value[count];
        initialized = new boolean[count];
        texts = program.strings.stream().map(Value.StringValue::new).toArray(Value[]::new);
        singles = new Item[program.types.size()];
        for (int i = 0; i < fast.length; i++) {
            VmRuntime.Helper helper = VmRuntime.HELPERS.get(i);
            helperParams[i] = helper.params();
            helperResults[i] = helper.result().charAt(0);
        }
        for (Fast each : Fast.values()) fast[VmRuntime.helper(each.name())] = each;
    }

    @Override public VmMachine fork(VmTasks.Copier copier) {
        VmMachine other = new VmMachine(context);
        copier.engine = other;
        System.arraycopy(globalInts, 0, other.globalInts, 0, globalInts.length);
        System.arraycopy(globalDoubles, 0, other.globalDoubles, 0, globalDoubles.length);
        System.arraycopy(initialized, 0, other.initialized, 0, initialized.length);
        for (int i = 0; i < globalValues.length; i++) other.globalValues[i] = copier.copy(globalValues[i]);
        return other;
    }
    @Override public VmObject duplicate(VmObject object) {
        Item item = (Item) object;
        return item.type.fields.isEmpty() ? single(item.type) : new Item(item.type, item.numbers.clone(), item.values.clone());
    }
    private Item single(VmProgram.Type type) {
        if (singles[type.id] == null) singles[type.id] = new Item(type, NO_NUMBERS, NO_VALUES);
        return singles[type.id];
    }
    @Override public Object globals() { return null; }
    @Override public RuntimeError locate(Throwable problem) { return VmRuntime.explain(problem, null, 0); }

    @Override public void run() {
        Function main = program.functions.get(0);
        execute(main, new long[main.ints], new double[main.doubles], new Value[main.refs]);
    }

    private final class Item extends VmObject {
        private final long[] numbers;
        private final Value[] values;

        Item(Type type, long[] numbers, Value[] values) {
            super(type);
            this.numbers = numbers;
            this.values = values;
        }

        @Override public Value field(int index) {
            return switch (type.fields.charAt(index)) {
                case 'I' -> VmRuntime.boxInt(numbers[index]);
                case 'B' -> VmRuntime.boxBool(numbers[index]);
                case 'D' -> VmRuntime.boxDouble(Double.longBitsToDouble(numbers[index]));
                default -> values[index];
            };
        }

        @Override public void set(int index, Value value) { values[index] = value; }

        @Override public Value call0() { return callN(new Value[0]); }
        @Override public Value call1(Value a) { return callN(new Value[] {a}); }
        @Override public Value call2(Value a, Value b) { return callN(new Value[] {a, b}); }
        @Override public Value call3(Value a, Value b, Value c) { return callN(new Value[] {a, b, c}); }
        @Override public Value callN(Value[] arguments) {
            if (type.body < 0 || arguments.length != type.arity) throw new RuntimeError("Function value argument count mismatch");
            Function body = program.functions.get(type.body);
            Value[] refs = new Value[body.refs];
            refs[0] = this;
            System.arraycopy(arguments, 0, refs, 1, arguments.length);
            execute(body, new long[body.ints], new double[body.doubles], refs);
            return valueResult;
        }
    }

    private static final long[] NO_NUMBERS = {};
    private static final Value[] NO_VALUES = {};

    private Item create(Type type, int[] code, int at, long[] ints, double[] doubles, Value[] refs) {
        String fields = type.fields;
        long[] numbers = NO_NUMBERS;
        Value[] values = NO_VALUES;
        for (int i = 0; i < fields.length(); i++) {
            char kind = fields.charAt(i);
            int register = code[at + i];
            if (kind == 'R') {
                if (values == NO_VALUES) values = new Value[fields.length()];
                values[i] = refs[register];
            } else {
                if (numbers == NO_NUMBERS) numbers = new long[fields.length()];
                numbers[i] = kind == 'D' ? Double.doubleToRawLongBits(doubles[register]) : ints[register];
            }
        }
        return new Item(type, numbers, values);
    }

    private static Value[] list(int[] code, int at, Value[] refs) {
        Value[] result = new Value[code[at]];
        for (int i = 0; i < result.length; i++) result[i] = refs[code[at + 1 + i]];
        return result;
    }

    /** Calls the function; its arguments are named from `at` on, and `receiver` comes before them if there is one. */
    private void call(Function f, Value receiver, int[] code, int at, long[] ints, double[] doubles, Value[] refs) {
        long[] newInts = new long[f.ints];
        double[] newDoubles = new double[f.doubles];
        Value[] newRefs = new Value[f.refs];
        int i = 0, d = 0, r = 0, first = 0;
        if (receiver != null) {
            newRefs[r++] = receiver;
            first = 1;
        }
        String params = f.params;
        for (int k = first; k < params.length(); k++) {
            int register = code[at++];
            switch (params.charAt(k)) {
                case 'I', 'B' -> newInts[i++] = ints[register];
                case 'D' -> newDoubles[d++] = doubles[register];
                default -> newRefs[r++] = refs[register];
            }
        }
        execute(f, newInts, newDoubles, newRefs);
    }

    private void execute(Function f, long[] ints, double[] doubles, Value[] refs) {
        int pc = 0;
        while (true) {
            // the loop below keeps its position here, for the error message and the handlers
            int[] at = {pc};
            try {
                loop(f, at, ints, doubles, refs);
                return;
            } catch (RuntimeException | StackOverflowError | OutOfMemoryError problem) {
                RuntimeError error = VmRuntime.explain(problem, f, at[0]);
                pc = -1;
                for (int i = 0; i < f.handlers.length && pc < 0; i += 4) {
                    if (at[0] >= f.handlers[i] && at[0] < f.handlers[i + 1]) {
                        refs[f.handlers[i + 3]] = VmRuntime.caught(error);
                        pc = f.handlers[i + 2];
                    }
                }
                if (pc < 0) throw error;
            }
        }
    }

    private void store(char kind, int register, long[] ints, double[] doubles, Value[] refs) {
        switch (kind) {
            case 'I', 'B' -> ints[register] = intResult;
            case 'D' -> doubles[register] = doubleResult;
            default -> refs[register] = valueResult;
        }
    }

    private void loop(Function f, int[] at, long[] ints, double[] doubles, Value[] refs) {
        int[] code = f.code;
        int pc = at[0];
        Op[] ops = VmProgram.OPS;
        while (true) {
            at[0] = pc;
            switch (ops[code[pc]]) {
                case ICONST -> { ints[code[pc + 1]] = code[pc + 2]; pc += 3; }
                case LCONST -> { ints[code[pc + 1]] = ((long) code[pc + 3] << 32) | (code[pc + 2] & 0xFFFFFFFFL); pc += 4; }
                case DCONST -> { doubles[code[pc + 1]] = program.numbers.get(code[pc + 2]); pc += 3; }
                case STR -> { refs[code[pc + 1]] = texts[code[pc + 2]]; pc += 3; }
                case NULL -> { refs[code[pc + 1]] = VmRuntime.nothing(); pc += 2; }
                case UNIT -> { refs[code[pc + 1]] = VmRuntime.unit(); pc += 2; }
                case IMOV -> { ints[code[pc + 1]] = ints[code[pc + 2]]; pc += 3; }
                case DMOV -> { doubles[code[pc + 1]] = doubles[code[pc + 2]]; pc += 3; }
                case RMOV -> { refs[code[pc + 1]] = refs[code[pc + 2]]; pc += 3; }
                case IADD -> { ints[code[pc + 1]] = Math.addExact(ints[code[pc + 2]], ints[code[pc + 3]]); pc += 4; }
                case ISUB -> { ints[code[pc + 1]] = Math.subtractExact(ints[code[pc + 2]], ints[code[pc + 3]]); pc += 4; }
                case IMUL -> { ints[code[pc + 1]] = Math.multiplyExact(ints[code[pc + 2]], ints[code[pc + 3]]); pc += 4; }
                case IDIV -> { ints[code[pc + 1]] = VmRuntime.divide(ints[code[pc + 2]], ints[code[pc + 3]]); pc += 4; }
                case IREM -> { ints[code[pc + 1]] = VmRuntime.remainder(ints[code[pc + 2]], ints[code[pc + 3]]); pc += 4; }
                case IINC -> { ints[code[pc + 1]]++; pc += 2; }
                case DADD -> { doubles[code[pc + 1]] = doubles[code[pc + 2]] + doubles[code[pc + 3]]; pc += 4; }
                case DSUB -> { doubles[code[pc + 1]] = doubles[code[pc + 2]] - doubles[code[pc + 3]]; pc += 4; }
                case DMUL -> { doubles[code[pc + 1]] = doubles[code[pc + 2]] * doubles[code[pc + 3]]; pc += 4; }
                case DDIV -> { doubles[code[pc + 1]] = VmRuntime.divideDouble(doubles[code[pc + 2]], doubles[code[pc + 3]]); pc += 4; }
                case DREM -> { doubles[code[pc + 1]] = VmRuntime.remainderDouble(doubles[code[pc + 2]], doubles[code[pc + 3]]); pc += 4; }
                case DNEG -> { doubles[code[pc + 1]] = -doubles[code[pc + 2]]; pc += 3; }
                case DCHK -> { doubles[code[pc + 1]] = VmRuntime.finite(doubles[code[pc + 2]]); pc += 3; }
                case DFIN -> { doubles[code[pc + 1]] = VmRuntime.bounded(doubles[code[pc + 2]]); pc += 3; }
                case I2D -> { doubles[code[pc + 1]] = ints[code[pc + 2]]; pc += 3; }
                case JMP -> pc = code[pc + 1];
                case JEQ -> pc = ints[code[pc + 1]] == ints[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case JNE -> pc = ints[code[pc + 1]] != ints[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case JLT -> pc = ints[code[pc + 1]] < ints[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case JLE -> pc = ints[code[pc + 1]] <= ints[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case JGT -> pc = ints[code[pc + 1]] > ints[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case JGE -> pc = ints[code[pc + 1]] >= ints[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case DJEQ -> pc = doubles[code[pc + 1]] == doubles[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case DJNE -> pc = doubles[code[pc + 1]] != doubles[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case DJLT -> pc = doubles[code[pc + 1]] < doubles[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case DJLE -> pc = doubles[code[pc + 1]] <= doubles[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case DJGT -> pc = doubles[code[pc + 1]] > doubles[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case DJGE -> pc = doubles[code[pc + 1]] >= doubles[code[pc + 2]] ? code[pc + 3] : pc + 4;
                case JT -> pc = ints[code[pc + 1]] != 0 ? code[pc + 2] : pc + 3;
                case JF -> pc = ints[code[pc + 1]] == 0 ? code[pc + 2] : pc + 3;
                case JNULL -> pc = VmRuntime.absent(refs[code[pc + 1]]) ? code[pc + 2] : pc + 3;
                case JNN -> pc = !VmRuntime.absent(refs[code[pc + 1]]) ? code[pc + 2] : pc + 3;
                case CALL -> {
                    Function target = program.functions.get(code[pc + 1]);
                    call(target, null, code, pc + 3, ints, doubles, refs);
                    store(target.result, code[pc + 2], ints, doubles, refs);
                    pc += 3 + target.params.length();
                }
                case CALLV -> {
                    Value receiver = refs[code[pc + 3]];
                    int body = receiver instanceof VmObject object ? object.type.method(code[pc + 1]) : -1;
                    if (body < 0) throw VmRuntime.unimplemented();
                    Function target = program.functions.get(body);
                    call(target, receiver, code, pc + 4, ints, doubles, refs);
                    store(target.result, code[pc + 2], ints, doubles, refs);
                    pc += 3 + target.params.length();
                }
                case CALLC -> {
                    refs[code[pc + 1]] = VmRuntime.call(refs[code[pc + 2]], list(code, pc + 3, refs));
                    pc += 4 + code[pc + 3];
                }
                case NEW -> {
                    Type type = program.types.get(code[pc + 1]);
                    refs[code[pc + 2]] = create(type, code, pc + 3, ints, doubles, refs);
                    pc += 3 + type.fields.length();
                }
                case SINGLE -> {
                    int type = code[pc + 2];
                    refs[code[pc + 1]] = single(program.types.get(type));
                    pc += 3;
                }
                case GETF -> {
                    Item item = (Item) refs[code[pc + 4]];
                    int field = code[pc + 2], target = code[pc + 3];
                    switch (item.type.fields.charAt(field)) {
                        case 'I', 'B' -> ints[target] = item.numbers[field];
                        case 'D' -> doubles[target] = Double.longBitsToDouble(item.numbers[field]);
                        default -> refs[target] = item.values[field];
                    }
                    pc += 5;
                }
                case PUTF -> {
                    Item item = (Item) refs[code[pc + 3]];
                    int field = code[pc + 2], value = code[pc + 4];
                    switch (item.type.fields.charAt(field)) {
                        case 'I', 'B' -> item.numbers[field] = ints[value];
                        case 'D' -> item.numbers[field] = Double.doubleToRawLongBits(doubles[value]);
                        default -> item.values[field] = refs[value];
                    }
                    pc += 5;
                }
                case TAG -> { ints[code[pc + 1]] = VmRuntime.tag(refs[code[pc + 2]]); pc += 3; }
                case GGET -> {
                    int global = code[pc + 1];
                    switch (program.globals.charAt(global)) {
                        case 'I', 'B' -> ints[code[pc + 2]] = globalInts[global];
                        case 'D' -> doubles[code[pc + 2]] = globalDoubles[global];
                        default -> refs[code[pc + 2]] = globalValues[global];
                    }
                    pc += 3;
                }
                case GPUT -> {
                    int global = code[pc + 1];
                    initialized[global] = true;
                    switch (program.globals.charAt(global)) {
                        case 'I', 'B' -> globalInts[global] = ints[code[pc + 2]];
                        case 'D' -> globalDoubles[global] = doubles[code[pc + 2]];
                        default -> globalValues[global] = refs[code[pc + 2]];
                    }
                    pc += 3;
                }
                case GCHK -> {
                    if (!initialized[code[pc + 1]]) throw VmRuntime.uninitialized(context, code[pc + 1]);
                    pc += 2;
                }
                case RT -> pc = helper(code, pc, ints, doubles, refs);
                case NATIVE -> {
                    refs[code[pc + 1]] = VmRuntime.callNative(context, code[pc + 2], list(code, pc + 3, refs));
                    pc += 4 + code[pc + 3];
                }
                case EVAL -> {
                    refs[code[pc + 1]] = VmRuntime.eval(context, code[pc + 2], list(code, pc + 3, refs));
                    pc += 4 + code[pc + 3];
                }
                case PRINT -> { VmRuntime.print(context, refs[code[pc + 1]]); pc += 2; }
                case IS -> { ints[code[pc + 1]] = VmRuntime.isKind(context, refs[code[pc + 2]], code[pc + 3]) ? 1 : 0; pc += 4; }
                case RET -> {
                    switch (f.result) {
                        case 'I', 'B' -> intResult = ints[code[pc + 1]];
                        case 'D' -> doubleResult = doubles[code[pc + 1]];
                        default -> valueResult = refs[code[pc + 1]];
                    }
                    return;
                }
                case FAIL -> throw VmRuntime.failure(context, code[pc + 1]);
                case THROW -> VmRuntime.rethrow(refs[code[pc + 1]]);
            }
        }
    }

    private int helper(int[] code, int pc, long[] ints, double[] doubles, Value[] refs) {
        int number = code[pc + 1];
        Fast known = fast[number];
        if (known == null) return reflect(code, pc, ints, doubles, refs);
        int a = code[pc + 2], b = code[pc + 3];
        switch (known) {
            case getInt -> ints[a] = VmRuntime.getInt(refs[b], ints[code[pc + 4]]);
            case getDouble -> doubles[a] = VmRuntime.getDouble(refs[b], ints[code[pc + 4]]);
            case getBool -> ints[a] = VmRuntime.getBool(refs[b], ints[code[pc + 4]]) ? 1 : 0;
            case get -> refs[a] = VmRuntime.get(refs[b], ints[code[pc + 4]]);
            case length -> ints[a] = VmRuntime.length(refs[b]);
            case boxInt -> refs[a] = VmRuntime.boxInt(ints[b]);
            case boxDouble -> refs[a] = VmRuntime.boxDouble(doubles[b]);
            case boxBool -> refs[a] = VmRuntime.boxBool(ints[b]);
            case unboxInt -> ints[a] = VmRuntime.unboxInt(refs[b]);
            case unboxDouble -> doubles[a] = VmRuntime.unboxDouble(refs[b]);
            case unboxBool -> ints[a] = VmRuntime.unboxBool(refs[b]) ? 1 : 0;
            case updateInt -> refs[a] = VmRuntime.updateInt(refs[b], ints[code[pc + 4]], ints[code[pc + 5]], ints[code[pc + 6]]);
            case updateDouble -> refs[a] = VmRuntime.updateDouble(refs[b], ints[code[pc + 4]], doubles[code[pc + 5]], ints[code[pc + 6]]);
            case update -> refs[a] = VmRuntime.update(refs[b], ints[code[pc + 4]], refs[code[pc + 5]], ints[code[pc + 6]]);
            case append -> refs[a] = VmRuntime.append(refs[b], refs[code[pc + 4]]);
            case addInt -> VmRuntime.addInt(refs[a], ints[b]);
            case addDouble -> VmRuntime.addDouble(refs[a], doubles[b]);
            case addValue -> VmRuntime.addValue(refs[a], refs[b]);
            case equal -> ints[a] = VmRuntime.equal(refs[b], refs[code[pc + 4]]) ? 1 : 0;
            case concat -> refs[a] = VmRuntime.concat(refs[b], refs[code[pc + 4]]);
            case contains -> ints[a] = VmRuntime.contains(refs[b], refs[code[pc + 4]]) ? 1 : 0;
            case position -> ints[a] = VmRuntime.position(refs[b], refs[code[pc + 4]]);
            case negate -> ints[a] = VmRuntime.negate(ints[b]);
            case sqrt -> doubles[a] = VmRuntime.sqrt(doubles[b]);
        }
        return pc + 2 + helperParams[number].length() + (helperResults[number] == 'V' ? 0 : 1);
    }

    private int reflect(int[] code, int pc, long[] ints, double[] doubles, Value[] refs) {
        int number = code[pc + 1];
        String params = helperParams[number];
        char kind = helperResults[number];
        int at = pc + (kind == 'V' ? 2 : 3);
        Object[] arguments = new Object[params.length()];
        for (int i = 0; i < arguments.length; i++) {
            int register = code[at + i];
            arguments[i] = switch (params.charAt(i)) {
                case 'I' -> (Object) ints[register];
                case 'D' -> doubles[register];
                default -> refs[register];
            };
        }
        Object result;
        try {
            result = VmRuntime.HELPERS.get(number).method().invoke(null, arguments);
        } catch (InvocationTargetException error) {
            if (error.getCause() instanceof Error serious) throw serious;
            throw (RuntimeException) error.getCause();
        } catch (IllegalAccessException error) {
            throw new IllegalStateException(error);
        }
        switch (kind) {
            case 'V' -> { }
            case 'I' -> ints[code[pc + 2]] = (Long) result;
            case 'B' -> ints[code[pc + 2]] = (Boolean) result ? 1 : 0;
            case 'D' -> doubles[code[pc + 2]] = (Double) result;
            default -> refs[code[pc + 2]] = (Value) result;
        }
        return at + arguments.length;
    }
}
