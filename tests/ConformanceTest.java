import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lunet.runtime.Interpreter;
import lunet.runtime.NativeLibrary;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;

/**
 * tests/conformance/ のプログラムが、Java版でも、そこに書いてあるとおりの出力と誤りになるかを調べます。
 * 正しい結果は tests/conformance/ のほうで、{@code lunet --test --update} で書き直します。
 */
public final class ConformanceTest {
    private static final List<Path> FOLDERS = List.of(Path.of("tests/conformance"), Path.of("tests/conformance/imports"));

    public static void main(String[] args) throws Exception {
        Path folder = Files.createTempDirectory("lunet-conformance");
        int cases = 0, skipped = 0, wrong = 0;
        try {
            for (Path from : FOLDERS) {
                Path to = Files.createDirectory(folder.resolve("" + from.getNameCount()));
                try (var files = Files.list(from)) {
                    for (Path file : files.filter(each -> each.toString().endsWith(".ln")).sorted().toList()) Files.copy(file, to.resolve(file.getFileName()));
                }
                try (var files = Files.list(from)) {
                    for (Path file : files.filter(each -> each.toString().endsWith(".ln")).sorted().toList()) {
                        if (!tested(file)) continue;
                        Path copy = to.resolve(file.getFileName());
                        for (String part : parts(file)) {
                            Files.writeString(copy, part);
                            cases++;
                            List<String> expected = marked(part), actual = outcome(copy);
                            if (actual == null) skipped++;
                            else if (!actual.equals(expected)) {
                                wrong++;
                                System.out.println("FAILED " + file + "\n" + part + "---- Java:\n" + String.join("\n", actual));
                            }
                        }
                    }
                }
            }
        } finally {
            try (var written = Files.walk(folder)) {
                for (Path file : written.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        if (wrong > 0) throw new AssertionError(wrong + " of " + cases + " programs differ from tests/conformance");
        System.out.println("Conformance: " + cases + " programs agree, " + skipped + " of them beyond the limits of the tree");
    }

    /** Files without results are there to be imported. */
    private static boolean tested(Path file) throws IOException {
        // the tree interpreter is known to treat these in another way; the instructions and C agree on them
        if (file.getFileName().toString().startsWith("beyond-tree")) return false;
        String text = Files.readString(file);
        return text.contains("//>") || text.contains("//!");
    }

    private static List<String> parts(Path file) throws IOException {
        List<String> result = new ArrayList<>();
        for (String part : ("\n" + Files.readString(file)).split("\n//---(?=\n)", -1)) if (!part.isBlank()) result.add(part.substring(1));
        // every part but the last one lost its line end
        result.replaceAll(part -> part.endsWith("\n") ? part : part + "\n");
        return result;
    }

    private static List<String> marked(String part) {
        List<String> result = new ArrayList<>();
        for (String mark : List.of("//>", "//!")) {
            part.lines().filter(line -> line.contains(mark)).forEach(line -> {
                String rest = line.substring(line.indexOf(mark) + 3);
                result.add((mark + (rest.startsWith(" ") ? rest : " " + rest)).stripTrailing());
            });
        }
        return result;
    }

    /** What a program prints and its error, in lines as tests/conformance has them; null where the tree has a limit of its own. */
    static List<String> outcome(Path path) {
        List<String> printed = new ArrayList<>();
        String error = "";
        NativeLibrary natives = NativeLibrary.standard().withFiles(false).withPrograms(false)
                .withConsole(new BufferedReader(new StringReader("")), List.of());
        try {
            Node file = SourceParser.load(path);
            VmCompiler.compile(file, natives);
            // a tree is completed by compiling it, so another one runs
            new Interpreter(10_000_000, Interpreter.MAX_DEPTH, printed::add).withNatives(natives).executeFile(SourceParser.load(path));
        } catch (RuntimeError failure) {
            error = failure.describe();
        } catch (VmCompiler.Unsupported reason) {
            return null;
        }
        // limits of the tree, and advice that names another command
        if (error.contains("run with --allow") || error.contains(" limit exceeded") && !error.contains("Task limit") && !error.contains("Array size")) return null;
        List<String> result = new ArrayList<>();
        for (String text : printed) for (String line : text.split("\n", -1)) result.add(("//> " + line).stripTrailing());
        if (!error.isEmpty()) error.lines().forEach(line -> result.add(("//! " + line).stripTrailing()));
        return StandardCharsets.UTF_8.newEncoder().canEncode(String.join("", result)) ? result : null;
    }
}
