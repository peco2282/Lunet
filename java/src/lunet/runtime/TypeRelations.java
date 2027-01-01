package lunet.runtime;

/** Relations between declared types, independent of the values in a call. */
final class TypeRelations {
    private TypeRelations() {}

    static boolean subtype(Node actual, Node expected) {
        TypeArguments.requireClosed(actual, 0);
        TypeArguments.requireClosed(expected, 0);
        return subtype(actual, expected, 0);
    }

    private static boolean subtype(Node actual, Node expected, int depth) {
        if (depth >= 128) throw new RuntimeError("Type relation nesting limit exceeded");
        if ("NullableType".equals(expected.kind())) {
            Node base = expected.child("baseType");
            return subtype("NullableType".equals(actual.kind()) ? actual.child("baseType") : actual,
                    base, depth + 1);
        }
        if ("NullableType".equals(actual.kind())) return false;
        if ("AnyType".equals(expected.kind())) return true;
        if (ObjectSupport.sameType(actual, expected)) return true;
        if ("NothingType".equals(actual.kind())) return true;
        if ("ResultType".equals(actual.kind()) && "ResultType".equals(expected.kind())) {
            var written = expected.children("typeArguments");
            var found = actual.children("typeArguments");
            // an untyped Result accepts every Result, but says too little to stand for a typed one
            if (written.isEmpty()) return true;
            if (found.size() != written.size()) return false;
            for (int i = 0; i < found.size(); i++) if (!subtype(found.get(i), written.get(i), depth + 1)) return false;
            return true;
        }
        if (actual.kind().equals(expected.kind()) && ("RecordType".equals(actual.kind()) || "InterfaceType".equals(actual.kind()))
                && actual.target() != null && actual.target() == expected.target()) {
            return ObjectSupport.conforms(expected.target(), actual.children("typeArguments"), expected.children("typeArguments"));
        }
        if ("ClassType".equals(actual.kind()) && "ClassType".equals(expected.kind())) {
            if (!ObjectSupport.lineage(actual.target()).contains(expected.target())) return false;
            return expected.target().children("typeParameters").isEmpty() || ObjectSupport.conforms(expected.target(),
                    ObjectSupport.argumentsFor(actual.target(), actual.children("typeArguments"), expected.target()),
                    expected.children("typeArguments"));
        }
        if (("ClassType".equals(actual.kind()) || "RecordType".equals(actual.kind()))
                && "InterfaceType".equals(expected.kind())) {
            if (!ObjectSupport.interfaces(actual.target()).contains(expected.target())) return false;
            return expected.target().children("typeParameters").isEmpty() || ObjectSupport.conforms(expected.target(),
                    ObjectSupport.argumentsFor(actual.target(), actual.children("typeArguments"), expected.target()),
                    expected.children("typeArguments"));
        }
        if ("FunctionType".equals(actual.kind()) && "FunctionType".equals(expected.kind())) {
            var inputs = actual.children("parameterTypes");
            var accepted = expected.children("parameterTypes");
            if (inputs.size() != accepted.size()) return false;
            for (int i = 0; i < inputs.size(); i++) {
                if (!subtype(accepted.get(i), inputs.get(i), depth + 1)) return false;
            }
            return subtype(actual.child("returnType"), expected.child("returnType"), depth + 1);
        }
        // Arrays remain invariant, including arrays whose element is Any.
        return false;
    }
}
