import lunet.runtime.CompiledProgram;
import lunet.runtime.Interpreter;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** .lnc の保存と読み込み、壊れた入力の拒否を確かめます。 */
public final class CompiledProgramTest {
    private static int assertions;

    public static void main(String[] args) throws IOException {
        Path directory = Files.createTempDirectory("lunet-lnc");
        Path file = directory.resolve("program.lnc");
        try {
            CompiledProgram.write(SourceParser.parse(
                    "fn twice(value: Int): Int = value * 2\nval names = [\"日本語\"]\nprint(names[0])\nprint(twice(21))"),
                    file);
            check(run(CompiledProgram.read(file)).equals(List.of("日本語", "42")), "round trip");

            CompiledProgram.write(SourceParser.parse("fn fail(): Int {\n    return 1 / 0\n}\nprint(fail())"), file);
            RuntimeError failed = failure(() -> run(CompiledProgram.read(file)));
            check(failed.location().contains("line 2") && failed.location().contains("fail"), failed.describe());

            byte[] bytes = Files.readAllBytes(file);
            Path damaged = directory.resolve("damaged.lnc");
            // every shorter file, and one with extra bytes, is refused without another kind of exception
            for (int length = 0; length < bytes.length; length++) {
                Files.write(damaged, Arrays.copyOf(bytes, length));
                failure(() -> CompiledProgram.read(damaged));
            }
            Files.write(damaged, Arrays.copyOf(bytes, bytes.length + 1));
            failure(() -> CompiledProgram.read(damaged));
            byte[] other = bytes.clone();
            other[3] = 99;
            Files.write(damaged, other);
            check(failure(() -> CompiledProgram.read(damaged)).getMessage().contains("another version"), "version");
            byte[] huge = bytes.clone();
            huge[4] = 0x7f;
            Files.write(damaged, huge);
            failure(() -> CompiledProgram.read(damaged));
        } finally {
            try (var files = Files.list(directory)) {
                for (Path path : files.toList()) Files.delete(path);
            }
            Files.delete(directory);
        }
        System.out.println("CompiledProgramTest: " + assertions + " assertions passed");
    }

    private static List<String> run(Node program) {
        List<String> output = new ArrayList<>();
        new Interpreter(output::add).executeFile(program);
        return output;
    }

    private static RuntimeError failure(Runnable action) {
        try {
            action.run();
        } catch (RuntimeError error) {
            assertions++;
            return error;
        }
        throw new AssertionError("Expected a RuntimeError");
    }

    private static void check(boolean condition, String message) {
        assertions++;
        if (!condition) throw new AssertionError(message);
    }
}
