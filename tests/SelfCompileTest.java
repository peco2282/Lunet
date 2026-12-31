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
 * Lunet で書いたコンパイラ（compiler/lunet.ln）を実行ファイルにし、それが自分自身から同じ C を作ること、
 * できたプログラムが動くこと、ほかのプログラムを実行する関数を確かめます。C コンパイラが要ります。
 */
public final class SelfCompileTest {
    private static Path folder;

    public static void main(String[] args) throws Exception {
        folder = Files.createTempDirectory("lunet self");
        try {
            VmProgram program = VmCompiler.compile(SourceParser.load(Path.of("compiler/lunet.ln")), ParserRuntimeTest.natives(List.of()));
            Path java = Files.writeString(folder.resolve("java.c"), CTranslator.translate(program, true, true));
            Path compiler = folder.resolve("compiler.exe");
            if (!compiled(java, compiler)) {
                System.out.println("Skipped, there is no C compiler");
                return;
            }
            String self = compiler.toString();
            // the C is the same again, so every further generation is too
            Path own = folder.resolve("own.c");
            expect(0, "", run(self, "--allow-files", "--allow-run", "--emit-c", own.toString(), "compiler/lunet.ln"));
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
            expect(1, "Lunet: Running programs is off; build with --allow-run\n  at closed.ln:2:7\n", run(self, "--run", closed.toString()));
            expect(1, "Lunet: Running programs is off; run with --allow-run\n  at closed.ln:2:7\n", java("--vm", closed.toString()));
            expect(1, "Lunet: Running programs is off; run with --allow-run\n  at closed.ln:2:7\n", java(closed.toString()));
            Path leaving = Files.writeString(folder.resolve("leaving.ln"), "native fn exit(code: Int): Bool = \"system.exit\"\nnative fn run(command: Array<String>): Int = \"system.run\"\n"
                    + "print(run([\"no-such-program-here\"]))\nif true { defer { print(1) }\nexit(3) }");
            for (String mode : List.of("--vm", "--allow-run")) expect(3, "-1\n", java("--allow-run", mode, leaving.toString()));
            expect(3, "-1\n", run(self, "--allow-run", "--run", leaving.toString()));

            // what it says about mistakes
            Path wrong = Files.writeString(folder.resolve("wrong.ln"), "val a: Int = true\nval b: String = 1");
            expect(1, "Lunet: wrong.ln:1:14: Value of 'a' must be Int, not Bool\nwrong.ln:2:17: Value of 'b' must be String, not Int\n", run(self, wrong.toString()));
            Path unknown = Files.writeString(folder.resolve("unknown.ln"), "native fn f(): Int = \"no.such\"\nprint(f())");
            expect(1, "Lunet: Unknown native function: no.such\n", run(self, unknown.toString()));
            expect(0, "", run(self, "--check", source.toString()));
            Result usage = run(self);
            if (usage.status != 2 || !usage.text.startsWith("Usage: lunet")) throw new AssertionError(usage.toString());
            System.out.println("The compiler written in Lunet compiles itself");
        } finally {
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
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
