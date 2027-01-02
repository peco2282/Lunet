package lunet.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import lunet.runtime.VmProgram.Function;
import lunet.runtime.VmProgram.Op;
import lunet.runtime.VmProgram.Selector;
import lunet.runtime.VmProgram.Test;
import lunet.runtime.VmProgram.Type;

/**
 * 命令列を C のソースコードに変換します。実行時ライブラリ lunet.c を先頭に入れるので、結果は 1 つのファイルで完結し、
 * できた実行ファイルは Java を使いません。仕様は docs/NATIVE.md です。
 */
public final class CTranslator {
    /** Runtime functions that take the place as their last argument, since they are part of the loops they stand in. */
    private static final Set<String> PLACED = Set.of("getInt", "getDouble", "getIntAt", "getDoubleAt", "product", "get", "getBool",
            "setInt", "setDouble", "poll");
    /** Those that never fail, so that it does not matter where they are. */
    private static final Set<String> SAFE = Set.of("length", "boxInt", "boxBool", "maxInt", "minInt", "signInt", "absDouble", "nothing",
            "unit", "absent", "cell", "cellInt", "cellDouble", "cellValue", "setCellInt", "setCellDouble", "setCellValue",
            "within", "bothTrue", "eitherTrue", "taskCount", "quiet");

    private final VmProgram program;
    private final StringBuilder out = new StringBuilder();
    private final Map<String, Integer> places = new LinkedHashMap<>();

    private CTranslator(VmProgram program) { this.program = program; }

    /** The whole program in C. */
    public static String translate(VmProgram program, boolean files) { return translate(program, files, false); }

    public static String translate(VmProgram program, boolean files, boolean runs) {
        return new CTranslator(program).translated(files, runs);
    }

    /**
     * Builds an executable with the C compiler that LUNET_CC names, or else the first one found.
     * Compiling may take its time; what counts is how fast the result is.
     */
    public static void build(VmProgram program, boolean files, boolean runs, boolean portable, Path target) {
        String source = translate(program, files, runs);
        String chosen = System.getenv("LUNET_CC");
        List<List<String>> compilers = chosen != null && !chosen.isBlank() ? List.of(List.of(chosen.trim().split("\\s+")))
                : List.of(List.of("clang"), List.of("gcc"), List.of("cc"), List.of("zig", "cc"));
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        String name = target.getFileName().toString();
        if (windows && !name.contains(".")) target = target.resolveSibling(name + ".exe");
        Path folder = null;
        try {
            folder = Files.createTempDirectory("lunet");
            Path file = folder.resolve("program.c"), messages = folder.resolve("messages.txt");
            Files.writeString(file, source);
            for (List<String> compiler : compilers) {
                List<String> command = new ArrayList<>(compiler);
                command.addAll(List.of("-std=gnu11", "-O3", "-falign-functions=32", "-ffp-contract=off", "-fno-math-errno", "-w"));
                if (!portable) command.add("-march=native");
                command.addAll(List.of(file.toString(), "-o", target.toAbsolutePath().toString()));
                command.addAll(windows ? List.of("-lshell32") : List.of("-lm", "-lpthread"));
                Process process;
                try {
                    process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(messages.toFile()).start();
                } catch (IOException missing) {
                    continue;
                }
                if (process.waitFor() == 0) return;
                String text = new String(Files.readAllBytes(messages), StandardCharsets.UTF_8);
                throw new RuntimeError("The C compiler failed (" + String.join(" ", compiler) + "):\n"
                        + text.substring(0, Math.min(text.length(), 4000)));
            }
            throw new RuntimeError("No C compiler found; install clang or gcc, or set LUNET_CC to one");
        } catch (IOException error) {
            throw new RuntimeError("Cannot build " + target.getFileName() + ": " + error.getMessage());
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new RuntimeError("Interrupted while building");
        } finally {
            remove(folder);
        }
    }

    private static void remove(Path folder) {
        if (folder == null) return;
        try (var entries = Files.list(folder)) {
            for (Path entry : entries.toList()) Files.deleteIfExists(entry);
        } catch (IOException ignored) {
            // it is in the folder for temporary files
        }
        folder.toFile().delete();
    }

    private static String runtime() {
        try (InputStream in = CTranslator.class.getResourceAsStream("lunet.c")) {
            if (in == null) throw new RuntimeError("lunet.c is missing next to the compiled classes");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException error) {
            throw new RuntimeError("Cannot read lunet.c: " + error.getMessage());
        }
    }

    private String translated(boolean files, boolean runs) {
        boolean tasks = program.tasks();
        for (int i = 0; i < program.strings.size(); i++) {
            String text = program.strings.get(i);
            line("static String s" + i + " = TEXT_CONSTANT(" + quoted(text) + ", " + bytes(text).length + ", "
                    + text.codePointCount(0, text.length()) + ");");
        }
        // values and objects in one structure, for the collector
        line("static LOCAL struct { V none;");
        for (int i = 0; i < program.globals.length(); i++) if (program.globals.charAt(i) == 'R') line("V g" + i + ";");
        line("} globals;");
        // in a program with tasks also the rest, since a new task gets a copy of all of it
        if (tasks) line("static LOCAL struct { int none;");
        String variable = tasks ? "" : "static ";
        for (int i = 0; i < program.globals.length(); i++) {
            char kind = program.globals.charAt(i);
            if (kind != 'R') line(variable + (kind == 'D' ? "double" : "int64_t") + " g" + i + ";");
            line(variable + "int ready" + i + ";");
        }
        if (tasks) {
            line("} scalars;");
            for (int i = 0; i < program.globals.length(); i++) {
                if (program.globals.charAt(i) != 'R') line("#define g" + i + " scalars.g" + i);
                line("#define ready" + i + " scalars.ready" + i);
            }
            line("static void task_globals(V **references, size_t *count, char **rest, size_t *size) { *references = (V *) &globals; "
                    + "*count = sizeof globals / sizeof(V); *rest = (char *) &scalars; *size = sizeof scalars; }");
        }
        line("static void mark_globals(void) { mark_words(&globals, &globals + 1); }");
        for (Type type : program.types) {
            line("typedef struct { uint64_t tag; " + members(type.fields) + "} T" + type.id + ";");
            if (type.fields.isEmpty()) line("static T" + type.id + " single" + type.id + " = {OBJECT_TAG(" + type.id + ")};");
        }
        for (int i = 0; i < program.functions.size(); i++) line(header(i) + ";");
        for (Type type : program.types) {
            StringBuilder offsets = new StringBuilder("static const int32_t offsets" + type.id + "[] = {");
            for (int i = 0; i < type.fields.length(); i++) offsets.append("offsetof(T").append(type.id).append(", f").append(i).append("), ");
            line(offsets + "0};");
        }
        line("static const TypeInfo TYPES[] = {");
        for (Type type : program.types) {
            line("{" + quoted(type.name) + ", " + quoted(type.fields) + ", offsets" + type.id + ", "
                    + (type.body < 0 ? "NULL" : "(void *) f" + type.body) + ", " + type.kind + ", " + type.tag + ", " + type.arity + ", "
                    + type.fields.length() + ", sizeof(T" + type.id + "), " + type.identity() + "},");
        }
        line("{0}};");
        for (int i = 0; i < program.tests.size(); i++) line("static int is" + i + "(V v) { return " + test(program.tests.get(i), "v", 0) + "; }");
        dispatchers();
        for (int i = 0; i < program.functions.size(); i++) new Body(i).write();
        line("__attribute__((noinline)) static void program(void) { " + (files ? "allow_files = 1; " : "")
                + (runs ? "allow_run = 1; " : "") + "f0(); }");
        line("static const char *const PLACES[] = {");
        for (String place : places.keySet()) line(quoted(place) + ",");
        line("\"\"};");
        String polled = program.calls("poll") ? "1" : "0";
        return (tasks ? "#define LUNET_THREADS\n#define LUNET_POLLED " + polled + "\n" : "") + runtime() + out;
    }

    private void line(String text) { out.append(text).append('\n'); }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    private static String quoted(String text) {
        StringBuilder result = new StringBuilder("\"");
        for (byte each : bytes(text)) {
            int c = each & 255;
            // always three digits, so that a digit after it is not taken along; ? could begin a trigraph
            if (c < 32 || c > 126 || c == '"' || c == '\\' || c == '?') result.append(String.format("\\%03o", c));
            else result.append((char) c);
        }
        return result.append('"').toString();
    }

    private static String ctype(char kind) { return kind == 'D' ? "double" : kind == 'R' ? "V" : kind == 'V' ? "void" : "int64_t"; }
    /** The bank of registers a kind belongs to. */
    private static String bank(char kind) {
        return switch (kind) {
            case 'I', 'i', 'B', 'b' -> "i";
            case 'D', 'd' -> "d";
            default -> "r";
        };
    }

    private static String members(String fields) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < fields.length(); i++) result.append(ctype(fields.charAt(i))).append(" f").append(i).append("; ");
        return result.toString();
    }

    private String header(int number) {
        Function f = program.functions.get(number);
        int[] next = new int[3];
        List<String> params = new ArrayList<>();
        for (char kind : f.params.toCharArray()) {
            String bank = bank(kind);
            params.add(ctype(kind) + " " + bank + next["idr".indexOf(bank)]++);
        }
        return "static " + ctype(f.result) + " f" + number + "(" + (params.isEmpty() ? "void" : String.join(", ", params)) + ")";
    }

    private String test(Test test, String value, int depth) {
        return switch (test.kind()) {
            case 'I' -> "is_int(" + value + ")";
            case 'D' -> "(tag_of(" + value + ") == T_DOUBLE)";
            case 'B' -> "(tag_of(" + value + ") == T_BOOL)";
            case 'S' -> "(tag_of(" + value + ") == T_STRING)";
            case 'U' -> "(tag_of(" + value + ") == T_UNIT)";
            case 'G' -> "(tag_of(" + value + ") == T_RANGE)";
            case '*' -> "(" + value + " != NOTHING)";
            case '?' -> "(" + value + " == NOTHING || " + test(test.inner(), value, depth) + ")";
            case 'N' -> {
                StringBuilder result = new StringBuilder("({ int yes = 0; switch (tag_of(" + value + ")) { ");
                for (Type type : program.types) if (type.isa(test.declaration())) result.append("case OBJECT_TAG(").append(type.id).append("): ");
                yield result + "yes = 1; default: ; } yes; })";
            }
            case 'A' -> {
                String each = "v" + depth, at = "n" + depth;
                // numbers are kept unboxed, so one of them speaks for all
                yield "({ int all" + depth + " = is_array(" + value + "); if (all" + depth + ") { Array *a" + depth + " = A(" + value
                        + "); int64_t " + at + " = a" + depth + "->h.tag != T_ITEMS && a" + depth + "->size > 1 ? 1 : a" + depth + "->size;"
                        + " for (int64_t i = 0; all" + depth + " && i < " + at + "; i++) { V " + each + " = element(a" + depth + ", i); all" + depth
                        + " = " + test(test.inner(), each, depth + 1) + "; } } all" + depth + "; })";
            }
            case 'T' -> "(tag_of(" + value + ") == T_TASK)";
            case 'E' -> {
                String each = "e" + depth;
                yield "(tag_of(" + value + ") == T_RESULT && ({ V " + each + " = ((Result *) " + value + ")->value; ((Result *) " + value
                        + ")->success ? " + test(test.inner(), each, depth + 1) + " : is" + test.declaration() + "(" + each + "); }))";
            }
            default -> "0";
        };
    }

    /** One function for every method that is called through a receiver, which chooses the implementation. */
    private void dispatchers() {
        for (int number = 0; number < program.selectors.size(); number++) {
            Selector selector = program.selectors.get(number);
            StringBuilder params = new StringBuilder("V self"), arguments = new StringBuilder("self");
            for (int i = 0; i < selector.params().length(); i++) {
                params.append(", ").append(ctype(selector.params().charAt(i))).append(" a").append(i);
                arguments.append(", a").append(i);
            }
            Map<Integer, List<Integer>> bodies = new LinkedHashMap<>();
            for (Type type : program.types) {
                int body = type.method(number);
                if (body >= 0) bodies.computeIfAbsent(body, k -> new ArrayList<>()).add(type.id);
            }
            line("INLINE " + ctype(selector.result()) + " m" + number + "(" + params + ", int at) { switch (tag_of(self)) {");
            for (var body : bodies.entrySet()) {
                StringBuilder cases = new StringBuilder();
                for (int type : body.getValue()) cases.append("case OBJECT_TAG(").append(type).append("): ");
                line(cases + "return f" + body.getKey() + "(" + arguments + ");");
            }
            line("default: fail_at(at, \"Method does not belong to receiver\"); } }");
        }
    }

    /** What the tree interpreter does for a built-in operation is a function of its own here. */
    private static String site(SourceNode site, String[] operands) {
        Map<String, String> roles = new HashMap<>();
        for (var role : site.children.entrySet()) {
            for (Node child : role.getValue()) {
                if (Interpreter.HELD.equals(child.kind())) roles.put(role.getKey(), operands[Integer.parseInt(child.property("index"))]);
            }
        }
        String operation = site.property("operation"), rank = site.property("rank");
        String array = roles.get("array"), value = roles.get("value"), left = roles.get("left"), right = roles.get("right"),
                operand = roles.get("operand");
        Node type = site.child("resultType");
        while (type != null && "ArrayType".equals(type.kind())) type = type.child("elementType");
        String doubles = type != null && "DoubleType".equals(type.kind()) ? "1" : "0";
        return switch (site.kind()) {
            case "BinaryExpression" -> "rt_elementwise(" + left + ", " + right + ", " + VmRuntime.operator(site.property("operator")) + ")";
            case "RemainderExpression" -> "rt_elementwise(" + left + ", " + right + ", " + VmRuntime.operator("%") + ")";
            case "NegateExpression" -> "site_negate(" + operand + ")";
            case "MaskNot" -> "site_not(" + operand + ")";
            case "NumberOperation" -> "site_number(" + operand + ", N_" + operation + ")";
            case "ArrayFlatten" -> "site_flatten(" + array + ", " + rank + ")";
            case "ArrayReshape" -> "site_reshape(" + array + ", " + value + ", " + rank + ")";
            case "ArrayAggregate" -> "site_aggregate(" + array + ", " + (value == null ? "NULL" : value) + ", G_" + operation + ", "
                    + ("DoubleType".equals(site.property("element")) ? 1 : 0) + ", " + (rank == null ? "1" : rank) + ")";
            case "ArraySelect" -> "site_select(" + array + ", " + value + ", " + rank + ")";
            case "ArrayColumn" -> "site_column(" + array + ", " + value + ")";
            case "ArrayTranspose" -> "site_transpose(" + array + ")";
            case "ArraySlice" -> "site_slice(" + array + ", " + roles.get("start") + ", " + roles.get("end") + ")";
            case "ArrayReverse" -> "site_reverse(" + array + ")";
            case "ArrayDistinct" -> "site_distinct(" + array + ")";
            case "ArraySorted" -> "site_sorted(" + array + ")";
            case "ArrayJoin" -> "site_joinStrings(" + left + ", " + right + ")";
            case "StringSplit" -> "site_split(" + left + ", " + right + ")";
            case "StringRepeat" -> "site_repeat(" + left + ", " + right + ")";
            case "StringRemovePrefix" -> "site_removePrefix(" + left + ", " + right + ")";
            case "StringRemoveSuffix" -> "site_removeSuffix(" + left + ", " + right + ")";
            case "StringTrim" -> "site_trim(" + operand + ")";
            case "StringLowercase" -> "site_lowercase(" + operand + ")";
            case "StringUppercase" -> "site_uppercase(" + operand + ")";
            case "StringChars" -> "site_chars(" + operand + ")";
            case "ArrayNumeric" -> switch (operation) {
                case "toDouble" -> "site_number(" + array + ", N_toDouble)";
                case "mean" -> "site_mean(" + array + ")";
                default -> ("ArrayType".equals(site.child("resultType").kind()) ? "site_matmul(" : "site_dot(") + array + ", "
                        + roles.get("other") + ", " + doubles + ")";
            };
            case "ArrayExtra" -> switch (operation) {
                case "toArray", "cumsum", "argmax", "argmin" -> "site_" + operation + "(" + array + ")";
                case "product" -> "site_product(" + array + ", " + doubles + ")";
                case "pow", "format", "columns", "take", "drop", "join", "pick", "axes", "permute" -> "site_" + operation + "(" + array + ", " + value + ")";
                case "count" -> "site_count(" + array + ", " + rank + ")";
                case "put" -> "site_put(" + roles.get("index") + ", " + value + ", " + array + ", " + rank + ", "
                        + ("true".equals(site.property("broadcast")) ? 1 : 0) + ")";
                case "putAxes" -> "site_putAxes(" + roles.get("index") + ", " + value + ", " + array + ", "
                        + ("true".equals(site.property("broadcast")) ? 1 : 0) + ")";
                case "sortedBy" -> "site_sortedBy(" + array + ", " + roles.get("function") + ")";
                case "indexOf" -> "site_find(" + array + ", " + value + ")";
                case "reversed" -> "site_reversedText(" + array + ")";
                case "toInt", "toDouble", "toIntOrNull", "toDoubleOrNull" -> "site_" + operation + "(" + array + ")";
                default -> throw new VmCompiler.Unsupported("the array member " + operation);
            };
            default -> throw new VmCompiler.Unsupported("the operation " + site.kind());
        };
    }

    /** One instruction with its operands taken apart. */
    private record Step(int pc, Op op, int next, List<Integer> reads, List<Integer> writes, int target) {}

    private final class Body {
        private final int number;
        private final Function f;
        private final int[] code;
        private final List<Step> steps = new ArrayList<>();
        private final Map<Integer, Integer> index = new HashMap<>();

        Body(int number) {
            this.number = number;
            f = program.functions.get(number);
            code = f.code;
            for (int pc = 0; pc < code.length;) {
                index.put(pc, steps.size());
                Step step = step(pc);
                steps.add(step);
                pc = step.next;
            }
        }

        /** Registers as numbers: the bank in the lowest digit to base three. */
        private static int register(char kind, int number) { return number * 3 + "idr".indexOf(bank(kind)); }

        private Step step(int pc) {
            Op op = VmProgram.OPS[code[pc]];
            List<Integer> reads = new ArrayList<>(), writes = new ArrayList<>();
            int at = pc + 1, target = -1;
            for (char operand : op.format.toCharArray()) {
                switch (operand) {
                    case '*' -> {
                        for (char kind : program.registers(op, code, pc, f).toCharArray()) {
                            (Character.isUpperCase(kind) ? writes : reads).add(register(kind, code[at++]));
                        }
                    }
                    case 'n' -> { for (int count = code[at++]; count > 0; count--) reads.add(register('r', code[at++])); }
                    case 'I', 'D', 'R' -> writes.add(register(operand, code[at++]));
                    case 'i', 'd', 'r' -> reads.add(register(operand, code[at++]));
                    case 't' -> target = code[at++];
                    default -> at++;
                }
            }
            if (op == Op.IINC) reads.addAll(writes);
            return new Step(pc, op, at, reads, writes, target);
        }

        private int place(int pc) {
            return places.computeIfAbsent(f.place(pc), key -> places.size());
        }

        /** The first handler around an instruction, or -1. */
        private int handler(int pc) {
            for (int i = 0; i < f.handlers.length; i += 4) if (pc >= f.handlers[i] && pc < f.handlers[i + 1]) return i / 4;
            return -1;
        }

        /** Registers whose value a handler still needs. After an error only volatile variables are sure to have theirs. */
        private BitSet kept() {
            BitSet[] live = new BitSet[steps.size() + 1];
            for (int i = 0; i <= steps.size(); i++) live[i] = new BitSet();
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int i = steps.size() - 1; i >= 0; i--) {
                    Step step = steps.get(i);
                    BitSet now = new BitSet();
                    if (step.op != Op.JMP && step.op != Op.RET && step.op != Op.FAIL && step.op != Op.THROW) now.or(live[i + 1]);
                    if (step.target >= 0) now.or(live[index.get(step.target)]);
                    for (int register : step.writes) now.clear(register);
                    int handler = handler(step.pc);
                    if (handler >= 0) {
                        BitSet needed = (BitSet) live[index.get(f.handlers[handler * 4 + 2])].clone();
                        needed.clear(register('R', f.handlers[handler * 4 + 3]));
                        now.or(needed);
                    }
                    for (int register : step.reads) now.set(register);
                    if (!now.equals(live[i])) {
                        live[i] = now;
                        changed = true;
                    }
                }
            }
            BitSet kept = new BitSet();
            for (int i = 0; i < f.handlers.length; i += 4) {
                BitSet needed = (BitSet) live[index.get(f.handlers[i + 2])].clone();
                needed.clear(register('R', f.handlers[i + 3]));
                kept.or(needed);
            }
            return kept;
        }

        /** Before every step, the registers that may hold a negative zero, which exists only between an operation and its check. */
        private BitSet[] negatives() {
            BitSet[] before = new BitSet[steps.size()];
            before[0] = new BitSet();
            boolean changed = true;
            while (changed) {
                changed = false;
                for (int i = 0; i < steps.size(); i++) {
                    if (before[i] == null) continue;
                    Step step = steps.get(i);
                    BitSet after = (BitSet) before[i].clone();
                    if (!step.writes.isEmpty()) after.set(step.writes.get(0), negative(step, before[i]));
                    if (step.op != Op.JMP && step.op != Op.RET && step.op != Op.FAIL && step.op != Op.THROW) changed |= merge(before, i + 1, after);
                    if (step.target >= 0) changed |= merge(before, index.get(step.target), after);
                    int handler = handler(step.pc);
                    if (handler >= 0) {
                        BitSet any = (BitSet) after.clone();
                        any.or(before[i]);
                        changed |= merge(before, index.get(f.handlers[handler * 4 + 2]), any);
                    }
                }
            }
            return before;
        }

        private static boolean merge(BitSet[] all, int at, BitSet more) {
            if (all[at] == null) {
                all[at] = (BitSet) more.clone();
                return true;
            }
            int count = all[at].cardinality();
            all[at].or(more);
            return all[at].cardinality() != count;
        }

        private boolean negative(Step step, BitSet before) {
            return switch (step.op) {
                case DMUL, DDIV, DREM, DNEG -> true;
                case DADD -> before.get(step.reads.get(0)) && before.get(step.reads.get(1));
                case DSUB, DMOV, DFIN -> before.get(step.reads.get(0));
                case DCONST -> Double.doubleToRawLongBits(program.numbers.get(code[step.pc + 2])) == Long.MIN_VALUE;
                default -> false;
            };
        }

        /**
         * Registers that only ever hold new objects of one type whose fields are read and nothing else: the fields become variables
         * and there is no object. Registers that are moved into each other are treated alike. The value is the type.
         */
        private Map<Integer, Type> apart() {
            Map<Integer, Type> types = new TreeMap<>();
            if (f.handlers.length > 0) return types;
            Set<Integer> whole = new java.util.HashSet<>();
            int params = (int) f.params.chars().filter(kind -> bank((char) kind).equals("r")).count();
            for (int i = 0; i < params; i++) whole.add(register('R', i));
            for (Step step : steps) {
                if (step.op == Op.RMOV) continue;
                for (int register : step.writes) {
                    if (step.op != Op.NEW) whole.add(register);
                    else {
                        Type type = program.types.get(code[step.pc + 1]);
                        if (types.putIfAbsent(register, type) != null && types.get(register) != type) whole.add(register);
                    }
                }
                if (step.op != Op.GETF) whole.addAll(step.reads);
            }
            boolean changed = true;
            while (changed) {
                changed = false;
                for (Step step : steps) {
                    if (step.op != Op.RMOV) continue;
                    int from = step.reads.get(0), to = step.writes.get(0);
                    Type type = types.get(from) == null ? types.get(to) : types.get(from);
                    if (type != null && (types.putIfAbsent(from, type) == null | types.putIfAbsent(to, type) == null)) changed = true;
                    if (types.get(from) != types.get(to)) changed |= whole.add(from);
                    if (whole.contains(from) != whole.contains(to)) {
                        whole.add(from);
                        whole.add(to);
                        changed = true;
                    }
                }
            }
            types.keySet().removeAll(whole);
            types.values().removeIf(type -> type.fields.length() > 16);
            return types;
        }

        private String part(int register, int field) { return name(register) + "_" + field; }

        void write() {
            boolean guarded = f.handlers.length > 0, calls = false;
            Set<Integer> labels = new TreeSet<>();
            for (Step step : steps) {
                if (step.target >= 0) labels.add(step.target);
                calls |= Set.of(Op.CALL, Op.CALLV, Op.CALLC, Op.RT, Op.EVAL, Op.NATIVE, Op.PRINT).contains(step.op);
            }
            for (int i = 0; i < f.handlers.length; i += 4) labels.add(f.handlers[i + 2]);
            BitSet kept = guarded ? kept() : new BitSet();
            line("/* " + f.name.replace("*/", "") + " */");
            line(header(number) + " {");
            int[] params = new int[3];
            for (char kind : f.params.toCharArray()) params["idr".indexOf(bank(kind))]++;
            declare("int64_t", 0, f.ints, params[0], kept);
            declare("double", 1, f.doubles, params[1], kept);
            declare("V", 2, f.refs, params[2], kept);
            apart = apart();
            for (var each : apart.entrySet()) {
                String fields = each.getValue().fields;
                for (int i = 0; i < fields.length(); i++) line(ctype(fields.charAt(i)) + " " + part(each.getKey(), i) + " = 0;");
            }
            if (calls) line("DEEP(" + place(0) + ");");
            if (guarded) {
                line("volatile int within = -1; Frame frame; frame.outer = frames; frames = &frame;");
                line("if (CATCH(&frame)) { switch (within) {");
                for (int i = 0; i < f.handlers.length; i += 4) {
                    line("case " + i / 4 + ": " + name(register('R', f.handlers[i + 3])) + " = problem; goto L" + f.handlers[i + 2] + ";");
                }
                line("default: frames = frame.outer; raise_error(problem); } }");
            }
            int within = -1;
            BitSet[] negatives = negatives();
            for (int i = 0; i < steps.size(); i++) {
                Step step = steps.get(i);
                // the start of a handler or what follows a jump may not be reached at all
                zero = negatives[i] == null || !step.reads.isEmpty() && negatives[i].get(step.reads.get(0));
                boolean entry = labels.contains(step.pc);
                if (entry) line("L" + step.pc + ":;");
                int handler = handler(step.pc);
                if (guarded && (entry || handler != within)) line("within = " + handler + ";");
                within = handler;
                line(instruction(step, guarded));
            }
            line("__builtin_unreachable(); }");
        }

        private boolean zero;
        private Map<Integer, Type> apart;
        private final BitSet renamed = new BitSet();

        private void declare(String type, int bank, int count, int params, BitSet kept) {
            for (int i = 0; i < count; i++) {
                int register = i * 3 + bank;
                boolean keep = kept.get(register);
                if (i < params && !keep) continue;
                String name = "idr".charAt(bank) + "" + i;
                // a parameter that has to survive an error moves into a variable of its own
                if (i < params) renamed.set(register);
                line((bank == 2 && keep ? "V volatile " : (keep ? "volatile " : "") + type + " ") + name(register) + " = "
                        + (i < params ? name : "0") + ";");
            }
        }

        private String name(int register) { return (renamed.get(register) ? "k" : "") + "idr".charAt(register % 3) + register / 3; }

        private String instruction(Step step, boolean guarded) {
            int pc = step.pc, at = place(pc);
            List<Integer> reads = step.reads;
            String to = step.writes.isEmpty() ? null : name(step.writes.get(0));
            String a = reads.isEmpty() ? null : name(reads.get(0)), b = reads.size() < 2 ? null : name(reads.get(1));
            String jump = "goto L" + step.target + ";";
            String all = String.join(", ", reads.stream().map(this::name).toList());
            return switch (step.op) {
                case ICONST -> to + " = " + integer(code[pc + 2]) + ";";
                case LCONST -> to + " = " + integer(((long) code[pc + 3] << 32) | (code[pc + 2] & 0xFFFFFFFFL)) + ";";
                case DCONST -> to + " = " + number(program.numbers.get(code[pc + 2])) + ";";
                case STR -> to + " = &s" + code[pc + 2] + ".h;";
                case NULL -> to + " = NOTHING;";
                case UNIT -> to + " = &UNIT_;";
                case RMOV -> {
                    Type type = apart.get(reads.get(0));
                    if (type == null) yield to + " = " + a + ";";
                    StringBuilder result = new StringBuilder();
                    for (int i = 0; i < type.fields.length(); i++) {
                        result.append(part(step.writes.get(0), i)).append(" = ").append(part(reads.get(0), i)).append("; ");
                    }
                    yield result.toString();
                }
                case IMOV, DMOV, I2D -> to + " = " + a + ";";
                case IADD -> checked("add", a, b, to, at);
                case ISUB -> checked("sub", a, b, to, at);
                case IMUL -> checked("mul", a, b, to, at);
                case IDIV -> "if (UNLIKELY(" + b + " == 0 || " + b + " == -1)) place = " + at + "; " + to + " = rt_divide(" + a + ", " + b + ");";
                case IREM -> "if (UNLIKELY(" + b + " == 0)) place = " + at + "; " + to + " = rt_remainder(" + a + ", " + b + ");";
                case IINC -> to + "++;";
                case DADD -> to + " = " + a + " + " + b + ";";
                case DSUB -> to + " = " + a + " - " + b + ";";
                case DMUL -> to + " = " + a + " * " + b + ";";
                case DDIV -> "if (UNLIKELY(" + b + " == 0)) fail_at(" + at + ", \"Division by zero\"); " + to + " = " + a + " / " + b + ";";
                case DREM -> "if (UNLIKELY(" + b + " == 0)) fail_at(" + at + ", \"Remainder by zero\"); " + to + " = fmod(" + a + ", " + b + ");";
                case DNEG -> to + " = -" + a + ";";
                case DCHK, DFIN -> "if (UNLIKELY(!(fabs(" + a + ") <= DBL_MAX))) fail_at(" + at + ", \"Double overflow\"); " + to + " = " + a
                        + (step.op == Op.DCHK && zero ? " + 0.0;" : ";");
                case JMP -> jump;
                case JEQ, DJEQ -> "if (" + a + " == " + b + ") " + jump;
                case JNE, DJNE -> "if (" + a + " != " + b + ") " + jump;
                case JLT, DJLT -> "if (" + a + " < " + b + ") " + jump;
                case JLE, DJLE -> "if (" + a + " <= " + b + ") " + jump;
                case JGT, DJGT -> "if (" + a + " > " + b + ") " + jump;
                case JGE, DJGE -> "if (" + a + " >= " + b + ") " + jump;
                case JT -> "if (" + a + ") " + jump;
                case JF -> "if (!" + a + ") " + jump;
                case JNULL -> "if (" + a + " == NOTHING) " + jump;
                case JNN -> "if (" + a + " != NOTHING) " + jump;
                case CALL -> to + " = f" + code[pc + 1] + "(" + all + ");";
                case CALLV -> to + " = m" + code[pc + 1] + "(" + all + ", " + at + ");";
                case CALLC -> to + " = ((V (*)(V" + ", V".repeat(reads.size() - 1) + ")) body_of(" + a + ", " + (reads.size() - 1) + ", " + at + "))("
                        + all + ");";
                case NEW -> {
                    if (!apart.containsKey(step.writes.get(0))) yield create(program.types.get(code[pc + 1]), reads, to);
                    StringBuilder result = new StringBuilder();
                    for (int i = 0; i < reads.size(); i++) result.append(part(step.writes.get(0), i)).append(" = ").append(name(reads.get(i))).append("; ");
                    yield result.toString();
                }
                case SINGLE -> to + " = (V) &single" + code[pc + 2] + ";";
                case GETF -> apart.containsKey(reads.get(0)) ? to + " = " + part(reads.get(0), code[pc + 2]) + ";" : to + " = " + field(code[pc + 1], code[pc + 2], a) + ";";
                case PUTF -> field(code[pc + 1], code[pc + 2], a) + " = " + b + ";";
                case TAG -> to + " = TYPES[" + a + "->tag >> 8].tag;";
                case GGET -> to + " = " + global(code[pc + 1]) + ";";
                case GPUT -> global(code[pc + 1]) + " = " + a + "; ready" + code[pc + 1] + " = 1;";
                case GCHK -> "if (UNLIKELY(!ready" + code[pc + 1] + ")) fail_at(" + at + ", "
                        + quoted("Variable is not initialized: " + program.globalNames.get(code[pc + 1])) + ");";
                case RT -> {
                    String name = VmRuntime.HELPERS.get(code[pc + 1]).name(), result = to == null ? "" : to + " = ";
                    if (PLACED.contains(name)) yield result + "rt_" + name + "(" + all + (all.isEmpty() ? "" : ", ") + at + ");";
                    String failing = switch (name) {
                        case "sqrt" -> a + " < 0";
                        case "negate", "absInt" -> a + " == INT64_MIN";
                        case "finite", "bounded" -> "!(fabs(" + a + ") <= DBL_MAX)";
                        default -> null;
                    };
                    yield (SAFE.contains(name) ? "" : (failing == null ? "" : "if (UNLIKELY(" + failing + ")) ") + "place = " + at + "; ") + result + "rt_" + name + "(" + all + ");";
                }
                case NATIVE -> "place = " + at + "; " + to + " = nat_" + program.natives.get(code[pc + 2]).replace('.', '_') + "(" + all + ");";
                case EVAL -> "place = " + at + "; " + to + " = "
                        + site(program.sites.get(code[pc + 2]), reads.stream().map(this::name).toArray(String[]::new)) + ";";
                case PRINT -> "place = " + at + "; print(" + a + ");";
                case IS -> to + " = is" + code[pc + 3] + "(" + a + ");";
                case RET -> guarded ? "{ " + ctype(f.result) + " answer = " + a + "; frames = frame.outer; return answer; }" : "return " + a + ";";
                case FAIL -> "place = " + at + "; fail_text(&s" + code[pc + 1] + ");";
                case THROW -> "raise_error(" + a + ");";
            };
        }

        private String checked(String operation, String a, String b, String to, int at) {
            return "{ int64_t t; if (UNLIKELY(__builtin_" + operation + "_overflow(" + a + ", " + b + ", &t))) overflow_at(" + at + "); " + to
                    + " = t; }";
        }

        private String create(Type type, List<Integer> values, String to) {
            StringBuilder result = new StringBuilder("{ T" + type.id + " *made = " + (type.fields.length() > 200 ? "allocate" : "allocate_inline")
                    + "(sizeof(T" + type.id + "), " + (type.fields.indexOf('R') < 0 ? 1 : 0) + "); ((V) made)->tag = OBJECT_TAG(" + type.id + "); ");
            for (int i = 0; i < values.size(); i++) {
                result.append(field(type.id, i, "made")).append(" = ").append(name(values.get(i))).append("; ");
            }
            return result + to + " = (V) made; }";
        }

        /** By the kind of the field alone, since an object of a derived type is also used as one of its base type. */
        private String field(int type, int field, String object) {
            char kind = program.types.get(type).fields.charAt(field);
            return "*(" + ctype(kind) + " *) ((char *) " + object + " + offsetof(T" + type + ", f" + field + "))";
        }

        private String global(int number) { return (program.globals.charAt(number) == 'R' ? "globals." : "") + "g" + number; }
    }

    private static String integer(int value) { return Integer.toString(value); }
    private static String integer(long value) { return value == Long.MIN_VALUE ? "INT64_MIN" : value + "LL"; }
    private static String number(double value) { return Double.toString(value); }

    /** The functions lunet.c has, for a check that none is missing. */
    public static List<String> missing() {
        String runtime = runtime();
        List<String> result = new ArrayList<>();
        for (VmRuntime.Helper helper : VmRuntime.HELPERS) {
            if (!runtime.contains(" rt_" + helper.name() + "(") && !runtime.contains("(rt_" + helper.name() + ",")) result.add(helper.name());
        }
        return result;
    }
}
