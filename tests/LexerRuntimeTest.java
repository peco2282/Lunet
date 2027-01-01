import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lunet.runtime.CTranslator;
import lunet.runtime.NativeLibrary;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;
import lunet.runtime.VmProgram;
import lunet.runtime.VmRuntime;

/**
 * Lunet で書いた字句解析（compiler/lexer.ln）の結果を、Java版（SourceParser.tokenize）と比べます。
 * 命令列での実行に加え、C コンパイラがあれば実行ファイルでも比べます。引数に数を渡すと、壊したソースの数を変えられます。
 */
public final class LexerRuntimeTest {
    private static final Pattern ERROR = Pattern.compile("Line (\\d+), column (\\d+): (.*)", Pattern.DOTALL);
    private static final List<String> CASES = List.of("", "\n", "   ", "a", "\uFEFFval a = 1", "\uFEFF", "a\uFEFF",
            "1 1.5 1.5e3 1.5e-3 1.5E+3 1_000 1_000.5_0 007 1.abs() 0..<n 0..n 1.2.3 1..2", "1e5 1E+5 1_0e-1_0 1e5x 1e+", "1e5 1e-5 1E300 0e0 1_0e3 1e0_1", "1e", "1e400", "1_", "1__0", "_1", "1a",
            "1.5e", "1.5e+", "1.5e+a", "1.5_", "1.5e1_0", "1.5e-1_0", "1.5f", "1.5e3+2", "1.5e+3-2", "1.a", "1.", "1.5e+3e+4",
            "\u0661", "a\u0661", "1\u0661", "1.5\u0661", "名前 = 1", "é ß Ω ж 가 ー 々", "𠮷", "a𠮷", "😀", "@", "#", "~", "^", "`", "'a' '0'", "'\\n' '\\'' '\\\\' '\\\"' '\\$' '\"'", "'漢' '😀' a", "''", "'''", "'ab'", "'", "'a", "'\n'", "'\\'", "'\\", "'\\q'", "'\\😀'", "'\\\n'", "'\0'", "'\t'",
            "$\"${'\"'}\" a", "$\"${'}'}\" a", "$\"${'\\''}\" a", "$\"${'😀'}\" a", "$\"${''}\" a", "$\"${'a}\" a", "$\"it's ${\"it's\"}\" a", "$\"${'\n'}\"", "$\"${'\\", "$\"${'",
            "\\", "$", "$a", "\0",
            "??=", "??", "?.?:", "..<", "...", "..", ".", "=>->|>::", "== != <= >= && || += -= *= /= %=", "===", "<<=", "&&&", "|||>",
            "(){}[],:;=<>+-*/%!?.&|", "a?.b?:c", "=!=", "?" + "?", "a ? ? b",
            "// comment", "// comment\na", "a // 😀", "a /* b */ c", "a /* b\n */ c", "a /*\n😀 */ c", "/* 😀 */ c", "/**/a", "/*/", "/* a", "/* a *", "\n /* a\n", "a/*b*/c",
            "/* a /* b */ c */", "/", "//", "a\r\nb\r\n", "a\rb", "a\tb", "a\fb", "a\u00A0b", "a\u3000b",
            "\"\"", "\"a\"", "\"a", "\"a\nb\"", "\"a\\nb\\t\\r\\\"\\\\\\$\"", "\"\\q\"", "\"\\", "\"\\\"", "\"\\\n\"", "\"😀\" a", "\"😀\\n😀\" a", "\"\\😀\"", "\"${a}\"",
            "$\"\"", "$\"a${b}c\" d", "$\"a${\"b\"}c\" d", "$\"${\"}\"}\"", "$\"${ {a} }\"", "$\"a{b}\"", "$\"\\${a\" b", "$\"\\\"\"", "$\"a", "$\"${a\"", "$\"${a}",
            "$\"\\", "$\"\\\n\"\na", "$\"a\\", "$\"$\"", "$\"$${a}\"", "$\"😀${\"😀\"}\" a", "$\"\\😀\" a", "$\"${\"\\\"}\"}\"", "$ \"a\"", "$\"}\"");
    private static final String[] PIECES = {"\"", "'", "'a'", "$\"", "${", "{", "}", "\\", "\n", " ", "/*", "*/", "//", "1", "_", ".", "e", "+", "=", "?", "<",
            "&", "|", ":", ">", "-", "é", "漢", "😀", "\u0661", "@", "\r", "\0", "\t"};

    public static void main(String[] args) throws Exception {
        List<String> sources = new ArrayList<>(CASES);
        for (String folder : List.of("examples", "stdlib", "compiler", "tools", "cli")) {
            try (var files = Files.list(Path.of(folder))) {
                for (Path file : files.filter(f -> f.toString().endsWith(".ln")).sorted().toList()) sources.add(Files.readString(file));
            }
        }
        int whole = sources.size();
        // broken sources: a short stretch of a real one, with a few pieces put in or taken out
        int broken = args.length > 0 && args[0].matches("\\d+") ? Integer.parseInt(args[0]) : 500;
        Random random = new Random(broken);
        for (int i = 0; i < broken; i++) {
            int[] codes = sources.get(CASES.size() + random.nextInt(whole - CASES.size())).codePoints().toArray();
            int from = random.nextInt(codes.length), size = Math.min(codes.length - from, 20 + random.nextInt(300));
            List<String> parts = new ArrayList<>();
            for (int k = from; k < from + size; k++) parts.add(Character.toString(codes[k]));
            for (int k = random.nextInt(4); k > 0; k--) {
                int at = random.nextInt(parts.size());
                if (random.nextInt(3) == 0) parts.remove(at);
                else parts.add(at, PIECES[random.nextInt(PIECES.length)]);
                if (parts.isEmpty()) parts.add("a");
            }
            sources.add(String.join("", parts));
        }
        Path folder = Files.createTempDirectory("lunet-lexer");
        try {
            List<String> paths = new ArrayList<>(), expected = new ArrayList<>();
            for (int i = 0; i < sources.size(); i++) {
                Path file = folder.resolve(i + ".ln");
                Files.writeString(file, sources.get(i));
                paths.add(file.toString());
                expected.add("== " + file + "\n" + tokens(sources.get(i)));
            }
            VmProgram program = VmCompiler.compile(SourceParser.load(Path.of("compiler/tokens.ln")), natives(List.of()));
            List<String> printed = new ArrayList<>();
            VmRuntime.run(program, natives(paths), printed::add, true);
            compare("VM", expected, printed);
            letters(folder);
            nativeProgram(program, folder, paths, expected);
        } finally {
            try (var files = Files.list(folder)) {
                for (Path file : files.toList()) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(folder);
        }
        long errors = expectedErrors(sources);
        System.out.println("Lexer: " + sources.size() + " sources agree, " + errors + " of them with an error");
    }

    private static long expectedErrors(List<String> sources) throws Exception {
        long errors = 0;
        for (String source : sources) if (tokens(source).startsWith("error")) errors++;
        return errors;
    }

    private static NativeLibrary natives(List<String> arguments) {
        return NativeLibrary.standard().withFiles(true).withConsole(new BufferedReader(new StringReader("")), arguments);
    }

    /** What compiler/tokens.ln should print for a source, from the lexer in Java. */
    private static String tokens(String source) throws Exception {
        Method tokenize = SourceParser.class.getDeclaredMethod("tokenize", String.class);
        tokenize.setAccessible(true);
        List<?> tokens;
        try {
            tokens = (List<?>) tokenize.invoke(null, source);
        } catch (InvocationTargetException failure) {
            if (!(failure.getCause() instanceof RuntimeError error)) throw failure;
            Matcher position = ERROR.matcher(error.getMessage());
            return position.matches() ? "error " + position.group(1) + ":" + position.group(2) + " " + position.group(3)
                    : "error 0:0 " + error.getMessage();
        }
        StringBuilder result = new StringBuilder();
        for (Object token : tokens) {
            if (!result.isEmpty()) result.append('\n');
            result.append(part(token, "line")).append(':').append(part(token, "column")).append(' ')
                    .append(part(token, "newlineBefore").equals(true) ? "n" : "-").append(part(token, "spaceBefore").equals(true) ? "s" : "-")
                    .append(' ').append(part(token, "kind")).append(' ')
                    .append(part(token, "text").toString().replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r"));
        }
        return result.toString();
    }

    private static Object part(Object token, String name) throws Exception {
        Method method = token.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(token);
    }

    private static void compare(String mode, List<String> expected, List<String> printed) {
        String[] wanted = String.join("\n", expected).split("\n", -1), found = String.join("\n", printed).split("\n", -1);
        for (int i = 0; i < Math.max(wanted.length, found.length); i++) {
            String left = i < wanted.length ? wanted[i] : "(end)", right = i < found.length ? found[i] : "(end)";
            if (left.equals(right)) continue;
            int source = i;
            while (source > 0 && !(source < wanted.length && wanted[source].startsWith("== "))) source--;
            String path = wanted[source].substring(3);
            String text;
            try {
                text = Files.readString(Path.of(path));
            } catch (IOException gone) {
                text = "";
            }
            throw new AssertionError(mode + ": Java gives " + left + " but Lunet gives " + right + " for\n" + text);
        }
    }

    /** Every 16-bit character, where this Java knows the same Unicode version as compiler/letters.ln. */
    private static void letters(Path folder) throws IOException {
        int java = Runtime.version().feature();
        if (java < 20 || java > 23) return;
        Path file = folder.resolve("letters.ln");
        Files.copy(Path.of("compiler/letters.ln"), folder.resolve("table.ln"));
        Files.writeString(file, "import \"table.ln\"\n"
                + "print((128 ..< 65536).filter((c) => isWideLetter(c)).join(\" \"))\nprint((128 ..< 65536).filter((c) => isWideDigit(c)).join(\" \"))");
        List<String> printed = new ArrayList<>();
        VmRuntime.run(VmCompiler.compile(SourceParser.load(file), natives(List.of())), natives(List.of()), printed::add, true);
        String letters = IntStream.range(128, 65536).filter(c -> Character.isLetter((char) c)).mapToObj(Integer::toString).collect(Collectors.joining(" "));
        String digits = IntStream.range(128, 65536).filter(c -> Character.isDigit((char) c)).mapToObj(Integer::toString).collect(Collectors.joining(" "));
        if (!printed.equals(List.of(letters, digits))) throw new AssertionError("compiler/letters.ln differs from Unicode in Java " + java);
    }

    private static void nativeProgram(VmProgram program, Path folder, List<String> paths, List<String> expected) throws Exception {
        String chosen = System.getenv("LUNET_CC");
        List<String> command = new ArrayList<>(List.of((chosen == null ? "clang" : chosen).split("\\s+")));
        Path code = folder.resolve("tokens.c"), executable = folder.resolve("tokens.exe"), output = folder.resolve("tokens.out");
        Files.writeString(code, CTranslator.translate(program, true));
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        command.addAll(List.of("-std=gnu11", "-O1", "-ffp-contract=off", "-fno-math-errno", "-w", code.toString(), "-o", executable.toString()));
        command.addAll(windows ? List.of("-lshell32") : List.of("-lm", "-lpthread"));
        try {
            Process compiler = new ProcessBuilder(command).redirectErrorStream(true).start();
            String said = new String(compiler.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (compiler.waitFor() != 0) throw new AssertionError("C compiler: " + said);
        } catch (IOException none) {
            System.out.println("Lexer: native part skipped, there is no C compiler");
            return;
        }
        // a command line has a limited length
        for (int from = 0; from < paths.size(); from += 200) {
            int to = Math.min(paths.size(), from + 200);
            List<String> run = new ArrayList<>(List.of(executable.toString()));
            run.addAll(paths.subList(from, to));
            int status = new ProcessBuilder(run).redirectErrorStream(true).redirectOutput(output.toFile()).start().waitFor();
            String printed = Files.readString(output).replace("\r\n", "\n");
            if (status != 0) throw new AssertionError("native lexer failed: " + printed.substring(Math.max(0, printed.length() - 500)));
            compare("native", expected.subList(from, to), List.of(printed.substring(0, printed.length() - 1)));
        }
    }
}
