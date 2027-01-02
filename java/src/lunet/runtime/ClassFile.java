package lunet.runtime;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * JVM のクラスファイルを組み立てる最小限の部品です。
 * 版は 49 なので、検証器が自分で型を推論し、StackMapTable は要りません。
 */
final class ClassFile {
    static final int PUBLIC = 1, STATIC = 8, FINAL = 16, SUPER = 32, ABSTRACT = 1024;

    /** The class or a method became larger than the format allows. */
    static final class TooLarge extends RuntimeException {
        TooLarge(String message) { super(message, null, false, false); }
    }

    final String name;
    private final String parent;
    private final int access;
    private final Bytes constants = new Bytes();
    private int constantCount = 1;
    private final Map<String, Integer> known = new HashMap<>();
    private final Bytes fields = new Bytes(), methods = new Bytes();
    private int fieldCount, methodCount;

    ClassFile(String name, String parent, int access) {
        this.name = name;
        this.parent = parent;
        this.access = access;
    }

    static final class Bytes {
        private byte[] data = new byte[64];
        int size;
        Bytes u1(int value) {
            if (size == data.length) data = java.util.Arrays.copyOf(data, size * 2);
            data[size++] = (byte) value;
            return this;
        }
        Bytes u2(int value) { return u1(value >> 8).u1(value); }
        Bytes u4(int value) { return u2(value >> 16).u2(value); }
        Bytes all(Bytes other) {
            if (size + other.size > data.length) data = java.util.Arrays.copyOf(data, Math.max(data.length * 2, size + other.size));
            System.arraycopy(other.data, 0, data, size, other.size);
            size += other.size;
            return this;
        }
        void set2(int at, int value) {
            data[at] = (byte) (value >> 8);
            data[at + 1] = (byte) value;
        }
        void set4(int at, int value) {
            set2(at, value >> 16);
            set2(at + 2, value);
        }
    }

    // ---- constants ----

    private int constant(String key, int slots, java.util.function.Supplier<Bytes> entry) {
        Integer index = known.get(key);
        if (index != null) return index;
        Bytes bytes = entry.get();
        if (constantCount + slots > 65535) throw new TooLarge("too many constants");
        constants.all(bytes);
        known.put(key, constantCount);
        constantCount += slots;
        return constantCount - slots;
    }

    int utf8(String text) {
        return constant("u" + text, 1, () -> {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                new DataOutputStream(out).writeUTF(text);
            } catch (IOException tooLong) {
                throw new TooLarge("a name is too long");
            }
            Bytes bytes = new Bytes().u1(1);
            for (byte each : out.toByteArray()) bytes.u1(each);
            return bytes;
        });
    }
    int type(String name) { return constant("c" + name, 1, () -> new Bytes().u1(7).u2(utf8(name))); }
    int integer(int value) { return constant("i" + value, 1, () -> new Bytes().u1(3).u4(value)); }
    int integer(long value) { return constant("j" + value, 2, () -> new Bytes().u1(5).u4((int) (value >> 32)).u4((int) value)); }
    int real(double value) {
        long bits = Double.doubleToRawLongBits(value);
        return constant("d" + bits, 2, () -> new Bytes().u1(6).u4((int) (bits >> 32)).u4((int) bits));
    }
    private int member(int tag, String owner, String name, String descriptor) {
        return constant(tag + owner + '.' + name + ' ' + descriptor, 1, () -> {
            int pair = constant("n" + name + ' ' + descriptor, 1, () -> new Bytes().u1(12).u2(utf8(name)).u2(utf8(descriptor)));
            return new Bytes().u1(tag).u2(type(owner)).u2(pair);
        });
    }

    void field(int access, String name, String descriptor) {
        fields.u2(access).u2(utf8(name)).u2(utf8(descriptor)).u2(0);
        fieldCount++;
    }

    Code method(int access, String name, String descriptor) { return new Code(access, name, descriptor); }

    byte[] toBytes() {
        int self = type(name), above = type(parent);
        Bytes out = new Bytes().u4(0xCAFEBABE).u2(0).u2(49).u2(constantCount).all(constants);
        out.u2(access | SUPER).u2(self).u2(above).u2(0);
        out.u2(fieldCount).all(fields).u2(methodCount).all(methods).u2(0);
        return java.util.Arrays.copyOf(out.data, out.size);
    }

    /** The slots a method's parameters take, and those of its result below them. */
    private static int slots(String descriptor, boolean result) {
        int count = 0, at = result ? descriptor.indexOf(')') + 1 : 1;
        while (at < descriptor.length() && descriptor.charAt(at) != ')') {
            char kind = descriptor.charAt(at);
            count += kind == 'D' || kind == 'J' ? 2 : kind == 'V' ? 0 : 1;
            while (descriptor.charAt(at) == '[') at++;
            at = descriptor.charAt(at) == 'L' ? descriptor.indexOf(';', at) + 1 : at + 1;
        }
        return count;
    }

    // ---- instructions ----

    static final class Label {
        private int at = -1;
        /** Pairs: where the jump instruction is, and where its offset is written. */
        private final List<int[]> uses = new ArrayList<>();
    }

    static final int ACONST_NULL = 1, DUP = 89, POP = 87, IADD = 96, LADD = 97, LSUB = 101, LMUL = 105, DADD = 99, DSUB = 103, DMUL = 107,
            DNEG = 119, I2L = 133, I2D = 135, L2I = 136, L2D = 138, LCMP = 148, DCMPL = 151, DCMPG = 152, IFEQ = 153, IFNE = 154, IFLT = 155, IFGE = 156, IFGT = 157, IFLE = 158, IF_ICMPEQ = 159,
            IF_ICMPNE = 160, IF_ICMPLT = 161, IF_ICMPGE = 162, IF_ICMPGT = 163, IF_ICMPLE = 164, GOTO = 167,
            IRETURN = 172, LRETURN = 173, DRETURN = 175, ARETURN = 176, RETURN = 177, AALOAD = 50, AASTORE = 83, ATHROW = 191,
            GETSTATIC = 178, PUTSTATIC = 179, GETFIELD = 180, PUTFIELD = 181, INVOKEVIRTUAL = 182, INVOKESPECIAL = 183,
            INVOKESTATIC = 184, NEW = 187, ANEWARRAY = 189, CHECKCAST = 192, INSTANCEOF = 193;

    final class Code {
        private final int access;
        private final String name, descriptor;
        private final Bytes code = new Bytes(), handlers = new Bytes(), lines = new Bytes();
        private int handlerCount, lineCount, locals, stack, deepest;
        /** Whether jumps may go further than 32 KB. */
        boolean wide;

        private Code(int access, String name, String descriptor) {
            this.access = access;
            this.name = name;
            this.descriptor = descriptor;
            locals = slots(descriptor, false) + ((access & STATIC) != 0 ? 0 : 1);
        }

        int size() { return code.size; }

        /** The change in the number of slots on the stack. */
        private void stack(int change) {
            stack += change;
            deepest = Math.max(deepest, stack);
        }

        private void locals(int needed) { locals = Math.max(locals, needed); }

        void op(int op) {
            code.u1(op);
            stack(switch (op) {
                case ACONST_NULL, DUP, I2D, I2L -> 1;
                case DADD, DSUB, DMUL, DRETURN, LADD, LSUB, LMUL, LRETURN -> -2;
                case DCMPL, DCMPG, AASTORE, LCMP -> -3;
                case POP, IADD, IRETURN, ARETURN, ATHROW, AALOAD, L2I -> -1;
                default -> 0;
            });
        }

        void push(int value) {
            if (value >= -1 && value <= 5) code.u1(3 + value);
            else if (value >= -128 && value <= 127) code.u1(16).u1(value);
            else if (value >= -32768 && value <= 32767) code.u1(17).u2(value);
            else load(integer(value));
            stack(1);
        }
        private void load(int constant) {
            if (constant < 256) code.u1(18).u1(constant);
            else code.u1(19).u2(constant);
        }
        void push(long value) {
            if (value == 0 || value == 1) code.u1(9 + (int) value);
            else code.u1(20).u2(integer(value));
            stack(2);
        }
        void push(double value) {
            // compares bits, so that a negative zero is kept
            if (Double.doubleToRawLongBits(value) == 0) code.u1(14);
            else if (value == 1) code.u1(15);
            else code.u1(20).u2(real(value));
            stack(2);
        }

        /** Loads or stores a variable: the kind is I, J (a long), D or A(ddress). */
        void load(char kind, int local) {
            variable(kind == 'I' ? 21 : kind == 'J' ? 22 : kind == 'D' ? 24 : 25, kind == 'I' ? 26 : kind == 'J' ? 30 : kind == 'D' ? 38 : 42, kind, local, 1);
        }
        void store(char kind, int local) {
            variable(kind == 'I' ? 54 : kind == 'J' ? 55 : kind == 'D' ? 57 : 58, kind == 'I' ? 59 : kind == 'J' ? 63 : kind == 'D' ? 71 : 75, kind, local, -1);
        }
        private void variable(int general, int short0, char kind, int local, int direction) {
            int slots = kind == 'D' || kind == 'J' ? 2 : 1;
            if (local < 4) code.u1(short0 + local);
            else if (local < 256) code.u1(general).u1(local);
            else code.u1(196).u1(general).u2(local);
            locals(local + slots);
            stack(slots * direction);
        }
        void increment(int local) {
            if (local < 256) code.u1(132).u1(local).u1(1);
            else code.u1(196).u1(132).u2(local).u2(1);
        }

        void type(int op, String name) {
            code.u1(op).u2(ClassFile.this.type(name));
            stack(op == NEW ? 1 : 0);
        }
        void field(int op, String owner, String name, String descriptor) {
            code.u1(op).u2(member(9, owner, name, descriptor));
            int slots = descriptor.equals("D") || descriptor.equals("J") ? 2 : 1;
            stack(switch (op) {
                case GETSTATIC -> slots;
                case PUTSTATIC -> -slots;
                case GETFIELD -> slots - 1;
                default -> -slots - 1;
            });
        }
        void call(int op, String owner, String name, String descriptor) {
            code.u1(op).u2(member(10, owner, name, descriptor));
            stack(-slots(descriptor, false) - (op == INVOKESTATIC ? 0 : 1));
            stack(slots(descriptor, true));
        }

        void jump(int op, Label target) {
            stack(op >= IF_ICMPEQ && op <= IF_ICMPLE ? -2 : op == GOTO ? 0 : -1);
            if (wide && op != GOTO) {
                // a conditional jump is short, so it goes around a long one
                code.u1((op - 1 ^ 1) + 1).u2(8);
                op = GOTO;
            }
            target.uses.add(new int[] {code.size, code.size + 1});
            if (wide) code.u1(200).u4(0);
            else code.u1(op).u2(0);
        }
        void mark(Label label) { label.at = code.size; }
        /** Nothing is on the stack at the start of an instruction of the program. */
        void settle(Label label) {
            for (int[] use : label.uses) {
                int offset = label.at - use[0];
                if (wide) code.set4(use[1], offset);
                else if (offset < -32768 || offset > 32767) throw new TooLarge("a jump is too long");
                else code.set2(use[1], offset);
            }
        }

        void handler(Label from, Label to, Label handler) {
            if (from.at == to.at) return;
            handlers.u2(from.at).u2(to.at).u2(handler.at).u2(0);
            handlerCount++;
        }
        /** An error arrives on the stack. */
        void startHandler() {
            stack = 0;
            stack(1);
        }
        void line(int number) {
            lines.u2(code.size).u2(number);
            lineCount++;
        }

        void finish() {
            if (code.size >= 65535) throw new TooLarge("the function " + name + " is too large");
            if (locals > 65535) throw new TooLarge("too many variables in " + name);
            int lineSize = lineCount == 0 ? 0 : 8 + lines.size;
            methods.u2(access).u2(utf8(name)).u2(utf8(descriptor)).u2(1).u2(utf8("Code"));
            methods.u4(12 + code.size + handlers.size + lineSize).u2(deepest + 2).u2(locals).u4(code.size).all(code);
            methods.u2(handlerCount).all(handlers).u2(lineCount == 0 ? 0 : 1);
            if (lineCount > 0) methods.u2(utf8("LineNumberTable")).u4(2 + lines.size).u2(lineCount).all(lines);
            methodCount++;
        }
    }
}
