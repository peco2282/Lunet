package lunet.runtime;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lunet.runtime.ClassFile.Code;
import lunet.runtime.ClassFile.Label;
import lunet.runtime.VmProgram.Function;
import lunet.runtime.VmProgram.Op;
import lunet.runtime.VmProgram.Type;

/**
 * 命令列を JVM のバイトコードに変換し、JIT コンパイラに機械語にさせます。
 * レジスタはローカル変数、関数は static メソッド、型はクラス、セレクタは共通の親クラスの仮想メソッドになります。
 */
final class VmTranslator {
    private static final String HERE = "lunet/program/", VALUE = "lunet/runtime/Value", V = "L" + VALUE + ";",
            RUNTIME = "lunet/runtime/VmRuntime", OBJECT = "lunet/runtime/VmObject", TYPE = "L" + "lunet/runtime/VmProgram$Type;",
            CONTEXT = "L" + RUNTIME + "$Context;", ROOT = HERE + "Root";
    /** How many functions or constants share a class. */
    private static final int GROUP = 1000;

    private final VmProgram program;
    private final VmRuntime.Context context;
    private final Map<String, byte[]> classes = new HashMap<>();
    /** Values the generated code finds in static final fields, which the JIT treats as constants. */
    private final List<Object> constants = new ArrayList<>();
    private final Map<String, Integer> constantNumbers = new HashMap<>();
    private final BitSet guarded = new BitSet();

    private boolean tasks;

    private VmTranslator(VmRuntime.Context context) {
        this.context = context;
        program = context.program;
    }

    /** Taken by the class initializers while a program is loaded. */
    private static final ThreadLocal<Object[]> HANDOVER = new ThreadLocal<>();
    public static Object constant(int number) { return HANDOVER.get()[number]; }

    /** The program ready to run, or null when it does not fit into class files. */
    static Linked link(VmRuntime.Context context) {
        VmTranslator translator = new VmTranslator(context);
        try {
            translator.translate();
        } catch (ClassFile.TooLarge tooLarge) {
            return null;
        }
        return translator.load();
    }

    private Linked load() {
        ClassLoader loader = new ClassLoader(VmTranslator.class.getClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = classes.remove(name);
                if (bytes == null) throw new ClassNotFoundException(name);
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        Runnable main;
        HANDOVER.set(constants.toArray());
        try {
            for (int i = 0; i * GROUP < constants.size(); i++) Class.forName("lunet.program.Data" + i, true, loader);
            main = java.lang.invoke.MethodHandleProxies.asInterfaceInstance(Runnable.class,
                    java.lang.invoke.MethodHandles.publicLookup().findStatic(Class.forName("lunet.program.Code0", true, loader),
                            "start", java.lang.invoke.MethodType.methodType(void.class)));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        } finally {
            HANDOVER.remove();
        }
        return new Linked(main, loader, tasks ? blank(loader) : null);
    }

    private static Object blank(ClassLoader loader) {
        try {
            return Class.forName("lunet.program.Globals", true, loader).getConstructor().newInstance();
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    /** The classes of the program; with tasks, also the global variables of one thread. */
    final class Linked implements Runnable, VmTasks.Engine {
        private final Runnable main;
        private final ClassLoader loader;
        private final Object globals;

        private Linked(Runnable main, ClassLoader loader, Object globals) {
            this.main = main;
            this.loader = loader;
            this.globals = globals;
        }

        @Override public void run() {
            try {
                main.run();
            } catch (RuntimeException | StackOverflowError | OutOfMemoryError problem) {
                throw locate(problem);
            }
        }
        @Override public Linked fork(VmTasks.Copier copier) {
            Linked other = new Linked(main, loader, blank(loader));
            copier.engine = other;
            try {
                for (var field : globals.getClass().getFields()) {
                    Object value = field.get(globals);
                    field.set(other.globals, value instanceof Value each ? copier.copy(each) : value);
                }
            } catch (IllegalAccessException error) {
                throw new IllegalStateException(error);
            }
            return other;
        }
        @Override public VmObject duplicate(VmObject object) { return object.type.fields.isEmpty() ? object : object.duplicate(); }
        @Override public Object globals() { return globals; }
        @Override public RuntimeError locate(Throwable problem) { return VmTranslator.this.locate(problem); }
    }

    /** The innermost function of the program in the stack trace tells where the error happened. */
    private RuntimeError locate(Throwable problem) {
        for (StackTraceElement frame : problem.getStackTrace()) {
            String name = frame.getMethodName();
            if (!frame.getClassName().startsWith("lunet.program.Code") || !name.startsWith("f")) continue;
            Function function = program.functions.get(Integer.parseInt(name.substring(1)));
            int line = frame.getLineNumber();
            return VmRuntime.explain(problem, function, line > 0 ? function.positions[(line - 1) * 3] : 0);
        }
        return VmRuntime.explain(problem, null, 0);
    }

    private static String descriptor(char kind) {
        return switch (kind) {
            case 'I' -> "J";
            case 'B' -> "Z";
            case 'D' -> "D";
            case 'V' -> "V";
            default -> V;
        };
    }
    /** Registers hold a Bool as an Int, and so do signatures and fields of the program. */
    private static String plain(char kind) { return kind == 'B' ? "J" : descriptor(kind); }
    /** The JVM kind of a local variable: an Int is a long, J. */
    private static char local(char kind) { return kind == 'I' || kind == 'B' || kind == 'i' || kind == 'b' ? 'J' : kind == 'D' || kind == 'd' ? 'D' : 'A'; }
    private static boolean wide(char kind) { return local(kind) != 'A'; }

    private static String signature(String params, char result) {
        StringBuilder text = new StringBuilder("(");
        for (char kind : params.toCharArray()) text.append(plain(kind));
        return text.append(')').append(plain(result)).toString();
    }

    private static String home(int function) { return HERE + "Code" + function / GROUP; }
    private static String object(int type) { return HERE + "T" + type; }

    private void constant(Code code, String key, String descriptor, java.util.function.Supplier<Object> value) {
        Integer number = constantNumbers.get(key);
        if (number == null) {
            number = constants.size();
            constants.add(value.get());
            constantNumbers.put(key, number);
        }
        code.field(ClassFile.GETSTATIC, HERE + "Data" + number / GROUP, "c" + number, descriptor);
    }
    private void context(Code code) { constant(code, "context", CONTEXT, () -> context); }

    private void translate() {
        tasks = program.tasks();
        for (Function f : program.functions) {
            for (int pc = 0; pc < f.code.length; pc += program.length(f.code, pc, f)) {
                if (VmProgram.OPS[f.code[pc]] == Op.GCHK) guarded.set(f.code[pc + 1]);
            }
        }
        root();
        for (Type type : program.types) object(type);
        globals();
        for (int first = 0; first < program.functions.size(); first += GROUP) {
            ClassFile file = new ClassFile(HERE + "Code" + first / GROUP, "java/lang/Object", ClassFile.PUBLIC);
            for (int i = first; i < Math.min(first + GROUP, program.functions.size()); i++) function(file, i);
            if (first == 0) {
                Code start = file.method(ClassFile.PUBLIC | ClassFile.STATIC, "start", "()V");
                start.call(ClassFile.INVOKESTATIC, home(0), "f0", signature("", 'R'));
                start.op(ClassFile.POP);
                start.op(ClassFile.RETURN);
                start.finish();
            }
            add(file);
        }
        data();
    }

    private void add(ClassFile file) { classes.put(file.name.replace('/', '.'), file.toBytes()); }

    /** The class above all objects, where every selector has a method. */
    private void root() {
        ClassFile file = new ClassFile(ROOT, OBJECT, ClassFile.PUBLIC | ClassFile.ABSTRACT);
        Code create = file.method(ClassFile.PUBLIC, "<init>", "(" + TYPE + ")V");
        create.load('A', 0);
        create.load('A', 1);
        create.call(ClassFile.INVOKESPECIAL, OBJECT, "<init>", "(" + TYPE + ")V");
        create.op(ClassFile.RETURN);
        create.finish();
        for (int i = 0; i < program.selectors.size(); i++) {
            VmProgram.Selector selector = program.selectors.get(i);
            Code code = file.method(ClassFile.PUBLIC, "v" + i, signature(selector.params(), selector.result()));
            code.call(ClassFile.INVOKESTATIC, RUNTIME, "unimplemented", "()Ljava/lang/RuntimeException;");
            code.op(ClassFile.ATHROW);
            code.finish();
        }
        add(file);
    }

    private void object(Type type) {
        String above = type.parent < 0 ? ROOT : object(type.parent);
        int inherited = type.parent < 0 ? 0 : program.types.get(type.parent).fields.length();
        ClassFile file = new ClassFile(object(type.id), above, ClassFile.PUBLIC);
        String fields = type.fields;
        for (int i = inherited; i < fields.length(); i++) file.field(ClassFile.PUBLIC, "a" + i, plain(fields.charAt(i)));

        String kinds = signature(fields, 'V');
        Code create = file.method(ClassFile.PUBLIC, "<init>", "(" + TYPE + kinds.substring(1));
        create.load('A', 0);
        create.load('A', 1);
        int[] at = new int[fields.length()];
        for (int i = 0, next = 2; i < fields.length(); i++) {
            at[i] = next;
            next += wide(fields.charAt(i)) ? 2 : 1;
            if (i < inherited) create.load(local(fields.charAt(i)), at[i]);
        }
        create.call(ClassFile.INVOKESPECIAL, above, "<init>", "(" + TYPE + signature(fields.substring(0, inherited), 'V').substring(1));
        for (int i = inherited; i < fields.length(); i++) {
            create.load('A', 0);
            create.load(local(fields.charAt(i)), at[i]);
            create.field(ClassFile.PUTFIELD, file.name, "a" + i, plain(fields.charAt(i)));
        }
        create.op(ClassFile.RETURN);
        create.finish();

        Code field = file.method(ClassFile.PUBLIC, "field", "(I)" + V);
        for (int i = 0; i < fields.length(); i++) {
            Label next = new Label();
            field.load('I', 1);
            field.push(i);
            field.jump(ClassFile.IF_ICMPNE, next);
            field.load('A', 0);
            field.field(ClassFile.GETFIELD, file.name, "a" + i, plain(fields.charAt(i)));
            switch (fields.charAt(i)) {
                case 'I' -> field.call(ClassFile.INVOKESTATIC, RUNTIME, "boxInt", "(J)" + V);
                case 'B' -> field.call(ClassFile.INVOKESTATIC, RUNTIME, "boxBool", "(J)" + V);
                case 'D' -> field.call(ClassFile.INVOKESTATIC, RUNTIME, "boxDouble", "(D)" + V);
                default -> { }
            }
            field.op(ClassFile.ARETURN);
            field.mark(next);
            field.settle(next);
        }
        field.op(ClassFile.ACONST_NULL);
        field.op(ClassFile.ARETURN);
        field.finish();

        Code set = file.method(ClassFile.PUBLIC, "set", "(I" + V + ")V");
        for (int i = 0; i < fields.length(); i++) {
            if (fields.charAt(i) != 'R') continue;
            Label next = new Label();
            set.load('I', 1);
            set.push(i);
            set.jump(ClassFile.IF_ICMPNE, next);
            set.load('A', 0);
            set.load('A', 2);
            set.field(ClassFile.PUTFIELD, file.name, "a" + i, V);
            set.op(ClassFile.RETURN);
            set.mark(next);
            set.settle(next);
        }
        set.op(ClassFile.RETURN);
        set.finish();

        for (int i = 0; i < type.methods.length; i += 2) {
            VmProgram.Selector selector = program.selectors.get(type.methods[i]);
            forward(file, "v" + type.methods[i], selector.params(), selector.result(), type.methods[i + 1]);
        }
        if (type.body >= 0 && type.arity <= 3) forward(file, "call" + type.arity, "R".repeat(type.arity), 'R', type.body);
        else if (type.body >= 0) {
            Code call = file.method(ClassFile.PUBLIC, "callN", "([" + V + ")" + V);
            call.load('A', 1);
            call.push(type.arity);
            call.call(ClassFile.INVOKESTATIC, RUNTIME, "count", "([" + V + "I)V");
            call.load('A', 0);
            for (int i = 0; i < type.arity; i++) {
                call.load('A', 1);
                call.push(i);
                call.op(ClassFile.AALOAD);
            }
            call.call(ClassFile.INVOKESTATIC, home(type.body), "f" + type.body, signature("R".repeat(type.arity + 1), 'R'));
            call.op(ClassFile.ARETURN);
            call.finish();
        }
        add(file);
    }

    /** A method that passes the object and its arguments on to a function. */
    private void forward(ClassFile file, String name, String params, char result, int function) {
        Code code = file.method(ClassFile.PUBLIC, name, signature(params, result));
        code.load('A', 0);
        int next = 1;
        for (char kind : params.toCharArray()) {
            code.load(local(kind), next);
            next += wide(kind) ? 2 : 1;
        }
        code.call(ClassFile.INVOKESTATIC, home(function), "f" + function, signature("R" + params, result));
        code.op(leave(result));
        code.finish();
    }

    private static int leave(char kind) {
        return switch (local(kind)) {
            case 'J' -> ClassFile.LRETURN;
            case 'D' -> ClassFile.DRETURN;
            default -> ClassFile.ARETURN;
        };
    }

    private void globals() {
        ClassFile file = new ClassFile(HERE + "Globals", "java/lang/Object", ClassFile.PUBLIC);
        for (int i = 0; i < program.globals.length(); i++) {
            int access = tasks ? ClassFile.PUBLIC : ClassFile.PUBLIC | ClassFile.STATIC;
            file.field(access, "g" + i, plain(program.globals.charAt(i)));
            if (guarded.get(i)) file.field(access, "z" + i, "I");
        }
        if (tasks) {
            Code create = file.method(ClassFile.PUBLIC, "<init>", "()V");
            create.load('A', 0);
            create.call(ClassFile.INVOKESPECIAL, "java/lang/Object", "<init>", "()V");
            create.op(ClassFile.RETURN);
            create.finish();
        }
        add(file);
    }

    /** With tasks every thread has global variables of its own, which its Thread object leads to. */
    private void globalsHere(Code code) {
        if (!tasks) return;
        code.call(ClassFile.INVOKESTATIC, RUNTIME, "globals", "()Ljava/lang/Object;");
        code.type(ClassFile.CHECKCAST, HERE + "Globals");
    }

    private void data() {
        for (int first = 0; first < constants.size(); first += GROUP) {
            ClassFile file = new ClassFile(HERE + "Data" + first / GROUP, "java/lang/Object", ClassFile.PUBLIC);
            Code code = file.method(ClassFile.STATIC, "<clinit>", "()V");
            for (int i = first; i < Math.min(first + GROUP, constants.size()); i++) {
                Object value = constants.get(i);
                String type = value instanceof Type ? TYPE : value instanceof VmRuntime.Context ? CONTEXT : V;
                file.field(ClassFile.PUBLIC | ClassFile.STATIC | ClassFile.FINAL, "c" + i, type);
                if (value instanceof Single single) {
                    code.type(ClassFile.NEW, object(single.type.id));
                    code.op(ClassFile.DUP);
                    push(code, single.number);
                    code.type(ClassFile.CHECKCAST, TYPE.substring(1, TYPE.length() - 1));
                    code.call(ClassFile.INVOKESPECIAL, object(single.type.id), "<init>", "(" + TYPE + ")V");
                } else {
                    push(code, i);
                    code.type(ClassFile.CHECKCAST, type.substring(1, type.length() - 1));
                }
                code.field(ClassFile.PUTSTATIC, file.name, "c" + i, type);
            }
            code.op(ClassFile.RETURN);
            code.finish();
            add(file);
        }
    }
    private void push(Code code, int number) {
        code.push(number);
        code.call(ClassFile.INVOKESTATIC, RUNTIME, "constant", "(I)Ljava/lang/Object;");
    }

    /** The only value of a type without fields; number is where the type itself is among the constants. */
    private record Single(Type type, int number) {}

    // ---- functions ----

    private void function(ClassFile file, int number) {
        Function f = program.functions.get(number);
        Code code = file.method(ClassFile.PUBLIC | ClassFile.STATIC, "f" + number, signature(f.params, f.result));
        try {
            new Writer(f, code).write();
        } catch (ClassFile.TooLarge jump) {
            code = file.method(ClassFile.PUBLIC | ClassFile.STATIC, "f" + number, signature(f.params, f.result));
            code.wide = true;
            new Writer(f, code).write();
        }
        code.finish();
    }

    private final class Writer {
        private final Function f;
        private final int[] in;
        private final Code code;
        /** The local variable of each register. */
        private final int[] ints, doubles, refs;
        private final Label[] labels;

        Writer(Function f, Code code) {
            this.f = f;
            this.code = code;
            in = f.code;
            ints = new int[f.ints];
            doubles = new int[f.doubles];
            refs = new int[f.refs];
            labels = new Label[in.length + 1];
            // the parameters are the first registers of each kind
            int next = 0, i = 0, d = 0, r = 0;
            for (char kind : f.params.toCharArray()) {
                switch (local(kind)) {
                    case 'J' -> {
                        ints[i++] = next;
                        next += 2;
                    }
                    case 'D' -> {
                        doubles[d++] = next;
                        next += 2;
                    }
                    default -> refs[r++] = next++;
                }
            }
            while (r < refs.length) refs[r++] = next++;
            while (i < ints.length) {
                ints[i++] = next;
                next += 2;
            }
            while (d < doubles.length) {
                doubles[d++] = next;
                next += 2;
            }
        }

        private int variable(char kind, int register) {
            return switch (local(kind)) {
                case 'J' -> ints[register];
                case 'D' -> doubles[register];
                default -> refs[register];
            };
        }
        private void load(char kind, int register) { code.load(local(kind), variable(kind, register)); }
        private void store(char kind, int register) { code.store(local(kind), variable(kind, register)); }
        private Label label(int pc) { return labels[pc] == null ? labels[pc] = new Label() : labels[pc]; }

        void write() {
            // the verifier wants a value in every variable that some path reads first
            BitSet early = early();
            int parameterInts = 0, parameterDoubles = 0, parameterRefs = 0;
            for (char kind : f.params.toCharArray()) {
                switch (local(kind)) {
                    case 'J' -> parameterInts++;
                    case 'D' -> parameterDoubles++;
                    default -> parameterRefs++;
                }
            }
            for (int each = early.nextSetBit(0); each >= 0; each = early.nextSetBit(each + 1)) {
                int register = each / 3;
                switch (each % 3) {
                    case 0 -> {
                        if (register < parameterInts) continue;
                        code.push(0L);
                        store('I', register);
                    }
                    case 1 -> {
                        if (register < parameterDoubles) continue;
                        code.push(0.0);
                        store('D', register);
                    }
                    default -> {
                        if (register < parameterRefs) continue;
                        code.op(ClassFile.ACONST_NULL);
                        store('R', register);
                    }
                }
            }
            for (int i = 0; i < f.handlers.length; i++) if (i % 4 < 3) label(f.handlers[i]);
            int position = 0;
            for (int pc = 0; pc < in.length; pc += program.length(in, pc, f)) {
                code.mark(label(pc));
                boolean moved = false;
                while (position < f.positions.length && f.positions[position] <= pc) {
                    position += 3;
                    moved = true;
                }
                if (moved && position / 3 < 65536) code.line(position / 3);
                instruction(pc);
            }
            code.mark(label(in.length));
            for (int i = 0; i < f.handlers.length; i += 4) {
                Label arrival = new Label();
                code.mark(arrival);
                code.startHandler();
                code.call(ClassFile.INVOKESTATIC, RUNTIME, "caught", "(Ljava/lang/Throwable;)" + V);
                store('R', f.handlers[i + 3]);
                code.jump(ClassFile.GOTO, label(f.handlers[i + 2]));
                code.handler(label(f.handlers[i]), label(f.handlers[i + 1]), arrival);
            }
            for (Label label : labels) if (label != null) code.settle(label);
        }

        /** Registers that may be read before anything is written to them: three bits each, for the kinds. */
        private BitSet early() {
            List<Integer> starts = new ArrayList<>();
            for (int pc = 0; pc < in.length; pc += program.length(in, pc, f)) starts.add(pc);
            int count = starts.size();
            int[] index = new int[in.length + 1];
            for (int i = 0; i < count; i++) index[starts.get(i)] = i;
            // blocks begin at jump targets, after jumps and at the edges of handlers
            BitSet edges = new BitSet();
            edges.set(0);
            for (int i = 0; i < count; i++) {
                int pc = starts.get(i), target = target(pc);
                if (target >= 0) edges.set(index[target]);
                if (target >= 0 || ends(pc)) edges.set(i + 1);
            }
            for (int i = 0; i < f.handlers.length; i += 4) {
                edges.set(index[f.handlers[i]]);
                if (f.handlers[i + 1] < in.length) edges.set(index[f.handlers[i + 1]]);
                edges.set(index[f.handlers[i + 2]]);
            }
            edges.clear(count, edges.length() + 1);
            Map<Integer, BitSet> live = new HashMap<>();
            for (boolean changed = true; changed; ) {
                changed = false;
                for (int block = edges.previousSetBit(count); block >= 0; block = edges.previousSetBit(block - 1)) {
                    int next = edges.nextSetBit(block + 1), end = next < 0 ? count : next, last = starts.get(end - 1);
                    BitSet now = new BitSet();
                    if (!ends(last) && end < count) now.or(live.getOrDefault(end, NONE));
                    if (target(last) >= 0) now.or(live.getOrDefault(index[target(last)], NONE));
                    BitSet handled = new BitSet();
                    for (int i = 0; i < f.handlers.length; i += 4) {
                        if (starts.get(block) < f.handlers[i] || starts.get(block) >= f.handlers[i + 1]) continue;
                        BitSet needed = (BitSet) live.getOrDefault(index[f.handlers[i + 2]], NONE).clone();
                        needed.clear(f.handlers[i + 3] * 3 + 2);
                        handled.or(needed);
                    }
                    now.or(handled);
                    for (int i = end - 1; i >= block; i--) step(starts.get(i), now);
                    now.or(handled);
                    if (!now.equals(live.get(block))) {
                        live.put(block, now);
                        changed = true;
                    }
                }
            }
            return live.getOrDefault(0, NONE);
        }

        private int target(int pc) {
            Op op = VmProgram.OPS[in[pc]];
            int at = op.format.indexOf('t');
            return at < 0 ? -1 : in[pc + 1 + at];
        }
        private boolean ends(int pc) {
            Op op = VmProgram.OPS[in[pc]];
            return op == Op.JMP || op == Op.RET || op == Op.FAIL || op == Op.THROW;
        }

        private void step(int pc, BitSet live) {
            Op op = VmProgram.OPS[in[pc]];
            for (int pass = 0; pass < 2; pass++) {
                int at = pc + 1;
                for (char operand : op.format.toCharArray()) {
                    if (operand == '*') {
                        for (char kind : program.registers(op, in, pc, f).toCharArray()) touch(kind, in[at++], pass, live);
                    } else if (operand == 'n') {
                        for (int left = in[at++]; left > 0; left--) touch('r', in[at++], pass, live);
                    } else {
                        if ("IDRidr".indexOf(operand) >= 0) touch(operand, in[at], pass, live);
                        at++;
                    }
                }
            }
            if (op == Op.IINC) live.set(in[pc + 1] * 3);
        }
        private void touch(char kind, int register, int pass, BitSet live) {
            boolean written = Character.isUpperCase(kind);
            if (written != (pass == 0)) return;
            live.set(register * 3 + switch (local(kind)) {
                case 'J' -> 0;
                case 'D' -> 1;
                default -> 2;
            }, !written);
        }

        // ---- one instruction ----

        private void runtime(String name, String descriptor) { code.call(ClassFile.INVOKESTATIC, RUNTIME, name, descriptor); }

        private void exact(int pc, String name) {
            load('I', in[pc + 2]);
            load('I', in[pc + 3]);
            code.call(ClassFile.INVOKESTATIC, "java/lang/Math", name, "(JJ)J");
            store('I', in[pc + 1]);
        }
        private void integer(int pc, String name) {
            load('I', in[pc + 2]);
            load('I', in[pc + 3]);
            runtime(name, "(JJ)J");
            store('I', in[pc + 1]);
        }
        private void real(int pc, int op) {
            load('D', in[pc + 2]);
            load('D', in[pc + 3]);
            code.op(op);
            store('D', in[pc + 1]);
        }
        private void compare(int pc, int op) {
            load('I', in[pc + 1]);
            load('I', in[pc + 2]);
            code.op(ClassFile.LCMP);
            code.jump(op, label(in[pc + 3]));
        }
        private void compareReal(int pc, int op) {
            load('D', in[pc + 1]);
            load('D', in[pc + 2]);
            code.op(ClassFile.DCMPL);
            code.jump(op, label(in[pc + 3]));
        }
        private void arguments(String kinds, int at) {
            for (int i = 0; i < kinds.length(); i++) load(kinds.charAt(i), in[at + i]);
        }
        private void array(int at) {
            int count = in[at];
            code.push(count);
            code.type(ClassFile.ANEWARRAY, VALUE);
            for (int i = 0; i < count; i++) {
                code.op(ClassFile.DUP);
                code.push(i);
                load('R', in[at + 1 + i]);
                code.op(ClassFile.AASTORE);
            }
        }
        private int type(int number) {
            Type type = program.types.get(number);
            constant(code, "type" + number, TYPE, () -> type);
            return constantNumbers.get("type" + number);
        }

        private void instruction(int pc) {
            Op op = VmProgram.OPS[in[pc]];
            switch (op) {
                case ICONST -> { code.push((long) in[pc + 2]); store('I', in[pc + 1]); }
                case LCONST -> { code.push(((long) in[pc + 3] << 32) | (in[pc + 2] & 0xFFFFFFFFL)); store('I', in[pc + 1]); }
                case DCONST -> { code.push(program.numbers.get(in[pc + 2]).doubleValue()); store('D', in[pc + 1]); }
                case STR -> {
                    int text = in[pc + 2];
                    constant(code, "text" + text, V, () -> new Value.StringValue(program.strings.get(text)));
                    store('R', in[pc + 1]);
                }
                case NULL -> { constant(code, "null", V, VmRuntime::nothing); store('R', in[pc + 1]); }
                case UNIT -> { constant(code, "unit", V, VmRuntime::unit); store('R', in[pc + 1]); }
                case IMOV -> { load('I', in[pc + 2]); store('I', in[pc + 1]); }
                case DMOV -> { load('D', in[pc + 2]); store('D', in[pc + 1]); }
                case RMOV -> { load('R', in[pc + 2]); store('R', in[pc + 1]); }
                case IADD -> exact(pc, "addExact");
                case ISUB -> exact(pc, "subtractExact");
                case IMUL -> exact(pc, "multiplyExact");
                case IDIV -> integer(pc, "divide");
                case IREM -> integer(pc, "remainder");
                case IINC -> {
                    load('I', in[pc + 1]);
                    code.push(1L);
                    code.op(ClassFile.LADD);
                    store('I', in[pc + 1]);
                }
                case DADD -> real(pc, ClassFile.DADD);
                case DSUB -> real(pc, ClassFile.DSUB);
                case DMUL -> real(pc, ClassFile.DMUL);
                case DDIV, DREM -> {
                    load('D', in[pc + 2]);
                    load('D', in[pc + 3]);
                    runtime(op == Op.DDIV ? "divideDouble" : "remainderDouble", "(DD)D");
                    store('D', in[pc + 1]);
                }
                case DNEG -> { load('D', in[pc + 2]); code.op(ClassFile.DNEG); store('D', in[pc + 1]); }
                case DCHK -> { load('D', in[pc + 2]); runtime("finite", "(D)D"); store('D', in[pc + 1]); }
                case DFIN -> { load('D', in[pc + 2]); runtime("bounded", "(D)D"); store('D', in[pc + 1]); }
                case I2D -> { load('I', in[pc + 2]); code.op(ClassFile.L2D); store('D', in[pc + 1]); }
                case JMP -> code.jump(ClassFile.GOTO, label(in[pc + 1]));
                case JEQ -> compare(pc, ClassFile.IFEQ);
                case JNE -> compare(pc, ClassFile.IFNE);
                case JLT -> compare(pc, ClassFile.IFLT);
                case JLE -> compare(pc, ClassFile.IFLE);
                case JGT -> compare(pc, ClassFile.IFGT);
                case JGE -> compare(pc, ClassFile.IFGE);
                case DJEQ -> compareReal(pc, ClassFile.IFEQ);
                case DJNE -> compareReal(pc, ClassFile.IFNE);
                case DJLT -> compareReal(pc, ClassFile.IFLT);
                case DJLE -> compareReal(pc, ClassFile.IFLE);
                case DJGT -> compareReal(pc, ClassFile.IFGT);
                case DJGE -> compareReal(pc, ClassFile.IFGE);
                case JT, JF -> {
                    load('I', in[pc + 1]);
                    code.op(ClassFile.L2I);
                    code.jump(op == Op.JT ? ClassFile.IFNE : ClassFile.IFEQ, label(in[pc + 2]));
                }
                case JNULL, JNN -> {
                    load('R', in[pc + 1]);
                    code.type(ClassFile.INSTANCEOF, VALUE + "$NullValue");
                    code.jump(op == Op.JNULL ? ClassFile.IFNE : ClassFile.IFEQ, label(in[pc + 2]));
                }
                case CALL -> {
                    int number = in[pc + 1];
                    Function target = program.functions.get(number);
                    arguments(target.params, pc + 3);
                    code.call(ClassFile.INVOKESTATIC, home(number), "f" + number, signature(target.params, target.result));
                    store(target.result, in[pc + 2]);
                }
                case CALLV -> {
                    VmProgram.Selector selector = program.selectors.get(in[pc + 1]);
                    load('R', in[pc + 3]);
                    code.type(ClassFile.CHECKCAST, ROOT);
                    arguments(selector.params(), pc + 4);
                    code.call(ClassFile.INVOKEVIRTUAL, ROOT, "v" + in[pc + 1], signature(selector.params(), selector.result()));
                    store(selector.result(), in[pc + 2]);
                }
                case CALLC -> {
                    int count = in[pc + 3];
                    load('R', in[pc + 2]);
                    code.type(ClassFile.CHECKCAST, OBJECT);
                    if (count > 3) {
                        array(pc + 3);
                        code.call(ClassFile.INVOKEVIRTUAL, OBJECT, "callN", "([" + V + ")" + V);
                    } else {
                        arguments("R".repeat(count), pc + 4);
                        code.call(ClassFile.INVOKEVIRTUAL, OBJECT, "call" + count, signature("R".repeat(count), 'R'));
                    }
                    store('R', in[pc + 1]);
                }
                case NEW -> {
                    int number = in[pc + 1];
                    String fields = program.types.get(number).fields;
                    code.type(ClassFile.NEW, object(number));
                    code.op(ClassFile.DUP);
                    type(number);
                    arguments(fields, pc + 3);
                    code.call(ClassFile.INVOKESPECIAL, object(number), "<init>", "(" + TYPE + signature(fields, 'V').substring(1));
                    store('R', in[pc + 2]);
                }
                case SINGLE -> {
                    int number = in[pc + 2];
                    if (!constantNumbers.containsKey("single" + number)) {
                        int type = type(number);
                        code.op(ClassFile.POP);
                        constant(code, "single" + number, V, () -> new Single(program.types.get(number), type));
                    } else constant(code, "single" + number, V, null);
                    store('R', in[pc + 1]);
                }
                case GETF -> {
                    String owner = object(in[pc + 1]);
                    char kind = program.types.get(in[pc + 1]).fields.charAt(in[pc + 2]);
                    load('R', in[pc + 4]);
                    code.type(ClassFile.CHECKCAST, owner);
                    code.field(ClassFile.GETFIELD, owner, "a" + in[pc + 2], plain(kind));
                    store(kind, in[pc + 3]);
                }
                case PUTF -> {
                    String owner = object(in[pc + 1]);
                    char kind = program.types.get(in[pc + 1]).fields.charAt(in[pc + 2]);
                    load('R', in[pc + 3]);
                    code.type(ClassFile.CHECKCAST, owner);
                    load(kind, in[pc + 4]);
                    code.field(ClassFile.PUTFIELD, owner, "a" + in[pc + 2], plain(kind));
                }
                case TAG -> {
                    load('R', in[pc + 2]);
                    code.type(ClassFile.CHECKCAST, OBJECT);
                    code.field(ClassFile.GETFIELD, OBJECT, "type", TYPE);
                    code.field(ClassFile.GETFIELD, TYPE.substring(1, TYPE.length() - 1), "tag", "I");
                    code.op(ClassFile.I2L);
                    store('I', in[pc + 1]);
                }
                case GGET -> {
                    char kind = program.globals.charAt(in[pc + 1]);
                    globalsHere(code);
                    code.field(tasks ? ClassFile.GETFIELD : ClassFile.GETSTATIC, HERE + "Globals", "g" + in[pc + 1], plain(kind));
                    store(kind, in[pc + 2]);
                }
                case GPUT -> {
                    char kind = program.globals.charAt(in[pc + 1]);
                    globalsHere(code);
                    load(kind, in[pc + 2]);
                    code.field(tasks ? ClassFile.PUTFIELD : ClassFile.PUTSTATIC, HERE + "Globals", "g" + in[pc + 1], plain(kind));
                    if (guarded.get(in[pc + 1])) {
                        globalsHere(code);
                        code.push(1);
                        code.field(tasks ? ClassFile.PUTFIELD : ClassFile.PUTSTATIC, HERE + "Globals", "z" + in[pc + 1], "I");
                    }
                }
                case GCHK -> {
                    Label fine = new Label();
                    globalsHere(code);
                    code.field(tasks ? ClassFile.GETFIELD : ClassFile.GETSTATIC, HERE + "Globals", "z" + in[pc + 1], "I");
                    code.jump(ClassFile.IFNE, fine);
                    context(code);
                    code.push(in[pc + 1]);
                    runtime("uninitialized", "(" + CONTEXT + "I)Ljava/lang/RuntimeException;");
                    code.op(ClassFile.ATHROW);
                    code.mark(fine);
                    code.settle(fine);
                }
                case RT -> {
                    VmRuntime.Helper helper = VmRuntime.HELPERS.get(in[pc + 1]);
                    char result = helper.result().charAt(0);
                    int at = pc + (result == 'V' ? 2 : 3);
                    StringBuilder signature = new StringBuilder("(");
                    for (int i = 0; i < helper.params().length(); i++) {
                        char kind = helper.params().charAt(i);
                        load(kind, in[at + i]);
                        // a Bool is a long in a register and a boolean in the signature
                        if (kind == 'B') code.op(ClassFile.L2I);
                        signature.append(descriptor(kind));
                    }
                    runtime(helper.name(), signature.append(')').append(descriptor(result)).toString());
                    if (result == 'B') code.op(ClassFile.I2L);
                    if (result != 'V') store(result, in[pc + 2]);
                }
                case NATIVE, EVAL -> {
                    context(code);
                    code.push(in[pc + 2]);
                    array(pc + 3);
                    runtime(op == Op.EVAL ? "eval" : "callNative", "(" + CONTEXT + "I[" + V + ")" + V);
                    store('R', in[pc + 1]);
                }
                case PRINT -> {
                    context(code);
                    load('R', in[pc + 1]);
                    runtime("print", "(" + CONTEXT + V + ")V");
                }
                case IS -> {
                    context(code);
                    load('R', in[pc + 2]);
                    code.push(in[pc + 3]);
                    runtime("isKind", "(" + CONTEXT + V + "I)Z");
                    code.op(ClassFile.I2L);
                    store('I', in[pc + 1]);
                }
                case RET -> {
                    load(f.result, in[pc + 1]);
                    code.op(leave(f.result));
                }
                case FAIL -> {
                    context(code);
                    code.push(in[pc + 1]);
                    runtime("failure", "(" + CONTEXT + "I)Ljava/lang/RuntimeException;");
                    code.op(ClassFile.ATHROW);
                }
                case THROW -> {
                    load('R', in[pc + 1]);
                    runtime("thrown", "(" + V + ")Ljava/lang/Throwable;");
                    code.op(ClassFile.ATHROW);
                }
            }
        }
    }

    private static final BitSet NONE = new BitSet();
}
