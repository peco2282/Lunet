import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lunet.runtime.CTranslator;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;
import lunet.runtime.VmProgram;

/**
 * Lunet で書いたコンパイラ（cli/lunet.ln）を実行ファイルにし、それが自分自身から同じ C を作ること、
 * できたプログラムが動くこと、ほかのプログラムを実行する関数を確かめます。C コンパイラが要ります。
 */
public final class SelfCompileTest {
    private static Path folder;

    public static void main(String[] args) throws Exception {
        folder = Files.createTempDirectory("lunet self");
        try {
            VmProgram program = VmCompiler.compile(SourceParser.load(Path.of("cli/lunet.ln")), ParserRuntimeTest.natives(List.of()));
            Path java = Files.writeString(folder.resolve("java.c"), CTranslator.translate(program, true, true));
            Path compiler = folder.resolve("compiler.exe");
            if (!compiled(java, compiler)) {
                System.out.println("Skipped, there is no C compiler");
                return;
            }
            String self = compiler.toString();
            // the C is the same again, so every further generation is too
            Path own = folder.resolve("own.c");
            expect(0, "", run(self, "--allow-files", "--allow-run", "--emit-c", own.toString(), "cli/lunet.ln"));
            if (Files.mismatch(java, own) >= 0) throw new AssertionError("The compiler gives different C for itself, from byte " + Files.mismatch(java, own));

            // a program that runs others: itself with arguments that are hard to pass on
            Path source = Files.writeString(folder.resolve("words.ln"), """
                    native fn args(): Array<String> = "io.args"
                    native fn run(command: Array<String>): Int = "system.run"
                    native fn env(name: String): String = "system.env"
                    native fn path(): String = "system.program"
                    native fn exit(code: Int): Bool = "system.exit"
                    native fn write(path: String, text: String): Bool = "io.writeFile"
                    native fn exists(path: String): Bool = "io.fileExists"
                    native fn delete(path: String): Bool = "io.deleteFile"
                    val words = args()
                    if words.length > 0 && words[0] == "inner" {
                        for word in words { print("[" + word + "]") }
                        exit(7)
                    }
                    print("outer")
                    print(run([path(), "inner", "a b", "", "c\\\\", "d\\\\ \\"e\\" f\\\\", "あ", "\\\\\\"", "g\\\\\\\\h"]))
                    print(run(["no-such-program-here"]))
                    print(env("NO_SUCH_VARIABLE") == "")
                    print(env("PATH") != "")
                    val file = words[0] + ".txt"
                    write(file, "x")
                    print(exists(file))
                    delete(file)
                    print(exists(file))
                    delete(file)
                    """);
            String told = "outer\n[inner]\n[a b]\n[]\n[c\\]\n[d\\ \"e\" f\\]\n[あ]\n[\\\"]\n[g\\\\h]\n7\n-1\ntrue\ntrue\ntrue\nfalse\n"
                    + "Lunet: deleteFile failed: " + folder.resolve("scratch") + ".txt\n  at words.ln:24:1\n";
            Path words = folder.resolve("words.exe");
            expect(0, "", run(self, "--allow-files", "--allow-run", "--portable", "--native", words.toString(), source.toString()));
            expect(1, told, run(words.toString(), folder.resolve("scratch").toString()));
            if (Files.exists(folder.resolve("words.exe.c"))) throw new AssertionError("The C source was left behind");

            // without leave
            Path closed = Files.writeString(folder.resolve("closed.ln"), "native fn run(command: Array<String>): Int = \"system.run\"\nprint(run([\"x\"]))");
            expect(1, "Lunet: Running programs is off; build with --allow-run\n  at closed.ln:2:7\n", run(self, "--compile", closed.toString()));
            expect(1, "Lunet: Running programs is off; run with --allow-run\n  at closed.ln:2:7\n", java("--vm", closed.toString()));
            expect(1, "Lunet: Running programs is off; run with --allow-run\n  at closed.ln:2:7\n", java(closed.toString()));
            Path leaving = Files.writeString(folder.resolve("leaving.ln"), "native fn exit(code: Int): Bool = \"system.exit\"\nnative fn run(command: Array<String>): Int = \"system.run\"\n"
                    + "print(run([\"no-such-program-here\"]))\nif true { defer { print(1) }\nexit(3) }");
            for (String mode : List.of("--vm", "--allow-run")) expect(3, "-1\n", java("--allow-run", mode, leaving.toString()));
            expect(3, "-1\n", run(self, "--compile", "--allow-run", leaving.toString()));

            // what it says about mistakes
            Path wrong = Files.writeString(folder.resolve("wrong.ln"), "val a: Int = true\nval b: String = 1");
            expect(1, "Lunet: wrong.ln:1:14: Value of 'a' must be Int, not Bool\nwrong.ln:2:17: Value of 'b' must be String, not Int\n", run(self, wrong.toString()));
            expect(1, "Lunet: wrong.ln:1:14: Value of 'a' must be Int, not Bool\nwrong.ln:2:17: Value of 'b' must be String, not Int\n", run(self, "--check", wrong.toString()));
            Path unknown = Files.writeString(folder.resolve("unknown.ln"), "native fn f(): Int = \"no.such\"\nprint(f())");
            expect(1, "Lunet: Unknown native function: no.such\n", run(self, "--compile", unknown.toString()));
            expect(0, "", run(self, "--check", source.toString()));
            Result usage = run(self, "--check");
            if (usage.status != 2 || !usage.text.startsWith("Usage: lunet")) throw new AssertionError(usage.toString());
            for (String[] mixed : new String[][] {{"--test"}, {"--check", source.toString(), "x"}, {"--test", "--check", "x"}, {"--no-such", source.toString()}}) {
                List<String> command = new ArrayList<>(List.of(self));
                command.addAll(List.of(mixed));
                if (run(command.toArray(String[]::new)).status != 2) throw new AssertionError(command.toString());
            }
            expect(0, "lunet 0.1.0\n", run(self, "--version"));
            capturing(self);
            testing(self);
            System.out.println("The compiler written in Lunet compiles itself");
        } finally {
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    /** Programs whose output is taken, and folders, the same in every way of running. */
    private static void capturing(String self) throws Exception {
        String library = Path.of("stdlib").toAbsolutePath().toString().replace('\\', '/');
        Path source = Files.writeString(folder.resolve("capture.ln"), "import \"" + library + "/system.ln\"\nimport \"" + library + "/files.ln\"\nimport \"" + library + "/io.ln\"\n" + """
                val words = args()
                if words.length > 1 {
                    if words[1] == "wait" { while true { } }
                    if words[1] == "endless" { while true { print("0123456789") } }
                    if words[1] == "much" { for i in 0 ..< 30000 { print("0123456789012345678901234567890123456789") } }
                    while hasLine() { print("<" + readLine() + ">") }
                    printError("told " + words[1])
                    exit(words[1].length())
                }
                val self = words[0]
                val one = output([self, self, "a/b c"], "x\\ny")
                print([one.code.toString(), one.text, one.errors])
                print(output(["no-such-program-here"]))
                print(outputs([[self, self, "a"], [self, self, "bb"], [self, self, "ccc"]], ["1", "", "3"], 2).map((each) => each.code.toString() + each.text.trim()))
                print(outputs([[self, self, "wait"], [self, self, "z"]], seconds = 3).map((each) => each.code))
                print(outputs([]))
                val folder = temporaryDirectory()
                print(listFiles(folder))
                createDirectory(folder + "/x")
                createDirectory(folder + "/x/")
                writeFile(folder + "/x/file", "1")
                print(listFiles(folder))
                deleteFile(folder + "/x/file")
                deleteDirectory(folder + "/x")
                print([directoryExists(folder), directoryExists(folder + "/"), directoryExists(self), directoryExists("")])
                deleteDirectory(folder)
                print(fileExists(folder) || directoryExists(folder))
                print(output([self, self, "much"]))
                print(output([self, self, "endless"]))
                """);
        Path program = folder.resolve("capture.exe");
        expect(0, "", run(self, "--allow-files", "--allow-run", "--native", program.toString(), source.toString()));
        String expected = "[5, <x>\n<y>\n, told a/b c\n]\nOutput(-1, , )\n[1<1>, 2, 3<3>]\n[-2, 1]\n[]\n[]\n[x]\n[true, true, false, false]\nfalse\nOutput(-3, , )\nOutput(-3, , )\n";
        List<Result> results = List.of(run(program.toString(), program.toString()), java("--allow-files", "--allow-run", source.toString(), program.toString()),
                java("--allow-files", "--allow-run", "--vm", source.toString(), program.toString()));
        for (Result result : results) {
            if (result.status != 0 || !result.text.equals(expected)) throw new AssertionError(expected + "\nbut got\n" + result.text);
        }
        for (String call : List.of("deleteDirectory(\"no-such\")", "deleteDirectory(\"\")", "createDirectory(\"no/such/one\")", "createDirectory(\"\")", "createDirectory(\"a\\u{0}b\")",
                "outputs([[]])", "outputs([[\"x\"]], [\"1\", \"2\"])")) {
            Path bad = Files.writeString(folder.resolve("bad.ln"), "import \"" + library + "/system.ln\"\nimport \"" + library + "/files.ln\"\n" + call);
            Result java = java("--allow-files", "--allow-run", bad.toString());
            if (java.status != 1) throw new AssertionError(call + "\n" + java.text);
            expect(1, java.text, run(self, "--compile", "--allow-files", "--allow-run", bad.toString()));
        }
    }

    private static void testing(String self) throws Exception {
        Path tests = Files.createDirectory(folder.resolve("tests"));
        Files.writeString(tests.resolve("good.ln"), "import \"helper.ln\"\nprint(twice(2)) //> 4\nprint(\"\") //>\n//---\nval a: Int = true\n//! good.ln:1:14: Value of 'a' must be Int, not Bool\n"
                + "//---\nprint(1)\nprint(1 / 0)\n//> 1\n//! Division by zero\n//!   at good.ln:2:9\n");
        Files.writeString(tests.resolve("helper.ln"), "fn twice(n: Int): Int = n * 2");
        Files.writeString(tests.resolve("only_test.ln"), "assert(1 + 1 == 2)\nprint(\"anything\")");
        expect(0, "4/4 passed\n", run(self, "--test", "--compile", tests.toString()));
        Path bad = Files.writeString(folder.resolve("bad.ln"), "print(1) //> 2\n//---\nassert(false)\n//---\nprint(1) //> 1\n//! never\n//---\nprint(1) //> 1\n//> 2\n");
        expect(1, "FAILED " + bad + ":1: line 1\n    expected: 2\n    actual:   1\nFAILED " + bad + ":3: ends with 1\n    Assertion failed\n      at bad.ln:1:1\nFAILED " + bad
                + ":5: error line 1\n    expected: never\n    actual:   (nothing)\nFAILED " + bad + ":8: line 2\n    expected: 2\n    actual:   (nothing)\n0/4 passed\n", run(self, "--test", "--compile", bad.toString()));
        Path none = Files.writeString(folder.resolve("nothing.ln"), "");
        expect(1, "Lunet: No tests; a test has //> or //! lines, or is in a file named *_test.ln\n", run(self, "--test", "--compile", none.toString()));
    }

    private record Result(int status, String text) {}

    private static void expect(int status, String text, Result result) {
        if (result.status != status || !result.text.equals(text)) {
            throw new AssertionError("expected " + status + "\n" + text + "\nbut got " + result.status + "\n" + result.text);
        }
    }

    private static Result java(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", System.getProperty("java.class.path"), "lunet.runtime.Main"));
        command.addAll(List.of(args));
        return run(command.toArray(String[]::new));
    }

    private static Result run(String... command) throws Exception {
        Path output = folder.resolve("output.txt");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        process.getOutputStream().close();
        if (!process.waitFor(3, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            throw new AssertionError("Too slow: " + String.join(" ", command));
        }
        return new Result(process.exitValue(), Files.readString(output).replace("\r\n", "\n"));
    }

    private static boolean compiled(Path code, Path executable) throws Exception {
        String chosen = System.getenv("LUNET_CC");
        List<String> command = new ArrayList<>(List.of((chosen == null ? "clang" : chosen).split("\\s+")));
        command.addAll(List.of("-std=gnu11", "-O1", "-ffp-contract=off", "-fno-math-errno", "-w", code.toString(), "-o", executable.toString()));
        command.addAll(System.getProperty("os.name").startsWith("Windows") ? List.of("-lshell32") : List.of("-lm", "-lpthread"));
        try {
            Process compiler = new ProcessBuilder(command).redirectErrorStream(true).start();
            String said = new String(compiler.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (compiler.waitFor() != 0) throw new AssertionError("C compiler: " + said);
            return true;
        } catch (IOException none) {
            return false;
        }
    }
}
