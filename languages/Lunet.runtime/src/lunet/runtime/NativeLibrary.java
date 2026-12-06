package lunet.runtime;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** An immutable set of {@link NativeFunction}s; hosts extend it with {@link #with}. */
public final class NativeLibrary {
    private static final String INT = "IntType", STRING = "StringType", BOOL = "BoolType";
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
                    int base = i(a, 0), exponent = i(a, 1);
                    if (exponent < 0) throw new RuntimeError("pow requires a non-negative exponent");
                    if (base == 0) return integer(exponent == 0 ? 1 : 0);
                    if (base == 1) return integer(1);
                    if (base == -1) return integer(exponent % 2 == 0 ? 1 : -1);
                    int result = 1;
                    try {
                        for (int k = 0; k < exponent; k++) result = Math.multiplyExact(result, base);
                    } catch (ArithmeticException e) {
                        throw new RuntimeError("Integer overflow");
                    }
                    return integer(result);
                }),
                function("math.gcd", List.of(INT, INT), INT, a -> {
                    long x = Math.abs((long) i(a, 0)), y = Math.abs((long) i(a, 1));
                    while (y != 0) { long t = x % y; x = y; y = t; }
                    if (x > Integer.MAX_VALUE) throw new RuntimeError("Integer overflow");
                    return integer((int) x);
                }),
                function("math.isqrt", List.of(INT), INT, a -> {
                    if (i(a, 0) < 0) throw new RuntimeError("isqrt requires a non-negative argument");
                    return integer((int) Math.floor(Math.sqrt(i(a, 0))));
                }),
                function("string.reverse", List.of(STRING), STRING,
                        a -> text(new StringBuilder(s(a, 0)).reverse().toString())),
                function("string.padStart", List.of(STRING, INT, STRING), STRING, a -> {
                    String source = s(a, 0), fill = s(a, 2);
                    int width = i(a, 1);
                    if (fill.isEmpty()) throw new RuntimeError("padStart requires a non-empty fill");
                    if (width < 0 || width > 10_000) throw new RuntimeError("padStart width out of range");
                    StringBuilder out = new StringBuilder();
                    while (out.length() + source.length() < width) out.append(fill);
                    out.setLength(Math.max(0, width - source.length()));
                    return text(out.append(source).toString());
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

    private static int i(List<Value> a, int index) { return ((Value.IntValue) a.get(index)).value(); }
    private static String s(List<Value> a, int index) { return ((Value.StringValue) a.get(index)).value(); }
    private static Value integer(int v) { return new Value.IntValue(v); }
    private static Value text(String v) { return new Value.StringValue(v); }
}
