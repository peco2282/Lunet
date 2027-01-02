package lunet.runtime;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 命令列に変換したプログラム。命令は型ごとのレジスタ（I: Int と Bool、D: Double、R: その他の値）を使い、
 * オペランドを含めて int の列で表します。仕様は docs/BYTECODE.md です。
 */
public final class VmProgram {
    static final int RECORD = 0, CLASS = 1, ENUM = 2, LAMBDA = 3, FUNCTION = 4;

    /**
     * Operands: I D R a register that is written, i d r one that is read (a Bool is an I, and a kind B in a signature), k a number, t a jump target, s a string,
     * (LCONST has two numbers: the low word, then the high word of a 64-bit Int)
     * c a Double constant, f v y g h x q p an index of a function, selector, type, global, runtime function,
     * native function, built-in operation or type test. n is a count followed by that many r registers; * means that
     * the registers depend on the item named by the index: a result, where there is one, then the arguments.
     */
    enum Op {
        ICONST("Ik"), LCONST("Ikk"), DCONST("Dc"), STR("Rs"), NULL("R"), UNIT("R"),
        IMOV("Ii"), DMOV("Dd"), RMOV("Rr"),
        IADD("Iii"), ISUB("Iii"), IMUL("Iii"), IDIV("Iii"), IREM("Iii"), IINC("I"),
        DADD("Ddd"), DSUB("Ddd"), DMUL("Ddd"), DDIV("Ddd"), DREM("Ddd"), DNEG("Dd"), DCHK("Dd"), DFIN("Dd"), I2D("Di"),
        JMP("t"), JEQ("iit"), JNE("iit"), JLT("iit"), JLE("iit"), JGT("iit"), JGE("iit"),
        DJEQ("ddt"), DJNE("ddt"), DJLT("ddt"), DJLE("ddt"), DJGT("ddt"), DJGE("ddt"),
        JT("it"), JF("it"), JNULL("rt"), JNN("rt"),
        CALL("f*"), CALLV("v*"), CALLC("Rrn"), NEW("y*"), SINGLE("Ry"), GETF("yk*"), PUTF("yk*"), TAG("Ir"),
        GGET("g*"), GPUT("g*"), GCHK("g"), RT("h*"), NATIVE("Rxn"), EVAL("Rqn"), PRINT("r"), IS("Irp"),
        RET("*"), FAIL("s"), THROW("r");

        final String format;
        Op(String format) { this.format = format; }
    }
    static final Op[] OPS = Op.values();

    static final class Function {
        String name = "";
        /** What an error message says after the position: the file, and the functions around this one. */
        String file = "", around = "";
        String params = "";
        char result = 'R';
        int ints, doubles, refs;
        int[] code = {};
        /** Triples: from this instruction offset on, the line and the column. */
        int[] positions = {};
        /** Quadruples: from, to, handler and the R register that receives the error. */
        int[] handlers = {};

        String place(int pc) {
            int line = 0, column = 0;
            for (int i = 0; i < positions.length && positions[i] <= pc; i += 3) {
                line = positions[i + 1];
                column = positions[i + 2];
            }
            String position = file.isEmpty() ? "line " + line + ", column " + column : file + ":" + line + ":" + column;
            return around.isEmpty() ? position : position + " in " + around;
        }
    }

    /** What NEW creates: one for every record, class, enum entry, lambda and function value. */
    public static final class Type {
        int id;
        int kind;
        String name = "";
        /** The type whose fields come first, or -1. */
        int parent = -1;
        /** Kinds of all fields, inherited ones first. */
        String fields = "";
        /** Which entry of its enum this is. */
        public int tag;
        /** Numbers of the declarations a value of this type belongs to. */
        int[] belongs = {};
        /** Pairs: a selector and the function that implements it. */
        int[] methods = {};
        /** The function behind a function value, whose parameters are this object and the arguments. */
        int body = -1;
        int arity;

        /** The same for all instantiations of a record or an enum entry, since equality does not look at type arguments. */
        int identity() { return structural() && parent >= 0 ? parent : id; }
        boolean structural() { return kind == RECORD || kind == ENUM; }
        boolean isa(int declaration) {
            for (int each : belongs) if (each == declaration) return true;
            return false;
        }
        int method(int selector) {
            for (int i = 0; i < methods.length; i += 2) if (methods[i] == selector) return methods[i + 1];
            return -1;
        }
    }

    /** The kinds of the arguments, without the receiver, and of the result. */
    record Selector(String name, String params, char result) {}

    /** What to look for: I D B S(tring) U(nit) G (range) *(anything present) N(ominal) A(rray of) ?(null or) T(ask)
     * E(ither): a Result whose success is as the inner test says and whose failure as the test numbered by the declaration. */
    record Test(char kind, int declaration, Test inner) {}

    final List<String> strings = new ArrayList<>();
    final List<Double> numbers = new ArrayList<>();
    final List<Function> functions = new ArrayList<>();
    final List<Type> types = new ArrayList<>();
    final List<Selector> selectors = new ArrayList<>();
    final List<String> natives = new ArrayList<>();
    final List<Test> tests = new ArrayList<>();
    /** Built-in operations the tree interpreter also has: a node whose operands are supplied from outside. */
    final List<SourceNode> sites = new ArrayList<>();
    /** The kind of each global variable. */
    final StringBuilder globals = new StringBuilder();
    final List<String> globalNames = new ArrayList<>();

    /** Whether the program uses one of these runtime functions anywhere. */
    boolean calls(String... helpers) {
        java.util.Set<Integer> wanted = new java.util.HashSet<>();
        for (String each : helpers) wanted.add(VmRuntime.helper(each));
        for (Function f : functions) {
            for (int pc = 0; pc < f.code.length; pc += length(f.code, pc, f)) {
                if (OPS[f.code[pc]] == Op.RT && wanted.contains(f.code[pc + 1])) return true;
            }
        }
        return false;
    }
    /** Whether the program needs threads for tasks. */
    boolean tasks() { return calls("start", "await", "cancel", "taskCount", "joinTasks", "poll", "quiet"); }

    // ---- walking the instructions ----

    /** Kinds of the registers behind a `*`: upper case for one that is written. */
    String registers(Op op, int[] code, int pc, Function in) {
        return switch (op) {
            case CALL -> { Function f = functions.get(code[pc + 1]); yield f.result + lower(f.params); }
            case CALLV -> { Selector s = selectors.get(code[pc + 1]); yield s.result + "r" + lower(s.params); }
            case NEW -> "R" + lower(types.get(code[pc + 1]).fields);
            case GETF -> Character.toString(types.get(code[pc + 1]).fields.charAt(code[pc + 2])) + "r";
            case PUTF -> "r" + lower(Character.toString(types.get(code[pc + 1]).fields.charAt(code[pc + 2])));
            case GGET -> Character.toString(globals.charAt(code[pc + 1]));
            case GPUT -> lower(Character.toString(globals.charAt(code[pc + 1])));
            case RT -> { VmRuntime.Helper h = VmRuntime.HELPERS.get(code[pc + 1]); yield (h.result().equals("V") ? "" : h.result()) + lower(h.params()); }
            case RET -> lower(Character.toString(in.result));
            default -> "";
        };
    }

    private static String lower(String kinds) { return kinds.toLowerCase(java.util.Locale.ROOT); }

    int length(int[] code, int pc, Function in) {
        Op op = OPS[code[pc]];
        int length = 1;
        for (int i = 0; i < op.format.length(); i++) {
            char operand = op.format.charAt(i);
            if (operand == '*') length += registers(op, code, pc, in).length();
            else if (operand == 'n') length += 1 + code[pc + length];
            else length++;
        }
        return length;
    }

    /** The program as text, for reading. */
    public String describe() {
        StringBuilder out = new StringBuilder();
        for (Type type : types) {
            out.append("type ").append(type.id).append(' ').append(type.name).append(" fields=").append(type.fields).append('\n');
        }
        for (int number = 0; number < functions.size(); number++) {
            Function f = functions.get(number);
            out.append("function ").append(number).append(' ').append(f.name).append(" (").append(f.params).append(") -> ")
                    .append(f.result).append("  I=").append(f.ints).append(" D=").append(f.doubles).append(" R=").append(f.refs).append('\n');
            for (int pc = 0; pc < f.code.length; pc += length(f.code, pc, f)) {
                Op op = OPS[f.code[pc]];
                out.append(String.format("%6d  %-7s", pc, op));
                int at = pc + 1;
                for (int i = 0; i < op.format.length(); i++) {
                    char operand = op.format.charAt(i);
                    if (operand == '*') {
                        for (char kind : registers(op, f.code, pc, f).toCharArray()) out.append(' ').append(kind == 'B' || kind == 'b' ? 'i' : Character.toLowerCase(kind)).append(f.code[at++]);
                    } else if (operand == 'n') {
                        int count = f.code[at++];
                        for (int k = 0; k < count; k++) out.append(" r").append(f.code[at++]);
                    } else {
                        int value = f.code[at++];
                        out.append(' ').append(switch (operand) {
                            case 'I', 'i', 'D', 'd', 'R', 'r' -> Character.toLowerCase(operand) + "" + value;
                            case 's' -> '"' + strings.get(value) + '"';
                            case 'c' -> numbers.get(value).toString();
                            case 'h' -> VmRuntime.HELPERS.get(value).name();
                            case 'f' -> functions.get(value).name;
                            case 'v' -> selectors.get(value).name();
                            case 'x' -> natives.get(value);
                            case 'q' -> sites.get(value).kind;
                            case 't' -> "->" + value;
                            case 'k' -> Integer.toString(value);
                            default -> operand + "" + value;
                        });
                    }
                }
                out.append('\n');
            }
        }
        return out.toString();
    }

    // ---- .lnc ----

    static final int MAGIC = 'L' << 24 | 'N' << 16 | 'C' << 8, VERSION = 2;
    private static final long MAX_SIZE = 64L * 1024 * 1024;

    public void write(Path path) {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path)))) {
            out.writeInt(MAGIC | VERSION);
            // a program only runs with the instructions and runtime functions it was compiled for
            out.writeInt(fingerprint());
            texts(out, strings);
            out.writeInt(numbers.size());
            for (double number : numbers) out.writeDouble(number);
            texts(out, natives);
            text(out, globals.toString());
            texts(out, globalNames);
            out.writeInt(selectors.size());
            for (Selector s : selectors) {
                text(out, s.name);
                text(out, s.params);
                out.writeInt(s.result);
            }
            out.writeInt(types.size());
            for (Type t : types) {
                out.writeInt(t.kind);
                text(out, t.name);
                out.writeInt(t.parent);
                text(out, t.fields);
                out.writeInt(t.tag);
                ints(out, t.belongs);
                ints(out, t.methods);
                out.writeInt(t.body);
                out.writeInt(t.arity);
            }
            out.writeInt(tests.size());
            for (Test test : tests) test(out, test);
            out.writeInt(sites.size());
            for (SourceNode site : sites) site(out, site);
            out.writeInt(functions.size());
            for (Function f : functions) {
                text(out, f.name);
                text(out, f.file);
                text(out, f.around);
                text(out, f.params);
                out.writeInt(f.result);
                out.writeInt(f.ints);
                out.writeInt(f.doubles);
                out.writeInt(f.refs);
                ints(out, f.code);
                ints(out, f.positions);
                ints(out, f.handlers);
            }
        } catch (IOException error) {
            throw new RuntimeError("Cannot write " + path.getFileName() + ": " + error.getMessage());
        }
    }

    /** Whether the file holds instructions rather than a syntax tree. */
    public static boolean recognizes(Path path) {
        try (DataInputStream in = new DataInputStream(Files.newInputStream(path))) {
            return in.readInt() == (MAGIC | VERSION);
        } catch (IOException unreadable) {
            return false;
        }
    }

    /** Reads a program back; read only files you built yourself. */
    public static VmProgram read(Path path) {
        try {
            long size = Files.size(path);
            if (size > MAX_SIZE) throw new RuntimeError("Compiled program is too large");
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
                if (in.readInt() != (MAGIC | VERSION)) throw damaged(path);
                if (in.readInt() != fingerprint()) {
                    throw new RuntimeError(path.getFileName() + " was built by another version of lunet; build it again");
                }
                Reader reader = new Reader(in, size);
                VmProgram program = new VmProgram();
                reader.texts(program.strings);
                for (int i = reader.count(); i > 0; i--) program.numbers.add(in.readDouble());
                reader.texts(program.natives);
                program.globals.append(reader.text());
                reader.texts(program.globalNames);
                for (int i = reader.count(); i > 0; i--) program.selectors.add(new Selector(reader.text(), reader.text(), (char) in.readInt()));
                for (int i = reader.count(); i > 0; i--) {
                    Type t = new Type();
                    t.id = program.types.size();
                    t.kind = in.readInt();
                    t.name = reader.text();
                    t.parent = in.readInt();
                    t.fields = reader.text();
                    t.tag = in.readInt();
                    t.belongs = reader.ints();
                    t.methods = reader.ints();
                    t.body = in.readInt();
                    t.arity = in.readInt();
                    program.types.add(t);
                }
                for (int i = reader.count(); i > 0; i--) program.tests.add(reader.test(0));
                for (int i = reader.count(); i > 0; i--) program.sites.add(reader.site(0));
                for (int i = reader.count(); i > 0; i--) {
                    Function f = new Function();
                    f.name = reader.text();
                    f.file = reader.text();
                    f.around = reader.text();
                    f.params = reader.text();
                    f.result = (char) in.readInt();
                    f.ints = reader.count();
                    f.doubles = reader.count();
                    f.refs = reader.count();
                    f.code = reader.ints();
                    f.positions = reader.ints();
                    f.handlers = reader.ints();
                    program.functions.add(f);
                }
                if (in.read() != -1 || program.functions.isEmpty()) throw damaged(path);
                program.verify();
                return program;
            }
        } catch (EOFException | IndexOutOfBoundsException error) {
            throw damaged(path);
        } catch (IOException error) {
            throw new RuntimeError("Cannot read compiled program: " + error.getMessage());
        }
    }

    /** Every register, jump and index has to exist, so that a damaged file is refused before it runs. */
    private void verify() {
        for (int i = 0; i < tests.size(); i++) verify(tests.get(i), i);
        for (Type t : types) {
            if (t.parent >= t.id || t.parent >= 0 && !t.fields.startsWith(types.get(t.parent).fields)) throw new IndexOutOfBoundsException();
            if (t.body >= 0) functions.get(t.body);
            for (int i = 0; i < t.methods.length; i += 2) {
                Selector selector = selectors.get(t.methods[i]);
                Function f = functions.get(t.methods[i + 1]);
                if (!f.params.equals("R" + selector.params) || f.result != selector.result) throw new IndexOutOfBoundsException();
            }
        }
        for (Function f : functions) {
            java.util.BitSet starts = new java.util.BitSet();
            List<Integer> targets = new ArrayList<>();
            for (int pc = 0; pc < f.code.length; pc += length(f.code, pc, f)) {
                starts.set(pc);
                Op op = OPS[f.code[pc]];
                int at = pc + 1;
                for (char operand : op.format.toCharArray()) {
                    if (operand == '*') {
                        for (char kind : registers(op, f.code, pc, f).toCharArray()) register(f, kind, f.code[at++]);
                    } else if (operand == 'n') {
                        for (int count = f.code[at++]; count > 0; count--) register(f, 'r', f.code[at++]);
                    } else {
                        int value = f.code[at++];
                        switch (operand) {
                            case 't' -> targets.add(value);
                            case 's' -> strings.get(value);
                            case 'c' -> numbers.get(value);
                            case 'y' -> types.get(value);
                            case 'x' -> natives.get(value);
                            case 'q' -> sites.get(value);
                            case 'p' -> tests.get(value);
                            case 'g' -> globals.charAt(value);
                            case 'I', 'i', 'D', 'd', 'R', 'r' -> register(f, operand, value);
                            default -> { }
                        }
                    }
                }
            }
            for (int target : targets) if (target < 0 || !starts.get(target)) throw new IndexOutOfBoundsException();
            for (int i = 0; i < f.handlers.length; i += 4) {
                if (!starts.get(f.handlers[i]) || !starts.get(f.handlers[i + 2])) throw new IndexOutOfBoundsException();
                register(f, 'R', f.handlers[i + 3]);
            }
        }
    }

    private static void verify(Test test, int number) {
        if (test == null) return;
        // each refers to earlier ones only, so looking them up comes to an end
        if (test.kind == 'E' && (test.declaration < 0 || test.declaration >= number)) throw new IndexOutOfBoundsException();
        if ((test.kind == 'E' || test.kind == 'A' || test.kind == '?') && test.inner == null) throw new IndexOutOfBoundsException();
        verify(test.inner, number);
    }

    private static void register(Function f, char kind, int number) {
        int limit = switch (Character.toUpperCase(kind)) {
            case 'I', 'B' -> f.ints;
            case 'D' -> f.doubles;
            case 'R' -> f.refs;
            default -> 0;
        };
        if (number < 0 || number >= limit) throw new IndexOutOfBoundsException();
    }

    private static int fingerprint() {
        StringBuilder all = new StringBuilder(Main.VERSION);
        for (Op op : OPS) all.append(op).append(op.format);
        for (VmRuntime.Helper helper : VmRuntime.HELPERS) all.append(helper);
        return all.toString().hashCode();
    }

    private static void texts(DataOutputStream out, List<String> values) throws IOException {
        out.writeInt(values.size());
        for (String value : values) text(out, value);
    }

    private static void text(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static void ints(DataOutputStream out, int[] values) throws IOException {
        out.writeInt(values.length);
        for (int value : values) out.writeInt(value);
    }

    private static void test(DataOutputStream out, Test test) throws IOException {
        out.writeInt(test.kind);
        out.writeInt(test.declaration);
        out.writeInt(test.inner == null ? 0 : 1);
        if (test.inner != null) test(out, test.inner);
    }

    private static void site(DataOutputStream out, SourceNode node) throws IOException {
        text(out, node.kind);
        Map<String, String> properties = new LinkedHashMap<>(node.properties);
        out.writeInt(properties.size());
        for (var property : properties.entrySet()) {
            text(out, property.getKey());
            text(out, property.getValue());
        }
        out.writeInt(node.children.size());
        for (var role : node.children.entrySet()) {
            text(out, role.getKey());
            out.writeInt(role.getValue().size());
            for (Node child : role.getValue()) site(out, (SourceNode) child);
        }
    }

    private static RuntimeError damaged(Path path) {
        return new RuntimeError("Not a compiled Lunet program: " + path.getFileName());
    }

    private record Reader(DataInputStream in, long size) {
        /** A length can never exceed the file it came from, so a damaged one cannot exhaust memory. */
        int count() throws IOException {
            int value = in.readInt();
            if (value < 0 || value > size) throw new EOFException();
            return value;
        }
        String text() throws IOException {
            byte[] bytes = new byte[count()];
            in.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
        void texts(List<String> into) throws IOException {
            for (int i = count(); i > 0; i--) into.add(text());
        }
        int[] ints() throws IOException {
            int[] values = new int[count()];
            for (int i = 0; i < values.length; i++) values[i] = in.readInt();
            return values;
        }
        Test test(int depth) throws IOException {
            if (depth > 128) throw new EOFException();
            return new Test((char) in.readInt(), in.readInt(), in.readInt() == 0 ? null : test(depth + 1));
        }
        SourceNode site(int depth) throws IOException {
            if (depth > 128) throw new EOFException();
            SourceNode node = new SourceNode(text());
            for (int i = count(); i > 0; i--) node.with(text(), text());
            for (int i = count(); i > 0; i--) {
                String role = text();
                for (int j = count(); j > 0; j--) node.add(role, site(depth + 1));
            }
            return node;
        }
    }
}
