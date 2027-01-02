import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lunet.runtime.Node;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.VmCompiler;
import lunet.runtime.VmProgram;
import lunet.runtime.VmRuntime;

/**
 * Lunet で書いた型検査（compiler/checker.ln）の、完成した構文木と誤りを、Java版（SourceBinder）と比べます。
 * 命令列での実行に加え、C コンパイラがあれば実行ファイルでも比べます。引数に数を渡すと、書き換えたソースの数を変えられます。
 */
public final class CheckerRuntimeTest {
    /** Programs with mistakes between lines of ---; each statement is checked on its own, so one program tells several. */
    private static final Path CASES = Path.of("tests/samples/mistakes.txt");
    private static final Map<String, String> HELPERS = Map.of("secret.ln", "private fn Int.inner(): Int = 1\nprivate fn hidden(): Int = 2\nrecord Shown(a: Int)\nfn open(): Int = hidden() + 1.inner()",
            
            "wrong.ln", "val a: Int = true\nfn wrong(): Int = \"\"", "abstract.ln", "class Bad { override fn f(): Int = 1 }\ninterface Shape { fn area(): Double }",
            "box.ln", "class Box<T>(var value: T) { fn get(): T = this.value }\nfn boxed<T>(value: T): Box<T> = Box(value)");
    /** Messages that only some mutations reach, so the corpus may or may not hold them. */
    private static final Set<String> OCCASIONAL = Set.of("Type argument count mismatch");
    /** What a tree made by the parser cannot lead to; saved models can, or an earlier check says it first. */
    private static final Set<String> UNREACHABLE = Set.of(
            "Repeated nullable wrapper is not supported", "Supertype argument count mismatch",
            "mean needs a one-dimensional array, not", ", column", "Unresolved generic function", "Target has no type parameters",
            "Generic value argument count mismatch", "Positional argument after named argument", "Duplicate or unknown named argument",
            "Foreign type parameter in signature", "Missing generic parameter type", "Unresolved variable in type inference",
            "Unresolved call in type inference", "Unresolved safe method call", "Result operations need a Result<T, E> type",
            "Unresolved field in type inference", "Unresolved method reference", "Missing method reference receiver",
            "Method reference requires a non-null receiver", "Cannot infer method reference receiver",
            "Unbound method reference requires a class, record or interface type", "Methods with defaults cannot be referenced as values",
            "Missing parameter type", "Missing return type", "Cannot infer generic method receiver",
            "Cannot infer generic record field type; provide explicit type arguments", "the declared type without its nullable wrapper",
            "Flow type inference nesting limit exceeded", "Missing function lambda implementation", "Function lambda requires a function type",
            "Type substitution nesting limit exceeded", "Missing or duplicate type parameter",
            "Bound nesting limit exceeded", "Incomplete intersection bound",
            "Type nesting limit exceeded", "Type argument nesting limit exceeded", "Unresolved type parameter after substitution",
            "Invalid enum type argument target", "Unresolved type argument", "Invalid nominal type argument target", "Unsupported type argument:",
            "Type relation nesting limit exceeded", "Invalid superclass", "Invalid interface type", "Missing method target", "Cyclic override link",
            "Override target is not inherited", "Out-of-file superclass", "Out-of-file interface",
            "Interface cannot have constructor fields or superclass", "Record fields must be immutable", "Missing method return type",
            "Abstract method cannot have a body", "Multiple method bodies", "Method parameters require types and do not support defaults",
            "Unsupported statement:");
    private static final Pattern WORD = Pattern.compile("[A-Za-z_]\\w*"), NUMBER = Pattern.compile("\\d+");
    private static final List<String> TYPES = List.of("Int", "String", "Bool", "Any", "IntRange", "Task", "Nothing", "Double", "Unit");
    private static final List<String> OPERATORS = List.of("+", "-", "*", "/", "%", "==", "<", ">=", "&&", "||", "&", "|", "?:", "..", "in", "concat");
    private static final List<String> VALUES = List.of("1", "2.5", "\"s\"", "true", "null", "[]", "[1]", "[[1.0]]", "(0 ..< 3)", "Success(1)", "Failure(\"\")");
    private static final List<String> MEMBERS = List.of("length", "map", "filter", "sum", "contains", "toString", "toDouble", "toInt", "unwrapOr",
            "reversed", "join", "fold", "append", "abs", "pow", "indexOf", "columns", "reshape", "flatten", "count", "sortedBy", "reduce");

    public static void main(String[] args) throws Exception {
        int changed = args.length > 0 && args[0].matches("\\d+") ? Integer.parseInt(args[0]) : 1_000;
        Path folder = Files.createTempDirectory("lunet-checker");
        try {
            List<Path> paths = new ArrayList<>();
            Path cases = Files.createDirectory(folder.resolve("cases"));
            for (Map.Entry<String, String> helper : HELPERS.entrySet()) Files.writeString(cases.resolve(helper.getKey()), helper.getValue());
            List<String> sources = new ArrayList<>(cases());
            sources.addAll(programs());
            sources.addAll(nested());
            for (int i = 0; i < sources.size(); i++) paths.add(Files.writeString(cases.resolve("c" + i + ".ln"), sources.get(i)));
            for (int i = 0; i < cases().size(); i++) {
                Path path = paths.get(i);
                for (int step = 0; step < 40; step++) {
                    String rest = withoutErrors(path);
                    if (rest == null) break;
                    paths.add(path = Files.writeString(cases.resolve("c" + i + "w" + step + ".ln"), rest));
                    sources.add(rest);
                }
            }
            List<Path> real = new ArrayList<>();
            for (String name : List.of("examples", "stdlib", "compiler", "tools", "cli", "tests/samples")) {
                Path copy = Files.createDirectories(folder.resolve(name));
                try (var files = Files.list(Path.of(name))) {
                    for (Path file : files.filter(f -> f.toString().endsWith(".ln")).sorted().toList()) {
                        real.add(Files.copy(file, copy.resolve(file.getFileName())));
                    }
                }
            }
            paths.addAll(real);
            // the programs above with words changed, as long as they can still be parsed
            Random random = new Random(changed);
            for (Path file : real) sources.add(Files.readString(file));
            for (int made = 0; made < changed; ) {
                int base = random.nextInt(sources.size());
                if (sources.get(base).length() > 20_000) continue;
                String source = changed(sources.get(base), random);
                // a file with imports has to be there to be read
                boolean alone = !source.contains("import");
                if (alone && !parses(source)) continue;
                Path path = Files.writeString(paths.get(base).resolveSibling("z" + made + ".ln"), source);
                if (!alone && ParserRuntimeTest.tree(path).startsWith("error ")) continue;
                paths.add(path);
                made++;
            }
            List<String> names = paths.stream().map(Path::toString).toList();
            String[] trees = new String[paths.size()];
            ParserRuntimeTest.inParts(paths.size(), (from, to) -> {
                for (int i = from; i < to; i++) {
                    try {
                        trees[i] = checked(paths.get(i));
                    } catch (Throwable crash) {
                        throw new AssertionError("Java stops at\n" + Files.readString(paths.get(i)), crash);
                    }
                }
            });
            List<String> expected = new ArrayList<>();
            int errors = 0;
            for (int i = 0; i < trees.length; i++) {
                if (trees[i].startsWith("error ")) errors++;
                expected.add("== " + names.get(i) + "\n" + trees[i]);
            }
            if (args.length < 2) complete(expected);
            VmProgram program = VmCompiler.compile(SourceParser.load(Path.of("compiler/check.ln")), ParserRuntimeTest.natives(List.of()));
            ParserRuntimeTest.inParts(paths.size(), (from, to) -> {
                List<String> printed = new ArrayList<>();
                VmRuntime.run(program, ParserRuntimeTest.natives(names.subList(from, to)), printed::add, true);
                ParserRuntimeTest.compare("VM", expected.subList(from, to), String.join("\n", printed));
            });
            ParserRuntimeTest.nativeProgram(program, folder, names, expected);
            System.out.println("Checker: " + paths.size() + " sources agree, " + errors + " of them with an error");
        } finally {
            try (var files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    private static List<String> cases() throws IOException {
        return List.of(Files.readString(CASES).replace("\r\n", "\n").split("\n---\n"));
    }

    /** The lines that the errors name are left empty, so that those hidden by them come out; null when there is none. */
    private static String withoutErrors(Path path) throws Exception {
        String tree = checked(path);
        if (!tree.startsWith("error ")) return null;
        List<String> lines = new ArrayList<>(List.of(Files.readString(path).split("\n", -1)));
        Matcher place = Pattern.compile("(?m)(?:^|^error )" + Pattern.quote(path.getFileName().toString()) + ":(\\d+):").matcher(tree);
        boolean changed = false;
        while (place.find()) changed |= !lines.set(Integer.parseInt(place.group(1)) - 1, "").isEmpty();
        return changed ? String.join("\n", lines) : null;
    }

    /** What is nested so deeply that the checker gives up instead of the stack. */
    private static List<String> nested() {
        List<String> result = new ArrayList<>();
        for (int depth : new int[] {30, 62, 63, 64, 65, 66, 100, 126, 127, 128, 129, 140}) {
            String array = "Array<".repeat(depth) + "Int" + ">".repeat(depth), literal = "[".repeat(depth) + "1" + "]".repeat(depth);
            result.add("fn f(a: " + array + "): Any = a\nval b: Any = 1\nprint(b is " + array + ")");
            result.add("fn g<T>(a: " + array.replace("Int", "T") + "): Int = 1\nfn h(a: " + array + "): Int = g(a)\nfn i<T>(a: T): T = a\nfn j(a: " + array + "): Int = i(a).length");
            result.add("interface I<out T> { fn f(): " + array.replace("Int", "T") + " }");
            result.add("val a = " + literal + "\nprint(a.length)\nval f = () => a");
            result.add("val a = " + "(".repeat(depth) + "1" + ")".repeat(depth) + "\nval b = 1" + " + 1".repeat(depth));
            result.add("val f = () => 1" + " + 1".repeat(depth) + "\nval a = true\nval g = " + "!".repeat(depth) + "a");
            result.add("fn f(a: Int?): Int { " + "if true { ".repeat(depth) + "if a != null { print(a + 1) }" + " }".repeat(depth) + "\nreturn 0 }");
            result.add("fn f(a: Int?): Int { if a != null { " + "if true { ".repeat(depth) + "print(a + 1)" + " }".repeat(depth) + " }\nreturn 0 }");
            result.add("fn f<T: " + "Any & ".repeat(depth) + "Any>(a: T): Int = 1\nprint(f(1))");
            StringBuilder chain = new StringBuilder("abstract class C0 { abstract fn f(): Int }\n"), aliases = new StringBuilder("val a0 = 1\n");
            for (int i = 1; i <= depth; i++) {
                chain.append("class C").append(i).append(" extends C").append(i - 1).append(" { override fn f(): Int = ").append(i).append(" }\n");
                aliases.append("val a").append(i).append(" = a").append(i - 1).append("\n");
            }
            // every class of a chain looks at all those above it
            if (depth == 30 || depth >= 127 && depth <= 129) result.add(chain + "print(C" + depth + "().f())");
            result.add(aliases + "val f = () => a" + depth);
        }
        return result;
    }

    static boolean parses(String source) throws Exception {
        Method tokenize = SourceParser.class.getDeclaredMethod("tokenize", String.class);
        Method scan = SourceParser.class.getDeclaredMethod("scan"), parse = SourceParser.class.getDeclaredMethod("parseFile", List.class);
        var constructor = SourceParser.class.getDeclaredConstructor(Path.class, List.class);
        for (var each : List.of(tokenize, scan, parse, constructor)) each.setAccessible(true);
        List<String> errors = new ArrayList<>();
        try {
            SourceParser parser = constructor.newInstance(null, tokenize.invoke(null, source));
            scan.invoke(parser);
            parse.invoke(parser, errors);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeError) return false;
            throw failure;
        }
        return errors.isEmpty();
    }

    /** The programs of the other tests, both the right and the wrong ones. */
    static List<String> programs() throws Exception {
        VmRuntimeTest.collected = new ArrayList<>();
        SourceParserRuntimeTest.main(new String[0]);
        VmRuntimeTest.main(new String[0]);
        List<String> result = new ArrayList<>(new LinkedHashSet<>(VmRuntimeTest.collected));
        VmRuntimeTest.collected = null;
        return result;
    }

    /** One to three words, numbers or operators replaced by others of the same sort, or by a value of any type. */
    static String changed(String source, Random random) {
        List<String> pieces = ParserRuntimeTest.pieces(source), words = new ArrayList<>();
        for (String piece : pieces) if (WORD.matcher(piece).matches()) words.add(piece);
        if (words.isEmpty()) words.add("a");
        int left = 1 + random.nextInt(3);
        for (int tries = 0; left > 0 && tries < 200 && !pieces.isEmpty(); tries++) {
            int at = random.nextInt(pieces.size());
            String piece = pieces.get(at), before = at == 0 ? "" : pieces.get(at - 1);
            if (TYPES.contains(piece)) pieces.set(at, pick(TYPES, random) + (random.nextInt(4) == 0 ? "?" : ""));
            else if (before.equals(".") && WORD.matcher(piece).matches()) pieces.set(at, pick(random.nextBoolean() ? MEMBERS : words, random));
            else if (NUMBER.matcher(piece).matches()) pieces.set(at, pick(VALUES, random));
            else if (OPERATORS.contains(piece)) pieces.set(at, pick(OPERATORS, random));
            else if (WORD.matcher(piece).matches()) pieces.set(at, random.nextInt(3) == 0 ? pick(VALUES, random) : pick(words, random));
            else if (piece.equals("?") || piece.equals(",") || piece.equals("!")) pieces.remove(at);
            else continue;
            left--;
        }
        return String.join("", pieces);
    }

    private static String pick(List<String> from, Random random) { return from.get(random.nextInt(from.size())); }

    /** Every message that the type checker in Java can give, and every node that it makes, must have been compared. */
    private static void complete(List<String> expected) throws IOException {
        String errors = ParserRuntimeTest.errorsIn(expected), trees = String.join("\n", expected);
        List<String> missing = new ArrayList<>();
        for (String file : List.of("SourceBinder", "TypeInference", "FunctionTypes", "TypeArguments", "TypeRelations", "ObjectSupport")) {
            String source = Files.readString(Path.of("java/src/lunet/runtime/" + file + ".java")).replaceAll("(?m)//.*$", "");
            Matcher text = Pattern.compile("\"((?:[^\"\\\\\\n]|\\\\.)*)\"").matcher(source);
            while (text.find()) {
                String message = text.group(1).strip();
                if (message.contains(" ") && !UNREACHABLE.contains(message) && !OCCASIONAL.contains(message) && !errors.contains(message)) {
                    missing.add(file + ": " + message);
                }
            }
        }
        for (String message : UNREACHABLE) if (errors.contains(message) && message.length() > 10) missing.add("no longer unreachable: " + message);
        String kinds = Files.readString(Path.of("compiler/node.ln"));
        kinds = kinds.substring(kinds.indexOf("\n", kinds.indexOf("//", kinds.indexOf("enum Kind {"))), kinds.indexOf("}", kinds.indexOf("enum Kind {")));
        for (String kind : kinds.trim().split("[\\s,]+")) if (!trees.contains(" " + kind + " ")) missing.add(kind);
        if (!missing.isEmpty()) throw new AssertionError("Not compared:\n" + String.join("\n", missing));
    }

    /** What compiler/check.ln should print for a file, from the type checker in Java. */
    private static String checked(Path path) throws Exception {
        Method open = SourceParser.class.getDeclaredMethod("open", Path.class, Map.class);
        Method finish = SourceParser.class.getDeclaredMethod("finish", SourceParser.class, List.class);
        Field file = SourceParser.class.getDeclaredField("file");
        open.setAccessible(true);
        finish.setAccessible(true);
        file.setAccessible(true);
        Map<Path, SourceParser> modules = new LinkedHashMap<>();
        List<SourceParser> all;
        try {
            Object entry = open.invoke(null, path.toAbsolutePath().normalize(), modules);
            all = ParserRuntimeTest.withPrelude(modules);
            finish.invoke(null, entry, all);
        } catch (InvocationTargetException failure) {
            if (!(failure.getCause() instanceof RuntimeError error)) throw failure;
            return "error " + error.getMessage();
        }
        List<String> lines = new ArrayList<>();
        for (SourceParser module : all) ParserRuntimeTest.show((Node) file.get(module), "", "", lines);
        return String.join("\n", lines);
    }
}
