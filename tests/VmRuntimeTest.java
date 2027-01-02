import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import lunet.runtime.Interpreter;
import lunet.runtime.NativeLibrary;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;
import lunet.runtime.VmProgram;
import lunet.runtime.VmRuntime;

/** 構文木の実行、VM、JVM への変換、保存した .lnc の4通りで、出力とエラーの位置が同じになることを確かめます。 */
public final class VmRuntimeTest {
    private static int checks;
    /** When set, the programs are only put here instead of being compared. */
    static List<String> collected;
    /** How the output begins of those programs whose whole output depends on time. */
    static final java.util.Map<String, String> beginnings = new java.util.HashMap<>();

    public static void main(String[] args) throws Exception {
        numbers();
        shown();
        control();
        inPlace();
        loops();
        counting();
        matrices();
        text();
        closures();
        objects();
        generics();
        defer();
        errors();
        tasks();
        defaults();
        typeArguments();
        characters();
        narrowing();
        matchStatements();
        inferred();
        searches();
        shorter();
        limits();
        System.out.println("VM: " + checks + " programs agree");
    }

    /** Ways of writing that are shortened to what there was before; the samples have the details. */
    private static void shorter() throws Exception {
        for (String name : java.util.List.of("values", "destructuring", "defaults", "extensions", "prelude", "prelude-shadowed", "loops")) {
            same(java.nio.file.Files.readString(java.nio.file.Path.of("tests/samples/" + name + ".ln")));
        }
        same("var a = [1, 2, 3]\nval b = a\na[0] = 9\na[1] += 5\nprint(a)\nprint(b)\na[3] = 1");
        same("var m = [[1, 2], [3, 4]]\nval row = m[0]\nm[0][1] = 7\nfor i in 0 ..< 2 { m[i][i] *= 10 }\nprint(m)\nprint(row)");
        same("class C<T>(var held: Array<T> = []) {\nfn set(i: Int, v: T) { this.held[i] = v } }\nval c = C([1, 2])\nval before = c.held\n"
                + "for i in 0 ..< 2 { c.set(i, 8) }\nprint(c.held)\nprint(before)\nval d = C([1.5, 2.5])\nd.set(1, 0.0)\nprint(d.held)\n"
                + "val e = C<Int?>([1, 2])\ne.set(0, null)\nprint(e.held)\nc.set(2, 0)");
        same("class B<T>() {\nvar xs: Array<T> = []\nfn add(x: T) { this.xs = this.xs.append(x) }\nfn set(i: Int, x: T) { this.xs[i] = x } }\n"
                + "val b = B<Int>()\nfor i in 0 ..< 12 { b.add(i); b.set(i / 2, -i) }\nval seen = b.xs\nb.add(100)\nb.set(0, 7)\n"
                + "val later = b.xs\nb.set(1, 8)\nprint(seen)\nprint(later)\nprint(b.xs)");
        same("val a: Int? = null\nval b: Int? = 3\nprint(a ?: b)\nprint(a ?: a)\nprint(a ?: a ?: 5)");
    }

    private static void searches() {
        same("val a = [5, 6, 7, 6]\nprint(a.contains(6))\nprint(a.indexOf(6))\nprint(a.indexOf(9))\nprint((1 ..< 5).contains(5))");
        same("val e: Array<String> = []\nprint(e.contains(\"a\"))\nprint(e.indexOf(\"a\"))\nval n: Array<Int?> = [1, null]\nprint(n.indexOf(null))\nprint(n.contains(null))");
        same("record P(a: Int)\nval a = (0 ..< 50).map((i) => P(i))\nvar found = 0\nfor i in 0 ..< 100 { if a.contains(P(i)) { found += a.indexOf(P(i)) } }\nprint(found)");
        same("var a = (0 ..< 20).toArray()\nfor i in 0 ..< 20 { print(a.indexOf(i))\n a[i] = -1 }\nprint(a.contains(3))");
    }

    private static void numbers() {
        same("print(7 / 2)\nprint(-7 / 2)\nprint(-7 % 3)\nprint(1.5 * 2.0 - 3.0)\nprint(-(1.0 - 1.0))\nprint(0.0 * -1.0)");
        same("val a = 2147483647\nprint(a + 1)");
        same("val a = 9223372036854775807\nprint(a + 1)");
        same("val a = -9223372036854775807 - 1\nprint(a)\nprint(-a)");
        same("val a = -9223372036854775807 - 1\nprint(a / -1)");
        same("val a = -9223372036854775807 - 1\nprint(a % -1)\nprint(a.abs())");
        same("print(2147483647 * 2147483647)\nprint(4294967296 * 2147483648)\nprint(-9223372036854775807 - 1)\nprint(0x7FFF_FFFF_FFFF_FFFF)\nprint(0b111111111111111111111111111111111111111111111111111111111111111)");
        same("val z = 0\nprint(1 % z)");
        same("val z = 0.0\nprint(1.0 / z)");
        same("val a = 1.0e200\nval b = a * a\nprint(b)");
        same("print((2.5).round())\nprint((-2.5).round())\nprint((-2.5).toInt())\nprint((9.0).sqrt())\nprint((-3).abs())");
        same("print((1.0e10).toInt())");
        same("print(1 < 2 && 2.0 >= 2.0 || !(\"a\" == \"b\"))\nprint(\"a\" < \"b\")\nprint([1, 2] == [1, 2])");
        same("print([1, 2, 3] * 2 + 1)\nprint([1.0, 2.0] / [4.0, 8.0])\nprint([1, 5] > 2)\nprint([[1, 2], [3, 4]] * [10, 100])");
        same("print([1, 2] + [1, 2, 3])");
        same("val a = [1.0, 2.0, 3.0]\nval b = a * 2.0 + a\nprint(b)\nprint((a + 1.0) / (a - 0.5))\nprint(1.0 - (a + a) * (a + 1.0))\nprint(a)\nprint([1.0] - (a * 2.0))\nprint((a * [2.0]) - 1.0)");
        same("val a = [1.0, 2.0]\nprint((a + 1.0) / (a - 1.0))");
        same("val a = [1.0e200, 2.0]\nprint((a + 1.0) * (a - 1.0))");
        same("val a = [1.0e308, 1.0e308, 1.0e308, 1.0e308, 1.0e308, 1.0e308, 1.0e308, 1.0e308]\nprint(a * 1.0)\nprint(-1.0 * (a * 0.0))");
    }

    private static void shown() {
        same("for d in [1.0e7, 9999999.0, 0.001, 0.00099, 1.0e300, 1.7976931348623157e308, 123456.789, 1.0e23, 9.007199254740993e15, 0.1, 100.25] { print(d)\n print(-d) }");
        same("print(0.1 + 0.2)\nprint(1.0 / 3.0)\nprint(2.0 / 3.0 * 100.0)\nprint(1.0e6 / 7.0)\nprint(-2147483647 - 1)\nprint(1000)");
        same("for d in [0.5, 1.5, 2.5, -0.5, 0.125, 0.375, 1.005, 2.675, 99.995, -0.04, 1.0e21] { print(d.format(0) + \" \" + d.format(1) + \" \" + d.format(2)) }");
        same("print([3, -1, 9223372036854775807, -9223372036854775807 - 1].sorted())\nval a = (0 ..< 200).toArray() * 7919 % 101\nprint(a.sorted())\nprint((a.toDouble() / 3.0 - 9.0).sorted())\nprint(a.sortedBy((x) => x % 10))");
        same("print(\"日本語🎉\".reversed())\nprint(\"日本語🎉\".chars())\nprint([\"b\", \"é\", \"あ\", \"🎉\", \"\"].sorted())\nprint(\"aÀß\".uppercase())");
        same("native fn n(s: Int, c: Int): Array<Double> = \"array.randomNormal\"\nnative fn r(s: Int, c: Int): Array<Double> = \"array.random\"\nprint(n(42, 50))\nprint(r(-1, 50))");
        same("val z = 0.0\nfn f(x: Double): Double { var s = 0.0\n for i in 0 ..< 3 { s = s + x * -1.0 }\n return s }\nprint(f(z))\nprint(z * -1.0 + z * -1.0)\nprint(z * -1.0 - z)\nprint(-(z * -1.0))");
    }

    private static void control() {
        same("var i = 0\nwhile i < 5 { i += 1; if i == 2 { continue }; if i == 4 { break }; print(i) }");
        same("var i = 0\ndo { i += 1; if i == 2 { continue }; print(i) } while i < 4");
        same("for i in 0 ..< 3 { for j in i ..< 3 { if j == 2 { break }; print(i * 10 + j) } }");
        same("val r = 1 ..< 4\nfor i in r { print(i) }\nprint(r)\nprint(3 in r)\nprint(5 in [1, 5])");
        same("fn f(n: Int): String { when { n < 0 -> { return \"neg\" }\n n == 0 -> { return \"zero\" }\n else -> { return \"pos\" } } }\n"
                + "print(f(-1))\nprint(f(0))\nprint(f(3))");
        same("var xs = [1, 2, 3]\nfor x in xs { xs = xs.append(x * 10); print(x) }\nprint(xs)");
        same("val xs = collect as Array<Int> { for i in 0 ..< 10 { if i % 3 == 0 { yield i } } }\nprint(xs)");
        same("fn f(a: Int, b: Int = 2, c: Int = 3): Int = a * 100 + b * 10 + c\nprint(f(1))\nprint(f(1, c = 5))\nprint(f(c = 7, a = 4))");
        same("fn half(n: Int): Result<Int, String> = n % 2 == 0 ? Success(n / 2) : Failure($\"odd ${n}\")\n"
                + "fn quarter(n: Int): Result<Int, String> { val h = half(n)?\n val q = half(h)?\n return Success(q) }\n"
                + "print(quarter(12))\nprint(quarter(6))\nprint(quarter(3))\nprint(quarter(6).unwrapOr(-1))\nprint(quarter(8).map((v) => v + 1))");
    }

    /** `x = x.updated(…)` changes the array itself only while nothing else can see it. */
    private static void inPlace() {
        same("var a = [1, 2, 3]\nval b = a\na = a.updated(0, 9)\nval c = a\na = a.updated(1, 8)\na = a.updated(2, 7)\nprint(a)\nprint(b)\nprint(c)");
        same("var a = [1.0, 2.0]\nvar kept = [a]\nfor i in 0 ..< 3 { a = a.updated(0, i.toDouble()); kept = kept.append(a) }\nprint(kept)");
        same("var a = [\"x\", \"y\"]\nval f = () => a\na = a.updated(0, \"p\")\nval b = f()\na = a.updated(0, \"q\")\nprint(b)\nprint(a)");
        same("fn keep(xs: Array<Int>): Array<Int> = xs\nvar a = [1, 2]\na = a.updated(0, 5)\nval k = keep(a)\na = a.updated(0, 6)\nprint(k)\nprint(a)");
        same("var a = [1, 2]\na = a.updated(0, 5)\nfor v in a { a = a.updated(1, 50); print(v) }\nprint(a)");
        same("var a = [1, 2, 3]\na = a.updated(0, 4)\nprint(a.contains(4))\na = a.updated(0, 5)\nprint(a.contains(4))\nprint(5 in a)\nprint(a.indexOf(5))");
        same("var a = [1, 2, 3]\na = a.updated(0, 4)\nval s = a[0 ..< 3]\na = a.updated(0, 5)\nprint(s)\nprint(a)");
        same("var g = [0, 0]\nfn put(i: Int): Int { g = g.updated(i, i + 1)\n return i }\nval before = g\nval u = put(0)\nval mid = g\nval w = put(1)\nprint(before)\nprint(mid)\nprint(g)");
        same("var a = [0]\nfor i in 1 ..< 20 { a = a.append(i); a = a.updated(0, i) }\nprint(a)");
        same("var a = [1, 2]\na = a.updated(2, 1)");
        same("record R(xs: Array<Int>)\nvar a = [1, 2]\na = a.updated(0, 3)\nval r = R(a)\na = a.updated(0, 4)\nprint(r)");
    }

    /** Loops that own their array, and indexes put together from a base and an offset. */
    private static void loops() {
        same("var a = [1, 2, 3, 4]\nval b = a\nfor i in 0 ..< 4 { a = a.updated(i, a[3 - i] + i) }\nprint(a)\nprint(b)");
        same("var a = [1.0, 2.0]\nval b = a\nvar i = 0\nwhile i < 2 { a = a.updated(i, a[i] * 0.5 - 1.0); if a[i] < 0.0 { a = a.updated(0, 7.0) }; i += 1 }\nprint(a)\nprint(b)");
        same("var a = [0, 0]\nval b = a\nvar i = 0\ndo { a = a.updated(i, 5); i += 1 } while i < 2\nval c = a\nfor k in 0 ..< 2 { a = a.updated(k, k) }\nprint(a)\nprint(b)\nprint(c)");
        same("var a = [1, 2]\nval b = a\nfor i in 0 ..< 0 { a = a.updated(i, 9) }\nwhile false { a = a.updated(0, 9) }\nprint(a == b)");
        same("var a = [0, 0, 0]\nvar kept = [a]\nfor r in 0 ..< 3 { for i in 0 ..< 3 { a = a.updated(i, a[i] + r) }\n kept = kept.append(a) }\nprint(kept)");
        same("var a = [0, 0, 0]\nvar kept = [a]\nfor i in 0 ..< 3 { a = a.updated(i, 1)\n if i == 1 { kept = kept.append(a) } }\nprint(kept)");
        same("var a = [3, 4]\nfor v in a { a = a.updated(0, a[0] + v) }\nprint(a)");
        same("var a = [1, 2]\nfor i in 0 ..< 3 { a = a.updated(i, 0) }\nprint(a)");
        same("var a: Array<Int> = []\nfor i in 0 ..< 3 { a = a.updated(i, 0) }\nprint(a)");
        same("var a = [1, 2, 3]\nvar s = a[0 ..< 2]\nfor i in 0 ..< 2 { s = s.updated(i, 9) }\nprint(a)\nprint(s)");
        same("fn f(n: Int): Array<Int> { var a = [0, 0, 0, 0]\n for i in 0 ..< n { a = a.updated(i, i)\n if i == 2 { return a } }\n return a }\nprint(f(2))\nprint(f(4))");
        same("var a = [0, 0]\nval f = () => a\nfor i in 0 ..< 2 { a = a.updated(i, 1)\n val g = f()\n print(g) }");
        same("val a = [1, 2, 3, 4, 5, 6]\nfor i in 0 ..< 2 { for j in 0 ..< 3 { print(a[i * 3 + j]) } }\nfor i in 1 ..< 6 { print(a[i] - a[i - 1]) }");
        same("val a = [1.0, 2.0]\nfor i in 0 ..< 2 { print(a[i - 1]) }");
        same("val a = [1, 2]\nval big = 2147483647\nfor i in 1 ..< 2 { print(a[big * i + 0]) }");
        same("val a = [1, 2]\nval big = 2147483647\nprint(a[big * 2 + 1])");
        fails("val a = [1, 2]\nval big = 9223372036854775807\nfor i in 1 ..< 2 { print(a[big + i]) }", "! Int overflow");
        fails("val a = [1, 2]\nval low = -9223372036854775807\nprint(a[low - 5])", "! Int overflow");
        fails("val a = [1, 2]\nval big = 2147483647\nfor i in 1 ..< 2 { print(a[big + i]) }", "! Array index out of bounds");
        same("val z = 0.0\nval n = z * -1.0\nprint(n)\nprint(z * -1.0 + z * -1.0)\nprint(z * -1.0 - z)\nprint(z - z)\nprint(-(z * -1.0 + 1.0) + 1.0)\nprint(z * -1.0 == z)\nprint(-z < z)\nprint(-4.0 % 2.0)\nprint((z * -1.0).toString())");
        same("val b = 1.0e200\nprint(b * b < 1.0)");
    }

    /** Loops with a step or a number, and powers; what they become must not disturb arrays that are changed in place. */
    private static void counting() {
        same("fn walk(a: Int, b: Int, s: Int): Array<Int> = collect as Array<Int> { for i in a ..< b step s { yield i }\n yield 99\n for i in a .. b step s { yield i } }\n"
                + "for a in -3 .. 3 { for b in -3 .. 3 { for s in -4 .. 4 { if s != 0 { print(walk(a, b, s)) } } } }");
        same("val s = 0\nfor i in 0 ..< 5 step s { print(i) }");
        same("val s = 0\nfor i in 5 ..< 0 step s { print(i) }");
        same("for i in -2147483647 .. 2147483647 step 1000000000 { print(i) }");
        same("for i in -9223372036854775807 .. 9223372036854775807 step 1000000000000000000 { print(i) }");
        same("for i in 9223372036854775800 ..< 9223372036854775807 { print(i) }");
        same("var a = [1, 2, 3]\na = a.updated(0, 5)\nfor i, v in a { a = a.updated(i, v * 10); a = a.updated(2, 0); print(v) }\nprint(a)");
        same("var a = [0, 0, 0, 0]\nval b = a\nfor i in 0 ..< 4 step 2 { a = a.updated(i, a[i + 1] + i) }\nprint(a)\nprint(b)");
        same("var a = [0, 0]\nfor i in 0 ..< 6 step 2 { a = a.updated(i, 1) }");
        same("var a = [[1, 2], [3, 4]]\nfor i, row in a { for j, v in row { a = a.updated(i, a[i].updated(j, v + i + j)) } }\nprint(a)");
        same("fn f(xs: Array<String>): String { for i, x in xs { if i == 1 { return x } }\n return \"none\" }\nprint(f([\"a\", \"b\"]))\nprint(f([]))");
        same("var fs: Array<() -> Int> = []\nfor i in 0 ..< 5 step 2 { var n = i\n fs = fs.append(() => n * i)\n n += 1 }\nfor f in fs { print(f()) }");
        same("for a in -3 .. 3 { for b in 0 .. 5 { print(a ** b) } }\nprint(3 ** 19)\nprint((-2) ** 31)");
        for (String each : List.of("2 ** 31", "3 ** 20", "(-2) ** 32", "2 ** -1", "0 ** -1", "0.0 ** -1", "10.0 ** 309", "(-1.0) ** 0.5", "[1, 2] ** [1, 2, 3]",
                "[2, 3] ** 31", "[2, 3] ** -1", "[1.0, 10.0] ** 400", "[0.0] ** -1", "[[2], [3]] ** [30, 31]")) same("val x = 1\nprint(" + each + ")");
        same("print((-8.0) ** 3)\nprint((-0.0) ** 3)\nprint([-0.0, 2.0] ** 3)\nprint(([1.5, 2.5] * 2.0) ** ([1.0, 1.0] + 1.0))\nprint(([1, 2] + 1) ** ([1, 1] + 1))\nval e: Array<Int> = []\nprint(e ** 2)");
        same("fn f(x: Any): Any = x\nfn g<T>(x: T) = [x]\nprint(g(2)[0] ** 3)\nprint(g([1.5])[0] ** 2)");
    }

    /** Changing one number in a matrix writes into the row only while nothing else can see that row. */
    private static void matrices() {
        String start = "var m = [[1, 2], [3, 4]]\nval first = m\n";
        same(start + "for i in 0 ..< 2 { for j in 0 ..< 2 { m = m.updated(i, m[i].updated(j, m[i][j] * 10 + j)) } }\nprint(m)\nprint(first)");
        same(start + "m = m.updated(0, m[0].updated(0, 9))\nval row = m[0]\nm = m.updated(0, m[0].updated(1, 8))\nprint(row)\nprint(m)\nprint(first)");
        same(start + "m = m.updated(0, m[0].updated(0, 9))\nval row = m[0]\nm = m.updated(1, [5, 5])\nm = m.updated(0, m[0].updated(1, 8))\nprint(row)\nprint(m)");
        same(start + "m = m.updated(0, m[0].updated(0, 9))\nval all = m\nm = m.updated(0, m[0].updated(0, 7))\nprint(all)\nprint(m)");
        same(start + "m = m.updated(0, m[0].updated(0, 9))\nm = m.append(m[0])\nm = m.updated(0, m[0].updated(0, 7))\nm = m.updated(2, m[2].updated(1, 6))\nprint(m)");
        same(start + "m = m.updated(0, m[0].updated(0, 9))\nm = m.updated(1, m[0])\nm = m.updated(0, m[0].updated(0, 7))\nprint(m)");
        same(start + "val f = () => m\nm = m.updated(0, m[0].updated(0, 9))\nval a = f()\nm = m.updated(0, m[0].updated(0, 7))\nprint(a)\nprint(m)");
        same(start + "for row in m { m = m.updated(0, m[0].updated(0, 9)); m = m.updated(1, m[1].updated(0, 9)); print(row) }\nprint(m)");
        same(start + "m = m.updated(0, m[0].updated(0, 9))\nval s = m[0 ..< 1]\nval t = m[0][0 ..< 2]\nm = m.updated(0, m[0].updated(0, 7))\nprint(s)\nprint(t)\nprint(m[0].sum())");
        same(start + "fn sum(x: Array<Array<Int>>): Int = x[0][0] + x[1][0]\nm = m.updated(0, m[0].updated(1, sum(m)))\nprint(m)\nprint(first)");
        same("val row = [1.0, 2.0]\nvar m = [row, row]\nm = m.updated(0, m[0].updated(1, 5.0))\nprint(m)\nprint(row)");
        // dot of a matrix and a vector, in either order
        same("val m = [[1, 2, 3], [4, 5, 6]]\nval v = [1, 0, -1]\nprint(m.dot(v))\nprint([1, 1].dot(m))\nprint([[1.0, 2.0], [3.0, 4.0]].dot([0.5, 0.5]))\n"
                + "print([2.0, 1.0].dot([[1.0, 2.0], [3.0, 4.0]]))\nprint(m.dot([[1, 0], [0, 1], [1, 1]]))\nprint(v.dot(v))\nval e: Array<Array<Int>> = []\nprint(e.dot(v))\n"
                + "fn Array<Array<Double>>.apply(x: Array<Double>): Array<Double> = this.dot(x)\nprint([[2.0, 0.0], [0.0, 3.0]].apply([1.0, 1.0]))");
        same("print([[1, 2]].dot([1, 2, 3]))");
        same("print([1, 2].dot([[1, 2], [3, 4], [5, 6]]))");
        same("print([1, 2].dot([[1, 2], [3]]))");
        same("print([[9223372036854775807, 1]].dot([2, 0]))");
        same("print([2, 0].dot([[9223372036854775807, 1], [1, 1]]))");
        same(start + "m = m.updated(2, m[2].updated(0, 1))");
        same(start + "m = m.updated(0, m[0].updated(2, 1 / 0))");
        same(start + "m = m.updated(0, m[0].updated(1, 1 / 0))");
        same("val a = [1]\nprint(a.updated(9, 1 / 0))");
        same("var a = [1]\na = a.updated(9, 1 / 0)");
    }

    private static void text() {
        same("var s = \"\"\nvar kept: Array<String> = []\nfor i in 0 ..< 400 { s = s concat \"ab\"; if i % 150 == 0 { kept = kept.append(s) } }\n"
                + "val t = s concat \"x\"\nval u = s concat \"y\"\nprint(s.length)\nprint(t == u)\nprint(t[800])\nprint(u[800])\nprint(u[799])\nprint(kept.map((k) => k.length))\nprint(kept[1] == s[0 ..< 302])\nprint(kept.contains(s))");
        same("val s = \"a😀b\"\nprint(s.length)\nprint(s[1])\nprint(s[2])\nprint(s[1 ..< 3])\nvar t = \"\"\nfor i in 0 ..< 200 { t = t concat s }\nprint(t.length)\nprint(t[598])\nprint(t[599])");
        String codes = "native fn codes(t: String): Array<Int> = \"string.codes\"\nnative fn from(c: Array<Int>, a: Int, b: Int): String = \"string.fromCodes\"\n";
        same(codes + "val c = codes(\"aé漢😀\")\nprint(c)\nprint(codes(\"\"))\nprint(codes(\"\").append(7))\nprint(from(c, 0, 4) + from(c, 1, 3) + from(c, 0, 1) + from(c, 2, 2) + \"|\")\nprint(from(c, 1, 4).length)\nprint(from([], 0, 0) + \"|\")");
        same(codes + "print(from([97], 0, 2))");
        same(codes + "print(from([97], -1, 1))");
        same(codes + "print(from([97, 98], 2, 1))");
        same(codes + "print(from([97, 55296], 0, 1))\nprint(from([97, 55296], 0, 2))");
        same(codes + "print(from([1114111], 0, 1).length)\nprint(from([1114112], 0, 1))");
        same(codes + "print(from([-1], 0, 1))");
        same("print(\"abc\"[3])");
        same("print(\"\"[0])");
        same("val a = [1, 2, 3]\nprint(a.reversed())\nprint(a.cumsum())\nprint([1.5, 2.5].reversed())\nprint([\"a\", \"b\"].reversed())\nprint((a * 2 + a) / 2 % 3)\nprint(10 - (a - 1))\nprint(12 / a)\nprint(a)");
        same("print([2147483647, 1] + 1)");
        same("print([9223372036854775807, 1] + 1)");
        same("print([-9223372036854775807, 1] - 2)");
        same("print([4294967296, 1] * 4294967296)");
        same("print([65536, 1] * 65536)");
        same("print([1, 2] / [1, 0])");
        same("print([5, 6] % 0)");
        same("print([2147483647, 1].cumsum())");
        same("print([9223372036854775807, 1].cumsum())");
        same("print([-9223372036854775807 - 1, 1] / -1)");
    }

    /** The message agrees, though the place may be the element instead of its index. */
    private static void fails(String source, String message) {
        for (String output : List.of(tree(SourceParser.parse(source)), compiled(SourceParser.parse(source), false),
                compiled(SourceParser.parse(source), true))) {
            if (!output.startsWith(message)) throw new AssertionError(source + "\n" + output);
        }
        checks++;
    }

    private static void closures() {
        same("fn counter(): () -> Int { var n = 0\n return () => { n += 1\n return n } }\nval c = counter()\nval d = counter()\nprint(c())\nprint(c())\nprint(d())");
        same("var fs: Array<() -> Int> = []\nfor i in 0 ..< 3 { var k = i\n val f: () -> Int = () => { k += 10\n return k }\n fs = fs.append(f) }\nfor f in fs { print(f()); print(f()) }");
        same("fn apply(f: (Int, Int) -> Int): Int = f(3, 4)\nprint(apply((a, b) => a * b))\nfn add(a: Int, b: Int): Int = a + b\nprint(apply(::add))");
        same("var total = 0.0\nval r = [1.0, 2.0].map((v) => { total += v\n return total })\nprint(r)\nprint(total)");
        same("print([3, 1, 2].map((n) => { if n == 1 { return -1 }\n return n * 2 }))\nprint([1, 2, 3, 4].reduce((a, b) => a * b))\n"
                + "print([1, 2, 3].fold(\"\", (s, n) => $\"${s}${n}\"))\nprint([1, 2, 3].any((n) => n > 2))\nprint([1, 2, 3].all((n) => n > 2))\nprint([1, 2, 3].find((n) => n > 1))");
        same("val f = (a: Int, b: Int, c: Int, d: Int) => a + b * c - d\nprint(f(1, 2, 3, 4))");
        same("var x = 1\nfn get(): Int = x\nx = 5\nprint(get())");
        same("val a = early()\nval later = 3\nfn early(): Int = later");
    }

    private static void objects() {
        same("record P(x: Double, y: Double)\nfn walk(n: Int): Double { var p = P(0.0, 1.0)\n for i in 0 ..< n { val q = p\n p = P(q.x + q.y * 0.5, q.y - q.x * 0.5) }\n return p.x }\nprint(walk(9))");
        same("record P(x: Int, y: Int)\nfn f(n: Int): P { var a = P(1, 2)\n var b = P(3, 4)\n for i in 0 ..< n { val t = a\n a = b\n b = P(t.y, t.x + a.x) }\n print(a.x + b.y)\n return b }\nprint(f(5))");
        same("record P(x: Int, y: Int)\nfn f(n: Int): Int { var a = P(1, 2)\n for i in 0 ..< n { a = P(a.y, a.x + i) }\n return a.x * 100 + a.y }\nprint(f(7))");
        same("record P(x: Int, y: Double)\nval p = P(1, 2.5)\nprint(p)\nprint(p == P(1, 2.5))\nprint(p with { x = 9 })\nprint([p, p].distinct())");
        same("interface S { fn name(): String\n fn hi(): String = \"hi \" concat this.name() }\n"
                + "abstract class A(val n: String) implements S { abstract fn legs(): Int }\n"
                + "class D(var age: Int) extends A { override fn legs(): Int = 4\n override fn name(): String = this.n\n fn grow(): Int { this.age += 1\n return this.age } }\n"
                + "val d = D(\"rex\", 3)\nprint(d.hi())\nprint(d.grow())\nprint(d.age)\nval a: A = d\nprint(a.legs())");
        same("enum E { A, B(n: Int), C(s: String, d: Double) }\nfn f(e: E): String = match e { A => \"a\"\n B(n) => $\"${n + 1}\"\n C(s, d) => $\"${s}${d}\" }\n"
                + "print(f(E.A))\nprint(f(E.B(4)))\nprint(f(E.C(\"z\", 0.5)))\nprint(E.B(4) == E.B(4))\nprint([E.A, E.B(1)])");
        same("class N(val v: Int, var next: N?)\nval a = N(1, null)\nval b = N(2, a)\nprint(b.next?.v)\nprint(a.next?.v ?: 7)\na.next ??= b\nprint(a.next == null)");
    }

    private static void generics() {
        same("fn id<T>(x: T): T = x\nprint(id(3) + 1)\nprint(id(2.5) * 2.0)\nprint(id(true) && false)\nprint(id(\"s\"))");
        same("class Box<T>(var v: T) { fn get(): T = this.v\n fn set(x: T): T { this.v = x\n return x } }\nval b = Box<Int>(4)\nb.v += 3\nprint(b.get() * 2)\nprint(b.set(9) - 1)\n"
                + "val c = Box<Array<Int>>([1, 2])\nc.v += 1\nprint(c.v)");
        same("interface Fold<T> { abstract fn join(a: T, b: T): T }\nclass Add() implements Fold<Int> { override fn join(a: Int, b: Int): Int = a + b }\n"
                + "fn all<T>(xs: Array<T>, f: Fold<T>): T { var r = xs[0]\n for i in 1 ..< xs.length { r = f.join(r, xs[i]) }\n return r }\nprint(all([1, 2, 3], Add()))");
        same("fn pick<T>(xs: Array<T>, f: (T) -> Bool): Array<T> = xs.filter(f)\nprint(pick([1, 2, 3], (n) => n > 1))\nprint(pick([1.5, 0.5], (n) => n > 1.0))");
    }

    private static void defer() {
        same("fn f(n: Int): Int { defer { print(\"out\") }\n if n > 0 { return n }\n print(\"in\")\n return 0 }\nprint(f(1))\nprint(f(0))");
        same("fn f(): Int { var x = 1\n defer { x = 2\n print(x) }\n return x }\nprint(f())");
        same("fn f(): Int { defer { print(\"a\") }\n defer { print(\"b\") }\n val z = 0\n return 1 / z }\nprint(f())");
        same("for i in 0 ..< 3 { defer { print(i) }\n if i == 1 { continue }\n print(\"body\") }");
        same("fn f(): Int { defer { val z = 0\n print(1 / z) }\n return 3 }\nprint(f())");
        same("fn f(): Int { val xs = [1]\n defer { print(xs[5]) }\n val z = 0\n return 1 / z }\nprint(f())");
    }

    private static void errors() {
        same("fn f(xs: Array<Int>): Int = xs[3]\nprint(1)\nprint(f([1]))");
        same("val xs = [1.0]\nprint(xs[-1])");
        same("val xs = [\"a\"]\nprint(xs[1])");
        same("print(\"abc\"[1])\nprint(\"abc\"[7])");
        same("assert(1 + 1 == 3)");
        same("val x: Any = 3\nprint(x is Int)\nprint(x is String)\nprint(x as String)");
        same("print([1, 2, 3].reduce((a, b) => a / (b - 2)))");
        same("val xs: Array<Int> = []\nprint(xs.max())");
    }

    private static void tasks() {
        String fib = "fn fib(n: Int): Int = n < 2 ? n : fib(n - 1) + fib(n - 2)\n";
        String spin = "fn spin(): Int {\nvar i = 0\nwhile true { i = (i + 1) % 1000 }\nreturn i\n}\n";
        String bad = "fn bad(n: Int): Int = 1 / n\n";
        same(fib + "val a = async fib(15)\nval b = async fib(16)\nprint(await a as Int)\nprint(await b as Int)\nprint(await a as Int)\nprint(a)");
        // a task sees everything as it was when it started, and changes only its own copy
        same("var g = 1\nfn up(): Int { g = g + 1\nreturn g }\nval t = async up() + up()\ng = 50\nprint(await t as Int)\nprint(g)\nprint(up())");
        same("var a = [1, 2, 3]\nval t = async a[0] + a.size()\na = a.updated(0, 99)\nval u = async a.sum()\na = a.updated(1, 7)\nprint(await t as Int)\nprint(await u as Int)\nprint(a)");
        same("fn run(): Int {\nvar a = [1, 2, 3]\nvar n = 5\nval t = async a[0] * 100 + n\na = a.updated(0, 9)\nn = n + 1\nval u = async a[0] * 100 + n\n"
                + "for i in 0 ..< 3 { a = a.updated(i, i) }\nreturn (await t as Int) * 1000 + (await u as Int)\n}\nprint(run())");
        same("var m = [[1, 2], [3, 4]]\nval t = async m[0][0] + m[1][1]\nm = m.updated(0, m[0].updated(0, 100))\nprint(await t as Int)\nprint(m)");
        same("class C(var n: Int) { fn up(): Int { this.n = this.n + 1\nreturn this.n } }\nval c = C(1)\nval d = [c, c]\nval t = async d[0].up() + d[1].up() + c.up()\n"
                + "print(await t as Int)\nprint(c.n)");
        same("class C(var n: Int) { fn later(): Int {\nval t = async this.n * 2\nthis.n = 100\nreturn await t as Int } }\nprint(C(4).later())");
        same("var n = 1\nval up: () -> Int = () => { n = n + 1\nreturn n }\nval t = async up() + up()\nprint(await t as Int)\nprint(up())\nprint(n)");
        same("record P(x: Int, s: String?)\nval t = async P(3, null)\nval p = await t as P\nprint(p)\nprint(p == P(3, null))\nval u = async P(p.x + 1, \"s\")\nprint(await u as P)");
        same("enum Shape { Dot, Box(w: Int, h: Int) }\nval t = async [Shape.Box(1, 2), Shape.Dot]\nfor s in await t as Array<Shape> { print(match s { Dot => 0, Box(w, h) => w + h }) }");
        same("val t = async [1.5, 2.5] * 2.0\nprint((await t as Array<Double>).sum())\nval u = async \"a\" + \"b\"\nprint(await u as String)\nval v = async 1 < 2\nprint(await v as Bool)\nval w = async 1.0 / 8.0\nprint(await w as Double)");
        same("var ts: Array<Task> = []\nfor i in 0 ..< 10 { ts = ts.append(async i * i) }\nvar sum = 0\nfor t in ts { sum += await t as Int }\nprint(sum)");
        same("val t = async 2\nval u = async (await t as Int) + 1\nprint(await u as Int)");
        same("fn half(n: Int): Result<Int, String> = n % 2 == 0 ? Success(n / 2) : Failure(\"odd\")\nval t = async half(5)\nprint(await t as Result<Int, String>)\nval u = async half(8)\nprint(await u as Result<Int, String>)");
        // errors
        same(bad + "val t = async bad(0)\nprint(await t as Int)");
        same(bad + "val t = async bad(0)\nprint(\"on\")");
        same(bad + "val t = async bad(1)\nval u = async bad(0)\nprint(await t as Int)");
        same("val t = async 1\nprint(await t as String)");
        same("val x: Any = async 3\nprint(await (x as Task) as Int)");
        same("val x: Any = 3\ncancel x as Task");
        same("fn f(): Int {\nval t = async 1\nreturn await t as Int }\nval t = async f()\nprint(await t as Int)");
        same("fn deep(n: Int): Int = deep(n + 1) + 1\nval t = async 1\nprint(await t as Int)\nval u = async [1, 2][5]\nprint(await u as Int)");
        same("var i = 0\nwhile i < 40 {\nval t = async 1\ni += 1 }");
        // cancelling
        same(spin + "val t = async spin()\ncancel t\nprint(\"end\")");
        // where the cancellation finds the task is a matter of time
        cancelled(spin + "val t = async spin()\ncancel t\nprint(await t as Int)", "! Task cancelled");
        same("fn spin(n: Int): Int = n == 0 ? 1 : spin(n - 1)\nfn long(): Int {\nwhile true { spin(10) }\nreturn 1 }\nval t = async long()\ncancel t\nprint(\"end\")");
        cancelled(spin + "fn tidy(): Int {\ndefer {\nvar n = 0\nfor i in 0 ..< 1000 { n += i }\nprint(n) }\nreturn spin() }\nval t = async tidy()\nvar n = 0\nfor i in 0 ..< 60000000 { n = (n + i) % 7 }\ncancel t", "499500");
        // scopes
        same(fib + "val r = taskScope as Int {\nval a = async fib(12)\nval b = async fib(13)\nyield (await a as Int) + (await b as Int) }\nprint(r)");
        same("val r = taskScope as String { yield \"x\" }\nprint(r)");
        same("val r = taskScope as Int { print(\"in\") }\nprint(r)");
        same(spin + "val r = taskScope as Int {\nval t = async spin()\nprint(\"in\") }\nprint(r)");
        same(spin + "fn f(): Int {\nval r = taskScope as Int {\nval t = async spin()\nreturn 5 }\nreturn r }\nprint(f())");
        same(spin + "for i in 0 ..< 3 {\nval r = taskScope as Int {\nval t = async spin()\nif i == 1 { break }\ncontinue }\nprint(r) }\nprint(\"end\")");
        same(spin + bad + "val r = taskScope as Int {\nval t = async spin()\nyield bad(0) }\nprint(r)");
        same(spin + bad + "val r = taskScope as Int {\nval t = async bad(0)\nval u = async spin()\nyield 1 }\nprint(r)");
        same("val r = taskScope as Int {\ndefer { print(\"out\") }\nval q = taskScope as Int { yield 2 }\nyield q + 1 }\nprint(r)");
        same("val r = taskScope as Int {\nval xs = collect as Array<Int> { for i in 0 ..< 3 { yield i } }\nyield xs.sum() }\nprint(r)");
        same(spin + bad + "val t = async spin()\ncancel t\nprint(bad(0))");
        same("fn f(): Int = taskScope as Int { yield 3 }\nval t = async f()\nprint(await t as Int)");
        // .. includes its end
        same("fn f(n: Int): Int { var t = 0\nfor i in 0 .. n { if i == 3 { continue }\nt += i }\nreturn t }\nprint([f(-1), f(0), f(9)])\nval xs = [1, 2, 3, 4]\nval r = 1 .. 2\n"
                + "print(xs[r])\nprint(xs[0 .. xs.length - 1])\nprint(2 in r)\nprint(3 in 1 .. 2)\nprint(3 in 1 .. 3)\nfor i in 0 .. xs.length - 1 { print(xs[i]) }\nfn g(n: Int): IntRange = 0 .. n\nprint(g(4))");
        same("fn last(): Int = 2147483647\nfor i in 2147483645 .. last() - 1 { print(i) }\nfor i in last() - 2 .. last() { print(i) }");
        same("fn last(): Int = 9223372036854775807\nfor i in 9223372036854775805 .. last() - 1 { print(i) }\nfor i in 0 .. last() { print(i) }");
        same("val xs = [1, 2]\nfor i in 0 .. xs.length { print(xs[i]) }");
        // += on texts, in a variable, a captured one, a field and with a value that changes the variable
        same("fn f(n: Int): String { var s = \"\"\nval add: (Int) -> String = (i: Int) => { s += i.toString() + \",\"\nreturn s }\nfor i in 0 ..< n { add(i) }\ns += s\nreturn s }\nprint(f(4))\n"
                + "var g = \"あ\"\nfn grow(): String { g += \"!\"\nreturn g }\ng += grow()\nprint(g)\nprint(grow())\nclass C(var t: String) { }\nval c = C(\"\")\nfor i in 0 ..< 300 { c.t += \"ab\" }\nprint(c.t.length())");
        same("var s = \"x\".repeat(1000)\nfor i in 0 ..< 20 { s += s }\nprint(s.length())");
    }

    private static void cancelled(String source, String expected) {
        if (collected != null) {
            collected.add(source);
            beginnings.put(source, expected);
            return;
        }
        for (boolean translate : new boolean[] {false, true}) {
            String output = compiled(SourceParser.parse(source), translate);
            if (!output.startsWith(expected)) throw new AssertionError(source + "\n" + output);
        }
        checks++;
    }

    private static void defaults() {
        same("fn f(a: Int, b: Int = a + 1, c: Double = b.toDouble() / 2.0): Double = (a * 100 + b * 10).toDouble() + c\n"
                + "print(f(3)); print(f(3, 1)); print(f(3, c = 0.5)); print(f(a = 1, b = 2, c = 3.0))");
        // the caller has variables and parameters of the same name
        same("fn f(a: Int, b: Int = a + 1): Int { if a == 0 { return b }; return f(a - 1) * 10 + b }\nval a = 7\nprint(f(3)); print(f(a, a))");
        same("fn g(xs: Array<Int>, each: (Int) -> Int = (x: Int) => x + xs[0]): Array<Int> = xs.map(each)\nprint(g([5, 6]))");
        same("fn first<T>(a: T, b: T = a): Array<T> = [a, b]\nprint(first(3)); print(first(\"x\", \"y\"))");
        same("fn f(a: Int, b: Int = 10 / a): Int = b\nprint(f(5)); print(f(0))");
    }

    /** Checks that look at type arguments, for which generic code is compiled once per type. */
    private static void typeArguments() {
        same("record Box<T>(value: T)\n"
                + "val b: Any = Box<Int>(1)\n"
                + "print(b is Box<Int>); print(b is Box<String>); print(b is Box<Any>); print(b is Box<Int?>)\n"
                + "print((b as Box<Int>).value + 1)\n"
                + "print(b as Box<String>)");
        same("fn has<T>(x: Any): Bool = x is T\n"
                + "fn get<T>(x: Any): T = x as T\n"
                + "print(has<Int>(1)); print(has<Int>(\"a\")); print(has<String>(\"a\")); print(has<Array<Int>>([1, 2])); print(has<Array<Int>>([1 as Any, \"a\" as Any]))\n"
                + "print(get<Int>(4) + 1); print(get<Double>(1.5) * 2.0)\n"
                + "print(get<String>(1))");
        same("record Box<T>(value: T)\n"
                + "fn wrap<T>(x: T): Any = Box(x)\n"
                + "fn deep<T>(x: T): Any = wrap<Box<T>>(Box<T>(x))\n"
                + "print(wrap(1) is Box<Int>); print(wrap(\"a\") is Box<Int>); print(deep(1.5) is Box<Box<Double>>); print(deep(1.5) is Box<Box<Int>>)\n"
                + "print(wrap(1) == wrap(1)); print(deep(true))");
        same("record Box<T>(value: T)\n"
                + "val a = Box<Int>(1)\n"
                + "val b: Box<Any> = Box<Any>(1)\n"
                + "val all: Array<Any> = [a, b, Box<String>(\"x\")]\n"
                + "print(all.contains(Box<Any>(\"x\"))); print((a as Any) == (b as Any))\n"
                + "for x in all { print(x is Box<Int>) }\n"
                + "print(all is Array<Any>); print([a] as Any is Array<Box<Int>>); print([a, a] as Any is Array<Box<Any>>)");
        same("enum Opt<T> { None, Some(value: T) }\n"
                + "val n: Any = Opt<Int>.None\n"
                + "val s: Any = Opt<Int>.Some(3)\n"
                + "print(n is Opt<Int>); print(n is Opt<String>); print(s is Opt<Int>); print(s is Opt<Any>)\n"
                + "print(n == (Opt<Int>.None as Any)); print(s == (Opt<Int>.Some(3) as Any)); print(s == n)\n"
                + "val o = s as Opt<Int>\n"
                + "print(match o { None => 0, Some(v) => v + 1 }); print(n); print(s)\n"
                + "print((n as Opt<String>))");
        same("class Cell<T>(var value: T) {\n"
                + "  fn put(x: T): Unit { this.value = x }\n"
                + "  fn same(x: Any): Bool = x is T\n"
                + "  fn copy(): Cell<T> = Cell<T>(this.value)\n"
                + "  fn pair<U>(other: U): Any = Pair<T, U>(this.value, other)\n"
                + "  fn is2<U>(x: Any): Bool = x is Pair<T, U>\n"
                + "}\n"
                + "record Pair<A, B>(first: A, second: B)\n"
                + "val c = Cell<Int>(3)\n"
                + "print(c.same(1)); print(c.same(\"a\")); print((c.copy() as Any) is Cell<Int>); print((c.copy() as Any) is Cell<String>)\n"
                + "val p = c.pair(\"x\")\n"
                + "print(p is Pair<Int, String>); print(p is Pair<String, Int>); print(c.is2<String>(p)); print(c.is2<Int>(p)); print(p)\n"
                + "print(Cell<String>(\"s\").same(\"a\"))");
        same("abstract class Animal<T>(val food: T) { fn eats(x: Any): Bool = x is T\n"
                + " abstract fn name(): String }\n"
                + "class Dog(var n: Int) extends Animal<Int> { override fn name(): String = \"dog\" }\n"
                + "class Any2<T>(val it: T) extends Animal<Array<T>> { override fn name(): String = \"any\" }\n"
                + "val d: Any = Dog(1, 2)\n"
                + "val a: Any = Any2<String>([\"p\"], \"q\")\n"
                + "print(d is Animal<Int>); print(d is Animal<String>); print(a is Animal<Array<String>>); print(a is Animal<String>); print(a is Any2<String>); print(a is Any2<Int>)\n"
                + "print((d as Animal<Int>).eats(3)); print((a as Animal<Array<String>>).eats([\"z\"])); print((a as Animal<Array<String>>).eats([1])); print((a as Animal<Array<String>>).name())");
        same("interface Source<out T> { fn get(): T\n"
                + " fn holds(x: Any): Bool = x is T\n"
                + " fn also<U>(x: U): Any = Two<T, U>(this.get(), x) }\n"
                + "record Two<A, B>(a: A, b: B)\n"
                + "class Fixed(val n: Int) implements Source<Int> { override fn get(): Int = this.n }\n"
                + "record Text<T>(s: T) implements Source<T> { override fn get(): T = this.s }\n"
                + "val s: Source<Any> = Fixed(4)\n"
                + "val t: Source<Any> = Text<String>(\"x\")\n"
                + "print((s as Any) is Source<Int>); print((s as Any) is Source<String>); print((s as Any) is Source<Any>); print((t as Any) is Source<Any>); print((t as Any) is Source<Int>)\n"
                + "print(s.holds(1)); print(s.holds(\"a\")); print(t.holds(\"a\")); print(s.get())\n"
                + "print(s.also(\"q\") is Two<Int, String>); print(s.also(\"q\") is Two<Any, String>); print(t.also(1) is Two<String, Int>)\n"
                + "val f: Any = ::s.get\n"
                + "print(f is () -> Int); print(f is () -> String); print(f is () -> Any); print((f as () -> Any)())");
        same("fun interface Mapper<T> { fn apply(value: T): T\n"
                + " fn twice(value: T): T = this.apply(this.apply(value))\n"
                + " fn knows(x: Any): Bool = x is T }\n"
                + "val m = Mapper<Int> { (v) => v + 1 }\n"
                + "print((m as Any) is Mapper<Int>); print((m as Any) is Mapper<String>); print(m.twice(3)); print(m.knows(1)); print(m.knows(\"a\"))\n"
                + "fn make<T>(x: T): Mapper<T> = Mapper<T> { (v) => x }\n"
                + "print((make(\"s\") as Any) is Mapper<String>); print(make(1).apply(5)); print(make(\"s\").knows(\"q\"))");
        same("record Out<out T>(value: T, n: Int)\n"
                + "val o: Out<Any> = Out<Int>(1, 2)\n"
                + "print((o with { n = 5 }) as Any is Out<Int>)\n"
                + "print((o with { value = 7 }) as Any is Out<Int>)\n"
                + "print((o as Any) is Out<Any>); print((o as Any) is Out<String>)\n"
                + "print(o with { value = \"s\" })");
        same("record Out<out T>(value: T, n: Int)\n"
                + "val o: Out<Any> = Out<Any>(1, 2)\n"
                + "print(o with { value = \"s\" })\n"
                + "val p: Out<Any> = Out<Int>(1, 2)\n"
                + "print(p with { value = 3, n = 4 })\n"
                + "print(p with { value = \"s\" })");
        same("val f: Any = (n: Int) => n + 1\n"
                + "print(f is (Int) -> Int); print(f is (String) -> Int); print(f is (Int) -> Any); print(f is (Any) -> Int); print(f is Int)\n"
                + "val g = f as (Int) -> Int\n"
                + "print(g(2))\n"
                + "print(f as (String) -> Int)");
        same("fn add(a: Int, b: Int): Int = a + b\n"
                + "fn pick<T>(f: (T) -> T): Any = f\n"
                + "class C<T>(val x: T) { fn get(): T = this.x\n"
                + " fn both<U>(u: U): Array<Any> = [this.x as Any, u as Any] }\n"
                + "val f: Any = ::add\n"
                + "print(f is (Int, Int) -> Int); print(f is (Int) -> Int)\n"
                + "print(pick<String>((s) => s + \"!\") is (String) -> String); print(pick<String>((s) => s) is (Int) -> Int)\n"
                + "val c = C<Double>(1.5)\n"
                + "val g: Any = ::c.get\n"
                + "print(g is () -> Double); print(g is () -> Int); print((g as () -> Double)() + 1.0)\n"
                + "val h: Any = ::C<Int>.get\n"
                + "print(h is (C<Int>) -> Int); print(h is (C<Double>) -> Int); print((h as (C<Int>) -> Int)(C<Int>(9)))\n"
                + "val k: Any = ::c.both<Int>\n"
                + "print(k is (Int) -> Array<Any>); print((k as (Int) -> Array<Any>)(3))\n"
                + "val q: C<Double>? = null\n"
                + "print((::q?.get as Any?) == null)");
        same("record Box<T>(value: T)\n"
                + "fn later<T>(x: T): Task = async Box<T>(x)\n"
                + "val t = later(3)\n"
                + "val r = await t as Box<Int>\n"
                + "print(r.value + 1)\n"
                + "val u = async (await later(\"a\") as Box<String>).value\n"
                + "print(await u as String)\n"
                + "print(await later(\"a\") as Box<Int>)");
        same("record Box<T>(value: T)\n"
                + "fn try1<T>(x: Any): Result<T, String> = if x is T then Success(x as T) else Failure(\"no\")\n"
                + "print(try1<Int>(1)); print(try1<Box<Int>>(Box(\"a\"))); print(try1<Box<String>>(Box(\"a\")))\n"
                + "val r: Any = try1<Int>(1)\n"
                + "print(r is Result<Int, String>); print(r is Result<String, String>)");
        same("record Box<T>(value: T)\n"
                + "fn count<T>(xs: Array<Any>): Int { var n = 0\n"
                + " for x in xs { if x is Box<T> { n = n + 1 } }\n"
                + " return n }\n"
                + "val xs: Array<Any> = [Box(1) as Any, Box(\"a\") as Any, Box(2) as Any, 3 as Any, Box([1]) as Any]\n"
                + "print(count<Int>(xs)); print(count<String>(xs)); print(count<Array<Int>>(xs)); print(count<Bool>(xs))\n"
                + "print(xs.filter((x) => x is Box<Int>)); print(xs.map((x) => x is Box<String>))\n"
                + "val mk = xs.map((x) => Box(x))\n"
                + "print((mk[0] as Any) is Box<Any>)");
        same("record Box<T>(value: T)\n"
                + "fn inner<T>(x: T, make: (T) -> Any = (y) => Box<T>(y), again: Any = make(x)): Any = again\n"
                + "print(inner(1) is Box<Int>); print(inner(\"a\") is Box<Int>); print(inner(\"a\", (y) => 1))");
        same("record Node<T>(value: T, next: Node<T>?)\n"
                + "fn build<T>(x: T, n: Int): Node<T>? { if n == 0 { return null }\n"
                + " return Node<T>(x, build<T>(x, n - 1)) }\n"
                + "val l: Any? = build(\"a\", 3)\n"
                + "print(l is Node<String>); print(l is Node<Int>); print(l is Node<Int>?); print(l == build(\"a\", 3)); print(l)");
        same("fn id<T>(x: Any?): T? = x as T?\n"
                + "print(id<Int>(3)); print(id<String>(\"a\")); print(id<Int>(\"a\"))");
        same("class Bag<T>(var items: Array<T>) {\n"
                + "  fn finder(): (Any) -> Bool = (x: Any) => x is T && this.items.size() > 0\n"
                + "  fn all(xs: Array<Any>): Array<Bool> = xs.map((x) => x is T)\n"
                + "  fn nested(): () -> (Any) -> Bool { return () => (x: Any) => x is Array<T> }\n"
                + "}\n"
                + "val b = Bag<String>([\"a\"])\n"
                + "print(b.finder()(\"q\")); print(b.finder()(1)); print(b.all([1 as Any, \"z\" as Any])); print(b.nested()()([\"q\"])); print(b.nested()()([1]))\n"
                + "val i = Bag<Int>([1])\n"
                + "print(i.finder()(\"q\")); print(i.finder()(1)); print(i.all([1 as Any, \"z\" as Any]))");
        same("enum Tree<T> { Leaf, Fork(left: Tree<T>, value: T, right: Tree<T>) }\n"
                + "fn put<T>(t: Tree<T>, x: T, less: (T, T) -> Bool): Tree<T> = match t {\n"
                + "  Leaf => Tree<T>.Fork(Tree<T>.Leaf, x, Tree<T>.Leaf)\n"
                + "  Fork(l, v, r) => if less(x, v) then Tree<T>.Fork(put(l, x, less), v, r) else Tree<T>.Fork(l, v, put(r, x, less))\n"
                + "}\n"
                + "var t = Tree<Int>.Leaf\n"
                + "for x in [3, 1, 2] { t = put(t, x, (a, b) => a < b) }\n"
                + "print(t); print((t as Any) is Tree<Int>); print((t as Any) is Tree<String>)\n"
                + "val u: Any = match t { Leaf => 0, Fork(l, v, r) => v }\n"
                + "print(u is Int)");
        same("interface Sink<in T> { fn takes(x: T): String }\n"
                + "class Show<T>(val name: String) implements Sink<T> { override fn takes(x: T): String = this.name\n"
                + "  fn mine(x: Any): Bool = x is T }\n"
                + "val s: Sink<Int> = Show<Any>(\"any\")\n"
                + "print(s.takes(3)); print((s as Any) is Sink<Int>); print((s as Any) is Sink<Any>); print((s as Any) is Show<Any>); print((s as Any) is Show<Int>)\n"
                + "val f: Any = ::s.takes\n"
                + "print(f is (Int) -> String); print(f is (Any) -> String); print(f is (String) -> String)");
        same("record Out<out T>(value: T) { fn holds(x: Any): Bool = x is T\n"
                + "  fn swap<U>(u: U): Any = Out<U>(u) }\n"
                + "fn show(o: Out<Any>): Any = ::o.holds\n"
                + "val o = Out<Int>(3)\n"
                + "print(o.holds(3)); print(o.holds(\"s\")); print((show(o) as (Any) -> Bool)(4)); print((show(Out(\"s\")) as (Any) -> Bool)(4)); print(o.swap(\"t\") is Out<String>); print(o.swap(\"t\") is Out<Int>)");
        same("fn kind<T: Any>(x: T): String { val a: Any = x\n"
                + " if a is T { return \"same\" }\n"
                + " return \"other\" }\n"
                + "fn call<T>(f: () -> T, x: Any): Bool { val r = f()\n"
                + " return x is T }\n"
                + "print(kind(1)); print(kind([1.5])); print(call(() => 3, 4)); print(call(() => \"a\", 4)); print(call(() => (n: Int) => n, 4)); print(call(() => (n: Int) => n, (n: Int) => 2))");
        same("record Box<T>(value: T)\n"
                + "fn grow<T>(x: T, n: Int): Any = if n == 0 then x as Any else grow<Array<T>>([x], n - 1)\n"
                + "fn stay<T>(x: Any, n: Int): Bool = if n == 0 then x is Box<T> else stay<T>(x, n - 1)\n"
                + "print(stay<Int>(Box(1), 5)); print(stay<Int>(Box(\"a\"), 5))");
        same("fn sum<T: Any>(xs: Array<T>, f: (T) -> Int): Int { var s = 0\n"
                + " for x in xs { s = s + f(x) }\n"
                + " return s }\n"
                + "record Pair<A, B>(a: A, b: B)\n"
                + "fn swap<A, B>(p: Pair<A, B>): Pair<B, A> = Pair(p.b, p.a)\n"
                + "val p = swap(Pair(1, \"x\"))\n"
                + "print((p as Any) is Pair<String, Int>); print((swap(p) as Any) is Pair<Int, String>); print(sum([Pair(1, 2), Pair(3, 4)], (q: Pair<Int, Int>) => q.a * q.b))\n"
                + "print((p with { b = 9 }) as Any is Pair<String, Int>); print(p with { b = 9 })");
        same("class Counter<T: Any>(var n: Int) { fn job(x: T): Task = async this.next(x)\n"
                + " fn next(x: T): Any { this.n = this.n + 1\n"
                + " return x } }\n"
                + "val c = Counter<String>(0)\n"
                + "print(await c.job(\"a\") as String); print(c.n)\n"
                + "fn wait<T>(t: Task): T = await t as T\n"
                + "print(wait<Int>(async 1 + 1)); print(wait<Array<Int>>(async [1, 2]))\n"
                + "print(wait<String>(async 1))");
        same("record Box<T>(value: T)\n"
                + "fn text<T>(r: Result<T, Box<T>>): Any = match r { Success(v) => Box(v), Failure(e) => e }\n"
                + "fn first<T>(r: Result<T, Box<T>>): T = match r { Success(v) => v, Failure(e) => e.value }\n"
                + "val a: Result<Int, Box<Int>> = Success(1)\n"
                + "val b: Result<Int, Box<Int>> = Failure(Box(2))\n"
                + "print(text(a) is Box<Int>); print(text(b) is Box<String>); print(first(a) + first(b)); print(text(b))\n"
                + "print((a as Any) is Result<Int, Box<Int>>); print((b as Any) is Result<Int, Box<String>>); print(a.map((x) => Box(x))); print((a.map((x) => Box(x)) as Any) is Result<Box<Int>, Box<Int>>)");
    }

    private static void characters() {
        same("print('a')\nprint(['0', '漢', '😀', ' ', '\"', '\\n', '\\'', '\\\\', '$', '{'])\nprint('z' - 'a' + 1)\nval c = 'b'\nprint(c >= 'a' && c <= 'z')\nprint($\"${'\"'} ${'}'} ${'{' + 1} ${'\\''} ${\"'\"} it's ${\"it's\"}\")\nprint(-'a')\nprint('a'.toString())");
        same("fn kind(c: Int): String = c >= '0' && c <= '9' ? \"digit\" : \"other\"\nprint(kind('7') + kind('x'))");
    }

    /** A var that is assigned again keeps what a check told until then. */
    private static void narrowing() {
        same("var a: Array<Int>? = [1]\nif a != null { a = a.append(2) }\nprint(a)");
        same("fn f(n: Int): Array<Int>? {\n    var a: Array<Int>? = null\n    for i in 0 ..< n {\n        if i == 0 { a = [1] } else if a != null { a = a.append(i) }\n    }\n    return a\n}\nprint(f(0))\nprint(f(4))");
        same("class Item(val n: Int, var next: Item?) { }\nvar at: Item? = Item(1, Item(2, Item(3, null)))\nvar total = 0\nwhile at != null {\n    total += at.n\n    at = at.next\n}\nprint(total)\nprint(at == null)");
        same("fn f(x: Int?): Int {\n    var n = x\n    if n == null { return -1 }\n    val twice = n * 2\n    n = null\n    if n == null { return twice }\n    return 0\n}\nprint(f(null))\nprint(f(4))");
        same("fn f(x: Int?): Int {\n    var n = x\n    var sum = 0\n    while true {\n        if n == null { break }\n        sum += n\n        if n > 3 { n = null } else { n = n + 1 }\n    }\n    return sum\n}\nprint(f(1))\nprint(f(null))");
        same("fn f(x: Any): String {\n    var v = x\n    if v is Int {\n        val n = v + 1\n        v = \"text \" + n.toString()\n    }\n    if v is String { v = v + \"!\"\n        return \"done\" }\n    return \"no\"\n}\nprint(f(1))\nprint(f(true))");
        same("fn f(x: String?): Int {\n    var s = x\n    if s != null && s.length() > 1 {\n        s = s + \"a\"\n        s = null\n        return 1\n    }\n    return 0\n}\nprint(f(\"ab\"))\nprint(f(null))");
        same("fn f(x: Array<Int>?): Int {\n    var a = x\n    var sum = 0\n    if a != null {\n        for n in a { a = [n]\n sum += n }\n    }\n    return sum\n}\nprint(f([1, 2]))\nprint(f(null))");
        same("enum E { A, B }\nfn f(e: E, x: Int?): Int {\n    var n = x\n    if n == null { return 0 }\n    match e { A => n = null, B => return n + 1 }\n    if n == null { return 5 }\n    return n\n}\nprint(f(E.A, 1))\nprint(f(E.B, 1))");
    }

    /** What the type checker in Lunet needed and the one in Java did not know. */
    private static void inferred() {
        same("fn f(a: Int?): Int = if a == null then 0 else a\nfn g(a: Int?): Int = a != null ? a + 1 : -1\nfn h(a: Any): Int = a is Int ? a : 0\n"
                + "print(f(null) + f(2))\nprint(g(null) + g(2))\nprint(h(\"x\") + h(3))");
        same("fn f(a: Int): Result<Bool, String> { if a > 2 { return Failure(\"big\") }; return Success(a > 0) }\n"
                + "fn g(a: Int): Result<Int, String> { if f(a)? { return Success(1) }; var n = 0\nwhile f(n)? { n += 1 }; return Success(n) }\n"
                + "print(g(1))\nprint(g(0))\nprint(g(3))");
        same("fn twice(a: Int): Int = a * 2\nfn id<T>(a: T): T = a\nfun interface F<T> { fn run(a: T): T }\nval f = F<Int> { (a) => a + 1 }\n"
                + "print(id([1, 2].map(::twice)))\nprint(id(f.run(1)))");
        same("fn f(a: Bool, b: Int?): Int = (a ? 1 : b) ?: 7\nfn id<T>(a: T): T = a\nprint(f(true, null) + f(false, null))\n"
                + "val n: Int? = null\nprint(id(true ? n : 1) ?: 5)");
    }

    private static void matchStatements() {
        same("enum Shape { Circle(r: Int), Box(w: Int, h: Int), Empty }\nfn show(s: Shape) {\n    match s {\n        Circle(r) => print(r * 3)\n        Box(w, h) => {\n            val area = w * h\n            print(area)\n        }\n        Empty => print(\"empty\")\n    }\n}\nshow(Shape.Circle(2))\nshow(Shape.Box(3, 4))\nshow(Shape.Empty)\nfn area(s: Shape): Int {\n    match s {\n        Circle(r) => return r * r * 3\n        Box(w, h) => { return w * h }\n        else => return 0\n    }\n}\nprint(area(Shape.Circle(2)) + area(Shape.Box(2, 5)) + area(Shape.Empty))");
        same("fn half(n: Int): Result<Int, String> = n % 2 == 0 ? Success(n / 2) : Failure(\"odd \" + n.toString())\nvar total = 0\nfor i in 0 ..< 6 {\n    match half(i) {\n        Success(v) => total += v\n        Failure(e) => { if i == 5 { break } else { continue } }\n    }\n    print(i)\n}\nprint(total)\nmatch half(3) { Success(v) => print(v), Failure(e) => print(e) }\nmatch half(3) { Failure(e) => print(e), else => print(\"fine\") }\nmatch half(4) { Failure(e) => print(e), else => { print(\"fine\") } }\nmatch half(4) { Success => print(\"yes\"), Failure => { } }\nfn twice(n: Int): Result<Int, String> {\n    match half(n) {\n        Success(v) => { val again = half(v)?\n            return Success(again) }\n        Failure(e) => return Failure(e + \"!\")\n    }\n}\nprint(twice(8))\nprint(twice(6))\nprint(twice(3))");
        same("enum Option<T> { Some(value: T), None }\nfn show<T>(o: Option<T>) {\n    match o {\n        Some(v) => print(v)\n        None => { }\n    }\n}\nshow(Option<Int>.Some(4))\nshow(Option<String>.Some(\"x\"))\nshow(Option<Double>.None)\nfn unit(o: Option<Int>) { match o { Some(v) => { if v > 1 { return }\n    print(\"small\") }, None => return, } \n    print(\"end\") }\nunit(Option<Int>.Some(1))\nunit(Option<Int>.Some(2))\nunit(Option<Int>.None)");
        same("enum Op { Add(n: Int), Stop }\nvar fs: Array<() -> Int> = []\nfor op in [Op.Add(1), Op.Add(2), Op.Stop] {\n    match op {\n        Add(n) => { defer { print(\"leaving \" + n.toString()) }\n            fs = fs.append(() => n * 10) }\n        Stop => fs = fs.append(() => 0)\n    }\n}\nprint(fs.map((f) => f()))\nmatch Op.Add(1 / 0) { Add(n) => print(n), Stop => print(0) }");
    }

    private static void limits() throws Exception {
        // a function whose jumps are too long for the short form
        StringBuilder large = new StringBuilder("var a = 0\nfor i in 0 ..< 2 {\n");
        for (int i = 0; i < 1500; i++) large.append("a = (a + ").append(i).append(") % 1000\n");
        same(large.append("}\nprint(a)").toString());
        // one that does not fit into a JVM method at all
        StringBuilder huge = new StringBuilder("var a = 0\n");
        for (int i = 0; i < 6000; i++) huge.append("a = (a + ").append(i).append(") % 1000\n");
        same(huge.append("print(a)").toString());
        if (collected != null) return;
        String endless = "fn f(n: Int): Int = f(n + 1) + 1\nprint(f(0))";
        for (boolean translate : new boolean[] {false, true}) {
            String output = compiled(SourceParser.parse(endless), translate);
            if (!output.startsWith("! Evaluation depth limit exceeded")) throw new AssertionError(output);
        }
        checks++;
        Path file = Files.createTempFile("lunet", ".lnc");
        try {
            VmCompiler.compile(SourceParser.parse("print([1, 2].map((n) => n * 2))"), natives()).write(file);
            byte[] bytes = Files.readAllBytes(file);
            for (int i = 0; i < bytes.length; i += 5) {
                byte[] damaged = bytes.clone();
                damaged[i] ^= 0x55;
                Files.write(file, damaged);
                try {
                    VmProgram.read(file);
                } catch (RuntimeError expected) {
                    // refused; anything else would escape
                }
            }
        } finally {
            Files.delete(file);
        }
        checks++;
    }

    static void same(String source) {
        if (collected != null) {
            collected.add(source);
            return;
        }
        String expected = tree(SourceParser.parse(source));
        for (boolean translate : new boolean[] {false, true}) {
            String actual = compiled(SourceParser.parse(source), translate);
            if (!actual.equals(expected)) {
                String shown = source.length() > 2000 ? source.substring(0, 200) + "…" : source;
                throw new AssertionError((translate ? "JVM" : "VM") + " differs for\n" + shown + "\n--- tree\n" + expected
                        + "\n--- compiled\n" + actual);
            }
        }
        checks++;
    }

    private static NativeLibrary natives() { return NativeLibrary.standard(); }

    static String tree(Node file) {
        List<String> printed = new ArrayList<>();
        try {
            new Interpreter(10_000_000, Interpreter.MAX_DEPTH, printed::add).withNatives(natives()).executeFile(file);
        } catch (RuntimeError error) {
            printed.add("! " + error.describe());
        }
        return String.join("\n", printed);
    }

    /** Goes through a file, so that saving and loading are covered as well. */
    private static String compiled(Node file, boolean translate) {
        List<String> printed = new ArrayList<>();
        try {
            Path saved = Files.createTempFile("lunet", ".lnc");
            VmProgram program;
            try {
                VmCompiler.compile(file, natives()).write(saved);
                program = VmProgram.read(saved);
            } finally {
                Files.delete(saved);
            }
            VmRuntime.run(program, natives(), printed::add, translate);
        } catch (RuntimeError error) {
            printed.add("! " + error.describe());
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        } catch (VmCompiler.Unsupported reason) {
            throw reason;
        } catch (RuntimeException | LinkageError error) {
            StringWriter trace = new StringWriter();
            error.printStackTrace(new java.io.PrintWriter(trace));
            printed.add("crash " + trace);
        }
        return String.join("\n", printed);
    }
}
