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

        // a var that is assigned again may be null after that, or where another round, a call or a deferred block comes between
        for (String use : List.of("a = null\nprint(a + 1)", "if x == 1 { a = null }\nprint(a + 1)", "for i in 0 ..< 2 { print(a + 1)\na = null }",
                "while a > 0 { a = null }", "defer { print(a + 1) }\na = null", "for i in 0 ..< 2 { a = null }\nprint(a + 1)",
                "val f = () => a + 1\na = null", "defer { a = null }\nval f = () => a + 1", "do { print(a + 1)\na = null } while true",
                "if x == 1 { a = null } else { }\nif a > 1 { }")) {
            fails("fn f(x: Int?) {\nvar a = x\nif a != null {\n" + use + "\n}\n}", "Int?");
            fails("fn f(x: Int?) {\nvar a = x\nif a == null { return }\n" + use + "\n}", "Int?");
        }
        fails("fn f(x: Int?) {\nvar a = x\nval clear = () => { a = null\nreturn 1 }\nif a != null { print(a + 1) }\n}", "Int?");
        fails("var a: Int? = 1\nfn clear() { a = null }\nif a != null { clear()\nprint(a + 1) }", "Int?");
        fails("fn f(x: Int?) {\nvar a = x\nif a == null { return } else { a = null }\nprint(a + 1)\n}", "Int?");
        for (String wrong : List.of("''", "'ab'", "'a", "'", "'\n'", "'\\'", "'\\q'")) fails("val a = " + wrong, "Line 1, column 9");
        fails("enum E { A, B }\nmatch E.A { A => print(1) }", "missing B");
        fails("enum E { A, B }\nmatch E.A { A => print(1), A => print(2), B => print(3) }", "Duplicate case: A");
        fails("enum E { A(n: Int) }\nmatch E.A(1) { A(n, m) => print(1) }", "Line 2");
        fails("enum E { A(n: Int) }\nmatch E.A(1) { A(n) => print(n + true) }", "Line 2, column 34");
        fails("enum E { A }\nmatch E.A { A => 1 }", "Expected a statement");
        fails("match 1 { A => print(1) }", "match needs an enum or a Result");
        fails("val r: Result<Int, String> = Success(1)\nmatch r { Success(v) => print(v) }", "needs Success and Failure");
        fails("enum E { A }\nfn f(e: E): Int { match e { A => print(1) } }", "f");
        fails("val a = 1\nprint($\"\\\n\")", "Line 2, column 7: Unterminated string");
        fails("print(😀)", "Unexpected character: 😀");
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
        indirect();
        importedConstants();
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
        fails("val a = 9223372036854775808", "out of range");
        value("99999999999", "99999999999");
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
        fails("var a = \"x\"\na += 1", "Right side of += must be String, not Int");
        fails("var a = \"x\"\na -= \"y\"", "Left side of -= must be Int");
        fails("var a = 1\na += true", "Right side of +=");
        fails("if 1 { print(1) }", "Condition of if must be Bool");
        fails("while 1 { }", "Condition of while");
        fails("val a = -true", "Operand of -");
        fails("val a = !1", "Operand of !");
        fails("val a = 1 concat \"x\"", "Left side of +");
        fails("val a = true && 1", "Right side of &&");
        fails("val a = \"a\" < 1", "Right side of < must be String");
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

        textLikeSymbols();
        mistakes();
        numbersAndUnit();
        arrays();
        shapes();
        slicesAndMath();
        statistics();
        members();

        // what remains for the run itself
        fails("val a = 1 / 0", "Division by zero");
        fails("val a = 9223372036854775807 + 1", "Int overflow");
        value("2147483647 + 1", "2147483648");
        fails("while true { }", "");
        System.out.println("PASS SourceParser " + checks);
    }

    private static void arrays() {
        value("[1.0, 2.0] + [0.5, 0.5]", "[1.5, 2.5]");
        value("val a = [1]\nval b = [2]\nval r = a.concat(b)", "r", "[1, 2]");
        value("val a = [[1]]\nval r = a.dot(a)", "r", "[[1]]");
        value("[1.0, 2.0] * 2.0", "[2.0, 4.0]");
        value("10 - [1, 2]", "[9, 8]");
        value("-[1, -2]", "[-1, 2]");
        value("[7, 8] % [4, 3]", "[3, 2]");
        value("[[1, 2], [3, 4]] + [[10, 20], [30, 40]]", "[[11, 22], [33, 44]]");
        value("2.0 * [[1.0], [2.0]]", "[[2.0], [4.0]]");
        value("[[1, 2], [3, 4]].dot([[5, 6], [7, 8]])", "[[19, 22], [43, 50]]");
        value("[1.0, 2.0].dot([3.0, 4.0])", "11.0");
        value("[[1], [2]].toDouble()", "[[1.0], [2.0]]");
        value("[1, 2].mean()", "1.5");
        value("var a = [1.0, 2.0]\na += [1.0, 1.0]\na *= 3.0\nval r = a", "r", "[6.0, 9.0]");
        value("fn twice(a: Array<Double>): Array<Double> = 2.0 * a\nval r = twice([1.5]) + [1.0]", "r", "[4.0]");
        fails("val a = [1.0] + [1]", "Right side of + must be Array<Double>, not Array<Int>");
        fails("val a = [1.0] * 2", "Right side of * must be Double, not Int");
        fails("val a = 2 * [1.0]", "Left side of * must be Double, not Int");
        fails("val a = [[1]] + [1.0]", "Right side of +");
        fails("val a = [\"x\"] * 2", "needs an array of Int or Double");
        fails("val a = [1, 2] + [1, 2, 3]", "Array lengths differ: 2 and 3");
        value("[1, 2] + [10]", "[11, 12]");
        value("[[1, 2], [3, 4]] + [10, 20]", "[[11, 22], [13, 24]]");
        value("[10, 20] - [[1, 2], [3, 4]]", "[[9, 18], [7, 16]]");
        value("[[1], [2]] * [10, 20]", "[[10, 20], [20, 40]]");
        value("[[[1]], [[2]]] + [5]", "[[[6]], [[7]]]");
        value("var a = [[1, 2]]\na += [1, 1]\nval r = a", "r", "[[2, 3]]");
        value("val r = [[1, 2]] + [1, 1]\nval s = r.transpose()", "s", "[[2], [3]]");
        value("[[1, 2, 3], [4, 5, 6]].transpose()", "[[1, 4], [2, 5], [3, 6]]");
        value("[[\"a\", \"b\"]].transpose()", "[[a], [b]]");
        fails("val a = [[1, 2], [3]].transpose()", "Array shapes differ");
        fails("val a = [1].transpose()", "transpose needs a matrix");
        fails("val a = [[1, 2], [3, 4]] + [1, 2, 3]", "Array lengths differ");
        fails("var a = [1]\na += [[1]]", "more dimensions");
        fails("val a = [[1, 2]].dot([[1, 2]])", "Array lengths differ");
        // a matrix and a vector, in either order, give a vector
        value("[[1, 2, 3], [4, 5, 6]].dot([1, 0, -1])", "[-2, -2]");
        value("[1, 1].dot([[1, 2, 3], [4, 5, 6]])", "[5, 7, 9]");
        value("[[1.0, 2.0], [3.0, 4.0]].dot([0.5, 0.5])", "[1.5, 3.5]");
        value("[2.0, 1.0].dot([[1.0, 2.0], [3.0, 4.0]])", "[5.0, 8.0]");
        value("val e: Array<Array<Int>> = []\nval r = e.dot([1, 2])", "r", "[]");
        value("fn Array<Array<Double>>.apply(x: Array<Double>): Array<Double> = this.dot(x)\nval r = [[2.0, 0.0], [0.0, 3.0]].apply([1.0, 1.0])", "r", "[2.0, 3.0]");
        fails("val a = [[1, 2]].dot([1.0, 2.0])", "Line 1, column 22: Argument of dot must be Array<Array<Int>>, not Array<Double>");
        fails("val a = [1, 2].dot([[1.0, 2.0]])", "Line 1, column 20: Argument of dot must be Array<Int>, not Array<Array<Double>>");
        fails("val a = [1, 2].dot(3)", "Argument of dot must be Array<Int>, not Int");
        fails("val a = [[1, 2]].dot([[[1]]])", "Argument of dot must be Array<Array<Int>>, not Array<Array<Array<Int>>>");
        fails("val a = [[1, 2]].dot([1, 2, 3])", "Array lengths differ");
        fails("val a = [1, 2].dot([[1, 2], [3, 4], [5, 6]])", "Array lengths differ");
        fails("val a = [1, 2].dot([[1, 2], [3]])", "Array shapes differ");
        fails("val a = [[9223372036854775807, 1]].dot([2, 0])", "Int overflow");
        fails("val a = [[1, 2]].dot([])", "Array lengths differ");
        fails("val a = [1] / 0", "Division by zero");
        fails("var a = 1\na += [1]", "Right side of +=");
    }

    private static void shapes() {
        value("[1, 5, 3] > 2", "[false, true, true]");
        value("2 > [1, 5]", "[true, false]");
        value("[[1.0], [3.0]] <= [2.0]", "[[true], [false]]");
        value("[1, 2, 3] == 2", "[false, true, false]");
        value("[\"a\", \"b\"] != [\"a\", \"c\"]", "[false, true]");
        value("[1, 2] == [1, 2]", "[true, true]");
        value("([[1, 2]] == [1, 3]).flatten()", "[true, false]");
        value("val x = [1, 5, 3]\nval r = x.select(x > 2)", "r", "[5, 3]");
        value("val m = [[1, 5], [7, 2]]\nval r = m.select(m > 1).sum()", "r", "14");
        value("[1, 2, 3, 4, 5, 6].reshape(2, 3)", "[[1, 2, 3], [4, 5, 6]]");
        value("[[1, 2], [3, 4]].flatten()", "[1, 2, 3, 4]");
        value("[[1, 2], [3, 4]].reshape(1, 4)", "[[1, 2, 3, 4]]");
        value("[[1, 2], [3, 4]].sum()", "10");
        value("[[1, 2], [3, 4]].sum(0)", "[4, 6]");
        value("[[1, 2], [3, 4]].sum(1)", "[3, 7]");
        value("[[1.0, 9.0], [3.0, 4.0]].max(0)", "[3.0, 9.0]");
        value("[[1, 2], [3, 4]].min(1)", "[1, 3]");
        value("[[1, 2], [3, 4]].mean(1)", "[1.5, 3.5]");
        value("[[1, 2], [3, 4]].mean()", "2.5");
        value("val t: Array<Int> = [[1, 2]].sum(0) + 1\nval r = t", "r", "[2, 3]");
        fails("if [1] > 0 { }", "Condition of if must be Bool, not Array<Bool>");
        fails("val a = [1.0] > 0", "Right side of > must be Double, not Int");
        fails("val a = [1, 2, 3].reshape(2, 2)", "Cannot reshape 3 elements to 2 x 2");
        fails("val a = [1].sum(0)", "takes an axis only for a matrix");
        fails("val a = [[1]].sum(2)", "Axis must be 0 or 1");
        fails("val a = [1].select([1])", "Mask of select must be Array<Bool>");
        fails("val a = [[\"x\"]].sum()", "needs an array of Int or Double");
    }

    private static void members() {
        value("[1, 2, 3].cumsum()", "[1, 3, 6]");
        value("[2.0, 3.0].product()", "6.0");
        value("[3, 9, 2].argmax()", "1");
        value("[3, 9, 2].argmin()", "2");
        value("([1, 2, 3] > 1).count()", "2");
        value("[1, 2, 3].count((x) => x < 2)", "1");
        value("[1, 2, 3].contains(4)", "false");
        value("[1, 2, 3].take(9)", "[1, 2, 3]");
        value("[1, 2, 3].drop(2)", "[3]");
        value("[1, 2, 3].reduce((a, b) => a * b)", "6");
        value("[3, 1, 2].sortedBy((x) => -x)", "[3, 2, 1]");
        value("(0 ..< 3).map((i) => i * i)", "[0, 1, 4]");
        value("(2 ..< 5).toArray()", "[2, 3, 4]");
        value("(5 ..< 0).toArray()", "[]");
        value("[[4.0, 9.0]].pow(0.5)", "[[2.0, 3.0]]");
        value("2.0.pow(3.0)", "8.0");
        value("1.005.format(1)", "1.0");
        value("[1, 2].join(\"+\")", "1+2");
        value("1_000_000 + 1", "1000001");
        value("/* a\n b */ val r = 1", "r", "1");
        value("var n = \"\"\nfor c in \"abc\" { n = c + n }\nval r = n", "r", "cba");
        value("class C(var n: Int, var xs: Array<Int>)\nval c = C(1, [1])\nc.n += 2\nc.n *= 4\nc.xs += 1\n"
                + "val r = $\"${c.n} ${c.xs}\"", "r", "12 [2]");
        fails("val a: Array<Int> = []\nprint(a.reduce((x, y) => x))", "empty array");
        fails("print([1].take(-1))", "0 or more");
        fails("record P(x: Int)\nprint([P(1)].sorted())", "sorted needs");
        fails("print([1].sortedBy((x) => [x]))", "can be ordered");
        fails("print([1].count())", "needs Bool");
        fails("print(1__0)", "Invalid number");
        fails("/* open", "Unterminated comment");
        value("\"lunet\".indexOf(\"ne\")", "2");
        value("\"abc\".reversed()", "cba");
        value("\"12\".toInt() + 1", "13");
        value("\"2.5\".toDouble()", "2.5");
        value("[[1, 2, 3], [4, 5, 6]].columns(1 ..< 3)", "[[2, 3], [5, 6]]");
        fails("print(\"x\".toInt())", "Not an Int");
        fails("print([[1]].columns(0 ..< 2))", "out of range");
    }

    private static void statistics() {
        value("[[1, 2], [3, 4]].column(1)", "[2, 4]");
        value("[4, 1, 3, 2].median()", "2.5");
        value("[5.0, 1.0, 3.0].median()", "3.0");
        value("[2, 4, 4, 4, 5, 5, 7, 9].variance()", "4.0");
        value("[2, 4, 4, 4, 5, 5, 7, 9].std()", "2.0");
        value("[[1, 2], [3, 6]].variance(0)", "[1.0, 4.0]");
        value("[[1, 2, 9], [3, 6, 4]].median(1)", "[2.0, 4.0]");
        fails("print([[1], [2]].column(1))", "out of bounds");
        fails("print([1].column(0))", "needs a matrix");
        fails("val a: Array<Int> = []\nprint(a.std())", "empty array");
        fails("print([\"a\"].median())", "median");
    }

    private static void slicesAndMath() {
        value("[1, 2, 3, 4][1 ..< 3]", "[2, 3]");
        value("[1, 2, 3][0 .. 1]", "[1, 2]");
        value("[[1, 2], [3, 4], [5, 6]][1 .. 2]", "[[3, 4], [5, 6]]");
        fails("print(0 .. 9223372036854775807)", "Int overflow");
        fails("print([1, 2][0 .. 2])", "Range out of bounds: 0..<3 of 2");
        fails("print(0 .. 1.5)", "End of a range must be Int");
        value("[[1, 2], [3, 4], [5, 6]][1 ..< 3]", "[[3, 4], [5, 6]]");
        value("val r0 = 0 ..< 2\nval r = [7, 8, 9][r0]", "r", "[7, 8]");
        value("\"lunet\"[1]", "u");
        value("\"lunet\"[1 ..< 3]", "un");
        value("\"ab\".chars()", "[a, b]");
        value("var n = 0\nfor c in \"banana\".chars() { if c == \"a\" { n += 1 } }\nval r = n", "r", "3");
        value("val x = [1, 5, 9]\nval r = x.select(x > 1 & x < 9)", "r", "[5]");
        value("[true, false] | [false, false]", "[true, false]");
        value("!([1, 2] > 1)", "[true, false]");
        value("true & false | true", "true");
        value("[1.0, 4.0].sqrt()", "[1.0, 2.0]");
        value("[[-1, 2]].abs()", "[[1, 2]]");
        value("[1.5, -1.5].round()", "[2, -1]");
        value("(0.0).exp() + (1.0).log() + (0.0).sin() + (0.0).cos()", "2.0");
        value("val t: Array<Double> = [0.0].exp() * 2.0\nval r = t", "r", "[2.0]");
        fails("val a = [1, 2][0 ..< 3]", "Range out of bounds");
        fails("val a = \"ab\"[2]", "String index out of bounds");
        fails("val a = [1] & [true]", "Left side of & must be Array<Bool>");
        fails("val a = 1 | true", "Left side of | must be Bool");
        fails("val a = [1].sqrt()", "sqrt needs Double elements");
        fails("val a = [0.0].log()", "log requires a positive value");
    }

    private static void numbersAndUnit() {
        value("1.5 + 2.25", "3.75");
        value("7.5 % 2.0", "1.5");
        value("-(1.0 / 4.0)", "-0.25");
        value("-0.0 == 0.0", "true");
        value("var x = 2.0\nx *= 3.0\nx -= 0.5\nval r = x", "r", "5.5");
        value("3.toDouble() / 2.0", "1.5");
        value("(2.5).round() * 100 + (-2.7).toInt() * 10 + (-2.5).floor()", "277");
        value("(9.0).sqrt()", "3.0");
        value("[3.0, 1.0].sorted()", "[1.0, 3.0]");
        value("[1.5, 2.0].sum()", "3.5");
        value("val xs: Array<Double> = []\nval r = xs.sum()", "r", "0.0");
        value("\"abc\" < \"abd\"", "true");
        value("[1, 2, 3, 4].slice(1, 3)", "[2, 3]");
        value("[1, 2, 3].slice(3, 3).length", "0");
        value("[\"a\", \"b\"].indexOf(\"b\") * 10 + [1].indexOf(2)", "9");
        fails("val a = [1].slice(1, 0)", "slice out of range");
        fails("val a = [1].indexOf(\"x\")", "Argument of indexOf must be Int");
        value("var n = 0\nfn f() { }\nfn g(a: Int) { if a > 0 { return }\n f() }\ng(1)\ng(0)\nval r = n", "r", "0");
        value("class C(var n: Int) { fn bump() { this.n = this.n + 1 } }\nval c = C(1)\nc.bump()\nval r = c.n", "r", "2");
        value("fn run(f: (Int) -> Unit) { f(1) }\nclass C(var n: Int) { fn add(a: Int) { this.n = this.n + a } }\n"
                + "val c = C(1)\nrun((a) => { c.add(a) })\nrun(::c.add)\nval r = c.n", "r", "3");
        fails("val a = 1 + 1.5", "Right side of + must be Int, not Double");
        fails("val a = 1.5 + 1", "Right side of + must be Double, not Int");
        fails("val a: Int = 1.5", "must be Int, not Double");
        fails("val a = 1.0 / 0.0", "Division by zero");
        fails("val a = 1.0e308 * 10.0", "Double overflow");
        fails("val a = (1.0e19).toInt()", "Int overflow");
        value("(3.0e9).toInt()", "3000000000");
        value("(9.2233720368547748e18).toInt()", "9223372036854774784");
        fails("val a = (9.223372036854775808e18).toInt()", "Int overflow");
        fails("val a = 1.x", "");
        fails("fn f() { return 1 }", "Return value must be Unit");
        fails("fn f(): Int { return }", "Return value must be Int");
        fails("fn f() 1", "Expected ':'");
        fails("fn f() { }\nval a: Int = f()", "must be Int, not Unit");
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
        // inside the braces of an interface lambda, it and `x =>` are enough; a lambda where a fun interface is expected becomes one
        value("fun interface M { fn apply(n: Int): Int }\nval r = M { it * 3 }.apply(4) + M { x => x + 1 }.apply(4)", "r", "17");
        value("fun interface Maker { fn make(): String }\nfn twice(m: Maker): String = m.make() + m.make()\n"
                + "val r = twice(Maker { \"x\" }) + twice { \"ab\" } + twice(() => \"y\")", "r", "xxababyy");
        value("fun interface Pred<T> { fn test(v: T): Bool }\nfn Array<T>.keep<T>(p: Pred<T>): Array<T> = this.filter { p.test(it) }\n"
                + "val r = [1, 2, 3, 4].keep { it % 2 == 0 }.concat([1, 2, 3, 4].keep((x) => x > 2)).concat([1, 2, 3].keep(Pred<Int> { it > 1 }))",
                "r", "[2, 4, 3, 4, 2, 3]");
        value("fun interface Pred<T> { fn test(v: T): Bool }\nfn Array<T>.keep<T>(p: Pred<T>): Array<T> = this.filter { p.test(it) }\n"
                + "val r = [\"a\", \"bb\"].keep { s => s.length() > 1 }", "r", "[bb]");
        value("fun interface Joiner { fn join(a: String, b: String): String }\n"
                + "fn combine(j: Joiner, xs: Array<String>): String = xs.reduce { a, b => j.join(a, b) }\n"
                + "val r = combine({ a, b => a + \"-\" + b }, [\"p\", \"q\"]) + combine(Joiner { (a, b) => b + a }, [\"p\", \"q\"])", "r", "p-qqp");
        value("fun interface Pred<T> { fn test(v: T): Bool }\nfn firstOk(p: Pred<Int>, xs: Array<Int>): Int? = xs.find { p.test(it) }\n"
                + "val r = [firstOk({ it > 2 }, [1, 2, 3, 4]), firstOk((x: Int) => x > 9, [1, 2])]", "r", "[3, null]");
        value("fun interface Pred<T> { fn test(v: T): Bool }\nval p: Pred<String> = { it.startsWith(\"a\") }\nval q: Pred<Int>? = (n) => n < 0\n"
                + "val preds: Array<Pred<Int>> = [{ it > 0 }, (x) => x == 0]\nval r = [p.test(\"abc\"), q?.test(-1) == true, preds[0].test(0), preds[1].test(0)]",
                "r", "[true, true, false, true]");
        value("fun interface Pred<T> { fn test(v: T): Bool }\nfun interface Maker { fn make(): String }\n"
                + "fn pick(flag: Bool): Pred<Int> = if flag then (x) => x > 0 else (x) => x <= 0\nfn make(): Maker { return { \"made\" } }\n"
                + "val r = $\"${make().make()} ${pick(true).test(5)} ${pick(false).test(-5)}\"", "r", "made true true");
        value("val g = function<(Int) -> Int> { it * 10 }\nval h = function<(Int) -> Int> { x => x + 1 }\nval r = g(4) + h(1)", "r", "42");
        fails("fun interface Pred<T> { fn test(v: T): Bool }\nfn Array<T>.keep<T>(p: Pred<T>): Array<T> = this.filter { p.test(it) }\n"
                + "print([1, 2].keep { a, b => a > b })", "Line 3, column 19: Wrong argument count for 'Pred': expected 1, got 2");
        fails("fun interface Pred<T> { fn test(v: T): Bool }\nfn Array<T>.keep<T>(p: Pred<T>): Array<T> = this.filter { p.test(it) }\n"
                + "print([1, 2].keep { it + 1 })", "Line 3, column 24: Lambda body must be Bool, not Int");
        fails("fun interface Maker { fn make(): String }\nval m: Maker = { it }", "Wrong argument count for 'Maker': expected 0, got 1");
        fails("interface Plain { fn make(): String }\nval m: Plain = { \"x\" }", "Write the type of it");
        // a bare name inside a pattern that names a field-less entry of an enum of this file is that case, not a binding
        value("enum Tree { Leaf, Node(left: Tree, value: Int, right: Tree) }\n"
                + "fn shape(t: Tree): String = match t {\n  Leaf => \"leaf\"\n  Node(Leaf, _, Leaf) => \"single\"\n  Node(Leaf, v, _) => $\"left $v\"\n"
                + "  Node(_, _, Leaf) => \"right\"\n  Node(Node(Leaf, a, Leaf), b, Node(_, c, _)) => $\"balanced $a $b $c\"\n  Node(_, v, _) => $\"other $v\"\n}\n"
                + "val l = Tree.Leaf\nval r = [shape(l), shape(Tree.Node(l, 1, l)), shape(Tree.Node(l, 2, Tree.Node(l, 3, l))),\n"
                + "  shape(Tree.Node(Tree.Node(l, 1, l), 2, Tree.Node(l, 3, l))), shape(Tree.Node(Tree.Node(l, 1, l), 2, l)),\n"
                + "  shape(Tree.Node(Tree.Node(Tree.Node(l, 0, l), 1, l), 2, Tree.Node(l, 3, l)))]",
                "r", "[leaf, single, left 2, balanced 1 2 3, right, other 2]");
        value("enum Color { Red, Green, Blue(level: Int) }\nenum Wrap { Some(a: Color, b: Color), None }\n"
                + "fn mix(c: Color): Int = match c { Red => 1, Green => 2, Blue(level) => level }\n"
                + "fn both(w: Wrap): String = match w {\n  Some(Red, Red) => \"all red\"\n  Some(Red, other) => $\"red and ${mix(other)}\"\n"
                + "  Some(Blue(level), Green) => $\"deep $level\"\n  Some(a, b) => $\"${mix(a)} ${mix(b)}\"\n  None => \"none\"\n}\n"
                + "val r = [both(Wrap.Some(Color.Red, Color.Red)), both(Wrap.Some(Color.Red, Color.Blue(4))),\n"
                + "  both(Wrap.Some(Color.Green, Color.Red)), both(Wrap.Some(Color.Blue(9), Color.Green)), both(Wrap.None)]",
                "r", "[all red, red and 4, 2 1, deep 9, none]");
        // the name of an entry with fields stays a binding; a constant pattern counts for exhaustiveness like Leaf()
        value("enum Tree { Leaf, Node(left: Tree, value: Int, right: Tree) }\n"
                + "fn f(t: Tree): Int = match t { Leaf => 0, Node(Node, v, _) => v + (match Node { Leaf => 0, Node(_, w, _) => w }) }\n"
                + "val r = f(Tree.Node(Tree.Node(Tree.Leaf, 1, Tree.Leaf), 2, Tree.Leaf))", "r", "3");
        fails("enum Tree { Leaf, Node(left: Tree, value: Int, right: Tree) }\n"
                + "fn f(t: Tree): Int = match t {\n  Leaf => 0\n  Node(Leaf, v, Leaf) => v\n  Node(Node(_, _, _), v, _) => v\n}", "match is not exhaustive: missing Node");
        fails("enum Tree { Leaf, Node(left: Tree, value: Int) }\nfn f(t: Tree): Int = match t { Leaf => 0, Node(Leaf(x), v) => v, Node(_, v) => v }",
                "Wrong argument count for 'Leaf': expected 0, got 1");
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

    /** The types of values from another file may be ones that this file cannot name. */
    private static void indirect() {
        try {
            var directory = java.nio.file.Files.createTempDirectory("lunet-indirect-");
            java.nio.file.Files.writeString(directory.resolve("item.ln"), "record Item(x: Int)");
            java.nio.file.Files.writeString(directory.resolve("lib.ln"), "import \"item.ln\"\nfn many(): Array<Item> = [Item(1), Item(2)]\n"
                    + "fn maybe(): Result<Item, String> = Success(Item(9))");
            var entry = java.nio.file.Files.writeString(directory.resolve("main.ln"), "import \"lib.ln\"\nvar r = 0\n"
                    + "for each in many() { r += each.x }\nmatch maybe() { Success(one) => r += one.x\nFailure(e) => print(e) }\n"
                    + "if val one = maybe() { r += one.x }\nval same = many().map((each) => { return each })\nr += same[1].x");
            try {
                String found = Value.display(new Interpreter().executeFile(SourceParser.load(entry)).get("r"));
                if (!found.equals("23")) throw new AssertionError("Indirect import -> " + found);
                checks++;
            } finally {
                for (String name : java.util.List.of("item.ln", "lib.ln", "main.ln")) java.nio.file.Files.delete(directory.resolve(name));
                java.nio.file.Files.delete(directory);
            }
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    /** The field-less entries of an imported file's enums are cases in nested patterns too, unless the file is imported `as`. */
    private static void importedConstants() {
        try {
            var directory = java.nio.file.Files.createTempDirectory("lunet-constants-");
            java.nio.file.Files.writeString(directory.resolve("lib.ln"), "enum Color { Red, Green, Blue(level: Int) }");
            var entry = java.nio.file.Files.writeString(directory.resolve("main.ln"), "import \"lib.ln\"\nenum Wrap { Some(a: Color, b: Color), None }\n"
                    + "fn f(w: Wrap): String = match w { Some(Red, Green) => \"rg\", Some(Red, other) => \"r?\", Some(a, b) => \"??\", None => \"-\" }\n"
                    + "val r = f(Wrap.Some(Color.Red, Color.Green)) + f(Wrap.Some(Color.Red, Color.Blue(1))) + f(Wrap.Some(Color.Green, Color.Red)) + f(Wrap.None)");
            var apart = java.nio.file.Files.writeString(directory.resolve("apart.ln"), "import \"lib.ln\" as c\nenum Wrap { Some(a: c.Color, b: c.Color), None }\n"
                    + "fn f(w: Wrap): String = match w { Some(Red, b) => \"bound\", None => \"-\" }\nval r = f(Wrap.Some(c.Color.Green, c.Color.Red))");
            try {
                String found = Value.display(new Interpreter().executeFile(SourceParser.load(entry)).get("r"));
                if (!found.equals("rgr???-")) throw new AssertionError("Imported constants -> " + found);
                checks++;
                found = Value.display(new Interpreter().executeFile(SourceParser.load(apart)).get("r"));
                if (!found.equals("bound")) throw new AssertionError("Constants of a file imported as -> " + found);
                checks++;
            } finally {
                for (String name : java.util.List.of("lib.ln", "main.ln", "apart.ln")) java.nio.file.Files.delete(directory.resolve(name));
                java.nio.file.Files.delete(directory);
            }
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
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
        if (VmRuntimeTest.collected != null) VmRuntimeTest.collected.add(source);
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
        VmRuntimeTest.same(source);
        return printed;
    }

    /** Mistakes that people make, with the place where they should be told of them. */
    private static void mistakes() {
        fails("print(1", "Line 1, column 8: Expected ')'");
        fails("val a = [1, 2\nprint(a)", "Line 2, column 1: Expected ']'");
        fails("if true {\n  print(1)\n", "Line 3, column 1: Missing '}'");
        fails("if (1 == 1) print(1)", "Line 1, column 13: Expected '{'");
        fails("val a = 1\na = 2", "Line 2, column 1: Cannot assign to 'a'; declare it with var");
        fails("val a 1", "Line 1, column 7: Expected '='");
        fails("val a: Integer = 1", "Line 1, column 8: Expected a type, but 'Integer' is not one");
        fails("val val = 1", "Line 1, column 5: Expected a name");
        fails("fn f(a) : Int = 1", "Line 1, column 7: Expected ':'");
        fails("fn f() 1", "Line 1, column 8: Expected ':' and a result type, or a block");
        fails("fn f(): Int {\n  fn g(): Int = 1\n}", "Line 2, column 3: Functions and types can only be declared at the top level");
        fails("fn f(): Int = 1\nval a = f", "Line 2, column 9: Call 'f' with ()");
        value("var a = 1\na++", "a", "2");
        fails("print(1) print(2)", "Line 1, column 10: Expected a new line or ';' before 'print'");
        fails("val a = 1 +", "Line 1, column 12: Expected a value");
        fails("val a = 1 === 1", "Line 1, column 13: Expected a value");
        fails("for (i in 0 ..< 3 { }", "Line 1, column 19: Expected ')'");
        fails("val a = 1\n    + 2", "Line 2, column 5: Expected a statement");
        fails("print(\"a)\nprint(1)", "Line 1, column 7: Unterminated string");
        fails("else { }", "Line 1, column 1: Expected a value");
        fails("val f = (x) = x", "Line 1, column 10: Unknown variable: x");
        fails("print(1)\nreturn", "Line 2, column 1: return is only allowed inside a function");
        // every statement with a mistake is told, once each
        fails("val a = b\nprint(a)\nval c = d", "Line 1, column 9: Unknown variable: b\nLine 3, column 9: Unknown variable: d");
    }

    /** A string is never a bracket, an operator or a word, whatever it says. */
    private static void textLikeSymbols() {
        value("fn f(s: String): String = s\nval r = f(\")\")", "r", ")");
        value("val c = true\nval r = c ? \"+\" : \"-\"", "r", "+");
        value("val r = [\"]\", \"(\"]", "r", "[], (]");
        fails("val a = 1 \"}\"", "Line 1, column 11: Expected a new line");
        value("fn f(): Result<Int, String> = Success(1)\nfn g(b: Bool): Result<Int, String> { return Success(if b then f()? else 2) }\nval r = g(true)",
                "r", "Success(1)");
        fails("val n = 1\nprint($\"a ${1a}\")", "Line 2, column 13: Invalid number: 1a");
        fails("val n = 1\nprint($\"${nope}\")", "Line 2, column 11: Unknown variable: nope");
        fails("}\nfn f(): Int = 1", "Line 1, column 1: Expected a statement");
    }

    private static void value(String expression, String expected) {
        value("val r = " + expression, "r", expected);
    }

    private static void value(String source, String name, String expected) {
        String actual = Value.display(new Interpreter().executeFile(SourceParser.parse(source)).get(name));
        VmRuntimeTest.same(source + "\nprint(" + name + ")");
        if (!actual.equals(expected)) throw new AssertionError(source + " -> " + actual + ", expected " + expected);
        checks++;
    }

    private static void fails(String source, String message) {
        if (VmRuntimeTest.collected != null) VmRuntimeTest.collected.add(source);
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
