import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lunet.runtime.CTranslator;
import lunet.runtime.NativeFunction;
import lunet.runtime.NativeLibrary;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;
import lunet.runtime.VmProgram;
import lunet.runtime.VmRuntime;

/**
 * Lunet で書いた命令列と C への変換（compiler/instructions.ln と c.ln）の結果を、Java版（VmCompiler と CTranslator）と
 * 1文字も違わないか比べます。命令列での実行に加え、C コンパイラがあれば実行ファイルでも比べます。
 * 引数に数を渡すと、書き換えたソースの数を変えられます。
 */
public final class CompilerRuntimeTest {
    /** Files that several of the programs below import. */
    private static final Map<String, String> HELPERS = Map.of(
            "shared.ln", "val base = 2\nval twice = base * 2\nval unused = 7\nfn scaled(a: Int): Int = a * twice\nrecord Pair<T>(a: T, b: T) { fn swap(): Pair<T> = Pair(this.b, this.a) }",
            "changing.ln", "var count = 0\nfn next(): Int { count += 1\nreturn count }",
            "deep.ln", "import \"shared.ln\"\nval more = scaled(3)\nfn deeper(a: Int): Int = scaled(a) + more");
    /** Runtime functions that the compiler in Java does not call either. */
    private static final Set<String> UNUSED = Set.of("absent", "bounded", "divide", "divideDouble", "finite", "nothing", "remainder",
            "remainderDouble");
    private static final List<String> CASES = List.of(
            "import \"shared.ln\"\nprint(scaled(4))\nprint(Pair(1, 2).swap())",
            "import \"deep.ln\"\nimport \"shared.ln\"\nprint(deeper(4))\nprint(scaled(1))",
            "import \"changing.ln\"\nprint(next())",
            // names and texts that C reads in its own way
            "val a = \"\\\"\\\\ ?? \\n\\t\\r 1あ😀\"\nprint(a)", "val s = \"é1漢9😀0\"\nprint(s)\nprint(s.length())",
            "val a = [1.0, 0.1, 1.0e300, 1.0e-300, 123456789.123, 1.0e7, 0.001, 4.9e-324, 1.7976931348623157e308]\nprint(a)",
            "val a = 2147483647\nprint(-a - 1)\nval b = -1.5\nprint(b * 0.0)\nprint(-(b * 0.0) - 0.0)",
            // arguments that a handler still needs, and one inside another
            "fn f(a: Int, b: String, c: Double): Int { var n = a\ndefer { print($\"${b}${n}${c}\")\ndefer { print(a) }\nn += 1 }\nfor i in 0 ..< a { defer { n += i }\nif i == 2 { return n / (a - 3) } }\nreturn n }\nprint(f(2, \"x\", 0.5))\nprint(f(3, \"y\", 1.5))",
            "record P(x: Double, y: Double)\nfn add(a: P, b: P): P = P(a.x + b.x, a.y + b.y)\nvar p = P(0.0, 0.0)\nfor i in 0 ..< 3 { val q = P(1.0, 2.0)\nval r = if i > 1 then q else P(3.0, 4.0)\np = add(p, P(q.x + r.y, r.x)) }\nprint(p)",
            // instructions that the other programs do not need
            "native fn max(a: Int, b: Int): Int = \"math.max\"\nnative fn min(a: Int, b: Int): Int = \"math.min\"\nprint(max(1, 2) + min(3, 4))\nprint([3, 1, 2].min())\nprint((-3).sign())\nval a = [true, false]\nfor b in a { print($\"${b} ${b.toString()}\") }\nprint(a[1])",
            "fn g(): Double { var d = 0.5\nval f: () -> Double = () => { d += 1.5\nreturn d }\nreturn f() + d }\nprint(g())\nvar e = 2.0\nwhile e == 2.0 { e += 1.0 }\nprint(e == 3.0 || e != 1.0)",
            // a value of unknown type for an array of numbers
            "val none = []\nvar a = [1, 2]\nvar m = [[1.0, 2.0], [3.0, 4.0]]\nfor i in 0 ..< 2 { if i > 5 { a = a.updated(i, none[0]) } }\nfor i in 0 ..< 2 { if i > 5 { m = m.updated(i, m[i].updated(0, none[i])) } }\nprint(a)\nprint(m)",
            // type arguments that never end, and those that do
            "record Box<T>(value: T)\nfn f<T: Any>(a: T, n: Int): Any = if n == 0 then a else f(Box(a), n - 1)\nval x: Any = f(1, 3)\nprint(x is Box<Int>)",
            "record Box<T>(value: T)\nfn f<T>(a: T): Box<T> = Box(a)\nval x: Any = f(1)\nval y: Any = f(\"s\")\nprint(x is Box<Int>)\nprint(y is Box<Int>)\nval g = (a: Int) => Box(a)\nval h: Any = g\nprint(h is (Int) -> Box<Int>)");

    public static void main(String[] args) throws Exception {
        int changed = args.length > 0 && args[0].matches("\\d+") ? Integer.parseInt(args[0]) : 500;
        Path folder = Files.createTempDirectory("lunet-compiler");
        try {
            Path cases = Files.createDirectory(folder.resolve("cases"));
            for (Map.Entry<String, String> helper : HELPERS.entrySet()) Files.writeString(cases.resolve(helper.getKey()), helper.getValue());
            List<String> sources = new ArrayList<>(CASES);
            sources.addAll(natives());
            sources.addAll(CheckerRuntimeTest.programs());
            List<Path> paths = new ArrayList<>();
            for (int i = 0; i < sources.size(); i++) paths.add(Files.writeString(cases.resolve("c" + i + ".ln"), sources.get(i)));
            for (String name : List.of("examples", "stdlib", "compiler", "tools", "cli", "tests/samples")) {
                Path copy = Files.createDirectories(folder.resolve(name));
                try (var files = Files.list(Path.of(name))) {
                    for (Path file : files.filter(f -> f.toString().endsWith(".ln")).sorted().toList()) {
                        paths.add(Files.copy(file, copy.resolve(file.getFileName())));
                        sources.add(Files.readString(file));
                    }
                }
            }
            // the programs above with words changed, as long as they are still right
            Random random = new Random(changed);
            for (int made = 0, tries = 0; made < changed && tries < changed * 40; tries++) {
                int base = random.nextInt(sources.size());
                if (sources.get(base).length() > 20_000) continue;
                String source = CheckerRuntimeTest.changed(sources.get(base), random);
                if (!source.contains("import") && !CheckerRuntimeTest.parses(source)) continue;
                Path path = Files.writeString(paths.get(base).resolveSibling("z" + tries + ".ln"), source);
                try {
                    SourceParser.load(path);
                } catch (RuntimeError wrong) {
                    continue;
                }
                paths.add(path);
                made++;
            }
            List<String> names = paths.stream().map(Path::toString).toList();
            String[] texts = new String[paths.size()];
            Set<String> used = java.util.Collections.synchronizedSet(new TreeSet<>());
            String runtime = Files.readString(Path.of("runtime/lunet.c")).replace("\r\n", "\n");
            ParserRuntimeTest.inParts(paths.size(), (from, to) -> {
                for (int i = from; i < to; i++) texts[i] = translated(paths.get(i), runtime, used);
            });
            List<String> expected = new ArrayList<>();
            int refused = 0;
            for (int i = 0; i < texts.length; i++) {
                if (i < CASES.size() && texts[i].startsWith("error ") && !texts[i].contains("Imported declarations")) {
                    throw new AssertionError(CASES.get(i) + "\n" + texts[i]);
                }
                if (texts[i].startsWith("unsupported ")) { refused++; if (Boolean.getBoolean("show")) System.out.println(texts[i] + "\n" + Files.readString(paths.get(i))); }
                expected.add("== " + names.get(i) + "\n" + texts[i]);
            }
            complete(used);
            VmProgram program = VmCompiler.compile(SourceParser.load(Path.of("compiler/emit.ln")), ParserRuntimeTest.natives(List.of()));
            ParserRuntimeTest.inParts(paths.size(), (from, to) -> {
                List<String> printed = new ArrayList<>();
                VmRuntime.run(program, ParserRuntimeTest.natives(names.subList(from, to)), printed::add, true);
                ParserRuntimeTest.compare("VM", expected.subList(from, to), String.join("\n", printed));
            });
            ParserRuntimeTest.nativeProgram(program, folder, names, expected);
            System.out.println("Compiler: the C of " + paths.size() + " sources agrees, " + refused + " of them not covered");
        } finally {
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    /** A declaration of every native function, and some that do not fit. */
    private static List<String> natives() throws Exception {
        var field = NativeLibrary.class.getDeclaredField("functions");
        field.setAccessible(true);
        List<String> result = new ArrayList<>(List.of("native fn f(): Int = \"no.such\"", "native fn f(): Int = \"\""));
        for (Object each : ((Map<?, ?>) field.get(ParserRuntimeTest.natives(List.of()))).values()) {
            NativeFunction function = (NativeFunction) each;
            List<String> params = new ArrayList<>(function.parameterTypes()), other = new ArrayList<>(params);
            result.add(declared(function, params, function.returnType()));
            result.add(declared(function, params, function.returnType() + "?"));
            other.add("Int");
            result.add(declared(function, other, function.returnType()));
            if (params.isEmpty()) continue;
            params.set(params.size() - 1, params.get(params.size() - 1).equals("Int") ? "Double" : "Int");
            result.add(declared(function, params, function.returnType()));
        }
        return result;
    }

    private static String declared(NativeFunction function, List<String> params, String result) {
        StringBuilder text = new StringBuilder("native fn f(");
        for (int i = 0; i < params.size(); i++) text.append(i == 0 ? "" : ", ").append("a").append(i).append(": ").append(params.get(i));
        return text + "): " + result + " = \"" + function.symbol() + "\"\nval g: Any = ::f\nprint(g is Int)";
    }

    /** What compiler/emit.ln should print for a file: the C without the runtime library. */
    private static String translated(Path path, String runtime, Set<String> used) throws IOException {
        try {
            VmProgram program = VmCompiler.compile(SourceParser.load(path), ParserRuntimeTest.natives(List.of()));
            Matcher word = Pattern.compile("(?m)^ *\\d+ +([A-Z][A-Z0-9]+)(?: +(\\w+))?").matcher(program.describe());
            while (word.find()) {
                used.add(word.group(1));
                if (word.group(1).equals("RT")) used.add("RT " + word.group(2));
            }
            return CTranslator.translate(program, false).replace(runtime, "").stripTrailing();
        } catch (VmCompiler.Unsupported reason) {
            return "unsupported " + reason.getMessage();
        } catch (RuntimeError error) {
            return "error " + error.getMessage();
        } catch (IllegalStateException crash) {
            throw new AssertionError("Java stops at\n" + Files.readString(path), crash);
        }
    }

    /** Every instruction and every runtime function must have been compared. */
    private static void complete(Set<String> used) throws IOException {
        String source = Files.readString(Path.of("compiler/program.ln"));
        List<String> missing = new ArrayList<>();
        String operations = source.substring(source.indexOf("enum Op {") + 9);
        // MARK is only written by lunet --profile and --debug, which the Java version does not have
        for (String name : operations.substring(0, operations.indexOf('}')).trim().split("[\\s,]+")) if (!used.contains(name) && !name.equals("MARK")) missing.add(name);
        Matcher helper = Pattern.compile("[\" ]([a-zA-Z]+) (?:-|[IDRB]+) [IDRBV](?=[,\"])").matcher(source);
        while (helper.find()) if (used.contains("RT " + helper.group(1)) == UNUSED.contains(helper.group(1))) missing.add("RT " + helper.group(1));
        if (!missing.isEmpty()) throw new AssertionError("Not compared: " + String.join(", ", missing));
    }
}
