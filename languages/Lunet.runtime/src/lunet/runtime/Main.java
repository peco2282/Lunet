package lunet.runtime;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Arrays;

public final class Main {
    static final String VERSION = "0.1.0";
    private static final String USAGE = """
            Usage: lunet [options] <source.ln> [arguments...]
                   lunet <saved-model.mps> [File-name=main]
            Options:
              --allow-files    let the program read and write files
              --check          report errors without running
              --max-steps <n>  execution step limit (default 100000)
              --version        print the version
              --help           print this help""";

    private Main() {}

    public static void main(String[] args) {
        boolean check = false, files = false;
        int maxSteps = 100_000;
        int at = 0;
        // options come before the file; everything after it belongs to the program
        while (at < args.length && args[at].startsWith("--")) {
            switch (args[at]) {
                case "--check" -> check = true;
                case "--allow-files" -> files = true;
                case "--max-steps" -> maxSteps = ++at < args.length ? positive(args[at]) : usageError();
                case "--version" -> {
                    System.out.println("lunet " + VERSION);
                    return;
                }
                case "--help" -> {
                    System.out.println(USAGE);
                    return;
                }
                default -> usageError();
            }
            at++;
        }
        if (at >= args.length || !args[at].endsWith(".ln") && (at > 0 || args.length > 2)) usageError();
        try {
            if (args[at].endsWith(".ln")) {
                Node file = SourceParser.load(Path.of(args[at]));
                if (check) return;
                // A source program shows only what it prints.
                new Interpreter(maxSteps, Interpreter.MAX_DEPTH).withNatives(NativeLibrary.standard().withFiles(files).withConsole(console(),
                        Arrays.asList(args).subList(at + 1, args.length))).executeFile(file);
                return;
            }
            new Interpreter().executeFile(SavedModel.load(Path.of(args[0]), args.length == 2 ? args[1] : "main"))
                    .forEach((name, value) -> System.out.println(name + " = " + Value.display(value)));
        } catch (RuntimeError error) {
            System.err.println("Lunet: " + error.describe());
            System.exit(1);
        }
    }

    private static int positive(String text) {
        try {
            int value = Integer.parseInt(text);
            if (value > 0) return value;
        } catch (NumberFormatException ignored) {
            // reported below
        }
        return usageError();
    }

    private static int usageError() {
        System.err.println(USAGE);
        System.exit(2);
        return 0;
    }

    /** Standard input in the encoding of the console, which is not UTF-8 everywhere. */
    private static BufferedReader console() {
        String encoding = System.getProperty("native.encoding");
        Charset charset = encoding == null ? Charset.defaultCharset() : Charset.forName(encoding);
        return new BufferedReader(new InputStreamReader(System.in, charset));
    }
}
