package lunet.runtime;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** An immutable set of {@link NativeFunction}s; hosts extend it with {@link #with}. */
public final class NativeLibrary {
    private static final String INT = "Int", STRING = "String", BOOL = "Bool", INTS = "Array<Int>", STRINGS = "Array<String>";
    private final Map<String, NativeFunction> functions;

    private NativeLibrary(Map<String, NativeFunction> functions) {
        this.functions = Collections.unmodifiableMap(functions);
    }

    public static NativeLibrary empty() {
        return new NativeLibrary(new LinkedHashMap<>());
    }

    /** The functions shipped with the language. */
    public static NativeLibrary standard() {
        return empty().with(
                function("math.max", List.of(INT, INT), INT, a -> integer(Math.max(i(a, 0), i(a, 1)))),
                function("math.min", List.of(INT, INT), INT, a -> integer(Math.min(i(a, 0), i(a, 1)))),
                function("math.clamp", List.of(INT, INT, INT), INT, a -> {
                    if (i(a, 1) > i(a, 2)) throw new RuntimeError("clamp requires lower <= upper");
                    return integer(Math.min(Math.max(i(a, 0), i(a, 1)), i(a, 2)));
                }),
                function("math.pow", List.of(INT, INT), INT, a -> {
                    long base = i(a, 0), exponent = i(a, 1);
                    if (exponent < 0) throw new RuntimeError("pow requires a non-negative exponent");
                    if (base == 0) return integer(exponent == 0 ? 1 : 0);
                    if (base == 1) return integer(1);
                    if (base == -1) return integer(exponent % 2 == 0 ? 1 : -1);
                    long result = 1;
                    try {
                        for (long k = 0; k < exponent; k++) result = Math.multiplyExact(result, base);
                    } catch (ArithmeticException e) {
                        throw new RuntimeError("Integer overflow");
                    }
                    return integer(result);
                }),
                function("math.gcd", List.of(INT, INT), INT, a -> {
                    long x = Math.abs(i(a, 0)), y = Math.abs(i(a, 1));
                    while (y != 0) { long t = x % y; x = y; y = t; }
                    // the absolute value of the smallest Int is itself
                    if (x < 0) throw new RuntimeError("Integer overflow");
                    return integer(x);
                }),
                function("math.isqrt", List.of(INT), INT, a -> {
                    long value = i(a, 0);
                    if (value < 0) throw new RuntimeError("isqrt requires a non-negative argument");
                    // the floating-point root may be off by one for large values
                    long root = (long) Math.sqrt((double) value);
                    while (root > 0 && (root > 3037000499L || root * root > value)) root--;
                    while (root < 3037000499L && (root + 1) * (root + 1) <= value) root++;
                    return integer(root);
                }),
                function("string.reverse", List.of(STRING), STRING,
                        a -> text(new StringBuilder(s(a, 0)).reverse().toString())),
                // positions count code points, like length()
                function("string.substring", List.of(STRING, INT, INT), STRING, a -> {
                    String source = s(a, 0);
                    long from = i(a, 1), to = i(a, 2);
                    if (from < 0 || from > to || to > source.codePointCount(0, source.length())) {
                        throw new RuntimeError("substring out of range: " + from + " to " + to);
                    }
                    int start = source.offsetByCodePoints(0, (int) from);
                    return text(source.substring(start, source.offsetByCodePoints(start, (int) (to - from))));
                }),
                // characters as Unicode numbers, for programs that read text one character at a time
                function("string.codes", List.of(STRING), INTS, a -> {
                    if (s(a, 0).length() > Interpreter.MAX_ARRAY) throw new RuntimeError("Array is too long");
                    long[] codes = s(a, 0).codePoints().asLongStream().toArray();
                    return codes.length == 0 ? new Value.ArrayValue(List.of()) : Value.ArrayValue.of(codes);
                }),
                function("string.fromCodes", List.of(INTS, INT, INT), STRING, a -> {
                    Value.ArrayValue codes = (Value.ArrayValue) a.get(0);
                    long from = i(a, 1), to = i(a, 2);
                    if (from < 0 || from > to || to > codes.size()) {
                        throw new RuntimeError("fromCodes out of range: " + from + " to " + to);
                    }
                    if (from == to) return text("");
                    if (codes.ints == null) throw new RuntimeError("Expected Int");
                    int[] points = new int[(int) (to - from)];
                    for (int k = 0; k < points.length; k++) {
                        long code = codes.ints[(int) from + k];
                        if (code < 0 || code > 0x10FFFF || code >= 0xD800 && code < 0xE000) {
                            throw new RuntimeError("Not a character code: " + code);
                        }
                        points[k] = (int) code;
                    }
                    return text(new String(points, 0, points.length));
                }),
                function("string.indexOf", List.of(STRING, STRING), INT, a -> {
                    int at = s(a, 0).indexOf(s(a, 1));
                    return integer(at < 0 ? -1 : s(a, 0).codePointCount(0, at));
                }),
                function("string.replace", List.of(STRING, STRING, STRING), STRING, a -> {
                    String source = s(a, 0), part = s(a, 1), replacement = s(a, 2);
                    if (part.isEmpty()) throw new RuntimeError("replace requires a non-empty part");
                    long count = 0;
                    for (int at = source.indexOf(part); at >= 0; at = source.indexOf(part, at + part.length())) count++;
                    if (source.length() + count * (replacement.length() - part.length()) > 1_000_000) {
                        throw new RuntimeError("replace result is too long");
                    }
                    return text(source.replace(part, replacement));
                }),
                function("string.padStart", List.of(STRING, INT, STRING), STRING, a -> {
                    String source = s(a, 0), fill = s(a, 2);
                    long wanted = i(a, 1);
                    if (fill.isEmpty()) throw new RuntimeError("padStart requires a non-empty fill");
                    if (wanted < 0 || wanted > 10_000) throw new RuntimeError("padStart width out of range");
                    int width = (int) wanted;
                    StringBuilder out = new StringBuilder();
                    while (out.length() + source.length() < width) out.append(fill);
                    out.setLength(Math.max(0, width - source.length()));
                    return text(out.append(source).toString());
                }),
                function("array.sum", List.of(INTS), INT, a -> {
                    long total = 0;
                    try {
                        for (long v : ints(a, 0)) total = Math.addExact(total, v);
                    } catch (ArithmeticException e) {
                        throw new RuntimeError("Integer overflow");
                    }
                    return integer(total);
                }),
                function("array.max", List.of(INTS), INT, a -> integer(ints(a, 0).stream().max(Long::compare).orElseThrow(() -> new RuntimeError("max of an empty array")))),
                function("array.min", List.of(INTS), INT, a -> integer(ints(a, 0).stream().min(Long::compare).orElseThrow(() -> new RuntimeError("min of an empty array")))),
                function("array.mean", List.of(INTS), INT, a -> {
                    List<Long> values = ints(a, 0);
                    if (values.isEmpty()) throw new RuntimeError("mean of an empty array");
                    long total = 0;
                    try {
                        for (long v : values) total = Math.addExact(total, v);
                    } catch (ArithmeticException e) {
                        throw new RuntimeError("Integer overflow");
                    }
                    return integer(total / values.size());
                }),
                function("array.indexOf", List.of(INTS, INT), INT, a -> integer(ints(a, 0).indexOf(i(a, 1)))),
                function("array.take", List.of(INTS, INT), INTS, a -> {
                    List<Long> values = ints(a, 0);
                    return intArray(values.subList(0, (int) Math.max(0, Math.min(i(a, 1), values.size()))));
                }),
                function("array.drop", List.of(INTS, INT), INTS, a -> {
                    List<Long> values = ints(a, 0);
                    return intArray(values.subList((int) Math.max(0, Math.min(i(a, 1), values.size())), values.size()));
                }),
                function("array.rangeOf", List.of(INT, INT), INTS, a -> {
                    long from = i(a, 0), to = i(a, 1), count = to - from;
                    // a difference that wraps around is a size that is far too large
                    if (count < 0 || count > 10_000 || from > to) throw new RuntimeError("rangeOf size out of range");
                    java.util.ArrayList<Long> values = new java.util.ArrayList<>();
                    for (long v = from; v < to; v++) values.add(v);
                    return intArray(values);
                }),
                function("string.toInt", List.of(STRING), INT, a -> {
                    try { return integer(Long.parseLong(s(a, 0).trim())); }
                    catch (NumberFormatException e) { throw new RuntimeError("Not an Int: " + s(a, 0)); }
                }),
                function("array.filled", List.of(INT, "Double"), "Array<Double>",
                        a -> filled(i(a, 0), a.get(1))),
                function("array.filledMatrix", List.of(INT, INT, "Double"), "Array<Array<Double>>", a -> {
                    Value row = filled(i(a, 1), a.get(2));
                    checkSize(checkSize(i(a, 0)) * (long) Math.max(1, checkSize(i(a, 1))));
                    return new Value.ArrayValue(Collections.nCopies(checkSize(i(a, 0)), row));
                }),
                // java.util.Random has a specified algorithm, so a seed gives the same numbers everywhere
                function("array.random", List.of(INT, INT), "Array<Double>", a -> {
                    java.util.Random random = new java.util.Random(i(a, 0));
                    return doubles(i(a, 1), random::nextDouble);
                }),
                function("array.randomNormal", List.of(INT, INT), "Array<Double>", a -> {
                    java.util.Random random = new java.util.Random(i(a, 0));
                    return doubles(i(a, 1), random::nextGaussian);
                }),
                function("core.fail", List.of(STRING), BOOL, a -> {
                    throw new RuntimeError(s(a, 0));
                }),
                function("time.millis", List.of(), "Double",
                        a -> new Value.DoubleValue(System.nanoTime() / 1_000_000.0)),
                function("time.epochMillis", List.of(), INT, a -> integer(System.currentTimeMillis())),
                function("time.zoneOffset", List.of(), INT,
                        a -> new Value.IntValue(java.time.ZoneId.systemDefault().getRules().getOffset(java.time.Instant.now()).getTotalSeconds() / 60)),
                function("array.identity", List.of(INT), "Array<Array<Double>>", a -> {
                    int size = checkSize(i(a, 0));
                    checkSize((long) size * size);
                    java.util.ArrayList<Value> rows = new java.util.ArrayList<>();
                    for (int row = 0; row < size; row++) {
                        java.util.ArrayList<Value> cells = new java.util.ArrayList<>(
                                Collections.nCopies(size, new Value.DoubleValue(0)));
                        cells.set(row, new Value.DoubleValue(1));
                        rows.add(new Value.ArrayValue(cells));
                    }
                    return new Value.ArrayValue(rows);
                }),
                function("string.toDouble", List.of(STRING), "Double", a -> {
                    String source = s(a, 0).trim();
                    if (!source.matches("-?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?")) throw new RuntimeError("Not a Double: " + s(a, 0));
                    return new Value.DoubleValue(Double.parseDouble(source));
                }),
                function("string.count", List.of(STRING, STRING), INT, a -> {
                    String source = s(a, 0), part = s(a, 1);
                    if (part.isEmpty()) throw new RuntimeError("count requires a non-empty part");
                    int count = 0;
                    for (int at = source.indexOf(part); at >= 0; at = source.indexOf(part, at + part.length())) count++;
                    return integer(count);
                }),
                function("string.words", List.of(STRING), STRINGS, a -> {
                    String trimmed = s(a, 0).trim();
                    java.util.ArrayList<Value> words = new java.util.ArrayList<>();
                    if (!trimmed.isEmpty()) for (String word : trimmed.split("\\s+")) words.add(text(word));
                    return new Value.ArrayValue(List.copyOf(words));
                }),
                function("string.lines", List.of(STRING), STRINGS, a -> {
                    java.util.ArrayList<Value> lines = new java.util.ArrayList<>();
                    for (String line : s(a, 0).split("\\R", -1)) lines.add(text(line));
                    return new Value.ArrayValue(List.copyOf(lines));
                }),
                // xorshift32 works on the low 32 bits of the seed, so a seed that fits in them gives the numbers it always did
                function("random.next", List.of(INT), INT, a -> integer(step((int) i(a, 0)))),
                function("random.between", List.of(INT, INT, INT), INT, a -> {
                    long low = i(a, 1), high = i(a, 2);
                    if (low > high) throw new RuntimeError("between requires low <= high");
                    long span;
                    try {
                        span = Math.addExact(Math.subtractExact(high, low), 1);
                    } catch (ArithmeticException e) {
                        throw new RuntimeError("Integer overflow");
                    }
                    return integer(low + (step((int) i(a, 0)) & 0xFFFFFFFFL) % span);
                }),
                function("random.shuffle", List.of(INT, INTS), INTS, a -> {
                    java.util.ArrayList<Long> values = new java.util.ArrayList<>(ints(a, 1));
                    int state = (int) i(a, 0);
                    for (int k = values.size() - 1; k > 0; k--) {
                        state = step(state);
                        java.util.Collections.swap(values, k, (int) ((state & 0xFFFFFFFFL) % (k + 1)));
                    }
                    return intArray(values);
                }),
                function("time.isLeapYear", List.of(INT), BOOL, a -> new Value.BoolValue(java.time.Year.isLeap(i(a, 0)))),
                function("time.daysInMonth", List.of(INT, INT), INT, a -> {
                    requireDate(i(a, 0), i(a, 1), 1);
                    return integer(java.time.YearMonth.of(d(a, 0), d(a, 1)).lengthOfMonth());
                }),
                function("time.dayOfWeek", List.of(INT, INT, INT), INT, a -> {
                    requireDate(i(a, 0), i(a, 1), i(a, 2));
                    return integer(java.time.LocalDate.of(d(a, 0), d(a, 1), d(a, 2)).getDayOfWeek().getValue() - 1);
                }),
                function("time.daysBetween", List.of(INT, INT, INT, INT, INT, INT), INT, a -> {
                    requireDate(i(a, 0), i(a, 1), i(a, 2));
                    requireDate(i(a, 3), i(a, 4), i(a, 5));
                    long days = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.of(d(a, 0), d(a, 1), d(a, 2)),
                            java.time.LocalDate.of(d(a, 3), d(a, 4), d(a, 5)));
                    return integer(days);
                }),
                function("string.isDigits", List.of(STRING), BOOL,
                        a -> new Value.BoolValue(!s(a, 0).isEmpty() && s(a, 0).chars().allMatch(c -> c >= '0' && c <= '9'))));
    }

    /** A copy that also contains {@code additions}; a repeated symbol is an error. */
    public NativeLibrary with(NativeFunction... additions) {
        Map<String, NativeFunction> copy = new LinkedHashMap<>(functions);
        for (NativeFunction function : additions) {
            Objects.requireNonNull(function, "function");
            String symbol = function.symbol();
            if (symbol == null || symbol.isBlank()) throw new IllegalArgumentException("Blank native symbol");
            if (copy.put(symbol, function) != null) throw new IllegalArgumentException("Duplicate native symbol: " + symbol);
        }
        return new NativeLibrary(copy);
    }

    private static int checkSize(long size) {
        if (size < 0 || size > Interpreter.MAX_ARRAY) throw new RuntimeError("Array size out of range: " + size);
        return (int) size;
    }

    private static Value filled(long size, Value value) {
        double[] values = new double[checkSize(size)];
        java.util.Arrays.fill(values, ((Value.DoubleValue) value).value());
        return Value.ArrayValue.of(values);
    }

    private static Value doubles(long size, java.util.function.DoubleSupplier next) {
        double[] values = new double[checkSize(size)];
        for (int at = 0; at < size; at++) values[at] = next.getAsDouble() + 0.0;
        return Value.ArrayValue.of(values);
    }

    private static final int MAX_INPUT = 1 << 20;

    /**
     * A copy that can also read the given input and program arguments. The standard library has none of
     * these, so a host has to choose what a program may read.
     */
    public NativeLibrary withConsole(BufferedReader input, List<String> arguments) {
        Objects.requireNonNull(input, "input");
        List<Value> values = arguments.stream().map(NativeLibrary::text).toList();
        return with(
                function("io.hasLine", List.of(), BOOL, a -> {
                    synchronized (input) {
                        try {
                            input.mark(2);
                            boolean more = input.read() >= 0;
                            input.reset();
                            return new Value.BoolValue(more);
                        } catch (IOException e) {
                            throw new RuntimeError("Cannot read input: " + e.getMessage());
                        }
                    }
                }),
                function("io.readLine", List.of(), STRING, a -> text(readLine(input))),
                function("io.readText", List.of(INT), STRING, a -> text(readText(input, i(a, 0)))),
                function("io.write", List.of(STRING), BOOL, a -> {
                    System.out.print(s(a, 0));
                    System.out.flush();
                    return new Value.BoolValue(true);
                }),
                function("io.writeError", List.of(STRING), BOOL, a -> {
                    System.out.flush();
                    System.err.println(s(a, 0));
                    return new Value.BoolValue(true);
                }),
                function("io.args", List.of(), STRINGS, a -> new Value.ArrayValue(values)));
    }

    /**
     * A copy that knows the file functions. Unless {@code allowed}, they fail when called, so a program that
     * declares them can still be checked. Paths are relative to the working directory.
     */
    public NativeLibrary withFiles(boolean allowed) {
        return with(
                file(allowed, "io.readFile", List.of(STRING), STRING, a -> {
                    Path path = Path.of(s(a, 0));
                    if (Files.size(path) > MAX_INPUT) throw new RuntimeError("File is too large: " + s(a, 0));
                    return text(Files.readString(path));
                }),
                file(allowed, "io.writeFile", List.of(STRING, STRING), BOOL, a -> {
                    Files.writeString(Path.of(s(a, 0)), s(a, 1));
                    return new Value.BoolValue(true);
                }),
                file(allowed, "io.appendFile", List.of(STRING, STRING), BOOL, a -> {
                    Files.writeString(Path.of(s(a, 0)), s(a, 1), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    return new Value.BoolValue(true);
                }),
                file(allowed, "io.fileExists", List.of(STRING), BOOL,
                        a -> {
                            try {
                                return new Value.BoolValue(Files.isRegularFile(Path.of(s(a, 0))));
                            } catch (InvalidPathException noFile) {
                                return new Value.BoolValue(false);
                            }
                        }),
                file(allowed, "io.deleteFile", List.of(STRING), BOOL, a -> {
                    Path path = Path.of(s(a, 0));
                    if (!Files.isRegularFile(path)) throw new RuntimeError("deleteFile failed: " + s(a, 0));
                    Files.delete(path);
                    return new Value.BoolValue(true);
                }),
                file(allowed, "io.directoryExists", List.of(STRING), BOOL, a -> {
                    try {
                        return new Value.BoolValue(!s(a, 0).isEmpty() && Files.isDirectory(Path.of(s(a, 0))));
                    } catch (java.nio.file.InvalidPathException none) {
                        return new Value.BoolValue(false);
                    }
                }),
                file(allowed, "io.createDirectory", List.of(STRING), BOOL, a -> {
                    if (s(a, 0).isEmpty()) throw new RuntimeError("createDirectory failed: ");
                    Path path = Path.of(s(a, 0));
                    if (!Files.isDirectory(path)) Files.createDirectory(path);
                    return new Value.BoolValue(true);
                }),
                file(allowed, "io.deleteDirectory", List.of(STRING), BOOL, a -> {
                    // only an empty one
                    if (s(a, 0).isEmpty() || !Files.isDirectory(Path.of(s(a, 0)))) throw new RuntimeError("deleteDirectory failed: " + s(a, 0));
                    Files.delete(Path.of(s(a, 0)));
                    return new Value.BoolValue(true);
                }),
                file(allowed, "io.temporaryDirectory", List.of(), STRING, a -> {
                    try {
                        return text(Files.createTempDirectory("lunet-").toString());
                    } catch (IOException none) {
                        throw new RuntimeError("temporaryDirectory failed");
                    }
                }),
                file(allowed, "io.listFiles", List.of(STRING), STRINGS, a -> {
                    try (var entries = Files.list(Path.of(s(a, 0)))) {
                        return new Value.ArrayValue(entries.map(p -> p.getFileName().toString()).sorted()
                                .limit(10_000).map(NativeLibrary::text).toList());
                    }
                }));
    }

    /**
     * A copy that knows the functions for other programs, the environment and the end of the process.
     * Those that reach outside fail when called unless {@code allowed}.
     */
    public NativeLibrary withPrograms(boolean allowed) {
        return with(
                function("system.run", List.of(STRINGS), INT, a -> {
                    if (!allowed) throw new RuntimeError("Running programs is off; run with --allow-run");
                    List<String> command = strings(a.get(0));
                    if (command.isEmpty()) throw new RuntimeError("run needs a program");
                    System.out.flush();
                    try {
                        return integer(new ProcessBuilder(command).inheritIO().start().waitFor());
                    } catch (IOException missing) {
                        return integer(-1);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeError("Interrupted while running " + command.get(0));
                    }
                }),
                function("system.capture", List.of("Array<Array<String>>", STRINGS, INT, INT), "Array<Array<String>>", a -> {
                    if (!allowed) throw new RuntimeError("Running programs is off; run with --allow-run");
                    List<List<String>> commands = ((Value.ArrayValue) a.get(0)).values().stream().map(NativeLibrary::strings).toList();
                    List<String> inputs = strings(a.get(1));
                    if (!inputs.isEmpty() && inputs.size() != commands.size()) throw new RuntimeError("capture needs one input for each command");
                    if (commands.stream().anyMatch(List::isEmpty)) throw new RuntimeError("run needs a program");
                    long together = i(a, 2) > 0 ? i(a, 2) : Runtime.getRuntime().availableProcessors() / 2;
                    return capture(commands, inputs, (int) Math.max(1, Math.min(64, together)), (int) Math.min(Integer.MAX_VALUE, i(a, 3)));
                }),
                function("system.env", List.of(STRING), STRING, a -> {
                    if (!allowed) throw new RuntimeError("The environment is off; run with --allow-run");
                    String value = System.getenv(s(a, 0));
                    return text(value == null ? "" : value);
                }),
                function("system.program", List.of(), STRING, a -> text("")),
                function("system.exit", List.of(INT), BOOL, a -> {
                    System.out.flush();
                    System.exit((int) i(a, 0));
                    return new Value.BoolValue(true);
                }));
    }

    private static List<String> strings(Value array) {
        return ((Value.ArrayValue) array).values().stream().map(each -> ((Value.StringValue) each).value()).toList();
    }

    /** Runs the programs, so many of them at a time, and gives the exit code, the output and the errors of each. */
    private static Value capture(List<List<String>> commands, List<String> inputs, int together, int seconds) {
        System.out.flush();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(together);
        try {
            List<java.util.concurrent.Future<Value>> results = new java.util.ArrayList<>();
            for (int i = 0; i < commands.size(); i++) {
                int at = i;
                results.add(pool.submit(() -> captured(commands.get(at), inputs.isEmpty() ? "" : inputs.get(at), seconds)));
            }
            List<Value> values = new java.util.ArrayList<>();
            for (var result : results) values.add(result.get());
            return new Value.ArrayValue(values);
        } catch (java.util.concurrent.ExecutionException failure) {
            // a new one, since the place is found from the stack of this thread
            if (failure.getCause() instanceof RuntimeError error) throw new RuntimeError(error.getMessage());
            throw new RuntimeError("Cannot make a temporary file");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new RuntimeError("Interrupted while running programs");
        } finally {
            pool.shutdownNow();
        }
    }

    private static Value captured(List<String> command, String input, int seconds) throws IOException, InterruptedException {
        // files, since pipes would have to be read all the while
        Path[] files = new Path[3];
        try {
            for (int i = 0; i < 3; i++) files[i] = Files.createTempFile("lunet", null);
            Files.writeString(files[0], input);
            Process process;
            try {
                process = new ProcessBuilder(command).redirectInput(files[0].toFile()).redirectOutput(files[1].toFile())
                        .redirectError(files[2].toFile()).start();
            } catch (IOException missing) {
                return new Value.ArrayValue(List.of(text("-1"), text(""), text("")));
            }
            int code;
            try {
                long end = System.nanoTime() + seconds * 1_000_000_000L;
                while (true) {
                    if (process.waitFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)) { code = process.exitValue(); break; }
                    if (Files.size(files[1]) > MAX_INPUT || Files.size(files[2]) > MAX_INPUT) { code = -3; break; }
                    if (seconds > 0 && System.nanoTime() - end >= 0) { code = -2; break; }
                }
            } finally {
                process.destroyForcibly().waitFor();
            }
            // one that prints too much is ended, with -3 and no text
            if (Files.size(files[1]) > MAX_INPUT || Files.size(files[2]) > MAX_INPUT) return new Value.ArrayValue(List.of(text("-3"), text(""), text("")));
            List<Value> result = new java.util.ArrayList<>(List.of(text(Integer.toString(code))));
            for (int i = 1; i < 3; i++) {
                result.add(text(new String(Files.readAllBytes(files[i]), java.nio.charset.StandardCharsets.UTF_8)));
            }
            return new Value.ArrayValue(result);
        } finally {
            for (Path file : files) if (file != null) file.toFile().delete();
        }
    }

    private interface FileBody {
        Value apply(List<Value> arguments) throws IOException;
    }

    private static NativeFunction file(boolean allowed, String symbol, List<String> parameters, String result, FileBody body) {
        return function(symbol, parameters, result, a -> {
            if (!allowed) throw new RuntimeError("File access is off; run with --allow-files");
            try {
                return body.apply(a);
            } catch (IOException | InvalidPathException e) {
                throw new RuntimeError(symbol.substring(3) + " failed: " + s(a, 0));
            }
        });
    }

    /** One line without its line break; reading past the end of the input is an error. */
    private static String readLine(BufferedReader input) {
        synchronized (input) {
            StringBuilder line = new StringBuilder();
            try {
                int c = input.read();
                if (c < 0) throw new RuntimeError("No more input; check io.hasLine first");
                while (c >= 0 && c != '\n') {
                    if (line.length() >= MAX_INPUT) throw new RuntimeError("Input line is too long");
                    line.append((char) c);
                    c = input.read();
                }
            } catch (IOException e) {
                throw new RuntimeError("Cannot read input: " + e.getMessage());
            }
            if (!line.isEmpty() && line.charAt(line.length() - 1) == '\r') line.setLength(line.length() - 1);
            return line.toString();
        }
    }

    /** Text that takes this many bytes as UTF-8, which is how some programs say how long a message is. */
    private static String readText(BufferedReader input, long size) {
        if (size < 0 || size > MAX_INPUT) throw new RuntimeError("Cannot read " + size + " bytes at once");
        synchronized (input) {
            StringBuilder text = new StringBuilder();
            try {
                for (long left = size; left > 0;) {
                    int c = input.read();
                    if (c < 0) throw new RuntimeError("The input ended too early");
                    text.append((char) c);
                    // the two halves of a wide character are two bytes each
                    left -= c < 0x80 ? 1 : c < 0x800 || Character.isSurrogate((char) c) ? 2 : 3;
                    if (left < 0) throw new RuntimeError("The input is not UTF-8 text");
                }
            } catch (IOException e) {
                throw new RuntimeError("Cannot read input: " + e.getMessage());
            }
            return text.toString();
        }
    }

    NativeFunction find(String symbol) {
        return functions.get(symbol);
    }

    public static NativeFunction function(String symbol, List<String> parameterTypes, String returnType,
            java.util.function.Function<List<Value>, Value> body) {
        List<String> parameters = List.copyOf(parameterTypes);
        return new NativeFunction() {
            public String symbol() { return symbol; }
            public List<String> parameterTypes() { return parameters; }
            public String returnType() { return returnType; }
            public Value call(List<Value> arguments) { return body.apply(arguments); }
        };
    }

    private static List<Long> ints(List<Value> a, int index) {
        java.util.ArrayList<Long> values = new java.util.ArrayList<>();
        for (Value v : ((Value.ArrayValue) a.get(index)).values()) values.add(((Value.IntValue) v).value());
        return values;
    }
    private static Value intArray(List<Long> values) {
        java.util.ArrayList<Value> out = new java.util.ArrayList<>();
        for (long v : values) out.add(new Value.IntValue(v));
        return new Value.ArrayValue(List.copyOf(out));
    }
    /** One xorshift32 step; the same seed always gives the same value. */
    private static int step(int seed) {
        int x = seed == 0 ? 0x2545F491 : seed;
        x ^= x << 13; x ^= x >>> 17; x ^= x << 5;
        return x;
    }
    private static void requireDate(long year, long month, long day) {
        if (year < 1 || year > 9999 || month < 1 || month > 12 || day < 1
                || day > java.time.YearMonth.of((int) year, (int) month).lengthOfMonth()) throw new RuntimeError("Invalid date");
    }
    private static long i(List<Value> a, int index) { return ((Value.IntValue) a.get(index)).value(); }
    /** A part of a date, after requireDate has seen it. */
    private static int d(List<Value> a, int index) { return (int) i(a, index); }
    private static String s(List<Value> a, int index) { return ((Value.StringValue) a.get(index)).value(); }
    private static Value integer(long v) { return new Value.IntValue(v); }
    private static Value text(String v) { return new Value.StringValue(v); }
}
