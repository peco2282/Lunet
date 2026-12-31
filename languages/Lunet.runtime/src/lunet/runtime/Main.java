package lunet.runtime;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.Arrays;

public final class Main {
    static final String VERSION = "0.1.0";
    private static final String USAGE = """
            Usage: lunet [options] <source.ln | program.lnc> [arguments...]
                   lunet --build <program.lnc> <source.ln>
                   lunet --native <program> <source.ln | program.lnc>
                   lunet <saved-model.mps> [File-name=main]
            Options:
              --allow-files    let the program read and write files
              --allow-run      let the program run other programs and read the environment
              --check          report errors without running
              --vm             compile to instructions and machine code first, for speed;
                               there is no step limit then
              --vm-interpret   the same, but execute the instructions one by one
              --native <file>  build an executable that does not need Java, with a C compiler
                               (clang, gcc or the one LUNET_CC names)
              --portable       with --native: for any processor of this kind, not just this one
              --emit-c <file>  write the C source instead of compiling it
              --list           print the instructions without running
              --max-steps <n>  execution step limit (default 500000000)
              --time           report the time to load and to run, on standard error
              --version        print the version
              --help           print this help""";

    private Main() {}

    public static void main(String[] args) {
        boolean check = false, files = false, runs = false, time = false, vm = false, translate = true, list = false;
        // enough for numeric work; an endless loop still stops
        int maxSteps = 500_000_000;
        int at = 0;
        String build = null, executable = null, csource = null;
        boolean portable = false;
        // options come before the file; everything after it belongs to the program
        while (at < args.length && args[at].startsWith("--")) {
            switch (args[at]) {
                case "--check" -> check = true;
                case "--time" -> time = true;
                case "--vm" -> vm = true;
                case "--vm-interpret" -> {
                    vm = true;
                    translate = false;
                }
                case "--list" -> list = true;
                case "--build" -> build = ++at < args.length ? args[at] : usageError() + "";
                case "--native" -> executable = ++at < args.length ? args[at] : usageError() + "";
                case "--emit-c" -> csource = ++at < args.length ? args[at] : usageError() + "";
                case "--portable" -> portable = true;
                case "--allow-files" -> files = true;
                case "--allow-run" -> runs = true;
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
        if (at >= args.length) usageError();
        boolean source = args[at].endsWith(".ln"), compiled = args[at].endsWith(".lnc");
        if (!source && !compiled && (at > 0 || args.length > 2)) usageError();
        // building takes one source file and runs nothing
        if (build != null && (!source || !build.endsWith(".lnc") || check || at + 1 != args.length)) usageError();
        boolean toC = executable != null || csource != null;
        if (toC && (build != null || check || list || at + 1 != args.length)) usageError();
        try {
            if (source || compiled) {
                Path path = Path.of(args[at]);
                long started = System.nanoTime();
                VmProgram program = null;
                Node file = null;
                NativeLibrary natives = NativeLibrary.standard().withFiles(files).withPrograms(runs).withConsole(console(),
                        Arrays.asList(args).subList(at + 1, args.length));
                if (compiled && VmProgram.recognizes(path)) program = VmProgram.read(path);
                else {
                    file = source ? SourceParser.load(path) : CompiledProgram.read(path);
                    if (source && (vm || list || build != null || toC)) {
                        try {
                            program = VmCompiler.compile(file, natives);
                        } catch (VmCompiler.Unsupported reason) {
                            if (toC) throw new RuntimeError("Cannot translate to C: instructions do not cover " + reason.getMessage());
                            System.err.println("Lunet: runs as a syntax tree, since instructions do not cover "
                                    + reason.getMessage());
                        }
                    }
                }
                if (toC) {
                    if (program == null) throw new RuntimeError("Cannot translate to C: " + path.getFileName() + " holds a syntax tree");
                    try {
                        if (csource != null) java.nio.file.Files.writeString(Path.of(csource), CTranslator.translate(program, files, runs));
                        if (executable != null) CTranslator.build(program, files, runs, portable, Path.of(executable));
                    } catch (VmCompiler.Unsupported reason) {
                        throw new RuntimeError("Cannot translate to C: " + reason.getMessage());
                    } catch (java.io.IOException error) {
                        throw new RuntimeError("Cannot write " + csource);
                    }
                    return;
                }
                if (build != null) {
                    if (program != null) program.write(Path.of(build));
                    else CompiledProgram.write(file, Path.of(build));
                }
                if (list && program != null) System.out.print(program.describe());
                if (check || build != null || list) return;
                long loaded = System.nanoTime();
                // A source program shows only what it prints.
                if (program != null) VmRuntime.run(program, natives, System.out::println, translate);
                else new Interpreter(maxSteps, Interpreter.MAX_DEPTH).withNatives(natives).executeFile(file);
                if (time) {
                    System.err.printf("load %.3f s, run %.3f s%n", (loaded - started) / 1e9,
                            (System.nanoTime() - loaded) / 1e9);
                }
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
