import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lunet.runtime.CTranslator;
import lunet.runtime.NativeLibrary;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;

/**
 * C に変換して作った実行ファイルの出力を、構文木のインタプリタと比べます。プログラムは VmRuntimeTest と同じものです。
 * C コンパイラ（LUNET_CC、または clang）がなければ何もせずに終わります。
 */
public final class NativeRuntimeTest {
    public static void main(String[] args) throws Exception {
        List<String> missing = CTranslator.missing();
        if (!missing.isEmpty()) throw new AssertionError("lunet.c lacks " + missing);
        String chosen = System.getenv("LUNET_CC");
        List<String> compiler = List.of((chosen == null ? "clang" : chosen).split("\\s+"));
        try {
            List<String> question = new ArrayList<>(compiler);
            question.add("--version");
            new ProcessBuilder(question).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
        } catch (IOException none) {
            System.out.println("Native: skipped, there is no C compiler");
            return;
        }
        List<String> sources = new ArrayList<>();
        if (args.length > 0 && Files.isDirectory(Path.of(args[0]))) {
            try (var files = Files.list(Path.of(args[0]))) {
                for (Path file : files.sorted().toList()) sources.add(Files.readString(file));
            }
        } else {
            VmRuntimeTest.collected = sources;
            VmRuntimeTest.main(args);
        }
        Path folder = Files.createTempDirectory("lunet-native");
        // the compiler is a process of its own, so half of the processors are left alone
        var pool = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
        int agreed = 0, skipped = 0;
        StringBuilder problems = new StringBuilder();
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < sources.size(); i++) {
                int number = i;
                results.add(pool.submit(() -> compare(sources.get(number), compiler, folder.resolve("p" + number + ".exe"))));
            }
            for (Future<String> result : results) {
                String problem = result.get();
                if (problem == null) agreed++;
                else if (problem.isEmpty()) skipped++;
                else problems.append(problem);
            }
        } finally {
            pool.shutdown();
            try (var files = Files.list(folder)) {
                for (Path file : files.toList()) remove(file);
            }
            remove(folder);
        }
        if (!problems.isEmpty()) throw new AssertionError(problems.toString());
        System.out.println("Native: " + agreed + " programs agree, " + skipped + " skipped");
    }

    /** null when both agree, empty when the program cannot be compared, or else the difference. */
    private static String compare(String source, List<String> compiler, Path program) throws IOException, InterruptedException {
        String expected, code, beginning = VmRuntimeTest.beginnings.get(source);
        try {
            Node file = SourceParser.parse(source);
            expected = beginning == null ? VmRuntimeTest.tree(file) : beginning;
            // such a program ends because of a limit that compiled programs do not have
            if (expected.contains("step limit")) return "";
            code = CTranslator.translate(VmCompiler.compile(SourceParser.parse(source), NativeLibrary.standard().withFiles(false)), false);
        } catch (VmCompiler.Unsupported reason) {
            return "Unsupported: " + reason.getMessage() + "\n" + shown(source);
        } catch (RuntimeError notAProgram) {
            return "";
        }
        Path file = Path.of(program + ".c"), output = Path.of(program + ".out"), errors = Path.of(program + ".err");
        Files.writeString(file, code);
        List<String> command = new ArrayList<>(compiler);
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        command.addAll(List.of("-std=gnu11", "-O1", "-ffp-contract=off", "-fno-math-errno", "-w", file.toString(), "-o", program.toString()));
        command.addAll(windows ? List.of("-lshell32") : List.of("-lm", "-lpthread"));
        Process build = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        if (build.waitFor() != 0) return "The C compiler refused\n" + shown(source) + "\n" + shown(read(output)) + "\n";
        Process run = new ProcessBuilder(program.toString()).redirectOutput(output.toFile()).redirectError(errors.toFile()).start();
        run.getOutputStream().close();
        if (!run.waitFor(20, TimeUnit.SECONDS)) {
            run.destroyForcibly().waitFor();
            return "Does not end\n" + shown(source) + "\n";
        }
        String actual = read(output).stripTrailing(), error = read(errors);
        if (error.startsWith("Lunet: ")) actual += (actual.isEmpty() ? "" : "\n") + "! " + error.substring(7).stripTrailing();
        else if (run.exitValue() != 0) actual += "\nexit code " + run.exitValue() + " " + error;
        for (String suffix : List.of("", ".c", ".out", ".err")) remove(Path.of(program + suffix));
        if (beginning != null ? actual.startsWith(beginning) : actual.equals(expected.stripTrailing())) return null;
        return "Differs for\n" + shown(source) + "\n--- tree\n" + shown(expected) + "\n--- native\n" + shown(actual) + "\n";
    }

    /** Windows may hold on to a program for a moment after it ended; the folder is a temporary one anyway. */
    private static void remove(Path file) {
        file.toFile().delete();
    }

    private static String read(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String shown(String text) { return text.length() > 1500 ? text.substring(0, 1500) + "…" : text; }
}
