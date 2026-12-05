package lunet.runtime;

import java.nio.file.Path;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Usage: lunet.runtime.Main <saved-model.mps> [File-name=main]");
            System.exit(2);
        }
        try {
            new Interpreter().executeFile(SavedModel.load(Path.of(args[0]), args.length == 2 ? args[1] : "main"))
                    .forEach((name, value) -> System.out.println(name + " = " + Value.display(value)));
        } catch (RuntimeError error) {
            System.err.println("Lunet: " + error.getMessage());
            System.exit(1);
        }
    }

}
