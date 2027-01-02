package lunet.runtime;

import java.util.ArrayList;
import java.util.List;

/** Arrays with any number of dimensions, which are arrays of arrays whose lengths have to agree. */
final class ArrayShapes {
    private ArrayShapes() {}

    private static Value.ArrayValue array(Value value) {
        if (value instanceof Value.ArrayValue array) return array;
        throw new RuntimeError("Expected Array");
    }

    /** How long the arrays are at every level; levels below an empty one count as empty. */
    static int[] shape(Value.ArrayValue array, int rank) {
        int[] shape = new int[rank];
        Value.ArrayValue at = array;
        for (int i = 0; i < rank; i++) {
            shape[i] = at.size();
            if (i + 1 == rank || at.size() == 0) break;
            at = array(at.get(0));
        }
        verify(array, shape, 0);
        return shape;
    }

    private static void verify(Value.ArrayValue array, int[] shape, int level) {
        if (array.size() != shape[level]) throw new RuntimeError("Array shapes differ");
        if (level + 1 < shape.length) for (Value part : array.values()) verify(array(part), shape, level + 1);
    }

    /** The axes that were asked for, each at most once. */
    static int[] axes(Value given, int rank) {
        List<Value> values = given instanceof Value.ArrayValue array ? array.values() : List.of(given);
        int[] axes = new int[values.size()];
        boolean[] seen = new boolean[rank];
        for (int i = 0; i < axes.length; i++) {
            long axis = ((Value.IntValue) values.get(i)).value();
            if (axis < 0 || axis >= rank) {
                throw new RuntimeError("Axis must be " + (rank == 2 ? "0 or 1" : "0 to " + (rank - 1)) + ", not " + axis);
            }
            axes[i] = (int) axis;
            if (seen[axes[i]]) throw new RuntimeError("Axis " + axes[i] + " is given twice");
            seen[axes[i]] = true;
        }
        return axes;
    }

    /** The axes that are left when these are taken away, and then these, both from the outermost. */
    static int[] last(int[] axes, int rank) {
        boolean[] taken = new boolean[rank];
        for (int axis : axes) taken[axis] = true;
        int[] order = new int[rank];
        int at = 0;
        for (int axis = 0; axis < rank; axis++) if (!taken[axis]) order[at++] = axis;
        for (int axis = 0; axis < rank; axis++) if (taken[axis]) order[at++] = axis;
        return order;
    }

    static int[] ordered(int[] shape, int[] order) {
        int[] result = new int[order.length];
        for (int i = 0; i < order.length; i++) result[i] = shape[order[i]];
        return result;
    }

    /** The elements in the order that they have when the axes change places. */
    static Value.ArrayValue permuted(Value.ArrayValue flat, int[] shape, int[] order) {
        int rank = shape.length, total = flat.size();
        int[] strides = new int[rank], counts = new int[rank];
        for (int i = rank - 1, size = 1; i >= 0; i--) {
            strides[i] = size;
            size *= shape[i];
        }
        long[] ints = flat.ints == null ? null : new long[total];
        double[] doubles = flat.doubles == null ? null : new double[total];
        Value[] items = ints == null && doubles == null ? new Value[total] : null;
        for (int to = 0, from = 0; to < total; to++) {
            if (ints != null) ints[to] = flat.ints[from];
            else if (doubles != null) doubles[to] = flat.doubles[from];
            else items[to] = flat.items[from];
            for (int i = rank - 1; i >= 0; i--) {
                from += strides[order[i]];
                if (++counts[i] < shape[order[i]]) break;
                from -= strides[order[i]] * shape[order[i]];
                counts[i] = 0;
            }
        }
        return Value.ArrayValue.prefix(ints, doubles, items, total);
    }

    static Value.ArrayValue nested(Value.ArrayValue flat, int[] shape, int levels) { return nested(flat, shape, levels, 0, 0); }

    private static Value.ArrayValue nested(Value.ArrayValue flat, int[] shape, int levels, int level, int from) {
        if (level + 1 == levels) return new Value.ArrayValue(flat.values().subList(from, from + shape[level]));
        int size = 1;
        for (int i = level + 1; i < levels; i++) size *= shape[i];
        List<Value> parts = new ArrayList<>(shape[level]);
        for (int i = 0; i < shape[level]; i++) parts.add(nested(flat, shape, levels, level + 1, from + i * size));
        return new Value.ArrayValue(parts);
    }

    /** The sizes for so many elements; one of them may be -1, which stands for what is left. */
    static int[] sizes(Value given, int count, int limit) {
        List<Value> values = array(given).values();
        int[] sizes = new int[values.size()];
        int open = -1;
        long known = 1;
        boolean good = true;
        for (int i = 0; i < sizes.length; i++) {
            long size = ((Value.IntValue) values.get(i)).value();
            sizes[i] = size < -1 || size > limit ? -2 : (int) size;
            if (size == -1 && open < 0) open = i;
            else if (size < 0 || size > limit) good = false;
            else if (good) good = (known *= size) <= limit;
        }
        if (good && open >= 0) {
            good = known > 0 && count % known == 0;
            if (good) {
                sizes[open] = (int) (count / known);
                known *= sizes[open];
            }
        }
        if (good && known == count) return sizes;
        StringBuilder text = new StringBuilder();
        for (Value value : values) text.append(text.isEmpty() ? "" : " x ").append(((Value.IntValue) value).value());
        throw new RuntimeError("Cannot reshape " + count + " elements to " + text);
    }

    // ---- a[.., 0]: three numbers for every axis, which are 0 for all of it, 1 for one place, 2 for a ..< b or 3 for a .. b, then a and b

    private static long at(List<Value> axes, int i) { return ((Value.IntValue) axes.get(i)).value(); }

    private static int place(List<Value> axes, int i, int size) {
        long place = at(axes, i + 1);
        if (place < 0 || place >= size) throw new RuntimeError("Array index out of bounds: " + place);
        return (int) place;
    }

    private static int[] range(List<Value> axes, int i, int size) {
        if (at(axes, i) == 0) return new int[] {0, size};
        long from = at(axes, i + 1), end = at(axes, i + 2), to = end == Long.MAX_VALUE ? end : end + (at(axes, i) == 3 ? 1 : 0);
        if (from < 0 || from > to || to > size) throw new RuntimeError("slice out of range: " + from + " to " + to);
        return new int[] {(int) from, (int) to};
    }

    static Value chosen(Value.ArrayValue source, List<Value> axes, int i) {
        boolean last = i + 3 == axes.size();
        if (at(axes, i) == 1) {
            Value one = source.get(place(axes, i, source.size()));
            return last ? one : chosen(array(one), axes, i + 3);
        }
        int[] range = range(axes, i, source.size());
        List<Value> part = source.values().subList(range[0], range[1]);
        if (last) return new Value.ArrayValue(part);
        List<Value> result = new ArrayList<>(part.size());
        for (Value each : part) result.add(chosen(array(each), axes, i + 3));
        return new Value.ArrayValue(result);
    }

    /** `value` is for every chosen element, or an array with the shape of what is chosen. */
    static Value replaced(Value.ArrayValue source, List<Value> axes, int i, Value value, boolean single) {
        boolean last = i + 3 == axes.size();
        List<Value> items = new ArrayList<>(source.values());
        if (at(axes, i) == 1) {
            int place = place(axes, i, source.size());
            items.set(place, last ? value : replaced(array(items.get(place)), axes, i + 3, value, single));
            return new Value.ArrayValue(items);
        }
        int[] range = range(axes, i, source.size());
        int count = range[1] - range[0];
        if (!single && array(value).size() != count) {
            throw new RuntimeError("Array lengths differ: " + count + " and " + array(value).size());
        }
        for (int k = 0; k < count; k++) {
            Value each = single ? value : array(value).get(k);
            items.set(range[0] + k, last ? each : replaced(array(items.get(range[0] + k)), axes, i + 3, each, single));
        }
        return new Value.ArrayValue(items);
    }
}
