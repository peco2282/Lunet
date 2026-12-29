package lunet.runtime;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Arrays;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        if (args.length < 1 || !args[0].endsWith(".ln") && args.length > 2) {
            System.err.println("Usage: lunet.runtime.Main <source.ln> [arguments...] | <saved-model.mps> [File-name=main]");
            System.exit(2);
        }
        try {
            if (args[0].endsWith(".ln")) {
                // A source program shows only what it prints.
                new Interpreter().withNatives(NativeLibrary.standard().withConsole(console(),
                        Arrays.asList(args).subList(1, args.length))).executeFile(SourceParser.load(Path.of(args[0])));
                return;
            }
            new Interpreter().executeFile(SavedModel.load(Path.of(args[0]), args.length == 2 ? args[1] : "main"))
                    .forEach((name, value) -> System.out.println(name + " = " + Value.display(value)));
        } catch (RuntimeError error) {
            System.err.println("Lunet: " + error.describe());
            System.exit(1);
        }
    }

    /** Standard input in the encoding of the console, which is not UTF-8 everywhere. */
    private static BufferedReader console() {
        String encoding = System.getProperty("native.encoding");
        Charset charset = encoding == null ? Charset.defaultCharset() : Charset.forName(encoding);
        return new BufferedReader(new InputStreamReader(System.in, charset));
    }
}
