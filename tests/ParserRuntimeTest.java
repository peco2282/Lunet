import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lunet.runtime.CTranslator;
import lunet.runtime.Interpreter;
import lunet.runtime.NativeLibrary;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;
import lunet.runtime.VmProgram;
import lunet.runtime.VmRuntime;

/**
 * Lunet で書いた構文解析（compiler/parser.ln）の構文木と誤りを、Java版（SourceParser）と比べます。型検査の前までです。
 * 命令列での実行に加え、C コンパイラがあれば実行ファイルでも比べます。引数に数を渡すと、壊したソースの数を変えられます。
 */
public final class ParserRuntimeTest {
    /** Each is a file of its own; helper files are written next to them. */
    private static final List<String> CASES = List.of("", "val a = 1", "\uFEFFval a = 1",
            // strings that look like symbols or words
            "fn f(s: String): String = s\nprint(f(\")\"))\nprint(true ? \"+\" : \"-\")\nval a = [\"]\", \"(\"]\nprint(if true then \"else\" else \"then\")",
            "val a = 1 \"}\"", "val a = (1 \")\"", "val a = [1, 2 \"]\"", "print($\")\")", "val f = (a: String) => \"=>\"", "val x = \"a\" \"is\" \"b\"",
            // statements
            "val a: Int = 1; var b = a\nb = 2\nb += 1\nb -= 1; b *= 2; b /= 2; b %= 2", "var a: Int? = null\na ??= 1", "val a = 1\na = 2", "val a = b\nprint(a)\na.x = 1\nval c = 1\nprint(b)",
            "val = 1", "val a 1", "val a = 1 val b = 2", "val a = 1\nval a = 2", "val a = a", "1", "a", "val a = 1\na", "val a = [1]\na[0] = 2", "\"a\"", ")", "}", "} fn f(): Int = 1\nprint(f())",
            "fn f() {\n  return\n}\nf()", "fn f(): Int { return 1; }\nfn g() { if true { return } }", "return 1", "break", "continue", "while true { break; continue }", "while true { val f = () => { break } }",
            "if true { print(1) } else if false { print(2) } else { print(3) }", "if true print(1)", "if true {", "{ val a = 1\n{ val a = 2 } }", "{ fn f() {} }", "{ import \"a.ln\" }",
            "do { print(1) } while true", "do { } until", "for i in 0 ..< 3 { print(i) }", "for i: Int in [1] { val i = 2 }", "for i of [1] {}", "for 1 in [1] {}",
            "when { true -> { print(1) }; false -> { }\n else -> { } }", "when { true -> { } else { } }", "when { true -> { } }", "when { else -> { } true -> { } }",
            "assert(1 == 1)\nassert(1", "val r: IntRange = 1 .. 2\nval t: Task = async 1\nval n = null\nn.x ??= 1\nn.x += 1\nn.x = 2\nfn f(a: Nothing, b: Any, c: Double) { }", "print 1", "defer { print(1) }", "cancel 1", "yield 1", "val t = async 1\nval r = await t as Int\ncancel t", "val r = await 1",
            "import \"none.ln\"", "import a", "import 1", "val a = 1\nimport \"none.ln\"", "import \"good.ln\"\nprint(good(1))\nval g = Good(1)\nprint(twice)", "import \"good.ln\"; import \"./good.ln\"\nimport \"../cases/good.ln\"",
            "import \"good.ln\"\nfn good(): Int = 1", "import \"good.ln\"\nrecord Good()", "import \"good.ln\"\nimport \"other.ln\"", "import \"bad.ln\"\nprint(z)", "import \"broken.ln\"", "import \"cycle.ln\"\nfn back(): Int = 1",
            "import \"good.ln\" import \"cycle.ln\"", "fn back(): Int = 1\nimport \"good.ln\"", "import \"twice.ln\"", "import \"good.ln \"", "import \"good.ln:a\"", "import \"go*d.ln\"", "import \"good.ln/\"\nprint(good(1))", "import \"NUL\"",
            // match
            "enum E { A, B(x: Int); C(y: Int, z: Int) }\nval e = E.B(1)\nmatch e { A => print(1), B(x) => { print(x) }\n C(y: Int, z) => print(y + z) }\nprint(match e { A => 1, else => 2; })",
            "enum E { A }\nmatch E.A { else => print(1)\n else => print(2) }", "enum E { A }\nmatch E.A { 1 => print(1) }", "enum E { A }\nval x = match E.A { 1 => 2 }", "enum E { A }\nmatch E.A { A => print(1) else => print(2) }",
            "enum E { A(x: Int, y: Int) }\nmatch E.A(1, 2) { A(x, x) => print(1) }", "val r = Success(1)\nval x = match r as Result<Int, Int> { Success(v) => v, Failure(e) => e }", "fn f(r: Result<Int, Int>): Int { match r { Success(v) => return v, Failure => return }\n return 1 }",
            // declarations
            "fn f<T, out U: T, in V>(a: T, b: U): T = a", "fn f<T: U, U: Array<T> & Any & (T) -> U>(a: T): T = a", "fn f<T, T>(a: T): T = a", "fn f<T(a: Int): Int = a", "fn f<in, out>(a: in): Int = 1", "fn f<out>(a: out): Int = 1",
            "fn f(a: Int, a: Int): Int = a", "fn f(a: Int = 1, b: Int = a): Int = b\nprint(f(b = 2))\nprint(f(1, b = 2))", "fn f(a): Int = 1", "fn f() = 1", "fn f() 1", "enum E { A, B, A }", "val a = if true { 1 }", "val n: Int? = 1\nval a = if val x = n { x }", "val a = match 1 { 1 => 2 }", "val a = [1]\na[0] = 2", "var a = [1]\na[0] ??= 2", "fn f(): Int", "fn f(): Int => 1", "fn f(", "fn (a: Int): Int = 1", "fn if(): Int = 1", "fn f(): Int = 1\nfn f(): Int = 2",
            "native fn n(a: Int): Int = \"x.y\"\nprint(n(1))", "native fn n(a: Int): Int = x", "native fn n(a: Int) = \"x\"", "native record R()", "record R(a: Int, val b: String)\nrecord R()", "record Int()", "record R(var a: Int)", "record R(a: Int = 1)", "record R", "record R<T>(a: T) { fn get(): T = this.a\n fn b(): Int { return 1 } }\nval r = R<Int>(1) with { a = 2 }\nprint(R(1))",
            "interface I { fn a(): Int\n fn b(): Int = 1; abstract fn c(x: Int) }\nabstract class C<T>(var x: T, y: Int) implements [I, I] { abstract fn d(): T; override fn a(): Int = 1 }\nclass D extends C<Int> implements I { fn e() {} }\nclass E { }\nval e = E()",
            "class C { abstract fn f(): Int = 1 }", "class C { fn f(a: Int = 1): Int = a }", "class C { fn f(): Int\n}", "class C { val a = 1 }", "class C { fn f() {}", "interface I { }\nclass C extends I { }", "class C { }\nclass D implements C { }", "abstract fn f()", "class C(a: Int) { fn f<T>(x: T): T = x\nfn f(): C = this }\nprint(this)",
            "fun interface F { fn run(a: Int): Int }\nval f = F { (a) => a + 1 }\nval g = F { (a: Int): Int { return a } }\nprint(f.run(1))", "fun interface F { fn run(): Int }\nval f = F(1)", "fun record", "val fun = 1\nprint(fun)", "enum E { A(x: Int = 1) }", "enum E { A, }\nval e = E", "enum E { A }\nval e = E.1", "enum E<T> { A(x: T) }\nval e = E<Int>.A(1)", "enum E { 1 }",
            "record R(a: Int)\nfn f<R>(a: R): R = R(a)", "record function(a: Int)\nval f = function(1)",
            // types
            "val a: Array<Array<Int?>?> = []\nval b: Result<Int, String>? = null\nval c: (Int, (String) -> Bool) -> Int? = null\nval d: (Int) = 1\nval e: () -> Unit = null", "val a: (Int, Int) = 1", "val a: Foo = 1", "val a: 1 = 1", "val a: Array = 1", "val a: Array<Int = 1", "val a: Int ? = 1", "val a: Result = 1",
            // expressions
            "val x = 1 + 2 * 3 - -4 % 5 / 6\nval y = !true || false && 1 < 2 | 3 >= 4 & 5 != 6\nval z = \"a\" concat \"b\"\nval w = 1 in 0 .. 3\nval v = null ?: 1\nval u = 1 is Int ? 2 : 3\nval t = x as Any as Int", "val x = 1\n+ 2", "val x = (1\n+ 2)", "val x = 1 +\n2", "val x = true\n? 1 : 2", "val x = [true\n? 1 : 2]", "val x = true ? 1", "val x = -", "val x = 1 + if",
            "val a = [1, 2,]\nval b = a[0]\nval c = a\n[0]\nval d = [1 2]", "val a = [1]\nval b = a.map((x) => x + 1).filter((x) => x > 1)\n  .length\nval c = a?.length\nval d = a.1", "val a = 1\nval b = a.x < 2\nval c = a.x<Int>(1)\nval d = a.x<Int\nval e = a.x<2", "val a = 1\nval b = a.f\n(1)", "val f = null\nval a = f?(1)\nval b = f?\nval c = [f?, f? + 1]\nval d = if true then f? else 1", "val f = null\nprint(f? else)",
            "fn f(a: Int, b: Int): Int = a\nval a = 1 |> f |> f\nval b = (1, 2) |> f\nval c = (1, 2)\nval d = 1 |> g", "fn f<T>(a: T): T = a\nval a = f<Int>(1)\nval b = f\nval c = f<Int>\nval d = g(1)\nval e = f(1)(2)(3)", "val a = 1\nval b = a(b = 1)", "val a = (x: Int, y) => x\nval b = (x): Int { return x }\nval c = () => { }\nval d = (x) 1\nval e = (x): Int 1", "val a = (x: Int, x: Int) => x", "val a = true ? (1) : 2\nval b = true ? (a) : (x: Int) => x\nval c = (((1)))\nval d = (1", "val a = function<(Int) -> Int> { (x) => x }\nval b = function<Int>", "val a = function<(Int) -> Int> { x }", "val a = function<(Int) -> Int> { (x) }",
            "record R(a: Int) { fn f(): Int = 1\n fn g<T>(): Int = 1 }\nfn h(): Int = 1\nval r = R(1)\nval a = ::r.f\nval b = ::R.f\nval c = ::R(1).f\nval d = ::h\nval e = ::r?.f\nval g = ::r.g<Int>\nval i = ::R.g<Int>\nval j = ::r.f()\nval k = ::r\nval l = ::R<Int\nval m = ::", "val h = 1\nfn h(): Int = 1\nval a = ::h",
            "val a = collect as Array<Int> { yield 1 }\nval b = taskScope as Int { yield 1 }\nval c = collect { }", "val a = Success(1)\nval b = Failure\nval c = Success()", "val a = null as Int?\nval b = null as\nval c = if true 1", "val a = if true then 1", "val a = 1 with { x = 1, y = 2 }\nval b = 1 with { x 1 }",
            "val a = 2147483647\nval b = 2147483648\nval c = 00002147483647\nval d = 99999999999\nval e = 0\nval f = 4147483647\nval g = 9223372036854775807", "val b = 9223372036854775808", "val c = 99999999999999999999", "val a = '\u6F22'",
            "val a = 0x7FFFFFFFFFFFFFFF\nval b = 0x00007FFF_FFFF_FFFF_FFFF\nval c = 0b111111111111111111111111111111111111111111111111111111111111111\nval d = 0xFFFFFFFF", "val a = 0x8000000000000000", "val b = 0x10000000000000000", "val c = 0b1000000000000000000000000000000000000000000000000000000000000000",
            "val a = 9223372036854775807L", "val b = 0L", "val c = 1_000L + 2L", "val d = 0x1FL", "val e = 1.5L",
            "val a = 1.5e308\nval b = 1.8e308\nval c = 1.0e999999999999\nval d = 0.0e999999999999\nval e = 1.0e-999999999999\nval f = 0.0001e312\nval g = 0.0001e313\nval h = 1000.0e305\nval i = 1000.0e306\nval j = 1.5E+308\nval k = 1.0e0000000000000001",
            "val a = 1.7976931348623157e308\nval b = 1.7976931348623158e308\nval c = 1.7976931348623159e308\nval d = 1.797693134862315807e308\nval e = 1.797693134862315808e308",
            // templates
            "val n = 1\nprint($\"a${n}b${n + 1}\\n${\"x\"}\")\nprint($\"\")\nprint($\"${n}\")\nprint($\"$n { } \\${n}\")", "print($\"${zz}\")\nprint(yy)", "print($\"${1 2}\")", "print($\"${}\")", "print($\"${1a}\")", "print($\"${\"\\q\"}\")", "print($\"\\q\")", "print($\"${ $\"${1}\" }\")", "print($\"${ \"}\" }${'}'}${'\\''}${'\"'}\")", "print($\"${[1, 2].map((x) => { return x }).length}\")", "print($\"${(1}\")", "  print($\"${1 +\\n 2}\")",
            // what a bracket, a loop or a body changes ends with it, so that a new line ends the value again
            "while true { val f = () => { }\n break }", "when { true -> { }\n else -> { }; }", "val a = (collect as Array<Int> { yield 1 }\n + 1)", "record r(a: Int) { fn f(): Int = 1 }\nval r = r(1)\nval b = ::r.f",
            "val a = true ? 1 : 2\n[3]", "val a = [1]\n[3]", "val a = (1)\n[3]", "val a = -1\n[3]", "val a = \"\".x(1)\n[3]", "val a = \"\"[1]\n[3]", "val a = 1 with { x = 1 }\n[3]", "val a = Success(1)\n[3]", "val a = $\"${1}\"\n[3]",
            "enum E { A }\nval a = match E.A { A => 1 }\n[3]", "val a = (x: Int) => x\n[3]", "val a = function<() -> Int> { () => 1 }\n[3]", "fun interface F { fn f(): Int }\nval a = F { () => 1 }\n[3]", "val a = collect as Array<Int> { }\n[3]",
            "print(1)\nval a = 1\n[3]", "fn f(a: Int): Int = a\n[3]", "record R(a: Int)\nval a = R(1)\n[3]", "class C(a: Int) { fn f(b: Int): Int = b\n[3] }", "enum E { A(x: Int) }\nval a = 1\n[3]", "match Success(1) { Success(v) => print(v)\n[3] }", "if true { val a = 1\n[3] }",
            "record R(a: Int)\nval a = R(a = 1)", "enum E { A(x: Int) }\nval a = E.A(x = 1)", "val a = \"\".x(y = 1)", "val f = (x: Int) => x\nval a = f(x = 1)\nval b = f?(x = 1)", "print((() => { val a = 1\n[3] }))",
            "fn f(): Int { val = 1 }\nreturn 1", "while true { val = 1 }\nbreak", "val f = () => { return 1 }\nreturn 2", "while true { val f = () => { return 1 }; break }\nbreak",
            "fn f() { return; }\nfn g() { match Success(1) { Success => return, Failure => return } }", "fn f() { return",
            "enum E { A }\nval e = E.A\nmatch e as E { A => print(1) }", "enum E { A }\nmatch E.A { A => fn f(): Int = 1 }", "val a = 1\na as Int", "val a = 1\na as Int = 2", "val a = 1\na.x", "enum E { A }\nval a = match E.A { A => 1\n+ 2 }",
            "for i in [1] { }\nbreak", "do { break } while true\nbreak", "while true { }\nbreak", "print($\"${1 is Int ? 2 : 3}\")", "record P<A, B>(a: A, b: B)\nfn f<T: P<Int, Int>, U: (Int, Int) -> Int, V>(a: T): T = a",
            "val a = (val)\nval b = 1\n[3]", "zz yy\nprint(yy)", "fn (a: Int): Int = 1\nfn (b: Int): Int = 2", "val a = 1\nval b = a.x <Int>(1)", "val a = 1\nval b = a.x\n<Int>(1)", "val a = 1 with { x = 1\n+ 2 }", "val a = Success(1\n+ 2)",
            "fn f(a: Int = 1\n+ 2): Int = a", "val a = function<(Int) -> Int> { (x) => x\n+ 2 }",
            // recovery
            "val a = (1\nval b = 2\nprint(b)", "fn f(): Int { val a = ( }\nfn g(): Int { return zz }\nprint(yy)", "val a = [1, }\nval b = ]\nprint(c)", "val a = zz\nprint(a)\nval b = a\nprint(b)\nprint(zz)", "print(1))\nelse\nprint(q)",
            "val a = '", "val a = 'ab'", "val a = ''", "print($\"${1)", "print($\"${1", "print($\"${\"a\")",
            "fn f(): Result<Bool, Int> = Success(true)\nfn g(): Result<Bool, Int> { if f()? { return f() }; while f()? { break }; for x in [f()?] { }; return f() }",
            // labels, tail calls, private and names of imports
            "class C { var x = [1] }",
            "a: for i in [1] { b: while true { do { continue a } while true; break a; break b; break } }", "a: while true { break c }", "a: val x = 1", "a: while true { val f = () => { a: do { break a } while true } }", "while true { break\na }",
            "tailrec fn f(n: Int, m: Int): Int = n == 0 ? m : f(m = n, n = n - 1)\nprint(f(1, 2))", "tailrec fn f(n: Int) = f(n)", "tailrec fn Int.f(): Int = this.f()", "tailrec fn f(n: Int): Int = f()", "tailrec fn f(n: Int): Int = f(1, 2)", "tailrec fn f(n: Int): Int = f(n = 1, n = 2)", "tailrec fn f(n: Int): Int = f(m = 1)",
            "tailrec fn f(n: Int): Int = f(f(n))", "tailrec fn f(n: Int): Bool = n > 1 || f(n + 1)", "tailrec fn f(n: Int): Bool = n > 1 && f(n + 1)", "tailrec fn f(n: Int) { if n > 1 { f(n - 1) } else { for i in [1] { f(i) } } }", "tailrec fn f(n: Int) { if n > 1 { f(n - 1) } else { for i in [1] { return f(i) } } }",
            "tailrec fn f(n: Int): Int { match Success(1) { Success(a) => { return f(a) } Failure => { return 1 } } }", "{ tailrec fn f(n: Int): Int = f(n) }", "tailrec val a = 1", "{ private val a = 1 }", "private val a = 1\nprint(a)\nprivate fn f() = a\nprivate record R(private a: Int) { private fn g() = a }\nprivate typealias T = Int\nval b: T = f()", "private class C { private val a = 1; private fn f() = a }", "private",
            "import \"space.ln\" as s\nval a: s.T = s.b + s.f() + s.R(1).a\nval r: s.R = s.R(1)", "import \"space.ln\" as s\ns.g()", "import \"space.ln\" as s\ns.x", "import \"space.ln\" as s\nval a: s.X = 1", "import \"space.ln\" as s\nval a: s.H = 1", "import \"space.ln\" as s\nf()", "import \"space.ln\" as s\nval s = R2(1)",
            "import \"space.ln\"\nprint(b + f())\nval a: T = g()", "import \"space.ln\"\nval a: H = 1", "import \"space.ln\"\nprint(h)", "import \"space.ln\" as 1", "import \"space.ln\" as val", "import \"space.ln\" as a; import \"good.ln\" as a", "import \"space.ln\"; import \"same.ln\"\nprint(b)", "import \"space.ln\"; import \"same.ln\" as s\nprint(b + s.b)", "import \"space.ln\" as s\nval s = 1\nprint(s)",
            "1a", "/* a", "val a = \"", "record A() record B()", "val a = 1 // x\nval b = /* y */ 2");
    private static final Map<String, String> HELPERS = Map.of("good.ln", "val hidden = 2\nfn good(a: Int): Int = a * hidden\nrecord Good(a: Int)",
            "other.ln", "fn good(): Int = 1", "bad.ln", "val a = b\nval c = d\nprint(a)", "broken.ln", "val a = \"", "cycle.ln", "import \"cycle2.ln\"\nfn cycle(): Int = 1",
            "cycle2.ln", "import \"cycle.ln\"\nfn cycle2(): Int = cycle()", "twice.ln", "fn a(): Int = 1\nfn a(): Int = 2",
            "space.ln", "val b = 1\nprivate val h = 2\nfn f(): Int = g() + h\nprivate fn g(): Int = 1\nrecord R(a: Int)\nprivate record H(a: Int)\ntypealias T = Int", "same.ln", "val b = 2");
    private static final Pattern PIECE = Pattern.compile("\\w+|\\s+|.", Pattern.DOTALL);

    public static void main(String[] args) throws Exception {
        samples();
        int broken = args.length > 0 && args[0].matches("\\d+") ? Integer.parseInt(args[0]) : 500;
        Path folder = Files.createTempDirectory("lunet-parser");
        try {
            List<Path> paths = new ArrayList<>();
            Path cases = Files.createDirectory(folder.resolve("cases"));
            for (Map.Entry<String, String> helper : HELPERS.entrySet()) Files.writeString(cases.resolve(helper.getKey()), helper.getValue());
            List<String> sources = new ArrayList<>(CASES);
            sources.addAll(nested());
            int pairs = sources.size();
            sources.add(pairs());
            sources.add("import \"" + cases.toAbsolutePath().toString().replace('\\', '/') + "/good.ln\"\nimport \"good.ln\"\nprint(good(1))");
            for (int i = 0; i < sources.size(); i++) paths.add(Files.writeString(cases.resolve("c" + i + ".ln"), sources.get(i)));
            for (int i = 0; i < CASES.size(); i++) {
                String rest = withoutErrors(cases.resolve("c" + i + ".ln"), CASES.get(i));
                if (rest != null) paths.add(Files.writeString(cases.resolve("v" + i + ".ln"), rest));
            }
            // the real files keep their folders, so that their imports work
            List<Path> real = new ArrayList<>();
            for (String name : List.of("examples", "stdlib", "compiler", "tools", "cli", "tests/samples")) {
                Path copy = Files.createDirectories(folder.resolve(name));
                try (var files = Files.list(Path.of(name))) {
                    for (Path file : files.filter(f -> f.toString().endsWith(".ln")).sorted().toList()) {
                        real.add(Files.copy(file, copy.resolve(file.getFileName())));
                    }
                }
            }
            paths.addAll(real);
            Random random = new Random(broken);
            List<String> words = new ArrayList<>();
            for (Path file : real) words.addAll(pieces(Files.readString(file)));
            for (int i = 0; i < broken; i++) {
                Path file = real.get(random.nextInt(real.size()));
                paths.add(Files.writeString(file.resolveSibling("z" + i + ".ln"), broken(Files.readString(file), words, random)));
            }
            List<String> expected = new ArrayList<>(), names = new ArrayList<>();
            int errors = 0;
            for (Path path : paths) {
                String tree = tree(path);
                if (tree.startsWith("error ")) errors++;
                names.add(path.toString());
                expected.add("== " + path + "\n" + tree);
            }
            if (expected.get(pairs).contains("\nerror ")) throw new AssertionError(expected.get(pairs));
            complete(expected);
            VmProgram program = VmCompiler.compile(SourceParser.load(Path.of("compiler/tree.ln")), natives(List.of()));
            List<String> printed = new ArrayList<>();
            VmRuntime.run(program, natives(names), printed::add, true);
            compare("VM", expected, String.join("\n", printed));
            nativeProgram(program, folder, names, expected);
            System.out.println("Parser: " + paths.size() + " sources agree, " + errors + " of them with an error");
        } finally {
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    /** tests/samples/ have their output, worked out by hand, after `//>`: a parser that both misread would not be found otherwise. */
    private static void samples() throws IOException {
        try (var files = Files.list(Path.of("tests/samples"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".ln")).sorted().toList()) {
                List<String> expected = Files.readString(file).lines().filter(line -> line.contains("//>"))
                        .map(line -> line.substring(line.indexOf("//>") + 3).strip()).toList();
                List<String> tree = new ArrayList<>(), vm = new ArrayList<>();
                new Interpreter(1_000_000, 1_000, tree::add).executeFile(SourceParser.load(file));
                VmRuntime.run(VmCompiler.compile(SourceParser.load(file), natives(List.of())), natives(List.of()), vm::add, true);
                for (List<String> printed : List.of(tree, vm)) {
                    for (int i = 0; i < Math.max(expected.size(), printed.size()); i++) {
                        String wanted = i < expected.size() ? expected.get(i) : "(end)", found = i < printed.size() ? printed.get(i).strip() : "(end)";
                        if (!wanted.equals(found)) throw new AssertionError(file + ": output " + (i + 1) + " is " + found + ", expected " + wanted);
                    }
                }
            }
        }
    }

    /** Just inside and just outside the limit on nesting. */
    private static List<String> nested() {
        List<String> result = new ArrayList<>();
        for (int depth : List.of(24, 25, 32, 33, 34, 48, 49, 50, 51, 97, 98, 99, 100, 101)) {
            result.add("val a = " + "(".repeat(depth) + "1" + ")".repeat(depth));
            result.add("val a = " + "-".repeat(depth) + "1");
            result.add("{".repeat(depth) + "}".repeat(depth));
            result.add("val a: " + "Array<".repeat(depth) + "Int" + ">".repeat(depth) + " = []");
            result.add("val a = 1" + ".x".repeat(depth));
            result.add("if true { }" + " else if true { }".repeat(depth));
            result.add("val a = 1\nval b = a.x" + "<Array".repeat(depth) + "\nval c = " + "[".repeat(60) + "]".repeat(60));
        }
        return result;
    }

    /** Every pair of operators, to compare which one binds tighter. */
    private static String pairs() {
        List<String> operators = List.of("||", "&&", "|", "&", "==", "!=", "<", "<=", ">", ">=", "in", "?:", "..", "..<", "+", "-", "concat",
                "*", "/", "%", "**");
        StringBuilder result = new StringBuilder("fn f(a: Int): Int = a\nval x = [\n");
        for (String first : operators) {
            for (String second : operators) result.append("1 " + first + " 2 " + second + " 3,\n");
            result.append("1 " + first + " 2 is Int ? 4 : 5,\n1 " + first + " 2 |> f |> f,\n");
            // ** belongs to the value before it, so it cannot follow a type
            if (!first.equals("**")) result.append("1 is Int " + first + " 2,\n");
            result.append("- 1 " + first + " ! 2 " + first + " f(1) as Int,\n");
        }
        return result.append("]").toString();
    }

    /** The source without the lines that have errors, since an error hides the tree of the rest; null if there is none. */
    private static String withoutErrors(Path file, String source) throws Exception {
        Pattern place = Pattern.compile("error " + Pattern.quote(file.getFileName().toString()) + ":(\\d+):.*", Pattern.DOTALL);
        List<String> lines = new ArrayList<>(List.of(source.split("\n", -1)));
        int whole = lines.size();
        while (true) {
            Path trial = Files.writeString(file, String.join("\n", lines));
            Matcher error = place.matcher(tree(trial));
            if (!error.matches()) break;
            lines.remove(Integer.parseInt(error.group(1)) - 1);
        }
        Files.writeString(file, source);
        return lines.size() == whole || lines.isEmpty() ? null : String.join("\n", lines);
    }

    static List<String> pieces(String source) {
        List<String> result = new ArrayList<>();
        Matcher piece = PIECE.matcher(source);
        while (piece.find()) result.add(piece.group());
        return result;
    }

    /** A few neighbouring paragraphs of a real file, with some words put in, taken out or replaced. */
    private static String broken(String source, List<String> words, Random random) {
        String[] paragraphs = source.split("\n\n");
        int from = random.nextInt(paragraphs.length), to = Math.min(paragraphs.length, from + 1 + random.nextInt(8));
        String part = String.join("\n\n", List.of(paragraphs).subList(from, to));
        if (from > 0 && random.nextBoolean()) part = paragraphs[0] + "\n\n" + part;
        List<String> pieces = pieces(part);
        for (int k = random.nextInt(5); k > 0 && !pieces.isEmpty(); k--) {
            int at = random.nextInt(pieces.size());
            switch (random.nextInt(3)) {
                case 0 -> pieces.remove(at);
                case 1 -> pieces.add(at, words.get(random.nextInt(words.size())));
                default -> pieces.set(at, words.get(random.nextInt(words.size())));
            }
        }
        return String.join("", pieces);
    }

    /** Without the trees, where a string of the source may read like a message. */
    static String errorsIn(List<String> expected) {
        return String.join("\n", expected.stream().filter(each -> each.substring(each.indexOf('\n') + 1).startsWith("error ")).toList());
    }

    /** Every message that the parser in Java can give must have been compared. */
    private static void complete(List<String> expected) throws IOException {
        String errors = errorsIn(expected), trees = String.join("\n", expected);
        String source = Files.readString(Path.of("java/src/lunet/runtime/SourceParser.java"));
        Matcher message = Pattern.compile("(?:error\\(|RuntimeError\\()(?!\"Line )[^\"\\n]*\"((?:[^\"\\\\]|\\\\.)+)\"").matcher(source);
        List<String> missing = new ArrayList<>();
        // these need a file that is too large, is not text, or has 64 imports
        List<String> skipped = List.of("Source file is too large", "Source file is not UTF-8: ", "Too many imported Files", "\\n",
                // a single source text only, which has no file
                "import is only available when running a file",
                // the lexer finds the same end, and says it first
                "Unterminated ${ in a string");
        while (message.find()) {
            String text = message.group(1);
            if (!skipped.contains(text) && !errors.contains(text)) missing.add(text);
        }
        if (!missing.isEmpty()) throw new AssertionError("No source gives these errors: " + missing);
        // and every kind of node must be in a tree, which a file with an error does not have
        String kinds = Files.readString(Path.of("compiler/node.ln"));
        // those after the comment come from the type checker
        kinds = kinds.substring(kinds.indexOf("enum Kind {") + 11, kinds.indexOf("//", kinds.indexOf("enum Kind {")));
        for (String kind : kinds.trim().split("[\\s,]+")) {
            if (!List.of("Holder", "ValueStatement").contains(kind) && !trees.contains(" " + kind + " ")) missing.add(kind);
        }
        if (!missing.isEmpty()) throw new AssertionError("No tree has these nodes: " + missing);
    }

    @SuppressWarnings("unchecked")
    static List<SourceParser> withPrelude(Map<Path, SourceParser> modules) throws Exception {
        Method method = SourceParser.class.getDeclaredMethod("withPrelude", List.class);
        method.setAccessible(true);
        return (List<SourceParser>) method.invoke(null, List.copyOf(modules.values()));
    }

    interface Part { void run(int from, int to) throws Exception; }

    /** A few parts at the same time; half of the processors are left alone. */
    static void inParts(int size, Part part) throws Exception {
        var pool = java.util.concurrent.Executors.newFixedThreadPool(Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() / 2)));
        List<java.util.concurrent.Future<?>> parts = new ArrayList<>();
        try {
            for (int from = 0; from < size; from += 100) {
                int start = from;
                parts.add(pool.submit(() -> {
                    part.run(start, Math.min(size, start + 100));
                    return null;
                }));
            }
            for (var each : parts) {
                try {
                    each.get();
                } catch (java.util.concurrent.ExecutionException failure) {
                    if (failure.getCause() instanceof Error error) throw error;
                    throw failure;
                }
            }
        } finally {
            // the parts that have started still use the folder, which is deleted next
            for (var each : parts) each.cancel(false);
            pool.shutdown();
            pool.awaitTermination(2, java.util.concurrent.TimeUnit.MINUTES);
        }
    }

    static NativeLibrary natives(List<String> arguments) {
        return NativeLibrary.standard().withFiles(true).withPrograms(true).withConsole(new BufferedReader(new StringReader("")), arguments);
    }

    /** What compiler/tree.ln should print for a file, from the parser in Java. */
    static String tree(Path path) throws Exception {
        Method open = SourceParser.class.getDeclaredMethod("open", Path.class, Map.class);
        Method parse = SourceParser.class.getDeclaredMethod("parseFile", List.class);
        Field file = SourceParser.class.getDeclaredField("file");
        open.setAccessible(true);
        parse.setAccessible(true);
        file.setAccessible(true);
        Map<Path, SourceParser> modules = new LinkedHashMap<>();
        try {
            open.invoke(null, path.toAbsolutePath().normalize(), modules);
        } catch (InvocationTargetException failure) {
            if (!(failure.getCause() instanceof RuntimeError error)) throw failure;
            return "error " + error.getMessage();
        }
        List<String> errors = new ArrayList<>();
        List<SourceParser> all = withPrelude(modules);
        for (SourceParser module : all) parse.invoke(module, errors);
        if (!errors.isEmpty()) return "error " + String.join("\n", errors.subList(0, Math.min(errors.size(), 20)));
        List<String> lines = new ArrayList<>();
        for (SourceParser module : all) show((Node) file.get(module), "", "", lines);
        return String.join("\n", lines);
    }

    @SuppressWarnings("unchecked")
    static void show(Node node, String role, String indent, List<String> lines) throws Exception {
        StringBuilder line = new StringBuilder(indent + role + node.kind() + " " + node.line() + ":" + node.column());
        if (node.property("name") != null) line.append(" name=").append(quoted(node.property("name")));
        String value = value(node);
        if (value != null) line.append(" value=").append(quoted(value));
        for (String operator : List.of("operator", "operation")) if (node.property(operator) != null) line.append(" operator=").append(node.property(operator));
        for (String flag : List.of("broadcast", "safe", "call", "override", "hidden")) if (node.property(flag) != null) line.append(" ").append(flag);
        // what only the type checker writes
        for (String name : List.of("rank", "element")) if (node.property(name) != null) line.append(" ").append(name).append("=").append(node.property(name));
        for (String flag : List.of("textOrder", "result")) if (node.property(flag) != null) line.append(" ").append(flag);
        Field type = node.getClass().getDeclaredField("type");
        type.setAccessible(true);
        if (type.get(node) != null) line.append(" : ").append(typeName((Node) type.get(node)));
        Node target = node.target();
        if (target != null) {
            line.append(" -> ").append(target.kind()).append(" ").append(target.property("name") == null ? "" : target.property("name"))
                    .append(" ").append(target.line()).append(":").append(target.column()).append(" ").append(value(target) == null ? "" : value(target));
        }
        lines.add(line.toString());
        Field children = node.getClass().getDeclaredField("children");
        children.setAccessible(true);
        for (var group : ((Map<String, List<Node>>) children.get(node)).entrySet()) {
            String name = group.getKey();
            for (Node child : group.getValue()) show(child, Character.toUpperCase(name.charAt(0)) + name.substring(1) + ": ", indent + "  ", lines);
        }
    }

    private static String typeName(Node type) throws Exception {
        Method name = Class.forName("lunet.runtime.SourceBinder").getDeclaredMethod("name", Node.class);
        name.setAccessible(true);
        return (String) name.invoke(null, type);
    }

    private static String value(Node node) {
        for (String name : List.of("value", "symbol", "source")) if (node.property(name) != null) return node.property(name);
        return null;
    }

    private static String quoted(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    static void compare(String mode, List<String> expected, String printed) throws IOException {
        // the reason is the system's own text
        Pattern reason = Pattern.compile("(Cannot read source file: ).*");
        String[] wanted = reason.matcher(String.join("\n", expected)).replaceAll("$1").split("\n", -1);
        String[] found = reason.matcher(printed).replaceAll("$1").split("\n", -1);
        for (int i = 0; i < Math.max(wanted.length, found.length); i++) {
            String left = i < wanted.length ? wanted[i] : "(end)", right = i < found.length ? found[i] : "(end)";
            if (left.equals(right)) continue;
            int source = Math.min(i, wanted.length - 1);
            while (!wanted[source].startsWith("== ")) source--;
            throw new AssertionError(mode + ": Java gives\n" + left + "\nbut Lunet gives\n" + right + "\nfor\n"
                    + Files.readString(Path.of(wanted[source].substring(3))));
        }
    }

    static void nativeProgram(VmProgram program, Path folder, List<String> paths, List<String> expected) throws Exception {
        String chosen = System.getenv("LUNET_CC");
        List<String> command = new ArrayList<>(List.of((chosen == null ? "clang" : chosen).split("\\s+")));
        Path code = folder.resolve("tree.c"), executable = folder.resolve("tree.exe");
        Files.writeString(code, CTranslator.translate(program, true));
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        command.addAll(List.of("-std=gnu11", "-O1", "-ffp-contract=off", "-fno-math-errno", "-w", code.toString(), "-o", executable.toString()));
        command.addAll(windows ? List.of("-lshell32") : List.of("-lm", "-lpthread"));
        try {
            Process compiler = new ProcessBuilder(command).redirectErrorStream(true).start();
            String said = new String(compiler.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (compiler.waitFor() != 0) throw new AssertionError("C compiler: " + said);
        } catch (IOException none) {
            System.out.println("Native part skipped, there is no C compiler");
            return;
        }
        // a command line has a limited length
        inParts(paths.size(), (from, to) -> {
            List<String> run = new ArrayList<>(List.of(executable.toString()));
            run.addAll(paths.subList(from, to));
            Path output = folder.resolve("tree" + from + ".out");
            int status = new ProcessBuilder(run).redirectErrorStream(true).redirectOutput(output.toFile()).start().waitFor();
            String printed = Files.readString(output).replace("\r\n", "\n");
            if (status != 0) throw new AssertionError("native program failed: " + printed.substring(Math.max(0, printed.length() - 500)));
            compare("native", expected.subList(from, to), printed.substring(0, printed.length() - 1));
        });
    }
}
