package lunet.runtime;

import java.nio.file.Path;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Usage: lunet.runtime.Main <source.ln> | <saved-model.mps> [File-name=main]");
            System.exit(2);
        }
        try {
            if (args[0].endsWith(".ln")) {
                if (args.length != 1) throw new RuntimeError("A .ln file takes no File name");
                // A source program shows only what it prints.
                new Interpreter().executeFile(SourceParser.load(Path.of(args[0])));
                return;
            }
            new Interpreter().executeFile(SavedModel.load(Path.of(args[0]), args.length == 2 ? args[1] : "main"))
                    .forEach((name, value) -> System.out.println(name + " = " + Value.display(value)));
        } catch (RuntimeError error) {
            System.err.println("Lunet: " + error.describe());
            System.exit(1);
        }
    }

}
