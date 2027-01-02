package lunet.runtime;

import java.util.Arrays;
import java.util.function.BiPredicate;

/** Finds the first position of a value in an array that only ever grows at its end. */
final class ArrayIndex {
    /** Positions plus one, by hash; a probe sequence visits equal hashes in the order they were added. */
    private int[] slots = new int[64];
    private int[] hashes = new int[64];
    private int covered;
    private int filled;

    /** Values whose equality is decided by their contents. */
    static boolean supports(Value value) {
        if (value instanceof Value.RecordValue record) return record.fields().stream().allMatch(ArrayIndex::supports);
        if (value instanceof Value.EnumValue constant) return constant.fields().stream().allMatch(ArrayIndex::supports);
        if (value instanceof VmObject object) {
            if (!object.type.structural()) return false;
            for (int i = 0; i < object.type.fields.length(); i++) if (!supports(object.field(i))) return false;
            return true;
        }
        return value instanceof Value.IntValue || value instanceof Value.DoubleValue
                || value instanceof Value.StringValue || value instanceof Value.BoolValue;
    }

    static int hash(Value value) {
        int hash;
        if (value instanceof Value.IntValue number) hash = Long.hashCode(number.value());
        else if (value instanceof Value.DoubleValue number) hash = Double.hashCode(number.value());
        else if (value instanceof Value.StringValue text) hash = text.value().hashCode();
        else if (value instanceof Value.BoolValue bool) hash = bool.value() ? 1 : 2;
        else if (value instanceof Value.RecordValue record) {
            hash = System.identityHashCode(record.declaration());
            for (Value field : record.fields()) hash = hash * 31 + hash(field);
        } else if (value instanceof Value.EnumValue constant) {
            hash = System.identityHashCode(constant.entry());
            for (Value field : constant.fields()) hash = hash * 31 + hash(field);
        } else if (value instanceof VmObject object && object.type.structural()) {
            hash = (object.type.identity() + 1) * 0x9E3779B1;
            for (int i = 0; i < object.type.fields.length(); i++) hash = hash * 31 + hash(object.field(i));
        } else hash = 0;
        hash *= 0x9E3779B9;
        return hash ^ hash >>> 15;
    }

    int find(Value.ArrayValue array, Value wanted, BiPredicate<Value, Value> same) {
        for (; covered < array.size(); covered++) add(array, covered);
        int hash = hash(wanted), mask = slots.length - 1;
        for (int slot = hash & mask; slots[slot] != 0; slot = slot + 1 & mask) {
            int position = slots[slot] - 1;
            // positions behind this array belong to a longer one that shares the storage
            if (hashes[slot] == hash && position < array.size() && same.test(array.get(position), wanted)) return position;
        }
        return -1;
    }

    private void add(Value.ArrayValue array, int position) {
        if (filled * 2 >= slots.length) enlarge();
        Value value = array.get(position);
        int hash = hash(value), mask = slots.length - 1, slot = hash & mask;
        for (; slots[slot] != 0; slot = slot + 1 & mask) {
            // only the first of equal values is ever the answer
            if (hashes[slot] == hash && array.get(slots[slot] - 1).equals(value)) return;
        }
        slots[slot] = position + 1;
        hashes[slot] = hash;
        filled++;
    }

    private void enlarge() {
        int[] oldSlots = slots, oldHashes = hashes;
        slots = new int[oldSlots.length * 2];
        hashes = new int[slots.length];
        int mask = slots.length - 1;
        // in the order of positions, so that equal hashes keep their order
        long[] entries = new long[filled];
        int count = 0;
        for (int i = 0; i < oldSlots.length; i++) if (oldSlots[i] != 0) entries[count++] = (long) oldSlots[i] << 32 | oldHashes[i] & 0xFFFFFFFFL;
        Arrays.sort(entries);
        for (long entry : entries) {
            int hash = (int) entry, slot = hash & mask;
            while (slots[slot] != 0) slot = slot + 1 & mask;
            slots[slot] = (int) (entry >>> 32);
            hashes[slot] = hash;
        }
    }
}
