import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lunet.runtime.Interpreter;
import lunet.runtime.NativeLibrary;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;
import lunet.runtime.VmRuntime;

/** importされたファイルの関数や型が使う、ファイル直下のvalを、構文木と命令列の実行で確かめます。 */
public final class ImportedConstantRuntimeTest {
    private static int checks;

    public static void main(String[] args) throws IOException {
        prints("5\n[1, 2, 3]\n7", Map.of(
                "main.ln", "import \"lib.ln\"\nprint(five())\nprint(table())\nprint(Box(2).sum())",
                "lib.ln", "val five = 2 + 3\nval items = [1, 2, 3]\nfn five(): Int = five\nfn table(): Array<Int> = items\nrecord Box(n: Int) { fn sum(): Int = this.n + five }"));
        // one val may use another one, a function and what its file imports; nothing else there is executed
        prints("low\nready\n12", Map.of(
                "main.ln", "import \"a.ln\"\nprint(\"ready\")\nprint(value())",
                "a.ln", "import \"b.ln\"\nprint(\"never\")\nval unused = 1 / 0\nval base = low()\nval twice = base * 2\nfn value(): Int = twice",
                "b.ln", "val six = noisy()\nfn low(): Int = six\nfn noisy(): Int { print(\"low\")\n return 6 }"));
        // both files have a val of the same name, and the entry file has one too
        prints("1\n2\n3", Map.of(
                "main.ln", "import \"a.ln\"\nimport \"b.ln\"\nval n = 3\nprint(a())\nprint(b())\nprint(n)",
                "a.ln", "val n = 1\nfn a(): Int = n", "b.ln", "val n = 2\nfn b(): Int = n"));
        // lambdas, defaults and tasks see them as well
        prints("[2, 3]\n1\n1", Map.of(
                "main.ln", "import \"a.ln\"\nprint(shift([1, 2]))\nprint(plain())\nval t = async plain()\nprint(await t as Int)",
                "a.ln", "val one = 1\nfn shift(a: Array<Int>): Array<Int> = a.map((x) => x + one)\nfn plain(n: Int = one): Int = n"));
        // files that import each other: a val that is needed too early is an error
        prints("4", Map.of("main.ln", "import \"a.ln\"\nprint(a())",
                "a.ln", "import \"b.ln\"\nval two = 2\nfn a(): Int = two * b()", "b.ln", "import \"a.ln\"\nval other = 2\nfn b(): Int = other"));
        prints("! Variable is not initialized: two", Map.of("main.ln", "import \"a.ln\"\nprint(a())",
                "a.ln", "import \"b.ln\"\nval two = 2\nfn a(): Int = two * b()\nfn early(): Int = two", "b.ln", "import \"a.ln\"\nval other = early()\nfn b(): Int = other"));
        prints("! Division by zero\n  at a.ln:1:11", Map.of("main.ln", "import \"a.ln\"\nprint(a())", "a.ln", "val a = 1 / 0\nfn a(): Int = a"));
        fails("Imported declarations cannot use a top-level var: n", Map.of("main.ln", "import \"a.ln\"\nprint(a())", "a.ln", "var n = 1\nfn a(): Int = n"));
        fails("Imported declarations cannot use a top-level var: n", Map.of("main.ln", "import \"a.ln\"\nprint(a())", "a.ln", "var n = 1\nval m = n\nfn a(): Int = m"));
        // the entry file sees the vals as well, but no var and nothing private
        prints("1\n3", Map.of("main.ln", "import \"a.ln\"\nprint(n)\nfn f(): Int = m\nprint(f())", "a.ln", "val n = 1\nval m = n + 2\nval unused = 1 / 0"));
        prints("1\n5", Map.of("main.ln", "import \"a.ln\" as a\nval n = 5\nprint(a.n)\nprint(n)", "a.ln", "val n = 1"));
        fails("Unknown variable: n", Map.of("main.ln", "import \"a.ln\"\nprint(n)", "a.ln", "var n = 1"));
        fails("'n' is private in a.ln", Map.of("main.ln", "import \"a.ln\"\nprint(n)", "a.ln", "private val n = 1"));
        fails("An imported File cannot use the variables of the File that runs: n", Map.of(
                "main.ln", "import \"a.ln\"\nval n = 1\nprint(a())", "a.ln", "import \"main.ln\"\nfn a(): Int = n"));
        System.out.println("Imported constants: " + checks + " checks");
    }

    private static void prints(String expected, Map<String, String> files) throws IOException {
        for (boolean compiled : List.of(false, true)) {
            String actual = run(files, compiled);
            // the place of an error is only looked at where the test gives it
            if (!(expected.contains("! ") ? actual.startsWith(expected) : actual.equals(expected))) {
                throw new AssertionError((compiled ? "VM" : "tree") + " gives\n" + actual + "\ninstead of\n" + expected);
            }
            checks++;
        }
    }

    private static void fails(String message, Map<String, String> files) throws IOException {
        for (boolean compiled : List.of(false, true)) {
            String actual = run(files, compiled);
            if (!actual.startsWith("! ") || !actual.contains(message)) throw new AssertionError(actual + "\ninstead of " + message);
            checks++;
        }
    }

    private static String run(Map<String, String> files, boolean compiled) throws IOException {
        Path folder = Files.createTempDirectory("lunet-import");
        List<String> output = new ArrayList<>();
        try {
            for (var file : files.entrySet()) Files.writeString(folder.resolve(file.getKey()), file.getValue());
            var file = SourceParser.load(folder.resolve("main.ln"));
            NativeLibrary natives = NativeLibrary.standard();
            if (compiled) VmRuntime.run(VmCompiler.compile(file, natives), natives, output::add, true);
            else new Interpreter(1_000_000, 128, output::add).executeFile(file);
        } catch (RuntimeError error) {
            output.add("! " + error.describe());
        } finally {
            for (String name : files.keySet()) Files.deleteIfExists(folder.resolve(name));
            Files.deleteIfExists(folder);
        }
        return String.join("\n", output);
    }
}
