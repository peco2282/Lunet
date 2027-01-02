package lunet.runtime;

import java.util.List;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;

/** Loops over unboxed arrays. Each answers null when the operands are not of the kind it handles. */
final class NumberArrays {
    private static final Value TRUE = new Value.BoolValue(true), FALSE = new Value.BoolValue(false);

    private NumberArrays() {}

    /** One-dimensional operands, either of which may be a single number that is repeated. */
    static Value.ArrayValue elementwise(Value left, Value right, String operator) {
        return elementwise(left, right, operator, null);
    }

    /** The result goes into the given array if that has the right size and kind; it may be one of the operands. */
    static Value.ArrayValue elementwise(Value left, Value right, String operator, Value.ArrayValue room) {
        if (doubles(left) != null && doubles(right) != null) {
            double[] a = doubles(left), b = doubles(right);
            int n = length(left, right), stepA = size(left) == 1 ? 0 : 1, stepB = size(right) == 1 ? 0 : 1;
            return switch (operator) {
                case "+", "-", "*", "/" -> {
                    boolean reuse = room != null && room.doubles != null && room.size == n
                            // the divisors are needed again to explain an error
                            && !(operator.equals("/") && room == right);
                    double[] out = reuse ? room.doubles : new double[n];
                    // in pieces that stay in the cache for the check
                    for (int from = 0; from < n; from += PIECE) {
                        int to = Math.min(n, from + PIECE);
                        if (stepA == 0) numberFirst(out, a[0], b, stepB, from, to, operator);
                        else if (stepB == 0) numberLast(out, a, b[0], from, to, operator);
                        else both(out, a, b, from, to, operator);
                        if (finite(out, from, to)) continue;
                        // x / 0 is never finite
                        for (int i = 0; operator.equals("/") && i < (stepB == 0 ? 1 : n); i++) {
                            if (b[i] == 0) throw new RuntimeError("Division by zero");
                        }
                        throw new RuntimeError("Double overflow");
                    }
                    yield reuse ? room : Value.ArrayValue.prefix(null, out, null, n);
                }
                case "%" -> {
                    double[] out = new double[n];
                    for (int i = 0; i < n; i++) {
                        double divisor = b[i * stepB];
                        if (divisor == 0) throw new RuntimeError("Remainder by zero");
                        out[i] = a[i * stepA] % divisor + 0.0;
                    }
                    yield Value.ArrayValue.of(out);
                }
                case "**" -> {
                    double[] out = new double[n];
                    for (int i = 0; i < n; i++) out[i] = Interpreter.powerOf(a[i * stepA], b[i * stepB]) + 0.0;
                    yield Value.ArrayValue.of(out);
                }
                case "==", "!=", "<", "<=", ">", ">=" -> {
                    Value[] out = new Value[n];
                    for (int i = 0; i < n; i++) out[i] = holds(operator, Double.compare(a[i * stepA], b[i * stepB]));
                    yield Value.ArrayValue.of(out);
                }
                default -> null;
            };
        }
        if (ints(left) != null && ints(right) != null) {
            long[] a = ints(left), b = ints(right);
            int n = length(left, right), stepA = size(left) == 1 ? 0 : 1, stepB = size(right) == 1 ? 0 : 1;
            switch (operator) {
                case "+", "-", "*", "/", "%" -> {
                    boolean reuse = room != null && room.ints != null && room.size == n;
                    long[] out = reuse ? room.ints : new long[n];
                    // a single number is repeated in a piece of its own, so that all cases share the loops below
                    long[] first = stepA == 0 ? repeated(a[0], n) : a, second = stepB == 0 ? repeated(b[0], n) : b;
                    for (int from = 0; from < n; from += PIECE) {
                        whole(out, first, stepA == 0 ? 0 : from, second, stepB == 0 ? 0 : from, from, Math.min(PIECE, n - from), operator);
                    }
                    return reuse ? room : Value.ArrayValue.of(out);
                }
                case "**" -> {
                    long[] out = new long[n];
                    try {
                        for (int i = 0; i < n; i++) out[i] = Interpreter.powerOf(a[i * stepA], b[i * stepB]);
                    } catch (ArithmeticException error) {
                        throw new RuntimeError("Int overflow");
                    }
                    return Value.ArrayValue.of(out);
                }
                case "==", "!=", "<", "<=", ">", ">=" -> {
                    Value[] out = new Value[n];
                    for (int i = 0; i < n; i++) out[i] = holds(operator, Long.compare(a[i * stepA], b[i * stepB]));
                    return Value.ArrayValue.of(out);
                }
                default -> { return null; }
            }
        }
        return null;
    }

    private static final int PIECE = 1024;

    private static long[] repeated(long value, int n) {
        long[] result = new long[Math.min(n, PIECE)];
        java.util.Arrays.fill(result, value);
        return result;
    }

    /** One piece of an operation on Ints; `at`, `atA` and `atB` are where it begins in each array. */
    private static void whole(long[] out, long[] a, int atA, long[] b, int atB, int at, int count, String operator) {
        long wrong = 0;
        switch (operator) {
            case "+" -> {
                for (int i = 0; i < count; i++) {
                    long x = a[atA + i], y = b[atB + i], sum = x + y;
                    out[at + i] = sum;
                    // the sign differs from that of both operands
                    wrong |= (x ^ sum) & (y ^ sum);
                }
            }
            case "-" -> {
                for (int i = 0; i < count; i++) {
                    long x = a[atA + i], y = b[atB + i], difference = x - y;
                    out[at + i] = difference;
                    wrong |= (x ^ y) & (x ^ difference);
                }
            }
            case "*" -> {
                for (int i = 0; i < count; i++) {
                    long x = a[atA + i], y = b[atB + i], product = x * y;
                    out[at + i] = product;
                    if (Math.multiplyHigh(x, y) != product >> 63) wrong = -1;
                }
            }
            default -> {
                boolean divide = operator.equals("/");
                for (int i = 0; i < count; i++) {
                    long x = a[atA + i], y = b[atB + i];
                    if (y == 0) throw new RuntimeError(divide ? "Division by zero" : "Remainder by zero");
                    if (divide && y == -1 && x == Long.MIN_VALUE) wrong = -1;
                    out[at + i] = divide ? x / y : x % y;
                }
            }
        }
        if (wrong < 0) throw new RuntimeError("Int overflow");
    }

    // One plain loop for each case: the JIT turns these into vector instructions, which it does not for a general one.
    // Adding 0.0 makes a negative zero positive.

    private static void both(double[] out, double[] a, double[] b, int from, int to, String operator) {
        switch (operator) {
            case "+" -> { for (int i = from; i < to; i++) out[i] = a[i] + b[i] + 0.0; }
            case "-" -> { for (int i = from; i < to; i++) out[i] = a[i] - b[i] + 0.0; }
            case "*" -> { for (int i = from; i < to; i++) out[i] = a[i] * b[i] + 0.0; }
            default -> { for (int i = from; i < to; i++) out[i] = a[i] / b[i] + 0.0; }
        }
    }

    private static void numberLast(double[] out, double[] a, double b, int from, int to, String operator) {
        switch (operator) {
            case "+" -> { for (int i = from; i < to; i++) out[i] = a[i] + b + 0.0; }
            case "-" -> { for (int i = from; i < to; i++) out[i] = a[i] - b + 0.0; }
            case "*" -> { for (int i = from; i < to; i++) out[i] = a[i] * b + 0.0; }
            default -> { for (int i = from; i < to; i++) out[i] = a[i] / b + 0.0; }
        }
    }

    private static void numberFirst(double[] out, double a, double[] b, int stepB, int from, int to, String operator) {
        if (stepB == 0) {
            // two single numbers, at least one of them in an array
            both(out, new double[] {a}, b, 0, 1, operator);
            return;
        }
        switch (operator) {
            case "+" -> { for (int i = from; i < to; i++) out[i] = a + b[i] + 0.0; }
            case "-" -> { for (int i = from; i < to; i++) out[i] = a - b[i] + 0.0; }
            case "*" -> { for (int i = from; i < to; i++) out[i] = a * b[i] + 0.0; }
            default -> { for (int i = from; i < to; i++) out[i] = a / b[i] + 0.0; }
        }
    }

    /** Whether all numbers are finite; zero times anything else is not zero. */
    private static boolean finite(double[] values, int from, int to) {
        double a = 0, b = 0, c = 0, d = 0;
        int i = from;
        for (; i + 7 < to; i += 8) {
            a += (values[i] + values[i + 1]) * 0.0;
            b += (values[i + 2] + values[i + 3]) * 0.0;
            c += (values[i + 4] + values[i + 5]) * 0.0;
            d += (values[i + 6] + values[i + 7]) * 0.0;
        }
        for (; i < to; i++) a += values[i] * 0.0;
        if (a + b + c + d == 0) return true;
        // two finite numbers may have added up to an infinite one
        for (i = from; i < to; i++) if (!Double.isFinite(values[i])) return false;
        return true;
    }

    private static Value holds(String operator, int order) {
        return switch (operator) {
            case "==" -> order == 0;
            case "!=" -> order != 0;
            case "<" -> order < 0;
            case "<=" -> order <= 0;
            case ">" -> order > 0;
            default -> order >= 0;
        } ? TRUE : FALSE;
    }

    private static double[] doubles(Value value) {
        if (value instanceof Value.ArrayValue array) return array.doubles;
        return value instanceof Value.DoubleValue number ? new double[] {number.value()} : null;
    }

    private static long[] ints(Value value) {
        if (value instanceof Value.ArrayValue array) return array.ints;
        return value instanceof Value.IntValue number ? new long[] {number.value()} : null;
    }

    private static int size(Value value) { return value instanceof Value.ArrayValue array ? array.size() : 1; }

    private static int length(Value left, Value right) {
        int a = size(left), b = size(right);
        if (a == b || b == 1) return a;
        if (a == 1) return b;
        throw new RuntimeError("Array lengths differ: " + a + " and " + b);
    }

    static Value.ArrayValue map(Value.ArrayValue source, DoubleUnaryOperator operation) {
        if (source.doubles == null) return null;
        double[] out = new double[source.size()];
        for (int i = 0; i < out.length; i++) out[i] = operation.applyAsDouble(source.doubles[i]) + 0.0;
        return Value.ArrayValue.of(out);
    }

    static Value.ArrayValue toDoubles(Value.ArrayValue source) {
        if (source.ints == null) return null;
        double[] out = new double[source.size()];
        for (int i = 0; i < out.length; i++) out[i] = source.ints[i];
        return Value.ArrayValue.of(out);
    }

    /** sum, min or max of a non-empty array. */
    static Value fold(Value.ArrayValue source, String operation) {
        int n = source.size();
        if (n == 0) return null;
        if (source.doubles != null) {
            DoubleBinaryOperator step = switch (operation) {
                case "sum" -> Double::sum;
                case "min" -> Math::min;
                case "max" -> Math::max;
                default -> null;
            };
            if (step == null) return null;
            double total = source.doubles[0];
            for (int i = 1; i < n; i++) total = step.applyAsDouble(total, source.doubles[i]);
            return new Value.DoubleValue(total);
        }
        if (source.ints == null) return null;
        long best = source.ints[0];
        switch (operation) {
            case "sum" -> {
                try {
                    for (int i = 1; i < n; i++) best = Math.addExact(best, source.ints[i]);
                } catch (ArithmeticException overflow) {
                    throw new RuntimeError("Int overflow");
                }
            }
            case "min" -> { for (int i = 1; i < n; i++) best = Math.min(best, source.ints[i]); }
            case "max" -> { for (int i = 1; i < n; i++) best = Math.max(best, source.ints[i]); }
            default -> { return null; }
        }
        return new Value.IntValue(best);
    }

    static Value dot(Value.ArrayValue left, Value.ArrayValue right) {
        int n = left.size();
        if (n == 0 || n != right.size()) return null;
        if (left.doubles != null && right.doubles != null) {
            double total = 0;
            for (int i = 0; i < n; i++) total += left.doubles[i] * right.doubles[i];
            return new Value.DoubleValue(total);
        }
        if (left.ints == null || right.ints == null) return null;
        long total = 0;
        try {
            for (int i = 0; i < n; i++) total = Math.addExact(total, Math.multiplyExact(left.ints[i], right.ints[i]));
        } catch (ArithmeticException overflow) {
            throw new RuntimeError("Int overflow");
        }
        return new Value.IntValue(total);
    }

    /** Rows of the same length that all hold Doubles, or null. */
    private static double[][] matrix(List<Value> rows) {
        double[][] result = new double[rows.size()][];
        for (int i = 0; i < result.length; i++) {
            if (!(rows.get(i) instanceof Value.ArrayValue row) || row.doubles == null) return null;
            if (i > 0 && row.size() != ((Value.ArrayValue) rows.get(0)).size()) return null;
            result[i] = row.doubles;
        }
        return result;
    }

    static Value.ArrayValue product(List<Value> left, List<Value> right) {
        if (left.isEmpty() || right.isEmpty()) return null;
        double[][] a = matrix(left), b = matrix(right);
        if (a == null || b == null || ((Value.ArrayValue) left.get(0)).size() != b.length) return null;
        int width = ((Value.ArrayValue) right.get(0)).size();
        Value[] rows = new Value[a.length];
        for (int row = 0; row < a.length; row++) {
            double[] out = new double[width];
            for (int k = 0; k < b.length; k++) {
                double factor = a[row][k];
                double[] line = b[k];
                for (int column = 0; column < width; column++) out[column] += factor * line[column];
            }
            for (int column = 0; column < width; column++) out[column] += 0.0;
            rows[row] = Value.ArrayValue.of(out);
        }
        return Value.ArrayValue.of(rows);
    }

    static Value.ArrayValue column(List<Value> rows, long column) {
        double[] out = new double[rows.size()];
        for (int i = 0; i < out.length; i++) {
            if (!(rows.get(i) instanceof Value.ArrayValue row) || row.doubles == null || column < 0 || column >= row.size()) return null;
            out[i] = row.doubles[(int) column];
        }
        return out.length == 0 ? null : Value.ArrayValue.of(out);
    }

    static Value.ArrayValue sorted(Value.ArrayValue source) {
        if (source.ints != null) {
            long[] out = java.util.Arrays.copyOf(source.ints, source.size());
            java.util.Arrays.sort(out);
            return Value.ArrayValue.of(out);
        }
        if (source.doubles == null) return null;
        double[] out = java.util.Arrays.copyOf(source.doubles, source.size());
        java.util.Arrays.sort(out);
        return Value.ArrayValue.of(out);
    }

    /** Running totals. */
    static Value.ArrayValue cumulative(Value.ArrayValue source) {
        if (source.ints != null) {
            long[] out = new long[source.size()];
            long total = 0;
            try {
                for (int i = 0; i < out.length; i++) out[i] = total = Math.addExact(total, source.ints[i]);
            } catch (ArithmeticException overflow) {
                throw new RuntimeError("Int overflow");
            }
            return Value.ArrayValue.of(out);
        }
        if (source.doubles == null) return null;
        double[] out = new double[source.size()];
        double total = 0;
        for (int i = 0; i < out.length; i++) out[i] = total += source.doubles[i];
        return Value.ArrayValue.of(out);
    }
}
