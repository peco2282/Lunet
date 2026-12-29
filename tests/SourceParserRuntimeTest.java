import java.util.ArrayList;
import java.util.List;
import lunet.runtime.Interpreter;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.Value;

public final class SourceParserRuntimeTest {
    private static int checks;

    public static void main(String[] args) {
        value("2 + 3 * 4", "14");
        value("10 - 2 - 3", "5");
        value("(2 + 3) * 4", "20");
        value("-7 % 3 + - -1", "0");
        value("20 / 3", "6");
        value("\"a\\\"b\" concat \"c\"", "a\"b" + "c");
        value("1 + 1 == 2 && !(3 < 2) || false", "true");
        value("\"x\" != \"y\"", "true");
        value("(1\n + 2)", "3");
        // a new line ends an expression, so the minus below starts nothing that joins the line above
        fails("val a = 1\n-a", "Line 2");

        value("fn f(a: Int): Int = a * 2\nval r = f(f(3))", "r", "12");
        value("val r = later()\nfn later(): String = \"ok\"", "r", "ok");
        value("fn even(n: Int): Bool { if n == 0 { return true }\n return odd(n - 1) }\n"
                + "fn odd(n: Int): Bool { if n == 0 { return false }\n return even(n - 1) }\nval r = even(10)", "r", "true");
        value("var i = 0\nvar s = 0\nwhile true { i += 1; if i == 3 { continue }; if i > 5 { break }; s += i }\nval r = s", "r", "12");
        value("val n = 2\nvar r = \"\"\nif n == 1 { r = \"one\" } else if n == 2 { r = \"two\" } else { r = \"many\" }", "r", "two");
        value("val x: Int = 1\nvar r = 0\nif true { val x = 2\n r = x }\nr = r * 10 + x", "r", "21");
        value("// comment\r\nval r = 1 // trailing\r\n", "r", "1");
        if (!run("print(1)\nprint(\"two\")").equals(List.of("1", "two"))) throw new AssertionError("print order");
        checks++;

        fails("val a = b", "Unknown variable: b");
        fails("val a = a", "Unknown variable: a");
        fails("if true { val a = 1 }\nprint(a)", "Unknown variable: a");
        fails("val a = 1\nval a = 2", "Duplicate variable name: a");
        fails("val a = 1\na = 2", "declare it with var");
        fails("fn f(n: Int): Int { n = 1\n return n }", "declare it with var");
        fails("fn f(): Int = 1\nfn f(): Int = 2", "Duplicate function name: f");
        fails("val a = g()", "Unknown function: g");
        fails("if true { fn f(): Int = 1 }", "top level");
        language();
        positions();
        files();
        console();
        several();
        deep();
        reading();
        statements();
        fileAccess();
        fails("return 1", "only allowed inside a function");
        fails("break", "only allowed inside a loop");
        fails("while true { fn f(): Int = 1 }", "top level");
        fails("val a = 1 val b = 2", "new line");
        fails("val a = \"open", "Unterminated string");
        fails("val a = 99999999999", "out of range");
        fails("val a = 1 @", "Unexpected character");
        fails("val a = (1", "Expected ')'");
        fails("if true { print(1)", "Missing '}'");
        fails("1 + 2", "Expected a statement");
        fails("val a: Text = 1", "Expected a type");
        fails("val val = 1", "Expected a name");
        fails("val a = " + "(".repeat(5000) + "1", "nested too deeply");
        fails("val a = " + "-".repeat(5000) + "1", "nested too deeply");
        fails("if true {".repeat(5000), "nested too deeply");

        // type errors are reported before anything runs, with their position
        fails("print(1)\nval a = 1 + true", "Line 2, column 13: Right side of + must be Int, not Bool");
        fails("val a = 1 + \"x\"", "Left side of + must be String, not Int");
        fails("val a: Int = \"x\"", "Value of 'a' must be Int, not String");
        fails("var a = 1\na = \"x\"", "Value of 'a' must be Int");
        fails("var a = \"x\"\na += 1", "Left side of += must be Int");
        fails("var a = 1\na += true", "Right side of +=");
        fails("if 1 { print(1) }", "Condition of if must be Bool");
        fails("while 1 { }", "Condition of while");
        fails("val a = -true", "Operand of -");
        fails("val a = !1", "Operand of !");
        fails("val a = 1 concat \"x\"", "Left side of +");
        fails("val a = true && 1", "Right side of &&");
        fails("val a = \"a\" < \"b\"", "Left side of <");
        fails("val a = 1 == true", "Cannot compare Int with Bool");
        fails("fn f(a: Int): Int = a\nval r = f()", "Wrong argument count");
        fails("val r = f(\"x\")\nfn f(a: Int): Int = a", "Argument 1 of 'f' must be Int");
        fails("fn f(): Int = 1\nval r: String = f()", "must be String, not Int");
        fails("fn f(): Int = \"x\"", "Body of 'f'");
        fails("fn f(): Int { return \"x\" }", "Return value must be Int");
        // an error inside code that would never run is still found
        fails("if false { val a: Int = true }", "must be Int");
        fails("fn f(): Int { }", "without return");
        fails("fn f(n: Int): Int { if n > 0 { return 1 } }", "without return");
        fails("fn f(): Int { while true { break }\n }", "without return");
        fails("val a = " + "1 + ".repeat(5000) + "1", "nested too deeply");
        value("fn f(n: Int): Int { if n > 0 { return 1 } else { return 2 } }\nval r = f(0)", "r", "2");
        value("fn f(): Int { while true { while true { break }\n return 3 } }\nval r = f()", "r", "3");

        // what remains for the run itself
        fails("val a = 1 / 0", "Division by zero");
        fails("val a = 2147483647 + 1", "Int overflow");
        fails("while true { }", "");
        System.out.println("PASS SourceParser " + checks);
    }

    /** One case for each part of the grammar beyond the basics, and the mistakes it should report. */
    private static void language() {
        value("var i = 0\ndo { i += 1 } while i < 3\nval r = i", "r", "3");
        value("var s = 0\nfor x in [1, 2, 3] { s += x }\nfor i in 0 ..< 3 { s += i }\nval r = s", "r", "9");
        value("var r = \"\"\nwhen { 1 > 2 -> { r = \"a\" } 2 > 1 -> { r = \"b\" } else -> { r = \"c\" } }", "r", "b");
        value("\"n=\" + \"x\"", "n=x");
        value("val n = 2\nval r = $\"n is ${n + 1}\"", "r", "n is 3");
        value("[1, 2, 3].map((x) => x * 2).filter((x) => x > 2).fold(0, (a, b) => a + b)", "10");
        value("\" a,b \".trim().split(\",\").join(\"-\")", "a-b");
        value("if 1 in [1] then 2 else 3", "2");
        value("val a: Int? = null\nval r = a ?: 7", "r", "7");
        value("val a: Int? = 4\nvar r = 0\nif a != null { r = a + 1 }", "r", "5");
        value("record P(x: Int, y: Int)\nval p = P(1, 2)\nval q = p with { y = 5 }\nval r = q.x + q.y", "r", "6");
        value("record Box<T>(v: T) { fn get(): T = this.v }\nval r = Box(3).get() + 1", "r", "4");
        value("interface Speaker { fn speak(): String }\n"
                + "abstract class Animal(val name: String) implements Speaker { override fn speak(): String = this.name }\n"
                + "class Dog(var count: Int) extends Animal {}\nval d = Dog(\"pochi\", 0)\nd.count = 2\n"
                + "val s: Speaker = d\nval r = s.speak() + d.count.toString()", "r", "pochi2");
        value("enum Shape { Circle(r: Int), Square(side: Int), Empty }\n"
                + "fn area(s: Shape): Int = match s { Circle(r) => r * r * 3, Square(x) => x * x, Empty => 0 }\n"
                + "val r = area(Shape.Circle(2)) + area(Shape.Square(3)) + area(Shape.Empty)", "r", "21");
        value("fn half(n: Int): Result<Int, String> { if n % 2 == 0 { return Success(n / 2) }\n return Failure(\"odd\") }\n"
                + "fn quarter(n: Int): Result<Int, String> { val h = half(n)?\n return half(h) }\n"
                + "val r = match quarter(6) { Success(v) => v.toString(), Failure(e) => e }", "r", "odd");
        value("fn id<T>(x: T): T = x\nfn add(a: Int, b: Int = 10): Int = a + b\nval r = id(add(1)) + add(b = 2, a = id<Int>(3))", "r", "16");
        value("fn twice(f: (Int) -> Int, x: Int): Int = f(f(x))\nfn inc(n: Int): Int = n + 1\nval r = twice(::inc, 5)", "r", "7");
        value("class C(val base: Int) { fn plus(n: Int): Int = this.base + n }\nval f = ::C(1).plus\n"
                + "val g = ::C.plus\nval r = f(2) + g(C(10), 3)", "r", "16");
        value("fun interface M { fn apply(n: Int): Int }\nval m = M { (x) => x * 3 }\nval r = m.apply(4)", "r", "12");
        value("val t = async 6 * 7\nval r = await t as Int", "r", "42");
        value("val r = collect as Array<Int> { for i in 0 ..< 3 { yield i } }", "r", "[0, 1, 2]");
        value("var r = 0\nif true { defer { r = r * 2 }\n r = 5 }", "r", "10");
        value("fn sq(n: Int): Int = n * n\nval r = 3 |> sq", "r", "9");
        value("val x: Any = 3\nval r = x is Int ? (x as Int) + 1 : 0", "r", "4");

        fails("val a: Int? = null\nval b = a + 1", "must be Int, not Int?");
        fails("record P(x: Int)\nval p: P? = null\nval a = p.x", "may be null");
        fails("record P(x: Int)\nval a = P(1).z", "has no member 'z'");
        fails("record P(x: Int)\nval a = P(\"x\")", "Field 'x' must be Int");
        fails("class C(val x: Int) {}\nval c = C(1)\nc.x = 2", "immutable field");
        fails("enum E { A, B }\nval r = match E.A { A => 1 }", "not exhaustive: missing B");
        fails("interface I { fn f(): Int }\nclass C implements I {}", "Unimplemented");
        fails("val a = [1].map((x) => x + 1).filter((x) => x)", "");
        fails("fn f(x: Int): Int = x\nval a = f(y = 1)", "no parameter y");
        fails("val a = \"x\".size()", "has no member");
        fails("fn id<T: Int>(x: T): T = x\nval a = id(\"x\")", "bound");
        fails("val a = null", "null as T?");
        fails("assert(1 == 2)", "");
    }

    /** A host may allow recursion far deeper than the default, also inside a task. */
    private static void deep() {
        String down = "fn down(n: Int): Int = n == 0 ? 0 : down(n - 1) + 1\n";
        var printed = new java.util.ArrayList<String>();
        new Interpreter(1_000_000, Interpreter.MAX_DEPTH, printed::add).executeFile(SourceParser.parse(
                down + "print(down(2000))\nval t = async down(2000)\nprint(await t as Int)"));
        if (!printed.equals(List.of("2000", "2000"))) throw new AssertionError(printed.toString());
        checks++;
        fails(down + "print(down(2000))", "Evaluation depth limit");
        try {
            new Interpreter(1_000_000, Interpreter.MAX_DEPTH).executeFile(SourceParser.parse(down + "print(down(100000))"));
            throw new AssertionError("unbounded recursion was accepted");
        } catch (lunet.runtime.RuntimeError error) {
            if (!error.getMessage().contains("Evaluation depth limit")) throw new AssertionError(error.getMessage());
            checks++;
        }
    }

    /** Mistakes in separate top-level statements are all found while reading; what follows from one is not. */
    private static void reading() {
        reports("val a = )\nfn f(): Int {\n  val b = \n}\nprint(missing)", "Line 1", "Line 4", "Line 5");
        reports("val a = missing\nprint(a)\nval b = 1 +\n", "Line 1", "Line 4");
        reports("class C {\n fn x( }\nval ok = 1\nprint(nothing)", "Line 2", "Line 4");
    }

    /** A call may be a statement; a computed value alone may not. Arrays grow by making new ones. */
    private static void statements() {
        var printed = run("fn say(s: String): Int { print(s)\n return 0 }\nsay(\"hi\")\n"
                + "val xs = [1].append(2).concat([3]).updated(0, 9)\nprint(xs)");
        if (!printed.equals(List.of("hi", "[9, 2, 3]"))) throw new AssertionError(printed.toString());
        checks++;
        reports("val xs = [1]\nxs.append(2)", "Line 2");
        reports("val xs = [1].append(true)", "Line 1");
        fails("print([1].updated(3, 0))", "out of bounds");
    }

    /** Files are reachable only when the host allows it. */
    private static void fileAccess() {
        try {
            var directory = java.nio.file.Files.createTempDirectory("lunet-files-");
            var target = directory.resolve("a.txt");
            String path = "\"" + target.toString().replace("\\", "/") + "\"";
            String source = "native fn write(p: String, t: String): Bool = \"io.writeFile\"\n"
                    + "native fn add(p: String, t: String): Bool = \"io.appendFile\"\n"
                    + "native fn read(p: String): String = \"io.readFile\"\n"
                    + "write(" + path + ", \"a\")\nadd(" + path + ", \"b\")\nprint(read(" + path + "))";
            var printed = new java.util.ArrayList<String>();
            new Interpreter(printed::add).withNatives(lunet.runtime.NativeLibrary.standard().withFiles(true))
                    .executeFile(SourceParser.parse(source));
            java.nio.file.Files.delete(target);
            if (!printed.equals(List.of("ab"))) throw new AssertionError(printed.toString());
            try {
                new Interpreter().withNatives(lunet.runtime.NativeLibrary.standard().withFiles(false))
                        .executeFile(SourceParser.parse(source));
                throw new AssertionError("files were written without permission");
            } catch (lunet.runtime.RuntimeError error) {
                if (!error.getMessage().contains("--allow-files") || java.nio.file.Files.exists(target)) {
                    throw new AssertionError(error.getMessage());
                }
            }
            java.nio.file.Files.delete(directory);
            checks++;
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    /** Errors raised while running point back into the source. */
    private static void positions() {
        at("val a = 1\nval b = a / 0", "line 2, column 11");
        at("fn half(n: Int): Int = n / 0\nval a = half(1)", "line 1, column 26 in half");
        at("val a = [1]\nprint(a[5])", "line 2, column 8");
        at("assert(1 == 2)", "line 1, column 1");
    }

    /** Errors found before running name the file they are in, also for imported ones. */
    private static void files() {
        rejected("val a = 1 +", "val b = 2", "lib.ln:1:");
        rejected("fn f(): Int = true", "val b = f()", "lib.ln:1:15: ");
        rejected("class C {}\nfn f(): Int = 1", "val b: Int = \"x\"", "main.ln:2:14: ");
        rejected("class C { override fn f(): Int = 1 }", "val b = 1", "lib.ln:1:");
        rejected("val a = #", "val b = 1", "lib.ln:1:");
    }

    private static void rejected(String library, String main, String start) {
        try {
            var directory = java.nio.file.Files.createTempDirectory("lunet-errors-");
            var lib = java.nio.file.Files.writeString(directory.resolve("lib.ln"), library);
            var entry = java.nio.file.Files.writeString(directory.resolve("main.ln"), "import \"lib.ln\"\n" + main);
            try {
                SourceParser.load(entry);
                throw new AssertionError(library + " was accepted");
            } catch (lunet.runtime.RuntimeError error) {
                if (!error.getMessage().startsWith(start)) throw new AssertionError(library + " -> " + error.getMessage());
                checks++;
            } finally {
                java.nio.file.Files.delete(lib);
                java.nio.file.Files.delete(entry);
                java.nio.file.Files.delete(directory);
            }
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    /** Type mistakes in separate statements are all reported, one line each. */
    private static void several() {
        reports("val a: Int = true\nfn f(): Int { val b: String = 1\n return \"x\" }\nval c = 1",
                "Line 1, column 14", "Line 2, column 31", "Line 3, column 9");
        reports("val a: Int = \"x\"\nval b = 1 + true", "Line 1", "Line 2");
        // the second statement fails only because of the first
        reports("val a = [1].map((x) => x + true)\nprint(a.sum())", "Line 1");
        reports("interface I { fn f(): Int }\nclass A implements I {}\nclass B { override fn g(): Int = 1 }\n"
                + "val c: Int = true", "Line 3", "Line 2");
        reports("interface I { fn f(): Int }\nclass A implements I {}\nclass B implements I {}", "Line 2", "Line 3");
    }

    private static void reports(String source, String... starts) {
        try {
            SourceParser.parse(source);
        } catch (lunet.runtime.RuntimeError error) {
            String[] lines = error.getMessage().split("\n");
            boolean same = lines.length == starts.length;
            for (int i = 0; same && i < lines.length; i++) same = lines[i].startsWith(starts[i]);
            if (!same) throw new AssertionError(source + " -> " + error.getMessage());
            checks++;
            return;
        }
        throw new AssertionError(source + " was accepted");
    }

    /** Input and arguments exist only when the host provides them. */
    private static void console() {
        String source = "native fn hasLine(): Bool = \"io.hasLine\"\nnative fn readLine(): String = \"io.readLine\"\n"
                + "native fn args(): Array<String> = \"io.args\"\nwhile hasLine() { print(\"[\" + readLine() + \"]\") }\n"
                + "for a in args() { print(a) }";
        var printed = new java.util.ArrayList<String>();
        var input = new java.io.BufferedReader(new java.io.StringReader("one\r\n\ntwo"));
        new Interpreter(printed::add)
                .withNatives(lunet.runtime.NativeLibrary.standard().withConsole(input, List.of("x", "y")))
                .executeFile(SourceParser.parse(source));
        if (!printed.equals(List.of("[one]", "[]", "[two]", "x", "y"))) throw new AssertionError(printed.toString());
        checks++;
        fails("native fn readLine(): String = \"io.readLine\"", "Unknown native function");
    }

    private static void at(String source, String location) {
        try {
            run(source);
        } catch (lunet.runtime.RuntimeError error) {
            if (!location.equals(error.location())) throw new AssertionError(source + " stopped at " + error.location());
            checks++;
            return;
        }
        throw new AssertionError(source + " did not fail");
    }

    private static List<String> run(String source) {
        List<String> printed = new ArrayList<>();
        new Interpreter(100_000, 128, printed::add).executeFile(SourceParser.parse(source));
        return printed;
    }

    private static void value(String expression, String expected) {
        value("val r = " + expression, "r", expected);
    }

    private static void value(String source, String name, String expected) {
        String actual = Value.display(new Interpreter().executeFile(SourceParser.parse(source)).get(name));
        if (!actual.equals(expected)) throw new AssertionError(source + " -> " + actual + ", expected " + expected);
        checks++;
    }

    private static void fails(String source, String message) {
        try {
            run(source);
        } catch (RuntimeError error) {
            if (!error.getMessage().contains(message)) {
                throw new AssertionError(source + " failed with: " + error.getMessage());
            }
            checks++;
            return;
        }
        throw new AssertionError("Accepted: " + source);
    }
}
