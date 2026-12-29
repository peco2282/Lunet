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

        // type rules are not checked before running; these are the runtime's checks
        fails("val a = 1 + \"x\"", "Expected Int");
        fails("val a: Int = \"x\"", "");
        fails("if 1 { print(1) }", "");
        fails("val a = 1 / 0", "Division by zero");
        fails("val a = 2147483647 + 1", "Int overflow");
        fails("fn f(a: Int): Int = a\nval r = f()", "argument count");
        fails("fn f(): Int { }\nval r = f()", "without return");
        fails("while true { }", "");
        System.out.println("PASS SourceParser " + checks);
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
