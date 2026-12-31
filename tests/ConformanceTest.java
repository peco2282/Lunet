import java.io.BufferedReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import lunet.runtime.Interpreter;
import lunet.runtime.NativeLibrary;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;

/**
 * ほかのテストのプログラムと、その出力や誤りを tests/conformance/ に保存しておき、Java がなくても {@code lunet --test} で
 * 確かめられるようにします。引数に --update を渡すと書き直し、なければ保存したものが今の結果と同じかを調べます。
 */
public final class ConformanceTest {
    private static final Path TARGET = Path.of("tests/conformance");
    private static final int PER_FILE = 150;
    private static int skipped;

    public static void main(String[] args) throws Exception {
        Map<String, List<String>> groups = new LinkedHashMap<>();
        VmRuntimeTest.collected = new ArrayList<>();
        SourceParserRuntimeTest.main(new String[0]);
        groups.put("language", VmRuntimeTest.collected);
        VmRuntimeTest.collected = new ArrayList<>();
        VmRuntimeTest.main(new String[0]);
        groups.put("programs", VmRuntimeTest.collected);
        VmRuntimeTest.collected = null;
        groups.put("mistakes", Arrays.asList(Files.readString(Path.of("tests/samples/mistakes.txt")).replace("\r\n", "\n").split("(?m)^---\n")));

        Map<String, String> files = new LinkedHashMap<>();
        Path folder = Files.createTempDirectory("lunet-conformance");
        int cases = 0;
        try {
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            for (Map.Entry<String, List<String>> group : groups.entrySet()) {
                List<String> parts = new ArrayList<>();
                for (String source : group.getValue()) {
                    if (!seen.add(source)) continue;
                    String part = withResult(source, folder.resolve("%s-%d.ln".formatted(group.getKey(), parts.size() / PER_FILE + 1)));
                    if (part == null) skipped++;
                    else parts.add(part);
                }
                cases += parts.size();
                for (int i = 0; i < parts.size(); i += PER_FILE) {
                    files.put("%s-%d.ln".formatted(group.getKey(), i / PER_FILE + 1),
                            String.join("//---\n", parts.subList(i, Math.min(parts.size(), i + PER_FILE))));
                }
            }
        } finally {
            try (var written = Files.walk(folder)) {
                for (Path file : written.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        boolean update = List.of(args).contains("--update");
        if (update) Files.createDirectories(TARGET);
        List<String> old = new ArrayList<>();
        try (var present = Files.list(TARGET)) {
            for (Path file : present.toList()) if (!files.containsKey(file.getFileName().toString())) old.add(file.toString());
        }
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = TARGET.resolve(file.getKey());
            if (update) Files.writeString(path, file.getValue());
            else if (!Files.exists(path) || !Files.readString(path).equals(file.getValue())) old.add(path.toString());
        }
        if (update) for (String file : old) Files.delete(Path.of(file));
        else if (!old.isEmpty()) {
            throw new AssertionError("Out of date: " + old + "; look at what `java ConformanceTest --update` changes");
        }
        System.out.println("Conformance: " + cases + " programs, " + skipped + " left out");
    }

    /** The source with its results after it, or null when they depend on Java or on the time. */
    private static String withResult(String source, Path file) throws Exception {
        if (source.length() > 20_000 || source.contains("\r") || source.contains("//>") || source.contains("//!") || source.contains("//---")
                || source.contains("import \"") || source.contains("millis") || source.isBlank() || VmRuntimeTest.beginnings.containsKey(source)
                || !StandardCharsets.UTF_8.newEncoder().canEncode(source)) return null;
        String text = source.endsWith("\n") ? source : source + "\n", marked = text;
        // what comes after the source can change where the source seems to end
        for (int i = 0; i < 3; i++) {
            Files.writeString(file, marked);
            String result = result(file);
            if (result == null) return null;
            String next = text + result;
            if (next.equals(marked)) return marked;
            marked = next;
        }
        return null;
    }

    private static String result(Path path) {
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
        String output = String.join("\n", printed);
        // limits of the tree, and advice that names another command
        if (error.contains("run with --allow") || error.contains(" limit exceeded") && !error.contains("Task limit") && !error.contains("Array size") || (output + error).contains("\r")
                || !StandardCharsets.UTF_8.newEncoder().canEncode(output + error)) return null;
        StringBuilder result = new StringBuilder();
        if (!printed.isEmpty()) output.lines().forEach(line -> result.append(("//> " + line).stripTrailing()).append('\n'));
        if (printed.size() > 0 && output.endsWith("\n") || printed.equals(List.of(""))) result.append("//>\n");
        if (!error.isEmpty()) error.lines().forEach(line -> result.append(("//! " + line).stripTrailing()).append('\n'));
        return result.toString();
    }
}
