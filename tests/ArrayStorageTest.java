import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import lunet.runtime.Interpreter;
import lunet.runtime.RuntimeError;
import lunet.runtime.SourceParser;
import lunet.runtime.Value;

/** Arrays keep numbers unboxed, share storage when appending and index searches; none of it may be visible. */
public final class ArrayStorageTest {
    public static void main(String[] args) {
        printed("branches of one array stay apart", "[1, 2, 3, 10] [1, 2, 3, 20] [1, 2, 3]", """
                val base = [1, 2].append(3)
                val left = base.append(10)
                val right = base.append(20)
                print($"${left} ${right} ${base}")
                """);
        printed("a slice does not grow into its source", "[1, 2, 9] [1, 2, 3, 4]", """
                val base = [1, 2, 3, 4]
                val part = base[0 ..< 2].append(9)
                print($"${part} ${base}")
                """);
        printed("nullable elements after plain ones", "[1, 2, null]", """
                val xs: Array<Int?> = [1, 2]
                print(xs.append(null as Int?))
                """);
        printed("empty arrays take any element", "[a] [1.5] [1]", """
                val a: Array<String> = []
                val b: Array<Double> = []
                val c: Array<Int> = []
                print($"${a.append("a")} ${b.append(1.5)} ${c.append(1)}")
                """);
        // many searches switch to the index; a shorter array must not see what a longer one added
        printed("search in arrays that share storage", "0 false true 499", """
                var xs: Array<Int> = []
                for i in 0 ..< 500 { xs = xs.append(i) }
                val short = xs[0 ..< 500]
                val long = xs.append(1000)
                var misses = 0
                for i in 0 ..< 2000 { if !(long.contains(i % 500)) { misses += 1 } }
                for i in 0 ..< 50 { if xs.contains(1000) { misses += 1 } }
                print($"${misses} ${xs.contains(1000)} ${long.contains(1000)} ${xs.indexOf(499)}")
                """);
        printed("records as keys", "10 40 true false", """
                record Point(x: Int, y: Int)
                var points: Array<Point> = []
                for i in 0 ..< 50 { points = points.append(Point(i % 40, 0)) }
                var found = 0
                for i in 0 ..< 200 { found = points.indexOf(Point(10, 0)) }
                print($"${found} ${points.distinct().length} ${Point(3, 0) in points} ${Point(3, 1) in points}")
                """);
        printed("more than 100,000 elements", "1000000 499999500000.0", """
                var xs: Array<Double> = []
                for i in 0 ..< 1000000 { xs = xs.append(i.toDouble()) }
                print($"${xs.length} ${xs.sum().format(1)}")
                """);
        fails("an Int overflow inside an array", "overflow", "print([9223372036854775807] + [1])");
        fails("a Double overflow inside an array", "overflow", "val x = [1.0e308]\nprint(x * 10.0)");
        fails("a division by zero inside an array", "Division by zero", "print([1.0] / [0.0])");
        randomOperations();
        System.out.println("Array storage tests passed");
    }

    /** Applies the same random edits to arrays and to plain lists, keeping several versions alive. */
    private static void randomOperations() {
        Random random = new Random(7);
        for (int round = 0; round < 40; round++) {
            boolean text = round % 3 == 2, real = round % 3 == 1;
            List<List<Object>> expected = new ArrayList<>(List.of(List.of()));
            StringBuilder source = new StringBuilder("val v0: Array<" + (text ? "String" : real ? "Double" : "Int") + "> = []\n");
            StringBuilder wanted = new StringBuilder();
            for (int step = 1; step <= 60; step++) {
                int from = random.nextInt(expected.size());
                if (random.nextInt(3) > 0) from = expected.size() - 1;
                List<Object> next = new ArrayList<>(expected.get(from));
                int number = random.nextInt(8);
                Object item = text ? "s" + number : real ? (Object) (number + 0.5) : (Object) number;
                String literal = text ? "\"s" + number + "\"" : item.toString();
                String edit;
                switch (random.nextInt(next.isEmpty() ? 1 : 5)) {
                    case 1 -> { int at = random.nextInt(next.size()); next.set(at, item); edit = ".updated(" + at + ", " + literal + ")"; }
                    case 2 -> { int at = random.nextInt(next.size() + 1); next = new ArrayList<>(next.subList(0, at)); edit = "[0 ..< " + at + "]"; }
                    case 3 -> { int other = random.nextInt(expected.size()); next.addAll(expected.get(other)); edit = ".concat(v" + other + ")"; }
                    default -> { next.add(item); edit = ".append(" + literal + ")"; }
                }
                if (next.size() > 200) { next = new ArrayList<>(next.subList(0, 5)); edit += "[0 ..< 5]"; }
                source.append("val v").append(step).append(" = v").append(from).append(edit).append('\n');
                source.append("print(v").append(step).append(".indexOf(").append(literal).append("))\n");
                wanted.append(next.indexOf(item)).append('\n');
                expected.add(next);
            }
            for (int i = 0; i < expected.size(); i++) {
                source.append("print(v").append(i).append(")\n");
                wanted.append(expected.get(i)).append('\n');
            }
            String actual = String.join("\n", run(source.toString())) + "\n";
            if (!actual.equals(wanted.toString())) throw new AssertionError("round " + round + "\n" + source);
        }
    }

    private static List<String> run(String source) {
        List<String> printed = new ArrayList<>();
        new Interpreter(500_000_000, 1000, printed::add).executeFile(SourceParser.parse(source));
        return printed;
    }

    private static void printed(String name, String expected, String source) {
        String actual = String.join("\n", run(source));
        if (!actual.equals(expected)) throw new AssertionError(name + ": " + actual);
    }

    private static void fails(String name, String message, String source) {
        try {
            run(source);
        } catch (RuntimeError error) {
            if (error.getMessage().contains(message)) return;
            throw new AssertionError(name + ": " + error.getMessage());
        }
        throw new AssertionError(name + ": no error");
    }
}
