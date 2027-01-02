package lunet.runtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lunet.runtime.VmProgram.Function;
import lunet.runtime.VmProgram.Op;
import lunet.runtime.VmProgram.Type;

/**
 * 型検査まで済んだ .ln の構文木を命令列（{@link VmProgram}）に変換します。
 * 式の型は {@link SourceBinder} が {@link SourceNode#type} に残したものを使います。型引数の情報は残しません。
 * 変換できない機能は {@link Unsupported} で知らせ、呼び出し側が構文木のまま実行します。
 */
public final class VmCompiler {
    /** The program uses something only the tree interpreter can run. */
    public static final class Unsupported extends RuntimeException {
        Unsupported(String message) { super(message, null, false, false); }
    }

    private final VmProgram program = new VmProgram();
    private final ParentMap parents;
    /** By declaration and by the text of its type arguments, which is empty unless they matter while running. */
    private final Map<Node, Map<String, Integer>> functions = new IdentityHashMap<>();
    private final Map<Node, Map<String, Integer>> selectors = new IdentityHashMap<>();
    private final Map<String, Integer> bridges = new java.util.HashMap<>();
    private final Map<Node, Type> types = new IdentityHashMap<>();
    private final Map<Node, Integer> declarations = new IdentityHashMap<>();
    private final Set<Node> instantiated = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Object, Integer> strings = new java.util.HashMap<>();
    private final Map<Double, Integer> numbers = new java.util.HashMap<>();
    /** Bodies still to be compiled; they come after the top level, which settles the kinds of the globals. */
    private final Deque<Runnable> pending = new ArrayDeque<>();

    /** Top-level variables that functions use. */
    private final Map<Node, Slot> globals = new IdentityHashMap<>();
    private final Set<Node> shared = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> unsafe = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> assigned = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> cells = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Array variables with an assignment of the form {@code x = x.updated(...)}. */
    private final Set<Node> updated = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Those of the form {@code x = x.updated(i, x[i].updated(j, …))}. */
    private final Set<Node> matrices = Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * Whether something looks at type arguments while the program runs. Then every generic function and type is
     * compiled once for each combination of type arguments, so that a value knows them by its type; otherwise one
     * version serves all, and the type arguments are forgotten.
     */
    private final boolean typed;

    private static final class NeedsTypes extends RuntimeException {
        NeedsTypes() { super(null, null, false, false); }
    }

    private VmCompiler(ParentMap parents, boolean typed) {
        this.parents = parents;
        this.typed = typed;
    }

    public static VmProgram compile(Node root, NativeLibrary natives) {
        try {
            return compile(root, natives, false);
        } catch (NeedsTypes again) {
            return compile(root, natives, true);
        }
    }

    private static VmProgram compile(Node root, NativeLibrary natives, boolean typed) {
        Interpreter checks = new Interpreter(1, 1, text -> { }).withNatives(natives);
        VmCompiler compiler = new VmCompiler(checks.prepare(root), typed);
        // what runs at the top level: first the constants of imported files
        List<Node> statements = new ArrayList<>(checks.constants());
        statements.addAll(root.children("statements"));
        compiler.analyze(statements);
        compiler.main(root, checks.constants());
        do {
            while (!compiler.pending.isEmpty()) compiler.pending.removeFirst().run();
        } while (compiler.answer());
        compiler.finishTypes();
        return compiler.program;
    }

    // ---- type arguments, where they matter while running ----

    /** The type with its type arguments that the objects of a type have. */
    private final Map<Type, Node> selves = new java.util.LinkedHashMap<>();
    private final Map<Node, Map<String, Type>> instances = new IdentityHashMap<>();
    /** The types that a check looks for, each with a number of its own like a declaration. */
    private final Map<String, Node> wanted = new java.util.LinkedHashMap<>();
    private final List<Receiver> receivers = new ArrayList<>();
    private final List<Message> messages = new ArrayList<>();

    /** An object type whose methods are compiled when a call may reach them. */
    private static final class Receiver {
        final Type type;
        final Map<Node, Node> slots, bindings;
        /** The slot that the body of a lambda answers. */
        final Node single;
        final int body;
        /** How many of the messages were looked at. */
        int seen;
        final Map<Integer, Integer> answers = new java.util.TreeMap<>();
        Receiver(Type type, Map<Node, Node> slots, Map<Node, Node> bindings, Node single, int body) {
            this.type = type;
            this.slots = slots;
            this.bindings = bindings;
            this.single = single;
            this.body = body;
        }
    }

    /** What a call asks for: a method, or something made up here that depends on the type of the object. */
    private record Message(int selector, Node slot, Map<Node, Node> bindings, java.util.function.ToIntFunction<Receiver> answer) {}

    /** Compiles the methods that calls may reach by now; false when there was nothing left to do. */
    private boolean answer() {
        for (int i = 0; i < receivers.size(); i++) {
            Receiver receiver = receivers.get(i);
            for (; receiver.seen < messages.size(); receiver.seen++) {
                Message message = messages.get(receiver.seen);
                if (!receiver.slots.containsKey(message.slot) && selves.get(receiver.type).target() != message.slot) continue;
                Node method = receiver.slots.get(message.slot);
                if (message.answer != null) receiver.answers.put(message.selector, message.answer.applyAsInt(receiver));
                else if (message.slot == receiver.single) receiver.answers.put(message.selector, receiver.body);
                else if (ObjectSupport.concrete(method)) {
                    Map<Node, Node> bindings = new IdentityHashMap<>(receiver.bindings);
                    bindings.putAll(message.bindings);
                    receiver.answers.put(message.selector, implementation(message.selector, method, bindings));
                }
            }
        }
        return !pending.isEmpty() || receivers.stream().anyMatch(each -> each.seen < messages.size());
    }

    private void finishTypes() {
        for (Receiver receiver : receivers) {
            receiver.type.methods = receiver.answers.entrySet().stream()
                    .flatMapToInt(each -> java.util.stream.IntStream.of(each.getKey(), each.getValue())).toArray();
        }
        selves.forEach((type, self) -> {
            List<Integer> belongs = new ArrayList<>();
            for (int each : type.belongs) belongs.add(each);
            for (Node each : wanted.values()) if (typing(() -> TypeRelations.subtype(self, each))) belongs.add(declaration(each));
            type.belongs = belongs.stream().mapToInt(Integer::intValue).toArray();
        });
    }

    private static <T> T typing(java.util.function.Supplier<T> question) {
        try {
            return question.get();
        } catch (RuntimeError problem) {
            throw new Unsupported("type arguments here (" + problem.getMessage() + ")");
        }
    }

    private static Environment environment(Map<Node, Node> bindings) {
        Environment result = new Environment(null);
        result.bindTypes(bindings);
        return result;
    }

    private static Node close(Node type, Environment environment) {
        return typing(() -> {
            Node result = environment.resolveType(type);
            TypeArguments.requireClosed(result, 0);
            return result;
        });
    }

    /** The same text for the same type. */
    private String text(Node type) {
        StringBuilder result = new StringBuilder();
        text(type, result);
        return result.toString();
    }

    private void text(Node type, StringBuilder result) {
        // a function that calls itself with ever larger type arguments has no end here
        if (result.length() > 1000) throw new Unsupported("type arguments that grow without end");
        result.append(type.kind());
        if (type.target() != null) result.append('#').append(declaration(type.target()));
        for (String role : List.of("elementType", "baseType", "typeArguments", "parameterTypes", "returnType")) {
            List<Node> children = type.children(role);
            if (children.isEmpty()) continue;
            result.append('(');
            for (Node child : children) {
                text(child, result);
                result.append(',');
            }
            result.append(')');
        }
    }

    /** What the declaration can see of the bindings, as text. */
    private String key(Node declaration, Map<Node, Node> bindings) {
        if (!typed) return "";
        StringBuilder result = new StringBuilder();
        for (Node at = declaration; at != null; at = parents.get(at)) {
            for (Node parameter : at.children("typeParameters")) {
                Node actual = bindings.get(parameter);
                if (actual == null) throw new Unsupported("an unknown type argument");
                result.append(text(actual)).append(';');
            }
        }
        if (program.functions.size() > 50_000) throw new Unsupported("so many combinations of type arguments");
        return result.toString();
    }

    private static String typeKind(Node declaration) {
        return switch (declaration.kind()) {
            case "RecordDeclaration" -> "RecordType";
            case "EnumDeclaration" -> "EnumType";
            default -> ObjectSupport.isInterface(declaration) ? "InterfaceType" : "ClassType";
        };
    }

    /** The type to create objects with: a type of its own below the common one for each list of type arguments. */
    private Type instance(Node declaration, List<Node> arguments) {
        if (!typed) return type(declaration, true);
        boolean entry = "EnumEntry".equals(declaration.kind());
        Node owner = entry ? parents.get(declaration) : declaration;
        Node self = TypeArguments.instantiate(typeKind(owner), owner, arguments);
        Type common = type(declaration, false);
        Map<String, Type> made = instances.computeIfAbsent(declaration, key -> new java.util.HashMap<>());
        Type known = made.get(text(self));
        if (known != null) return known;
        Type type = common;
        if (!arguments.isEmpty()) {
            type = newType(common.kind, common.name, common.fields);
            type.parent = common.id;
            type.tag = common.tag;
            type.belongs = common.belongs;
        }
        made.put(text(self), type);
        selves.put(type, self);
        if (!entry) {
            receivers.add(new Receiver(type, ObjectSupport.methods(declaration),
                    typing(() -> ObjectSupport.bindings(declaration, arguments)), null, -1));
        }
        return type;
    }

    /** Whether the type of a member may differ between objects that one variable can hold. */
    private static boolean varies(Node owner, Node type) {
        if (type == null) return false;
        if ("TypeParameterType".equals(type.kind())) {
            return owner.children("typeParameters").contains(type.target()) && TypeArguments.variance(type.target()) != 0;
        }
        for (String role : List.of("elementType", "baseType", "typeArguments", "parameterTypes", "returnType")) {
            for (Node child : type.children(role)) if (varies(owner, child)) return true;
        }
        return false;
    }

    // ---- looking at the whole program first ----

    private static final Set<String> INLINE = Set.of("ArrayMap", "ArrayFilter", "ArrayAny", "ArrayAll", "ArrayFind",
            "ArrayFold", "ResultMap", "ResultMapError", "ResultFlatMap");

    /** A lambda written where it is applied becomes part of the function around it. */
    private boolean inlined(Node lambda) {
        Node parent = parents.get(lambda);
        return "FunctionLambdaExpression".equals(lambda.kind()) && parent != null && parent.child("function") == lambda
                && (INLINE.contains(parent.kind()) || "ArrayExtra".equals(parent.kind())
                && Set.of("count", "reduce").contains(parent.property("operation")));
    }

    private boolean declaresFunction(Node node) {
        return Set.of("FunctionDeclaration", "MethodDeclaration").contains(node.kind())
                && !"ResultMatchExpression".equals(parents.get(node) == null ? "" : parents.get(node).kind());
    }

    /** Whether loops and calls look for a cancellation, which only something in the program can ask for. */
    private boolean polls;

    private void analyze(List<Node> main) {
        boolean starts = false, stops = false;
        for (Node node : parents.keySet()) {
            starts |= "AsyncExpression".equals(node.kind());
            stops |= "CancelStatement".equals(node.kind())
                    || "TaskScopeExpression".equals(node.kind()) && !"block".equals(node.property("operator"));
        }
        polls = starts && stops;
        for (Node node : parents.keySet()) {
            if (Set.of("AssignmentStatement", "NullCoalescingAssignment").contains(node.kind())) {
                Node declaration = node.child("target").target();
                assigned.add(declaration);
                if (selfUpdate(node, "ArrayUpdated")) updated.add(declaration);
                if (rowUpdate(node)) matrices.add(declaration);
            }
            if (fieldUpdate(node)) updated.add(node.target());
        }
        for (Node node : parents.keySet()) {
            if (!"VariableReference".equals(node.kind())) continue;
            Node declaration = node.target(), home = parents.get(declaration);
            boolean crossed = false;
            for (Node at = parents.get(node), below = node; at != null && at != home; below = at, at = parents.get(at)) {
                // the constants of an imported file are computed in a function of their own
                if (declaresFunction(at) || "File".equals(at.kind())) {
                    if (home != null && "File".equals(home.kind())) shared.add(declaration);
                    break;
                }
                if (apart(at)) crossed = true;
            }
            if (crossed && assigned.contains(declaration)) cells.add(declaration);
        }
        cells.removeAll(shared);
        // a function that runs before the variable is initialized has to notice
        boolean calls = false;
        for (Node statement : main) {
            if (!declaresFunction(statement)) calls |= mentions(statement, VmCompiler::runsCode);
            if (calls && shared.contains(statement)) unsafe.add(statement);
        }
    }

    /** Whether the node becomes a function of its own that captures the variables it uses. */
    private boolean apart(Node node) {
        return "AsyncExpression".equals(node.kind()) || "LambdaBody".equals(node.kind()) && !inlined(parents.get(node));
    }

    private static boolean selfUpdate(Node assignment, String kind) {
        if (!"AssignmentStatement".equals(assignment.kind()) || assignment.property("operator") != null) return false;
        Node value = assignment.child("value");
        return kind.equals(value.kind()) && "VariableReference".equals(value.child("array").kind())
                && value.child("array").target() == assignment.child("target").target();
    }

    /** Whether the assignment only changes one number in a row of a matrix variable, which nothing in it can see. */
    private boolean rowUpdate(Node assignment) {
        if (!selfUpdate(assignment, "ArrayUpdated")) return false;
        Node outer = assignment.child("value"), inner = outer.child("value"), declaration = assignment.child("target").target();
        if (!"ArrayUpdated".equals(inner.kind()) || !"ArrayAccess".equals(inner.child("array").kind())) return false;
        Node row = inner.child("array"), type = type(row);
        if (!"VariableReference".equals(row.child("array").kind()) || row.child("array").target() != declaration) return false;
        char kind = is(type, "ArrayType") ? kind(type.child("elementType")) : '?';
        return (kind == 'I' || kind == 'D') && same(outer.child("index"), row.child("index")) && !mentions(outer, VmCompiler::assigns)
                && !leaks(inner.child("index"), declaration, false) && !leaks(inner.child("value"), declaration, false);
    }

    /** `this.xs[i] = v`, which changes the array in place while only the field sees it. */
    private static boolean fieldUpdate(Node assignment) {
        if (!"FieldAssignment".equals(assignment.kind()) || assignment.property("operator") != null) return false;
        Node value = assignment.child("value");
        return late(value) && "ArrayUpdated".equals(value.kind()) && ownField(value.child("array"), assignment);
    }

    /** Whether the node reads the field that the assignment sets. */
    private static boolean ownField(Node node, Node assignment) {
        return "RecordFieldAccess".equals(node.kind()) && node.target() == assignment.target()
                && same(node.child("receiver"), assignment.child("receiver"));
    }

    /** `this.rows[i][j] = v` for numbers. */
    private boolean fieldRow(Node assignment) {
        Node outer = assignment.child("value"), inner = outer.child("value");
        if (!late(inner) || !"ArrayUpdated".equals(inner.kind()) || !"ArrayAccess".equals(inner.child("array").kind())) return false;
        Node row = inner.child("array"), type = type(row);
        char kind = is(type, "ArrayType") ? kind(type.child("elementType")) : '?';
        return (kind == 'I' || kind == 'D') && ownField(row.child("array"), assignment) && same(outer.child("index"), row.child("index"));
    }

    private static boolean late(Node node) { return "late".equals(node.property("operator")); }

    /** It calls nothing and assigns nothing. */
    private static boolean still(Node node) {
        return !mentions(node, each -> assigns(each) || runsCode(each) || each.kind().endsWith("FieldAssignment"));
    }

    /** The right `this.xs` of `this.xs = this.xs.append(v)`: nothing sees the old array any more, so the field stays the only one. */
    private boolean fieldAppend(Node node, Node append) {
        Node assignment = parents.get(append);
        return assignment != null && "FieldAssignment".equals(assignment.kind()) && assignment.property("operator") == null
                && append.child("array") == node && assignment.child("value") == append && ownField(node, assignment)
                && still(append.child("value"));
    }

    /** Whether the array of a field that is changed in place is only looked at, before anything can change it. */
    private boolean passing(Node node) {
        Node parent = parents.get(node);
        if (parent == null) return false;
        return switch (parent.kind()) {
            case "ArrayLength", "ArraySize", "ArrayReduction" -> true;
            case "ArrayAppend" -> fieldAppend(node, parent);
            case "ArrayAccess" -> parent.child("array") == node && is(type(parent.child("index")), "IntType")
                    && (late(parent) || still(parent.child("index")));
            default -> false;
        };
    }

    private static boolean same(Node left, Node right) {
        if (!left.kind().equals(right.kind())) return false;
        if ("ThisExpression".equals(left.kind())) return true;
        if ("BinaryExpression".equals(left.kind())) {
            return left.property("operator").equals(right.property("operator"))
                    && same(left.child("left"), right.child("left")) && same(left.child("right"), right.child("right"));
        }
        return "VariableReference".equals(left.kind()) && left.target() == right.target()
                || "IntLiteral".equals(left.kind()) && left.property("value").equals(right.property("value"));
    }

    /** Whether the row that `x[i]` gives is only looked at, as in `x[i][j]`. */
    private static boolean glances(Node row, Node parent) {
        if (parent == null) return false;
        return switch (parent.kind()) {
            case "ArrayLength", "ArraySize", "ArrayReduction" -> true;
            case "ArrayAccess" -> parent.child("array") == row && is(type(parent.child("index")), "IntType");
            default -> false;
        };
    }

    /** Evaluating it neither fails nor does anything. */
    private boolean quiet(Node node) {
        return node.kind().endsWith("Literal") && !"ArrayLiteral".equals(node.kind())
                || "VariableReference".equals(node.kind()) && !unsafe.contains(node.target());
    }

    private static boolean runsCode(Node node) {
        String kind = node.kind();
        return kind.endsWith("Call") && (node.target() == null || !"NativeFunctionDeclaration".equals(node.target().kind()))
                || kind.endsWith("Reference") && !kind.equals("VariableReference");
    }

    private static boolean assigns(Node node) {
        return Set.of("AssignmentStatement", "NullCoalescingAssignment").contains(node.kind());
    }

    /** Whether the condition holds for a node or anything in it. */
    private static boolean mentions(Node node, java.util.function.Predicate<Node> condition) {
        if (condition.test(node)) return true;
        for (List<Node> children : ((SourceNode) node).children.values()) {
            for (Node child : children) if (mentions(child, condition)) return true;
        }
        return false;
    }

    /** Whether an Int is certain not to be below zero. */
    private boolean nonNegative(Node node, int depth) {
        if (depth > 16) return false;
        switch (node.kind()) {
            case "IntLiteral", "ArrayLength", "ArraySize", "StringLength" -> { return true; }
            case "RemainderExpression" -> { return nonNegative(node.child("left"), depth + 1); }
            case "BinaryExpression" -> {
                return !"-".equals(node.property("operator")) && kind(type(node)) == 'I'
                        && nonNegative(node.child("left"), depth + 1) && nonNegative(node.child("right"), depth + 1);
            }
            case "VariableReference" -> {
                Node declaration = node.target(), parent = parents.get(declaration);
                if (assigned.contains(declaration)) return false;
                if ("VariableDeclaration".equals(declaration.kind()) && declaration.child("value") != null) {
                    return kind(type(declaration.child("value"))) == 'I' && nonNegative(declaration.child("value"), depth + 1);
                }
                if (parent == null || !"ForStatement".equals(parent.kind()) || parent.child("variable") != declaration) return false;
                Node range = parent.child("iterable");
                return "RangeExpression".equals(range.kind()) && nonNegative(range.child("start"), depth + 1);
            }
            default -> { return false; }
        }
    }

    /**
     * Array variables that the loop changes in every round and otherwise only reads elements of. One copy before the
     * first round is then enough, and `updated` can write into that.
     */
    private List<Node> exclusive(Node loop) {
        List<Node> result = new ArrayList<>();
        for (Node statement : loop.child("body").children("statements")) {
            if (selfUpdate(statement, "ArrayUpdated")) {
                Node declaration = statement.child("target").target(), type = type(statement.child("value").child("array"));
                char kind = is(type, "ArrayType") ? kind(type.child("elementType")) : '?';
                if ((kind == 'I' || kind == 'D') && !result.contains(declaration) && !leaks(loop, declaration, false)) result.add(declaration);
            }
            if (mentions(statement, each -> Set.of("BreakStatement", "ContinueStatement", "ReturnStatement", "TryExpression",
                    "YieldStatement", "DeferStatement").contains(each.kind()))) break;
        }
        return result;
    }

    /** Whether something in the node may see the array itself, or gives the variable another one. */
    private boolean leaks(Node node, Node declaration, boolean apart) {
        if (apart(node)) apart = true;
        if ("VariableReference".equals(node.kind()) && node.target() == declaration) {
            Node parent = parents.get(node);
            if (apart || parent == null) return true;
            switch (parent.kind()) {
                case "ArrayLength", "ArraySize", "ArrayReduction" -> { return false; }
                case "ArrayAccess" -> {
                    Node index = parent.child("index");
                    return index == node || !is(type(index), "IntType") || mentions(index, VmCompiler::assigns)
                            || !(kind(type(parent)) != 'R' && type(parent) != null) && !glances(parent, parents.get(parent));
                }
                case "ArrayUpdated" -> {
                    Node assignment = parents.get(parent);
                    return parent.child("array") != node || assignment == null || !selfUpdate(assignment, "ArrayUpdated")
                            || assignment.child("value") != parent || mentions(parent, VmCompiler::assigns);
                }
                default -> { return parent.child("target") != node || !selfUpdate(parent, "ArrayUpdated"); }
            }
        }
        for (List<Node> children : ((SourceNode) node).children.values()) {
            for (Node child : children) if (leaks(child, declaration, apart)) return true;
        }
        return false;
    }

    /** Whether evaluating the expression may leave the function around it, which a lambda in it cannot. */
    private static boolean leaves(Node node) {
        if (Set.of("TryExpression", "ReturnStatement").contains(node.kind())) return true;
        if (Set.of("LambdaBody", "AsyncExpression").contains(node.kind())) return false;
        for (List<Node> children : ((SourceNode) node).children.values()) for (Node child : children) if (leaves(child)) return true;
        return false;
    }

    // ---- types and constants ----

    /** I Int, B Bool, D Double, R everything else, or ? where the type is not known. */
    private static char kind(Node type) {
        if (type == null) return '?';
        return switch (type.kind()) {
            case "IntType" -> 'I';
            case "BoolType" -> 'B';
            case "DoubleType" -> 'D';
            default -> 'R';
        };
    }
    private static char stored(Node type) {
        char kind = kind(type);
        return kind == '?' ? 'R' : kind;
    }
    private static Node type(Node node) { return node instanceof SourceNode source ? source.type : null; }
    private static boolean is(Node type, String kind) { return type != null && kind.equals(type.kind()); }
    private static boolean isArray(Node node) { return is(type(node), "ArrayType"); }

    private int string(String text) {
        return strings.computeIfAbsent(text, key -> {
            program.strings.add(text);
            return program.strings.size() - 1;
        });
    }
    private int number(double value) {
        return numbers.computeIfAbsent(value, key -> {
            program.numbers.add(value);
            return program.numbers.size() - 1;
        });
    }
    private int declaration(Node node) {
        return declarations.computeIfAbsent(node, key -> declarations.size());
    }
    private int nativeFunction(String symbol) {
        int index = program.natives.indexOf(symbol);
        if (index >= 0) return index;
        program.natives.add(symbol);
        return program.natives.size() - 1;
    }

    private Type newType(int kind, String name, String fields) {
        Type type = new Type();
        type.id = program.types.size();
        type.kind = kind;
        type.name = name;
        type.fields = fields;
        program.types.add(type);
        return type;
    }

    /** The type of a record, a class or an enum entry, without its methods. */
    private Type type(Node declaration, boolean create) {
        Type type = types.get(declaration);
        if (type == null) {
            if ("EnumEntry".equals(declaration.kind())) {
                Node owner = parents.get(declaration);
                type = newType(VmProgram.ENUM, owner.property("name") + "." + declaration.property("name"),
                        kinds(declaration.children("fields")));
                type.tag = owner.children("entries").indexOf(declaration);
                type.belongs = new int[] {declaration(owner)};
            } else {
                Node parent = declaration.child("superType");
                int above = parent == null ? -1 : type(parent.target(), false).id;
                boolean record = "RecordDeclaration".equals(declaration.kind());
                type = newType(record ? VmProgram.RECORD : VmProgram.CLASS, declaration.property("name"),
                        kinds(ObjectSupport.fields(declaration)));
                type.parent = above;
                List<Node> belongs = new ArrayList<>(ObjectSupport.lineage(declaration));
                belongs.addAll(ObjectSupport.interfaces(declaration));
                type.belongs = belongs.stream().mapToInt(this::declaration).toArray();
            }
            types.put(declaration, type);
        }
        if (create && !"EnumEntry".equals(declaration.kind()) && instantiated.add(declaration)) {
            type.methods = methods(ObjectSupport.methods(declaration), null, -1);
        }
        return type;
    }

    private static String kinds(List<Node> declarations) {
        StringBuilder result = new StringBuilder();
        for (Node each : declarations) result.append(stored(each.child("typeAnnotation")));
        return result.toString();
    }

    /** Pairs of selector and function; the given slot is answered by the body of a lambda. */
    private int[] methods(Map<Node, Node> slots, Node single, int body) {
        List<Node> keys = new ArrayList<>(slots.keySet());
        keys.sort(Comparator.comparing(slot -> slot.property("name")));
        List<Integer> result = new ArrayList<>();
        for (Node slot : keys) {
            int selector = selector(slot, Map.of());
            if (slot == single) {
                result.add(selector);
                result.add(body);
            } else if (ObjectSupport.concrete(slots.get(slot))) {
                result.add(selector);
                result.add(implementation(selector, slots.get(slot), Map.of()));
            }
        }
        return result.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The bindings are those of the method's own type parameters. */
    private int selector(Node method, Map<Node, Node> bindings) {
        Node slot = ObjectSupport.slot(method);
        StringBuilder key = new StringBuilder();
        if (typed) for (Node parameter : slot.children("typeParameters")) key.append(text(bindings.get(parameter))).append(';');
        return selectors.computeIfAbsent(slot, each -> new java.util.HashMap<>()).computeIfAbsent(key.toString(),
                each -> message(slot.property("name"), kinds(slot.children("params")), stored(slot.child("returnType")), slot, bindings, null));
    }

    private int message(String name, String params, char result, Node slot, Map<Node, Node> bindings,
            java.util.function.ToIntFunction<Receiver> answer) {
        int selector = program.selectors.size();
        program.selectors.add(new VmProgram.Selector(name, params, result));
        messages.add(new Message(selector, slot, bindings, answer));
        return selector;
    }

    /** The method's function, behind a conversion when it declares other kinds than the selector. */
    private int implementation(int selector, Node method, Map<Node, Node> bindings) {
        VmProgram.Selector wanted = program.selectors.get(selector);
        int number = function(method, bindings);
        Function function = program.functions.get(number);
        if (function.params.equals("R" + wanted.params()) && function.result == wanted.result()) return number;
        Integer known = bridges.get(selector + ":" + number);
        if (known != null) return known;
        Body bridge = new Body(method, method.property("name"), "R" + wanted.params(), wanted.result(), environment(bindings));
        bridges.put(selector + ":" + number, bridge.number);
        List<Operand> arguments = new ArrayList<>();
        for (int i = 0; i < bridge.parameters.size(); i++) {
            arguments.add(bridge.coerce(bridge.parameters.get(i), function.params.charAt(i)));
        }
        bridge.leave(bridge.call(Op.CALL, number, function.result, arguments));
        return bridge.finish();
    }

    /** The function of a declaration; its body is compiled later. */
    private int function(Node declaration, Map<Node, Node> bindings) {
        Map<String, Integer> made = functions.computeIfAbsent(declaration, each -> new java.util.HashMap<>());
        String key = key(declaration, bindings);
        Integer known = made.get(key);
        if (known != null) return known;
        boolean method = "MethodDeclaration".equals(declaration.kind());
        List<Node> parameters = declaration.children("params");
        Body body = new Body(declaration, declaration.property("name"), (method ? "R" : "") + kinds(parameters),
                stored(declaration.child("returnType")), environment(bindings));
        made.put(key, body.number);
        pending.add(() -> {
            if (method) body.self = body.parameters.get(0);
            for (int i = 0; i < parameters.size(); i++) body.bind(parameters.get(i), body.parameters.get(i + (method ? 1 : 0)));
            body.run(declaration);
            body.finish();
        });
        return body.number;
    }

    /** The parameters that the default of another one looks at. */
    private List<Node> usedBy(Node parameter) {
        Node value = parameter.child("defaultValue");
        return parents.get(parameter).children("params").stream().filter(each -> mentions(value,
                node -> "VariableReference".equals(node.kind()) && node.target() == each)).toList();
    }

    /** A default is evaluated by each call that needs it, and is given the arguments it looks at. */
    private int defaultValue(Node parameter, Map<Node, Node> bindings) {
        Map<String, Integer> made = functions.computeIfAbsent(parameter, each -> new java.util.HashMap<>());
        String key = key(parameter, bindings);
        Integer known = made.get(key);
        if (known != null) return known;
        Node value = parameter.child("defaultValue");
        List<Node> used = usedBy(parameter);
        Body body = new Body(value, "default of " + parameter.property("name"), kinds(used), stored(parameter.child("typeAnnotation")),
                environment(bindings));
        made.put(key, body.number);
        pending.add(() -> {
            for (int i = 0; i < used.size(); i++) body.bind(used.get(i), body.parameters.get(i));
            body.expect(value, parameter.child("typeAnnotation"), body.environment);
            body.leave(body.expression(value));
            body.finish();
        });
        return body.number;
    }

    private void main(Node root, List<Node> constants) {
        Body body = new Body(root, "main", "", 'R', new Environment(null));
        // the constants of each imported file are a function of their own, since a function belongs to one file
        for (int from = 0, to; from < constants.size(); from = to) {
            Node file = parents.get(constants.get(from));
            for (to = from; to < constants.size() && parents.get(constants.get(to)) == file; to++) { }
            Body first = new Body(file, "main", "", 'R', new Environment(null));
            first.statements(constants.subList(from, to), 0);
            first.current = file;
            first.leave(first.rt("unit"));
            body.call(Op.CALL, first.finish(), 'R', List.of());
        }
        body.statements(root.children("statements"), 0);
        body.current = root;
        body.leave(body.rt("unit"));
        body.finish();
    }

    // ---- functions ----

    /** Where a value is: the kind says in which bank of registers. */
    private static final class Operand {
        final char kind;
        final int register;
        /** The register belongs to a variable, which later code may change. */
        final boolean variable;
        /** A Double that may have overflowed or be a negative zero, which is looked at only once per expression. */
        final boolean raw;
        /** What is raw may be a negative zero as well. */
        boolean signed;
        Operand(char kind, int register, boolean variable, boolean raw) {
            this.kind = kind;
            this.register = register;
            this.variable = variable;
            this.raw = raw;
        }
    }

    private static final class Slot {
        final char kind;
        /** The register, or the number of a global. */
        final int at;
        final boolean cell;
        final boolean global;
        /** Where it is noted that nothing else can see the array in this variable; -1 when that is of no use. */
        int owned = -1;
        /** The mark of the rows that nothing else can see either; -1 when that is of no use. */
        int mark = -1;
        Slot(char kind, int at, boolean cell, boolean global) {
            this.kind = kind;
            this.at = at;
            this.cell = cell;
            this.global = global;
        }
    }

    private static final class Label {
        int at = -1;
        final List<Integer> uses = new ArrayList<>();
    }

    private record Loop(Label next, Label end, int deferred) {}

    /** Where return and ? go when the function around them is part of another one. */
    private record Exit(Operand result, Label end, int deferred) {}

    /** Where yield goes: into the builder, or out of the task scope or the block (without a first task) with the result. */
    private record Yield(Operand builder, Exit scope, Operand first) {}

    /** A deferred block, or without one a task scope, whose tasks end with it. */
    private static final class Deferred {
        final Node body;
        final Operand first;
        /** Pairs of positions between which leaving code runs that this block no longer protects. */
        final List<Integer> gaps = new ArrayList<>();
        int opened;
        Deferred(Node body, Operand first) {
            this.body = body;
            this.first = first;
        }
    }

    private static final class Ints {
        int[] values = new int[64];
        int size;
        void add(int value) {
            if (size == values.length) values = Arrays.copyOf(values, size * 2);
            values[size++] = value;
        }
        int[] toArray() { return Arrays.copyOf(values, size); }
    }

    private static final Exit FORBIDDEN = new Exit(null, null, 0);

    /** The code of one function while it is written. */
    private final class Body {
        final Function function = new Function();
        final int number;
        final List<Operand> parameters = new ArrayList<>();
        private final Ints code = new Ints(), positions = new Ints(), handlers = new Ints();
        private int ints, doubles, refs;
        private final Map<Node, Slot> slots = new IdentityHashMap<>();
        Operand self;
        Node current;
        /** Runs the statements of a file, where a variable is only used after its declaration. */
        private final boolean topLevel;
        private int line, column;
        private List<Loop> loops = new ArrayList<>();
        private List<Deferred> deferred = new ArrayList<>();
        private List<Yield> yields = new ArrayList<>();
        /** null for the function itself. */
        private Exit exit;
        /** Array variables that the loops around this place may change in place. */
        private Set<Node> owners = Collections.newSetFromMap(new IdentityHashMap<>());
        /** Those of the loop that is about to begin. */
        private List<Node> entering = List.of();
        /** The end of the last instruction and its result, so that a move after it can be saved. */
        private int lastEnd = -1, lastResult = -1;
        private char lastBank;

        /** The type arguments of the function, and what is expected of the function values in it. */
        final Environment environment;
        private final Map<Node, Node> expected = new IdentityHashMap<>();

        Body(Node place, String name, String params, char result, Environment around_) {
            environment = new Environment(around_);
            number = program.functions.size();
            program.functions.add(function);
            function.name = name == null ? "" : name;
            function.params = params;
            function.result = result;
            StringBuilder around = new StringBuilder();
            for (Node at = place; at != null; at = parents.get(at)) {
                if ("FunctionDeclaration".equals(at.kind()) && declaresFunction(at)) {
                    around.insert(0, at.property("name") + (around.isEmpty() ? "" : " > "));
                }
                if (at.property("source") != null) function.file = at.property("source");
            }
            function.around = around.toString();
            current = place;
            topLevel = "File".equals(place.kind());
            for (char kind : params.toCharArray()) parameters.add(new Operand(kind, allocate(kind), true, false));
        }

        int finish() {
            // the end is never reached, but code that is never reached may lead there
            emit(Op.FAIL, string("Function completed without return: " + function.name));
            function.code = code.toArray();
            function.positions = positions.toArray();
            function.handlers = handlers.toArray();
            return number;
        }

        /** The body of a function or method. */
        void run(Node declaration) {
            if (polls) rt("poll");
            Node expression = declaration.child("AsyncExpression".equals(declaration.kind()) ? "operand" : "expressionBody");
            if (expression != null) leave(expression(expression));
            else block(declaration.child("body"));
        }

        private Node close(Node type) { return VmCompiler.close(type, environment); }

        /** The static type of an expression, with the type arguments of this function. */
        private Node closed(Node expression) {
            Node known = type(expression);
            return close(known != null ? known : typing(() -> TypeInference.typeOf(expression, environment, parents, 0)));
        }

        /** The class, record or interface type of a receiver. */
        private Node receiver(Node expression) {
            Node type = closed(expression);
            return is(type, "NullableType") ? type.child("baseType") : type;
        }

        private Map<Node, Node> bindings(Node type) {
            return typing(() -> ObjectSupport.bindings(type.target(), type.children("typeArguments")));
        }

        /** Notes the type that the place of a function value asks for, which its own type depends on. */
        void expect(Node expression, Node type, Environment at) {
            if (!typed || type == null || expression == null || !"FunctionLambdaExpression".equals(expression.kind())
                    && !expression.kind().endsWith("MethodReference")) return;
            expected.put(expression, VmCompiler.close(type, at));
            environment.bindContextualTypes(expected);
        }

        private void expect(List<Node> expressions, List<Node> declarations, Map<Node, Node> bindings) {
            if (!typed) return;
            Environment at = VmCompiler.environment(bindings);
            for (int i = 0; i < expressions.size(); i++) expect(expressions.get(i), declarations.get(i).child("typeAnnotation"), at);
        }

        void bind(Node parameter, Operand operand) {
            slots.put(parameter, new Slot(operand.kind, operand.register, false, false));
        }

        // ---- registers and instructions ----

        private int allocate(char kind) {
            switch (kind) {
                case 'I', 'B' -> {
                    function.ints = Math.max(function.ints, ints + 1);
                    return ints++;
                }
                case 'D' -> {
                    function.doubles = Math.max(function.doubles, doubles + 1);
                    return doubles++;
                }
                default -> {
                    function.refs = Math.max(function.refs, refs + 1);
                    return refs++;
                }
            }
        }

        private Operand temporary(char kind) { return new Operand(kind, allocate(kind), false, false); }

        private void place() {
            Node node = current;
            for (int level = 0; node != null && node.line() == 0 && level < 256; level++) node = parents.get(node);
            if (node == null || node.line() == line && node.column() == column) return;
            line = node.line();
            column = node.column();
            positions.add(code.size);
            positions.add(line);
            positions.add(column);
        }

        private void emit(Op op, int... operands) {
            place();
            code.add(op.ordinal());
            for (int operand : operands) code.add(operand);
            lastEnd = -1;
        }

        /** An instruction that writes its first operand. */
        private Operand produce(Op op, char kind, int... operands) {
            Operand result = temporary(kind);
            lastBank = bank(kind);
            place();
            code.add(op.ordinal());
            lastResult = code.size;
            code.add(result.register);
            for (int operand : operands) code.add(operand);
            lastEnd = code.size;
            return result;
        }

        private void jump(Op op, Label target, int... operands) {
            emit(op, operands);
            target.uses.add(code.size);
            code.add(target.at);
        }

        private void mark(Label label) {
            label.at = code.size;
            lastEnd = -1;
            for (int use : label.uses) code.values[use] = label.at;
        }

        private void jumpTo(Label target) { jump(Op.JMP, target); }

        /** Writes the instruction whose operands depend on the item it names. */
        Operand call(Op op, int item, char result, List<Operand> arguments) {
            Operand answer = result == 'V' ? null : temporary(result);
            place();
            code.add(op.ordinal());
            code.add(item);
            if (answer != null) {
                lastResult = code.size;
                lastBank = bank(result);
                code.add(answer.register);
            }
            for (Operand argument : arguments) code.add(argument.register);
            lastEnd = answer == null ? -1 : code.size;
            return answer;
        }

        Operand rt(String name, Operand... arguments) {
            int helper = VmRuntime.helper(name);
            String params = VmRuntime.HELPERS.get(helper).params();
            if (params.length() != arguments.length) throw new IllegalStateException(name + " takes " + params);
            for (int i = 0; i < arguments.length; i++) {
                if (bank(params.charAt(i)) != bank(arguments[i].kind)) throw new IllegalStateException(name + " takes " + params);
                if (arguments[i].raw) arguments[i] = checked(arguments[i]);
            }
            return call(Op.RT, helper, VmRuntime.HELPERS.get(helper).result().charAt(0), List.of(arguments));
        }

        private static char bank(char kind) { return kind == 'B' ? 'I' : kind; }

        private Operand constant(int value) { return produce(Op.ICONST, 'I', value); }
        private Operand text(String value) { return produce(Op.STR, 'R', string(value)); }

        private void move(Operand target, Operand value) {
            if (value.raw) value = checked(value);
            if (bank(target.kind) != bank(value.kind)) throw new IllegalStateException("Kinds differ: " + target.kind + value.kind);
            if (target.register == value.register) return;
            if (!value.variable && lastEnd == code.size && lastBank == bank(value.kind)
                    && code.values[lastResult] == value.register) {
                code.values[lastResult] = target.register;
                lastEnd = -1;
                return;
            }
            emit(switch (bank(target.kind)) {
                case 'I' -> Op.IMOV;
                case 'D' -> Op.DMOV;
                default -> Op.RMOV;
            }, target.register, value.register);
        }

        private Operand checked(Operand value) {
            return value.raw ? produce(value.signed ? Op.DCHK : Op.DFIN, 'D', value.register) : value;
        }

        /** The same value in a register that no variable has. */
        private Operand copy(Operand value) {
            if (!value.variable) return value;
            Operand result = temporary(value.kind);
            move(result, value);
            return result;
        }

        Operand coerce(Operand value, char kind) {
            if (kind == '?' || kind == value.kind) return checked(value);
            if (kind == 'R') {
                return switch (value.kind) {
                    case 'I' -> rt("boxInt", value);
                    case 'B' -> rt("boxBool", value);
                    default -> rt("boxDouble", new Operand('D', value.register, value.variable, false));
                };
            }
            if (value.kind != 'R') throw new Unsupported("a value whose type is not clear");
            return switch (kind) {
                case 'I' -> rt("unboxInt", value);
                case 'B' -> rt("unboxBool", value);
                default -> rt("unboxDouble", value);
            };
        }

        private Operand boxed(Operand value) { return coerce(value, 'R'); }

        /** Forgets the temporary registers made since. */
        private int[] top() { return new int[] {ints, doubles, refs}; }
        private void reset(int[] top) {
            ints = top[0];
            doubles = top[1];
            refs = top[2];
        }

        // ---- variables ----

        private Slot slot(Node declaration) {
            Slot slot = slots.get(declaration);
            if (slot == null) slot = globals.get(declaration);
            if (slot == null) throw new Unsupported("the variable " + declaration.property("name") + " here");
            return slot;
        }

        /** Declares a variable with its first value; the registers used for the value are free again. */
        private void define(Node declaration, Operand value, char kind, int[] before) {
            value = coerce(value, kind == '?' ? value.kind : kind);
            kind = value.kind;
            boolean watched = kind == 'R' && updated.contains(declaration) && !cells.contains(declaration);
            if (shared.contains(declaration)) {
                Slot slot = new Slot(kind, global(declaration.property("name"), kind), false, true);
                if (watched) {
                    slot.owned = global(declaration.property("name"), 'I');
                    emit(Op.GPUT, slot.owned, constant(0).register);
                }
                globals.put(declaration, slot);
                emit(Op.GPUT, slot.at, value.register);
                reset(before);
                return;
            }
            if (cells.contains(declaration)) {
                Operand cell = rt("cell");
                setCell(cell, value);
                reset(before);
                Operand variable = temporary('R');
                move(variable, cell);
                slots.put(declaration, new Slot(kind, variable.register, true, false));
                return;
            }
            reset(before);
            Operand variable = temporary(kind);
            move(variable, value);
            Slot slot = new Slot(kind, variable.register, false, false);
            slots.put(declaration, slot);
            if (watched) {
                slot.owned = allocate('I');
                emit(Op.ICONST, slot.owned, 0);
                if (matrices.contains(declaration)) slot.mark = allocate('R');
            }
        }

        private int global(String name, char kind) {
            program.globals.append(kind);
            program.globalNames.add(name);
            return program.globals.length() - 1;
        }

        private Operand cellValue(Operand cell, char kind) {
            return switch (kind) {
                case 'I' -> rt("cellInt", cell);
                case 'B' -> new Operand('B', rt("cellInt", cell).register, false, false);
                case 'D' -> rt("cellDouble", cell);
                default -> rt("cellValue", cell);
            };
        }

        private void setCell(Operand cell, Operand value) {
            rt(switch (bank(value.kind)) {
                case 'I' -> "setCellInt";
                case 'D' -> "setCellDouble";
                default -> "setCellValue";
            }, cell, value);
        }

        private Operand read(Node declaration, boolean borrowed) {
            Slot slot = slot(declaration);
            if (!borrowed) own(slot, 0);
            if (slot.global) {
                if (unsafe.contains(declaration) && !topLevel) emit(Op.GCHK, slot.at);
                return call(Op.GGET, slot.at, slot.kind, List.of());
            }
            Operand register = new Operand(slot.cell ? 'R' : slot.kind, slot.at, true, false);
            return slot.cell ? cellValue(register, slot.kind) : register;
        }

        private void write(Slot slot, Operand value) {
            value = coerce(value, slot.kind);
            if (slot.global) emit(Op.GPUT, slot.at, value.register);
            else if (slot.cell) setCell(new Operand('R', slot.at, true, false), value);
            else move(new Operand(slot.kind, slot.at, true, false), value);
        }

        /** Notes whether nothing but the variable can see its array. */
        private void own(Slot slot, int owned) {
            if (slot.owned < 0) return;
            if (slot.global) emit(Op.GPUT, slot.owned, constant(owned).register);
            else emit(Op.ICONST, slot.owned, owned);
        }

        // ---- statements ----

        private void block(Node block) {
            int[] top = top();
            statements(block.children("statements"), 0);
            reset(top);
        }

        void statements(List<Node> statements, int from) {
            for (int i = from; i < statements.size(); i++) {
                Node statement = statements.get(i);
                if ("DeferStatement".equals(statement.kind())) {
                    defer(statement.child("body"), statements, i + 1);
                    return;
                }
                statement(statement);
            }
        }

        private void statement(Node node) {
            Node outer = current;
            current = node;
            int[] top = top();
            boolean keeps = false;
            switch (node.kind()) {
                case "VariableDeclaration", "MutableVariableDeclaration" -> {
                    define(node, expression(node.child("value")), kind(node.child("typeAnnotation")), top);
                    keeps = true;
                }
                case "ImportDeclaration", "FunctionDeclaration", "NativeFunctionDeclaration", "RecordDeclaration",
                        "EnumDeclaration", "ClassDeclaration", "AbstractClassDeclaration", "InterfaceDeclaration",
                        "FunctionalInterfaceDeclaration" -> { }
                case "AssignmentStatement" -> assign(node);
                case "NullCoalescingAssignment" -> {
                    Slot slot = slot(node.child("target").target());
                    Label end = new Label();
                    if (slot.kind == 'R') jump(Op.JNN, end, read(node.child("target").target(), true).register);
                    else jumpTo(end);
                    write(slot, present(expression(node.child("value")), "??= fallback must be non-null"));
                    own(slot, 0);
                    mark(end);
                }
                case "FieldAssignment", "NullCoalescingFieldAssignment" -> assignField(node);
                case "Block" -> block(node);
                case "ReturnStatement" -> leave(expression(node.child("value")));
                case "ExpressionStatement" -> expression(node.child("value"));
                case "CancelStatement" -> rt("cancel", boxed(expression(node.child("operand"))));
                case "PrintStatement" -> emit(Op.PRINT, boxed(expression(node.child("value"))).register);
                case "AssertStatement" -> {
                    Label fine = new Label();
                    condition(node.child("condition"), true, fine);
                    emit(Op.FAIL, string("Assertion failed"));
                    mark(fine);
                }
                case "BreakStatement", "ContinueStatement" -> {
                    int out = Interpreter.out(node);
                    if (loops.size() <= out) {
                        emit(Op.FAIL, string(exit == FORBIDDEN ? "Control flow cannot escape defer" : "Loop control outside loop"));
                        break;
                    }
                    Loop loop = loops.get(loops.size() - 1 - out);
                    unwind(loop.deferred);
                    jumpTo("BreakStatement".equals(node.kind()) ? loop.end : loop.next);
                    unwound(loop.deferred);
                }
                case "YieldStatement" -> {
                    if (yields.isEmpty()) throw new Unsupported("this yield");
                    Yield yield = yields.get(yields.size() - 1);
                    Operand value = expression(node.child("value"));
                    if (yield.builder != null) {
                        addTo(yield.builder, value);
                        break;
                    }
                    Exit scope = yield.scope;
                    value = copy(coerce(value, scope.result.kind));
                    unwind(scope.deferred);
                    move(scope.result, value);
                    if (yield.first != null) rt("joinTasks", yield.first, constant(0));
                    jumpTo(scope.end);
                    unwound(scope.deferred);
                }
                case "IfStatement" -> {
                    Label otherwise = new Label(), end = new Label();
                    condition(node.child("condition"), false, otherwise);
                    block(node.child("body"));
                    if (node.child("elseBody") != null) {
                        jumpTo(end);
                        mark(otherwise);
                        block(node.child("elseBody"));
                        mark(end);
                    } else mark(otherwise);
                }
                case "WhenStatement" -> {
                    Label end = new Label();
                    for (Node branch : node.children("branches")) {
                        Label next = new Label();
                        condition(branch.child("condition"), false, next);
                        block(branch.child("body"));
                        jumpTo(end);
                        mark(next);
                    }
                    block(node.child("elseBody"));
                    mark(end);
                }
                case "MatchStatement" -> match(node);
                case "WhileStatement" -> {
                    // the test is at the end, so each round jumps once
                    Label body = new Label(), next = new Label(), end = new Label();
                    List<Node> arrays = entering(node);
                    if (arrays.isEmpty()) jumpTo(next);
                    else {
                        condition(node.child("condition"), false, end);
                        enter(arrays);
                    }
                    mark(body);
                    loop(node.child("body"), next, end);
                    mark(next);
                    condition(node.child("condition"), true, body);
                    mark(end);
                    owners.removeAll(arrays);
                }
                case "DoWhileStatement" -> {
                    Label body = new Label(), next = new Label(), end = new Label();
                    mark(body);
                    loop(node.child("body"), next, end);
                    mark(next);
                    condition(node.child("condition"), true, body);
                    mark(end);
                }
                case "ForStatement" -> {
                    Node variable = node.child("variable");
                    Label end = new Label();
                    List<Node> arrays = entering(node);
                    Sequence items = sequence(node.child("iterable"));
                    entering = arrays;
                    each(items, kind(variable.child("typeAnnotation")), 0, end, (item, next) -> {
                        if (cells.contains(variable)) define(variable, item, item.kind, top());
                        else bind(variable, item);
                        loop(node.child("body"), next, end);
                    });
                    mark(end);
                    owners.removeAll(arrays);
                }
                default -> throw new Unsupported(node.kind().replace("Statement", "").toLowerCase(java.util.Locale.ROOT));
            }
            if (!keeps) reset(top);
            current = outer;
        }

        /** The variables that this loop is the first to change in place. */
        private List<Node> entering(Node loop) {
            if (!deferred.isEmpty()) return List.of();
            return exclusive(loop).stream().filter(each -> {
                Slot slot = slots.get(each);
                return slot != null && slot.owned >= 0 && !slot.cell && !slot.global && !owners.contains(each);
            }).toList();
        }

        private void enter(List<Node> arrays) {
            for (Node each : arrays) {
                Slot slot = slots.get(each);
                write(slot, rt("own", read(each, true), new Operand('I', slot.owned, true, false)));
                own(slot, 1);
            }
            owners.addAll(arrays);
        }

        private void loop(Node body, Label next, Label end) {
            if (polls) rt("poll");
            loops.add(new Loop(next, end, deferred.size()));
            block(body);
            loops.remove(loops.size() - 1);
        }

        private Operand present(Operand value, String message) {
            if (value.kind != 'R') return value;
            Label fine = new Label();
            jump(Op.JNN, fine, value.register);
            emit(Op.FAIL, string(message));
            mark(fine);
            return value;
        }

        private void assign(Node node) {
            Node declaration = node.child("target").target(), value = node.child("value");
            Slot slot = slot(declaration);
            String operator = node.property("operator");
            if (operator != null) {
                Operand before = read(declaration, false);
                if (mentions(value, VmCompiler::assigns)) before = copy(before);
                write(slot, compound(node, before, operator));
                own(slot, 0);
                return;
            }
            // nothing evaluated in between may replace the array
            boolean append = selfUpdate(node, "ArrayAppend"), update = selfUpdate(node, "ArrayUpdated");
            boolean late = update && late(value);
            if ((append || update) && slot.kind == 'R' && !slot.cell
                    && (late || !mentions(value, slot.global ? each -> assigns(each) || runsCode(each) : VmCompiler::assigns))) {
                current = value;
                if (append) {
                    // a longer array is as private as the one it replaces
                    Operand element = boxed(expression(value.child("value")));
                    write(slot, rt("append", read(declaration, true), element));
                    return;
                }
                Operand index = copyIf(coerce(expression(value.child("index")), 'I'), value.child("value"));
                Operand flag = new Operand('I', slot.owned, true, false);
                if (slot.mark >= 0 && rowUpdate(node)) {
                    if (!late) rt("checkIndex", read(declaration, true), index);
                    Node inner = value.child("value");
                    Operand column = coerce(expression(inner.child("index")), 'I');
                    current = inner;
                    if (!late && !quiet(inner.child("value"))) rt("checkIndex", rt("get", read(declaration, true), index), column);
                    Operand number = coerce(expression(inner.child("value")), elementKind(inner.child("array")));
                    if (late) {
                        current = inner.child("array");
                        rt("get", read(declaration, true), index);
                        current = inner;
                    }
                    Label known = new Label();
                    jump(Op.JT, known, slot.owned);
                    write(slot, rt("own", read(declaration, true), flag));
                    freshMark(slot);
                    own(slot, 1);
                    mark(known);
                    Operand row = rt("ownRow", read(declaration, true), index, new Operand('R', slot.mark, true, false));
                    rt(number.kind == 'I' ? "setInt" : "setDouble", row, column, number);
                    current = node;
                    return;
                }
                if (!late && !quiet(value.child("value"))) rt("checkIndex", read(declaration, true), index);
                Operand element = element(value);
                if (owners.contains(declaration)) {
                    element = coerce(element, elementKind(value.child("array")));
                    rt(element.kind == 'I' ? "setInt" : "setDouble", read(declaration, true), index, element);
                    current = node;
                    return;
                }
                Operand array = read(declaration, true);
                if (slot.mark >= 0) {
                    Label known = new Label();
                    jump(Op.JT, known, slot.owned);
                    freshMark(slot);
                    mark(known);
                }
                Operand owned = slot.owned < 0 ? constant(0) : slot.global ? call(Op.GGET, slot.owned, 'I', List.of())
                        : flag;
                write(slot, rt(updater(element.kind), array, index, element, owned));
                own(slot, 1);
                return;
            }
            write(slot, expression(value));
            own(slot, 0);
        }

        /** Rows marked before are no longer known to be private. */
        private void freshMark(Slot slot) { move(new Operand('R', slot.mark, true, false), rt("cell")); }

        /** The new element of `updated`, unboxed where the array holds such numbers. */
        /** What is updated in place holds numbers of one kind. */
        private char elementKind(Node array) { return kind(type(array).child("elementType")); }

        private Operand element(Node update) {
            Operand value = expression(update.child("value"));
            return value.kind == 'B' ? boxed(value) : value;
        }

        private String updater(char kind) { return kind == 'I' ? "updateInt" : kind == 'D' ? "updateDouble" : "update"; }

        /** `before op= value`. */
        private Operand compound(Node node, Operand before, String operator) {
            Operand value = value(node.child("value"));
            String sign = operator.substring(0, 1);
            // an array, or a number that is boxed because its type is a type parameter
            if (before.kind == 'R' || value.kind == 'R') {
                return rt("combine", boxed(before), boxed(value), constant(VmRuntime.operator(sign)));
            }
            return arithmetic(before, value, sign);
        }

        private void assignField(Node node) {
            Operand receiver = expression(node.child("receiver"));
            Node field = node.target(), value = node.child("value");
            Type owner = type(parents.get(field), false);
            int index = ObjectSupport.fields(parents.get(field)).indexOf(field);
            char kind = owner.fields.charAt(index);
            if (mentions(value, VmCompiler::assigns)) receiver = copy(receiver);
            if (fieldUpdate(node)) {
                Node last = value.child("value"), inner = fieldRow(node) ? last : null;
                Operand position = copyIf(coerce(expression(value.child("index")), 'I'), last), whole;
                if (inner != null) {
                    Operand column = copyIf(coerce(expression(inner.child("index")), 'I'), inner.child("value"));
                    Operand number = coerce(expression(inner.child("value")), elementKind(inner.child("array")));
                    Operand before = field(receiver, owner, index);
                    current = inner.child("array");
                    rt("get", before, position);
                    current = inner;
                    whole = rt("claim", before);
                    rt(number.kind == 'I' ? "setInt" : "setDouble", rt("claimRow", whole, position), column, number);
                } else {
                    Operand element = element(value);
                    current = value;
                    whole = rt(updater(element.kind), rt("claim", field(receiver, owner, index)), position, element, constant(1));
                }
                current = node;
                emit(Op.PUTF, owner.id, index, receiver.register, whole.register);
                return;
            }
            Label end = new Label();
            Operand result;
            if ("NullCoalescingFieldAssignment".equals(node.kind())) {
                Operand before = field(receiver, owner, index);
                if (before.kind == 'R') jump(Op.JNN, end, before.register);
                else jumpTo(end);
                result = present(expression(value), "??= fallback must be non-null");
            } else if (node.property("operator") != null) {
                result = compound(node, field(receiver, owner, index), node.property("operator"));
            } else result = expression(value);
            emit(Op.PUTF, owner.id, index, receiver.register, coerce(result, kind).register);
            mark(end);
        }

        private Operand field(Operand receiver, Type owner, int index) {
            Operand result = temporary(owner.fields.charAt(index));
            place();
            code.add(Op.GETF.ordinal());
            code.add(owner.id);
            code.add(index);
            lastResult = code.size;
            lastBank = bank(result.kind);
            code.add(result.register);
            code.add(receiver.register);
            lastEnd = code.size;
            return result;
        }

        // ---- leaving ----

        /** Returns the value from the function, after the deferred blocks. */
        void leave(Operand value) {
            if (exit == FORBIDDEN) {
                emit(Op.FAIL, string("Control flow cannot escape defer"));
                return;
            }
            int depth = exit == null ? 0 : exit.deferred;
            value = coerce(value, exit == null ? function.result : exit.result.kind);
            // a deferred block may still change the variable
            if (deferred.size() > depth) value = copy(value);
            unwind(depth);
            if (exit == null) emit(Op.RET, value.register);
            else {
                move(exit.result, value);
                jumpTo(exit.end);
            }
            unwound(depth);
        }

        /** Runs the deferred blocks down to the given depth. */
        private void unwind(int depth) {
            List<Deferred> all = deferred;
            for (int i = all.size() - 1; i >= depth; i--) {
                all.get(i).opened = code.size;
                deferred = new ArrayList<>(all.subList(0, i));
                cleanup(all.get(i));
            }
            deferred = all;
        }

        private void unwound(int depth) {
            for (int i = deferred.size() - 1; i >= depth; i--) {
                deferred.get(i).gaps.add(deferred.get(i).opened);
                deferred.get(i).gaps.add(code.size);
            }
        }

        private void cleanup(Deferred entry) {
            if (entry.body == null) {
                rt("joinTasks", entry.first, constant(1));
                return;
            }
            if (polls) rt("quiet", constant(1));
            Exit outerExit = exit;
            List<Loop> outerLoops = loops;
            List<Yield> outerYields = yields;
            exit = FORBIDDEN;
            loops = new ArrayList<>();
            yields = new ArrayList<>();
            block(entry.body);
            if (polls) rt("quiet", constant(-1));
            exit = outerExit;
            loops = outerLoops;
            yields = outerYields;
        }

        /** The rest of the block with the deferred body after it, however the rest ends. */
        private void defer(Node body, List<Node> statements, int next) {
            protect(new Deferred(body, null), () -> statements(statements, next));
        }

        private void protect(Deferred entry, Runnable rest) {
            int start = code.size;
            deferred.add(entry);
            rest.run();
            int end = code.size;
            deferred.remove(deferred.size() - 1);
            cleanup(entry);
            Label done = new Label();
            jumpTo(done);

            Operand error = temporary('R');
            int handler = code.size;
            lastEnd = -1;
            boolean used = false;
            entry.gaps.add(end);
            for (int i = 0, from = start; i < entry.gaps.size(); i += 2) {
                if (entry.gaps.get(i) > from) {
                    handle(from, entry.gaps.get(i), handler, error);
                    used = true;
                }
                if (i + 1 < entry.gaps.size()) from = entry.gaps.get(i + 1);
            }
            if (used) {
                int inner = code.size;
                cleanup(entry);
                int innerEnd = code.size;
                emit(Op.THROW, error.register);
                // an error while cleaning up does not hide the first one
                if (innerEnd > inner) {
                    handle(inner, innerEnd, code.size, temporary('R'));
                    emit(Op.THROW, error.register);
                }
            }
            mark(done);
        }

        private void handle(int from, int to, int handler, Operand error) {
            handlers.add(from);
            handlers.add(to);
            handlers.add(handler);
            handlers.add(error.register);
        }

        // ---- walking over arrays and ranges ----

        private interface Round { void run(Operand item, Label next); }

        /** Either an array, or the numbers from start to end. */
        private record Sequence(Operand array, Operand start, Operand end, char kind) {}

        private Sequence sequence(Node node) {
            if ("ArrayExtra".equals(node.kind()) && "toArray".equals(node.property("operation"))) {
                Sequence range = sequence(node.child("array"));
                if (range.array == null) return range;
            }
            if ("RangeExpression".equals(node.kind())) {
                List<Operand> bounds = expressions(List.of(node.child("start"), node.child("end")));
                return new Sequence(null, copy(coerce(bounds.get(0), 'I')), copy(coerce(bounds.get(1), 'I')), 'I');
            }
            if (is(type(node), "IntRangeType")) {
                Operand range = expression(node);
                return new Sequence(null, rt("rangeStart", range), rt("rangeEnd", range), 'I');
            }
            Node type = type(node);
            if (type != null && !"ArrayType".equals(type.kind()) || type == null && !"StringChars".equals(node.kind())) {
                throw new Unsupported("walking over a value of unknown type");
            }
            char kind = type == null ? 'R' : kind(type.child("elementType"));
            // the walk goes on over this array when the variable gets another one
            return new Sequence(copy(expression(node)), null, null, kind);
        }

        private Operand size(Sequence sequence) {
            if (sequence.array != null) return rt("length", sequence.array);
            return rt("rangeSize", sequence.start, sequence.end);
        }

        private Operand item(Sequence sequence, Operand index, char kind) {
            char found = sequence.kind == '?' ? kind : sequence.kind;
            Operand item = switch (found) {
                case 'I' -> rt("getInt", sequence.array, index);
                case 'B' -> rt("getBool", sequence.array, index);
                case 'D' -> rt("getDouble", sequence.array, index);
                default -> rt("get", sequence.array, index);
            };
            return coerce(item, kind);
        }

        private void each(Sequence sequence, char kind, int first, Label end, Round round) {
            boolean range = sequence.array == null;
            Operand index = temporary('I');
            if (range) move(index, sequence.start);
            else emit(Op.ICONST, index.register, first);
            if (range && first > 0) emit(Op.IINC, index.register);
            Operand limit = range ? sequence.end : rt("length", sequence.array);
            Label body = new Label(), next = new Label(), test = new Label();
            if (entering.isEmpty()) jumpTo(test);
            else {
                jump(Op.JGE, end, index.register, limit.register);
                List<Node> arrays = entering;
                entering = List.of();
                enter(arrays);
            }
            mark(body);
            int[] top = top();
            // the counter only changes after the round, so it can serve as the item
            Operand item = range ? coerce(new Operand('I', index.register, true, false), kind) : item(sequence, index, kind);
            round.run(item, next);
            reset(top);
            mark(next);
            emit(Op.IINC, index.register);
            mark(test);
            jump(Op.JLT, body, index.register, limit.register);
        }

        // ---- conditions ----

        /** Jumps to the target when the condition has the given value, and goes on otherwise. */
        private void condition(Node node, boolean wanted, Label target) {
            Node outer = current;
            current = node;
            int[] top = top();
            switch (node.kind()) {
                case "LogicalNotExpression" -> condition(node.child("operand"), !wanted, target);
                case "LogicalBinaryExpression" -> {
                    // `a && b` is false, and `a || b` is true, as soon as a says so
                    boolean decisive = "||".equals(node.property("operator"));
                    if (wanted == decisive) {
                        condition(node.child("left"), wanted, target);
                        condition(node.child("right"), wanted, target);
                    } else {
                        Label skip = new Label();
                        condition(node.child("left"), decisive, skip);
                        condition(node.child("right"), wanted, target);
                        mark(skip);
                    }
                }
                case "NullCheckExpression" -> {
                    Operand value = expression(node.child("operand"));
                    boolean absent = "==".equals(node.property("operator")) == wanted;
                    if (value.kind == 'R') jump(absent ? Op.JNULL : Op.JNN, target, value.register);
                    else if (!absent) jumpTo(target);
                }
                case "ComparisonExpression" -> {
                    if (node.child("resultType") == null) comparison(node, wanted, target);
                    else throw new Unsupported("an array as a condition");
                }
                default -> {
                    Operand value = coerce(expression(node), 'B');
                    current = node;
                    jump(wanted ? Op.JT : Op.JF, target, value.register);
                }
            }
            reset(top);
            current = outer;
        }

        private Operand compared(Node node) {
            Operand value = value(node);
            value.signed = false;
            return located(node, value);
        }

        private void comparison(Node node, boolean wanted, Label target) {
            Node first = node.child("left"), second = node.child("right");
            Operand left, right;
            if (kind(type(first)) == 'D' && kind(type(second)) == 'D') {
                // comparing does not tell a negative zero from zero
                left = compared(first);
                if (left.variable && mentions(second, VmCompiler::assigns)) left = copy(left);
                right = compared(second);
            } else {
                List<Operand> sides = expressions(List.of(first, second));
                left = sides.get(0);
                right = sides.get(1);
            }
            String operator = node.property("operator");
            boolean equality = operator.equals("==") || operator.equals("!=");
            if (left.kind == 'R' || right.kind == 'R') {
                if (equality) {
                    Operand equal = rt("equal", boxed(left), boxed(right));
                    jump(operator.equals("==") == wanted ? Op.JT : Op.JF, target, equal.register);
                    return;
                }
                if (left.kind == right.kind) {
                    left = rt("order", left, right);
                    right = constant(0);
                } else if (left.kind == 'R') left = coerce(left, right.kind);
                else right = coerce(right, left.kind);
            }
            boolean real = left.kind == 'D';
            String sign = wanted ? operator : switch (operator) {
                case "==" -> "!=";
                case "!=" -> "==";
                case "<" -> ">=";
                case "<=" -> ">";
                case ">" -> "<=";
                default -> "<";
            };
            jump(switch (sign) {
                case "==" -> real ? Op.DJEQ : Op.JEQ;
                case "!=" -> real ? Op.DJNE : Op.JNE;
                case "<" -> real ? Op.DJLT : Op.JLT;
                case "<=" -> real ? Op.DJLE : Op.JLE;
                case ">" -> real ? Op.DJGT : Op.JGT;
                default -> real ? Op.DJGE : Op.JGE;
            }, target, left.register, right.register);
        }

        // ---- expressions ----

        /** The values in order; a variable that a later one changes is copied. */
        private List<Operand> expressions(List<Node> nodes) {
            List<Operand> result = new ArrayList<>();
            for (int i = 0; i < nodes.size(); i++) {
                Operand value = expression(nodes.get(i));
                if (value.variable && later(nodes, i)) value = copy(value);
                result.add(value);
            }
            return result;
        }

        private boolean later(List<Node> nodes, int at) {
            return nodes.subList(at + 1, nodes.size()).stream().anyMatch(node -> mentions(node, VmCompiler::assigns));
        }

        Operand expression(Node node) { return located(node, value(node)); }

        private Operand located(Node node, Operand value) {
            if (!value.raw) return value;
            Node outer = current;
            current = node;
            value = checked(value);
            current = outer;
            return value;
        }

        /** Reads an array that is only looked at. */
        private Operand borrowed(Node node, Node... rest) {
            if (!"VariableReference".equals(node.kind())) return expression(node);
            for (Node each : rest) if (mentions(each, VmCompiler::assigns)) return copy(expression(node));
            return read(node.target(), true);
        }

        private Operand value(Node node) {
            Node outer = current;
            current = node;
            Operand result = evaluate(node);
            // what a generic declaration hands over is boxed; the branches of a conditional settle this themselves
            char kind = kind(type(node));
            if (result.kind == 'R' && kind != '?' && kind != 'R'
                    && !Set.of("ConditionalExpression", "IfExpression").contains(node.kind())) result = coerce(result, kind);
            current = outer;
            return result;
        }

        private interface Branch { Operand value(); }

        /** Evaluates into the result and forgets what it took. */
        private void branch(Operand result, Branch branch) {
            int[] top = top();
            move(result, coerce(branch.value(), result.kind));
            reset(top);
        }

        private Operand truth(Node node) {
            Operand result = temporary('B');
            Label end = new Label();
            emit(Op.ICONST, result.register, 0);
            condition(node, false, end);
            emit(Op.ICONST, result.register, 1);
            mark(end);
            return result;
        }

        private Operand evaluate(Node node) {
            switch (node.kind()) {
                case "IntLiteral" -> { return constant(Integer.parseInt(node.property("value"))); }
                case "BoolLiteral" -> { return produce(Op.ICONST, 'B', "true".equals(node.property("value")) ? 1 : 0); }
                case "DoubleLiteral" -> { return produce(Op.DCONST, 'D', number(Double.parseDouble(node.property("value")) + 0.0)); }
                case "LongLiteral" -> { return rt("longOf", text(node.property("value"))); }
                case "StringLiteral" -> { return text(node.property("value")); }
                case "UnitLiteral" -> { return produce(Op.UNIT, 'R'); }
                case "NullLiteral" -> { return produce(Op.NULL, 'R'); }
                case "VariableReference" -> { return read(node.target(), false); }
                case "ThisExpression" -> {
                    if (self == null) throw new Unsupported("this here");
                    return self;
                }
                case "LogicalNotExpression", "LogicalBinaryExpression", "NullCheckExpression" -> { return truth(node); }
                case "ComparisonExpression" -> {
                    if (node.child("resultType") == null) return truth(node);
                    return elementwise(node, node.property("operator"));
                }
                case "MaskExpression" -> {
                    if (!isArray(node.child("left")) && !isArray(node.child("right"))) {
                        List<Operand> sides = expressions(List.of(node.child("left"), node.child("right")));
                        return rt("&".equals(node.property("operator")) ? "bothTrue" : "eitherTrue",
                                coerce(sides.get(0), 'B'), coerce(sides.get(1), 'B'));
                    }
                    return elementwise(node, node.property("operator"));
                }
                case "BinaryExpression", "RemainderExpression" -> {
                    String operator = "RemainderExpression".equals(node.kind()) ? "%" : node.property("operator");
                    Node left = node.child("left"), right = node.child("right");
                    if (isArray(left) || isArray(right)) return elementwise(node, operator);
                    Operand first = value(left);
                    if (first.variable && mentions(right, VmCompiler::assigns)) first = copy(first);
                    Operand second = value(right);
                    // without a type either one may be an array
                    if (first.kind == 'R' || second.kind == 'R') return site(node, List.of(boxed(first), boxed(second)));
                    return arithmetic(first, second, operator);
                }
                case "NegateExpression" -> {
                    Operand operand = value(node.child("operand"));
                    if (operand.kind == 'I') return rt("negate", operand);
                    if (operand.kind == 'D') return raw(produce(Op.DNEG, 'D', operand.register), true);
                    return site(node, List.of(boxed(operand)));
                }
                case "StringConcatenation" -> {
                    List<Operand> sides = expressions(List.of(node.child("left"), node.child("right")));
                    return rt("concat", boxed(sides.get(0)), boxed(sides.get(1)));
                }
                case "StringTemplate" -> {
                    Operand buffer = rt("buffer");
                    for (Node part : node.children("parts")) {
                        int[] top = top();
                        if ("TemplateText".equals(part.kind())) {
                            if (part.property("value") != null) rt("addText", buffer, text(part.property("value")));
                        } else {
                            Operand value = expression(part.child("expression"));
                            rt(switch (value.kind) {
                                case 'I' -> "addTextInt";
                                case 'B' -> "addTextBool";
                                case 'D' -> "addTextDouble";
                                default -> "addText";
                            }, buffer, value);
                        }
                        reset(top);
                    }
                    return rt("bufferText", buffer);
                }
                case "ToStringExpression" -> {
                    Operand value = expression(node.child("operand"));
                    return rt(switch (value.kind) {
                        case 'I' -> "showInt";
                        case 'B' -> "showBool";
                        case 'D' -> "showDouble";
                        default -> "show";
                    }, value);
                }
                case "NumberOperation" -> { return numberOperation(node); }
                case "IntAbsolute" -> { return rt("absInt", coerce(expression(node.child("operand")), 'I')); }
                case "IntSign" -> { return rt("signInt", coerce(expression(node.child("operand")), 'I')); }
                case "StringLength" -> { return rt("textLength", boxed(expression(node.child("operand")))); }
                case "StringIsBlank" -> { return rt("isBlank", boxed(expression(node.child("operand")))); }
                case "StringStartsWith", "StringEndsWith", "StringContains" -> {
                    List<Operand> sides = expressions(List.of(node.child("left"), node.child("right")));
                    return rt(switch (node.kind()) {
                        case "StringStartsWith" -> "startsWith";
                        case "StringEndsWith" -> "endsWith";
                        default -> "containsText";
                    }, boxed(sides.get(0)), boxed(sides.get(1)));
                }
                case "RangeExpression" -> {
                    List<Operand> bounds = expressions(List.of(node.child("start"), node.child("end")));
                    return rt("range", coerce(bounds.get(0), 'I'), coerce(bounds.get(1), 'I'));
                }
                case "InExpression" -> { return membership(node); }
                case "LetExpression" -> {
                    Node variable = node.child("variable");
                    Operand value = expression(variable.child("value"));
                    define(variable, value, kind(variable.child("typeAnnotation")), top());
                    return expression(node.child("expression"));
                }
                case "ConditionalExpression", "IfExpression" -> {
                    Node first = node.child("trueValue"), second = node.child("falseValue");
                    char kind = kind(type(first)) == kind(type(second)) ? stored(type(first)) : 'R';
                    Operand result = temporary(kind);
                    Label otherwise = new Label(), end = new Label();
                    condition(node.child("condition"), false, otherwise);
                    branch(result, () -> expression(first));
                    jumpTo(end);
                    mark(otherwise);
                    branch(result, () -> expression(second));
                    mark(end);
                    return result;
                }
                case "ElvisExpression" -> {
                    char kind = stored(type(node));
                    Operand result = temporary(kind);
                    Operand left = expression(node.child("left"));
                    Label absent = new Label(), end = new Label();
                    if (left.kind == 'R') jump(Op.JNULL, absent, left.register);
                    branch(result, () -> left);
                    if (left.kind == 'R') {
                        jumpTo(end);
                        mark(absent);
                        branch(result, () -> present(expression(node.child("right")), "Elvis fallback must be non-null"));
                        mark(end);
                    }
                    return result;
                }
                case "TypeTestExpression" -> { return typeTest(node); }
                case "CheckedCastExpression" -> { return cast(node); }
                case "ArrayLiteral" -> {
                    List<Node> elements = node.children("elements");
                    Operand builder = rt("builder", constant(elements.size()));
                    Node array = type(node);
                    char kind = array == null ? '?' : kind(array.child("elementType"));
                    for (Node element : elements) {
                        int[] top = top();
                        addTo(builder, coerce(expression(element), kind == '?' ? 'R' : kind));
                        reset(top);
                    }
                    return rt(kind == '?' && elements.size() > 1 ? "builtAlike" : "built", builder);
                }
                case "ArrayAccess" -> { return access(node); }
                case "ArrayLength", "ArraySize" -> {
                    return rt("length", borrowed(node.child(node.child("array") != null ? "array" : "operand")));
                }
                case "ArrayAppend" -> {
                    List<Operand> values = expressions(List.of(node.child("array"), node.child("value")));
                    return rt("append", values.get(0), boxed(values.get(1)));
                }
                case "ArrayConcat" -> {
                    List<Operand> values = expressions(List.of(node.child("array"), node.child("other")));
                    return rt("join", values.get(0), values.get(1));
                }
                case "ArrayUpdated" -> {
                    Node last = node.child("value");
                    if (late(node)) {
                        Operand index = copyIf(coerce(expression(node.child("index")), 'I'), last), element = element(node);
                        Operand array = expression(node.child("array"));
                        return rt(updater(element.kind), array, index, element, constant(0));
                    }
                    List<Operand> values = expressions(List.of(node.child("array"), node.child("index")));
                    Operand array = copyIf(values.get(0), last), index = copyIf(coerce(values.get(1), 'I'), last);
                    if (!quiet(last)) rt("checkIndex", array, index);
                    Operand element = element(node);
                    return rt(updater(element.kind), array, index, element, constant(0));
                }
                case "ArrayReduction" -> {
                    Operand array = borrowed(node.child("array"));
                    return rt(("DoubleType".equals(node.property("element")) ? "doubles" : "LongType".equals(node.property("element")) ? "longs" : "ints")
                            + switch (node.property("operation")) {
                                case "sum" -> "Sum";
                                case "min" -> "Min";
                                default -> "Max";
                            }, array);
                }
                case "ArrayMap", "ArrayFilter", "ArrayAny", "ArrayAll", "ArrayFind", "ArrayFold" -> { return walk(node, node.kind()); }
                case "ArrayExtra" -> {
                    if (node.child("function") != null && Set.of("count", "reduce").contains(node.property("operation"))) {
                        return walk(node, node.property("operation"));
                    }
                    return "contains".equals(node.property("operation")) ? search(node) : site(node);
                }
                case "ArrayNumeric", "StringTrim", "StringLowercase", "StringUppercase", "StringChars", "StringRemovePrefix",
                        "StringRemoveSuffix", "StringRepeat", "StringSplit", "ArrayJoin", "ArrayReverse", "ArraySlice",
                        "ArrayTranspose", "ArrayFlatten", "ArrayReshape", "ArrayAggregate", "ArraySelect", "ArrayColumn",
                        "ArrayDistinct", "ArraySorted", "MaskNot" -> { return site(node); }
                case "ArrayIndexOf" -> { return search(node); }
                case "FunctionCall", "PipelineCall", "GenericFunctionCall" -> { return callFunction(node); }
                case "FunctionValueCall", "SafeFunctionValueCall" -> {
                    Operand function = expression(node.child("function"));
                    if ("FunctionValueCall".equals(node.kind())) return callValue(function, node);
                    return unlessNull(function, () -> callValue(function, node));
                }
                case "MethodCall" -> { return callMethod(node, expression(node.child("receiver"))); }
                case "SafeMethodCall" -> {
                    Operand receiver = expression(node.child("receiver"));
                    return unlessNull(receiver, () -> callMethod(node, receiver));
                }
                case "RecordFieldAccess" -> { return field(node, expression(node.child("receiver"))); }
                case "SafeFieldAccess" -> {
                    Operand receiver = expression(node.child("receiver"));
                    return unlessNull(receiver, () -> field(node, receiver));
                }
                case "RecordConstruction", "ClassConstruction" -> {
                    Node type = node.child("type");
                    Node declaration = type.target();
                    List<Node> arguments = List.of(), values = node.children("arguments");
                    if (typed && !declaration.children("typeParameters").isEmpty()) {
                        List<Node> fields = ObjectSupport.fields(declaration);
                        Node whole = close(typing(() -> TypeInference.constructionType(node, environment.resolveType(type), fields,
                                environment, parents)));
                        arguments = whole.children("typeArguments");
                        expect(values, fields, bindings(whole));
                    }
                    return create(instance(declaration, arguments), expressions(values));
                }
                case "RecordUpdateExpression" -> { return updateRecord(node); }
                case "EnumValue" -> {
                    List<Node> arguments = List.of();
                    if (typed) {
                        Node whole = close(node.child("type"));
                        arguments = whole.children("typeArguments");
                        expect(node.children("arguments"), node.target().children("fields"), bindings(whole));
                    }
                    Type type = instance(node.target(), arguments);
                    if (type.fields.isEmpty()) return produce(Op.SINGLE, 'R', type.id);
                    return create(type, expressions(node.children("arguments")));
                }
                case "EnumMatch" -> { return match(node); }
                case "ResultMatchExpression" -> { return matchResult(node); }
                case "SuccessExpression" -> { return rt("success", boxed(expression(node.child("value")))); }
                case "FailureExpression" -> { return rt("failure", boxed(expression(node.child("value")))); }
                case "TryExpression" -> {
                    Operand result = copy(expression(node.child("operand")));
                    Label fine = new Label();
                    jump(Op.JT, fine, rt("succeeded", result).register);
                    leave(result);
                    mark(fine);
                    return rt("payload", result);
                }
                case "ResultMap", "ResultMapError", "ResultFlatMap" -> { return transformResult(node); }
                case "ResultUnwrapOr" -> {
                    char kind = stored(type(node));
                    Operand result = temporary(kind);
                    Operand operand = copy(expression(node.child("operand")));
                    Label failed = new Label(), end = new Label();
                    jump(Op.JF, failed, rt("succeeded", operand).register);
                    branch(result, () -> rt("payload", operand));
                    jumpTo(end);
                    mark(failed);
                    branch(result, () -> expression(node.child("value")));
                    mark(end);
                    return result;
                }
                case "CollectExpression" -> {
                    Operand builder = rt("builder", constant(0));
                    yields.add(new Yield(builder, null, null));
                    block(node.child("body"));
                    yields.remove(yields.size() - 1);
                    return rt("built", builder);
                }
                case "TaskScopeExpression" -> {
                    if ("block".equals(node.property("operator"))) {
                        Operand value = temporary(kind(node.child("resultType")));
                        Label after = new Label();
                        yields.add(new Yield(null, new Exit(value, after, deferred.size()), null));
                        block(node.child("body"));
                        emit(Op.FAIL, string("taskScope completed without yield"));
                        yields.remove(yields.size() - 1);
                        mark(after);
                        return value;
                    }
                    Operand result = temporary(kind(node.child("resultType"))), first = rt("taskCount");
                    Label end = new Label();
                    yields.add(new Yield(null, new Exit(result, end, deferred.size() + 1), first));
                    protect(new Deferred(null, first), () -> {
                        block(node.child("body"));
                        emit(Op.FAIL, string("taskScope completed without yield"));
                    });
                    yields.remove(yields.size() - 1);
                    mark(end);
                    return result;
                }
                case "AsyncExpression" -> {
                    // like a lambda without parameters that another thread calls with a copy of what it uses
                    return rt("start", closure(newType(VmProgram.FUNCTION, "", ""), node, "", 'R'));
                }
                case "AwaitExpression" -> {
                    Node type = node.child("resultType");
                    Operand value = rt("await", boxed(expression(node.child("operand"))));
                    check(value, type);
                    return coerce(value, kind(type));
                }
                case "FunctionLambdaExpression" -> { return lambda(node); }
                case "LambdaExpression" -> { return interfaceLambda(node); }
                case "FunctionReference" -> { return functionReference(node); }
                case "MethodReference", "SafeMethodReference", "UnboundMethodReference" -> { return methodReference(node); }
                default -> throw new Unsupported(node.kind().replace("Expression", "").toLowerCase(java.util.Locale.ROOT));
            }
        }

        private Operand raw(Operand value, boolean signed) {
            Operand result = new Operand(value.kind, value.register, value.variable, true);
            result.signed = signed;
            return result;
        }

        /** Arithmetic on two unboxed numbers. */
        private Operand arithmetic(Operand left, Operand right, String operator) {
            if (operator.equals("**") && left.kind == right.kind && left.kind != 'R') {
                return rt(left.kind == 'D' ? "pow" : "powInt", left, right);
            }
            if (left.kind == 'D' && right.kind == 'D') {
                boolean divides = operator.equals("/") || operator.equals("%");
                if (divides) right = checked(right);
                // a sum is only a negative zero when both sides are, and a square never is
                boolean signed = switch (operator) {
                    case "+" -> left.signed && right.signed;
                    case "-" -> left.signed;
                    case "*" -> left.register != right.register;
                    default -> true;
                };
                return raw(produce(switch (operator) {
                    case "+" -> Op.DADD;
                    case "-" -> Op.DSUB;
                    case "*" -> Op.DMUL;
                    case "/" -> Op.DDIV;
                    default -> Op.DREM;
                }, 'D', left.register, right.register), signed);
            }
            if (left.kind != 'I' || right.kind != 'I') throw new Unsupported("arithmetic on values of different types");
            return produce(switch (operator) {
                case "+" -> Op.IADD;
                case "-" -> Op.ISUB;
                case "*" -> Op.IMUL;
                case "/" -> Op.IDIV;
                default -> Op.IREM;
            }, 'I', left.register, right.register);
        }

        private Operand elementwise(Node node, String operator) {
            List<Operand> sides = expressions(List.of(node.child("left"), node.child("right")));
            int free = (fresh(node.child("left")) ? 1 : 0) + (fresh(node.child("right")) ? 2 : 0);
            Operand left = boxed(sides.get(0)), right = boxed(sides.get(1)), sign = constant(VmRuntime.operator(operator));
            return free == 0 ? rt("elementwise", left, right, sign) : rt("elementwiseReusing", left, right, sign, constant(free));
        }

        /** Whether the node makes a new array that only the expression around it sees. */
        private boolean fresh(Node node) {
            return isArray(node) && ("ArrayMap".equals(node.kind())
                    || "BinaryExpression".equals(node.kind()) && !"%".equals(node.property("operator")));
        }

        private Operand numberOperation(Node node) {
            Operand value = expression(node.child("operand"));
            String operation = node.property("operation");
            if (value.kind == 'R') {
                // the operations of a Long; arrays and boxed numbers go to the built-in operation
                if (is(type(node.child("operand")), "LongType")) {
                    switch (operation) {
                        case "toInt" -> { return rt("longToInt", value); }
                        case "toDouble" -> { return rt("longToDouble", value); }
                        case "abs" -> { return rt("longAbs", value); }
                        case "sign" -> { return rt("longSign", value); }
                        default -> { }
                    }
                }
                return site(node, List.of(value));
            }
            if (operation.equals("toLong")) return rt(value.kind == 'I' ? "intToLong" : "doubleToLong", coerce(value, value.kind));
            if (value.kind == 'I') {
                if (operation.equals("toDouble")) return produce(Op.I2D, 'D', value.register);
                if (operation.equals("abs")) return rt("absInt", value);
                throw new Unsupported(operation + " of an Int");
            }
            return rt(operation.equals("abs") ? "absDouble" : operation, value);
        }

        private Operand membership(Node node) {
            Node container = node.child("right");
            if ("RangeExpression".equals(container.kind())) {
                List<Operand> parts = expressions(List.of(node.child("left"), container.child("start"), container.child("end")));
                return rt("within", coerce(parts.get(0), 'I'), coerce(parts.get(1), 'I'), coerce(parts.get(2), 'I'));
            }
            Operand item = expression(node.child("left"));
            if (mentions(container, VmCompiler::assigns)) item = copy(item);
            // the search may leave an index in the array, which changes in place do not keep up to date
            return rt("contains", boxed(item), expression(container));
        }

        private Operand access(Node node) {
            Node array = node.child(node.child("array") != null ? "array" : "operand"), index = node.child("index");
            Operand first = late(node) ? expression(index) : null;
            Operand source = first != null ? expression(array) : isArray(array) ? borrowed(array, index) : copyIf(expression(array), index);
            char element = isArray(array) ? kind(type(array).child("elementType")) : '?';
            if (first == null && (element == 'I' || element == 'D') && "BinaryExpression".equals(index.kind()) && kind(type(index)) == 'I'
                    && !mentions(index, VmCompiler::assigns)) {
                Node left = index.child("left"), right = index.child("right");
                String name = element == 'I' ? "getIntAt" : "getDoubleAt";
                boolean plus = "+".equals(index.property("operator")), minus = "-".equals(index.property("operator"));
                if (minus && "IntLiteral".equals(right.kind()) && Integer.parseInt(right.property("value")) < 2_000_000_000) {
                    return rt(name, source, factor(left), constant(-Integer.parseInt(right.property("value"))));
                }
                if (plus && (nonNegative(right, 0) || nonNegative(left, 0))) {
                    Operand base = factor(left), offset = factor(right);
                    return nonNegative(right, 0) ? rt(name, source, base, offset) : rt(name, source, offset, base);
                }
            }
            Operand position = first != null ? first : expression(index);
            if (is(type(array), "StringType") && position.kind == 'I') return rt("character", source, position);
            if (element == 'R' && "VariableReference".equals(array.kind()) && slot(array.target()).mark >= 0
                    && !glances(node, parents.get(node))) own(slot(array.target()), 0);
            if (!isArray(array) || position.kind != 'I') {
                // a slice of the whole array is the array itself
                if ("VariableReference".equals(array.kind())) own(slot(array.target()), 0);
                return rt("at", source, boxed(position));
            }
            return switch (kind(type(array).child("elementType"))) {
                case 'I' -> rt("getInt", source, position);
                case 'B' -> rt("getBool", source, position);
                case 'D' -> rt("getDouble", source, position);
                default -> shares(array) && !glances(node, parents.get(node)) ? rt("share", rt("get", source, position))
                        : rt("get", source, position);
            };
        }

        /** Whether the array is a field whose rows may be changed in place. */
        private boolean shares(Node array) {
            return "RecordFieldAccess".equals(array.kind()) && updated.contains(array.target())
                    && is(type(array).child("elementType"), "ArrayType");
        }

        /** Part of an index. */
        private Operand factor(Node node) {
            if (!"BinaryExpression".equals(node.kind()) || !"*".equals(node.property("operator"))) return coerce(expression(node), 'I');
            List<Operand> sides = expressions(List.of(node.child("left"), node.child("right")));
            Node outer = current;
            current = node;
            Operand result = rt("product", coerce(sides.get(0), 'I'), coerce(sides.get(1), 'I'));
            current = outer;
            return result;
        }

        private Operand copyIf(Operand value, Node later) {
            return mentions(later, VmCompiler::assigns) ? copy(value) : value;
        }

        private void addTo(Operand builder, Operand value) {
            rt(switch (value.kind) {
                case 'I' -> "addInt";
                case 'B' -> "addBool";
                case 'D' -> "addDouble";
                default -> "addValue";
            }, builder, value);
        }

        /** Leaves the operation to the tree interpreter, with the operands already evaluated. */
        private Operand site(Node node) { return site(node, operands(node)); }

        /** The values of all parts that are not types. */
        private List<Operand> operands(Node node) {
            List<Node> operands = new ArrayList<>();
            for (List<Node> children : ((SourceNode) node).children.values()) {
                for (Node child : children) if (!child.kind().endsWith("Type")) operands.add(child);
            }
            return expressions(operands).stream().map(this::boxed).toList();
        }

        /** `array.contains(item)` and `array.indexOf(item)`. */
        private Operand search(Node node) {
            List<Operand> parts = operands(node);
            return "ArrayIndexOf".equals(node.kind()) ? rt("position", parts.get(0), parts.get(1)) : rt("contains", parts.get(1), parts.get(0));
        }

        private Operand site(Node node, List<Operand> operands) {
            SourceNode copy = new SourceNode(node.kind());
            copy.properties.putAll(((SourceNode) node).properties);
            int next = 0;
            for (var role : ((SourceNode) node).children.entrySet()) {
                for (Node child : role.getValue()) {
                    copy.add(role.getKey(), child.kind().endsWith("Type") ? shape(child)
                            : new SourceNode(Interpreter.HELD).with("index", Integer.toString(next++)));
                }
            }
            program.sites.add(copy);
            int[] all = new int[operands.size() + 2];
            all[0] = program.sites.size() - 1;
            all[1] = operands.size();
            for (int i = 0; i < operands.size(); i++) all[i + 2] = operands.get(i).register;
            return produce(Op.EVAL, 'R', all);
        }

        /** Only whether it is an array, and of which numbers, matters to these operations. */
        private SourceNode shape(Node type) {
            SourceNode copy = new SourceNode(type.kind());
            if (type.child("elementType") != null) copy.add("elementType", shape(type.child("elementType")));
            return copy;
        }

        // ---- applying functions to elements ----

        /** The function given to map and the like: a lambda to write in place, or a value to call. */
        private record Applied(Node lambda, Operand value, char result) {}

        private Applied applied(Node function) {
            Node type = type(function);
            char result = is(type, "FunctionType") ? stored(type.child("returnType")) : 'R';
            return inlined(function) ? new Applied(function, null, result) : new Applied(null, copy(expression(function)), result);
        }

        /** What kind the function takes its parameter as. */
        private char taken(Applied function, int parameter) {
            return function.lambda == null ? 'R' : kind(type(function.lambda.child("implementation").children("params").get(parameter)));
        }

        private Operand apply(Applied function, Operand... arguments) {
            if (function.lambda == null) {
                int[] operands = new int[arguments.length + 2];
                operands[0] = function.value.register;
                operands[1] = arguments.length;
                for (int i = 0; i < arguments.length; i++) operands[i + 2] = boxed(arguments[i]).register;
                return coerce(produce(Op.CALLC, 'R', operands), function.result);
            }
            Node implementation = function.lambda.child("implementation");
            List<Node> parameters = implementation.children("params");
            for (int i = 0; i < arguments.length; i++) bind(parameters.get(i), coerce(arguments[i], kind(type(parameters.get(i)))));
            return inside(implementation, function.result);
        }

        /** The value of a body that is written in place, where return only leaves the body. */
        private Operand inside(Node implementation, char kind) {
            Node expression = implementation.child("expressionBody");
            Exit outerExit = exit;
            List<Loop> outerLoops = loops;
            if (expression != null && !leaves(expression)) return coerce(expression(expression), kind);
            Operand result = temporary(kind);
            exit = new Exit(result, new Label(), deferred.size());
            loops = new ArrayList<>();
            Label end = exit.end;
            int[] top = top();
            if (expression != null) leave(expression(expression));
            else block(implementation.child("body"));
            reset(top);
            mark(end);
            exit = outerExit;
            loops = outerLoops;
            return result;
        }

        private Operand walk(Node node, String operation) {
            Operand answer = switch (operation) {
                case "ArrayAny", "ArrayAll" -> temporary('B');
                case "count" -> temporary('I');
                case "ArrayFind" -> temporary('R');
                case "ArrayFold" -> temporary(stored(type(node.child("initial"))));
                case "reduce" -> temporary(stored(type(node)));
                default -> null;
            };
            Sequence items = sequence(node.child("array"));
            if ("ArrayFold".equals(operation)) branch(answer, () -> expression(node.child("initial")));
            Applied function = applied(node.child("function"));
            Label end = new Label();
            switch (operation) {
                case "ArrayMap" -> {
                    Operand builder = rt("builder", size(items));
                    each(items, taken(function, 0), 0, end, (item, next) -> addTo(builder, apply(function, item)));
                    mark(end);
                    return rt("built", builder);
                }
                case "ArrayFilter" -> {
                    Operand builder = rt("builder", constant(0));
                    each(items, items.kind, 0, end, (item, next) -> {
                        jump(Op.JF, next, coerce(apply(function, item), 'B').register);
                        addTo(builder, item);
                    });
                    mark(end);
                    return rt("built", builder);
                }
                case "ArrayAny", "ArrayAll" -> {
                    boolean all = "ArrayAll".equals(operation);
                    emit(Op.ICONST, answer.register, all ? 1 : 0);
                    each(items, taken(function, 0), 0, end, (item, next) -> {
                        jump(all ? Op.JT : Op.JF, next, coerce(apply(function, item), 'B').register);
                        emit(Op.ICONST, answer.register, all ? 0 : 1);
                        jumpTo(end);
                    });
                }
                case "count" -> {
                    emit(Op.ICONST, answer.register, 0);
                    each(items, taken(function, 0), 0, end, (item, next) -> {
                        jump(Op.JF, next, coerce(apply(function, item), 'B').register);
                        emit(Op.IINC, answer.register);
                    });
                }
                case "ArrayFind" -> {
                    emit(Op.NULL, answer.register);
                    each(items, items.kind, 0, end, (item, next) -> {
                        jump(Op.JF, next, coerce(apply(function, item), 'B').register);
                        move(answer, boxed(item));
                        jumpTo(end);
                    });
                }
                case "ArrayFold" -> each(items, taken(function, 1), 0, end, (item, next) ->
                        move(answer, coerce(apply(function, reading(answer), item), answer.kind)));
                default -> {
                    Label some = new Label();
                    Operand size = size(items);
                    jump(Op.JT, some, size.register);
                    emit(Op.FAIL, string("reduce of an empty array"));
                    mark(some);
                    branch(answer, () -> items.array == null ? items.start : item(items, constant(0), items.kind));
                    each(items, taken(function, 1), 1, end, (item, next) ->
                            move(answer, coerce(apply(function, reading(answer), item), answer.kind)));
                }
            }
            mark(end);
            return answer;
        }

        private Operand reading(Operand value) { return new Operand(value.kind, value.register, true, false); }

        // ---- calls ----

        private Operand callFunction(Node node) {
            Node function = node.target();
            List<Node> parameters = function.children("params");
            Node[] given = new Node[parameters.size()];
            int next = 0;
            for (Node argument : node.children("arguments")) {
                boolean named = "NamedArgument".equals(argument.kind());
                given[named ? parameters.indexOf(argument.target()) : next++] = named ? argument.child("value") : argument;
            }
            Map<Node, Node> bindings = !typed || function.children("typeParameters").isEmpty() ? Map.of()
                    : typing(() -> TypeInference.arguments(node, environment, parents));
            expect(Arrays.asList(given), parameters, bindings);
            // evaluated in the order of the parameters
            List<Operand> arguments = new ArrayList<>();
            for (int i = 0; i < given.length; i++) {
                char kind = stored(parameters.get(i).child("typeAnnotation"));
                Operand value;
                if (given[i] == null) {
                    List<Operand> used = usedBy(parameters.get(i)).stream().map(each -> arguments.get(parameters.indexOf(each))).toList();
                    value = call(Op.CALL, defaultValue(parameters.get(i), bindings), kind, used);
                }
                else {
                    value = coerce(expression(given[i]), kind);
                    for (int k = i + 1; k < given.length && value.variable; k++) {
                        if (given[k] != null && mentions(given[k], VmCompiler::assigns)) value = copy(value);
                    }
                }
                arguments.add(value);
            }
            char result = stored(function.child("returnType"));
            if (!"NativeFunctionDeclaration".equals(function.kind())) return call(Op.CALL, function(function, bindings), result, arguments);
            return callNative(function, arguments);
        }

        private Operand callNative(Node function, List<Operand> arguments) {
            String symbol = function.property("symbol");
            if (symbol.equals("math.max")) return rt("maxInt", arguments.toArray(Operand[]::new));
            if (symbol.equals("math.min")) return rt("minInt", arguments.toArray(Operand[]::new));
            int[] operands = new int[arguments.size() + 2];
            operands[0] = nativeFunction(symbol);
            operands[1] = arguments.size();
            for (int i = 0; i < arguments.size(); i++) operands[i + 2] = boxed(arguments.get(i)).register;
            return coerce(produce(Op.NATIVE, 'R', operands), stored(function.child("returnType")));
        }

        private Operand callValue(Operand function, Node node) {
            if (typed) {
                List<Node> given = node.children("arguments"), types = receiver(node.child("function")).children("parameterTypes");
                for (int i = 0; i < given.size() && i < types.size(); i++) expect(given.get(i), types.get(i), environment);
            }
            List<Operand> arguments = expressions(node.children("arguments"));
            int[] operands = new int[arguments.size() + 2];
            operands[0] = function.register;
            operands[1] = arguments.size();
            for (int i = 0; i < arguments.size(); i++) operands[i + 2] = boxed(arguments.get(i)).register;
            return produce(Op.CALLC, 'R', operands);
        }

        private Operand callMethod(Node node, Operand receiver) {
            List<Node> given = node.children("arguments");
            if (given.stream().anyMatch(each -> mentions(each, VmCompiler::assigns))) receiver = copy(receiver);
            List<Operand> arguments = new ArrayList<>(List.of(receiver));
            Map<Node, Node> own = Map.of();
            if (typed) {
                Map<Node, Node> all = new IdentityHashMap<>(bindings(receiver(node.child("receiver"))));
                if (!node.target().children("typeParameters").isEmpty()) {
                    own = typing(() -> TypeInference.methodArguments(node, all, environment, parents));
                    all.putAll(own);
                }
                expect(given, node.target().children("params"), all);
            }
            int selector = selector(node.target(), own);
            String params = program.selectors.get(selector).params();
            List<Operand> values = expressions(given);
            for (int i = 0; i < values.size(); i++) arguments.add(coerce(values.get(i), params.charAt(i)));
            return call(Op.CALLV, selector, program.selectors.get(selector).result(), arguments);
        }

        private Operand field(Node node, Operand receiver) {
            Node owner = parents.get(node.target());
            Operand result = field(receiver, type(owner, false), ObjectSupport.fields(owner).indexOf(node.target()));
            return updated.contains(node.target()) && !passing(node) ? rt("share", result) : result;
        }

        /** null when the value is null, and otherwise what the rest gives. */
        private Operand unlessNull(Operand value, Branch rest) {
            if (value.kind != 'R') return boxed(rest.value());
            Operand result = temporary('R');
            Label end = new Label();
            emit(Op.NULL, result.register);
            jump(Op.JNULL, end, value.register);
            branch(result, rest);
            mark(end);
            return result;
        }

        private Operand create(Type type, List<Operand> values) {
            List<Operand> fields = new ArrayList<>();
            for (int i = 0; i < values.size(); i++) fields.add(coerce(values.get(i), type.fields.charAt(i)));
            return call(Op.NEW, type.id, 'R', fields);
        }

        private Operand updateRecord(Node node) {
            Operand record = expression(node.child("receiver"));
            Node declaration = type(node.child("receiver")).target();
            List<Node> updates = node.children("updates");
            if (updates.stream().anyMatch(each -> mentions(each, VmCompiler::assigns))) record = copy(record);
            // when the type arguments may be narrower in the record than here, the record itself has to make its copy
            if (!typed && updates.stream().anyMatch(update -> varies(declaration, update.target().child("typeAnnotation")))) {
                throw new NeedsTypes();
            }
            boolean varies = typed && declaration.children("typeParameters").stream().anyMatch(each -> TypeArguments.variance(each) != 0);
            Type type = varies ? type(declaration, false)
                    : instance(declaration, typed ? receiver(node.child("receiver")).children("typeArguments") : List.of());
            Operand[] fields = new Operand[type.fields.length()];
            List<Operand> values = expressions(updates.stream().map(update -> update.child("value")).toList());
            for (int i = 0; i < updates.size(); i++) {
                int index = declaration.children("fields").indexOf(updates.get(i).target());
                if (fields[index] != null) throw new RuntimeError("Duplicate field update");
                fields[index] = values.get(i);
            }
            for (int i = 0; i < fields.length; i++) if (fields[i] == null) fields[i] = field(record, type, i);
            if (!varies) return create(type, Arrays.asList(fields));
            List<Operand> all = new ArrayList<>(List.of(record));
            for (int i = 0; i < fields.length; i++) all.add(coerce(fields[i], type.fields.charAt(i)));
            int copy = message("with", type.fields, 'R', declaration, Map.of(), receiver -> {
                Body body = new Body(node, "with", "R" + type.fields, 'R', VmCompiler.environment(receiver.bindings));
                for (Node update : updates) {
                    Node wanted = update.target().child("typeAnnotation");
                    Operand value = body.parameters.get(1 + declaration.children("fields").indexOf(update.target()));
                    if (varies(declaration, wanted)) body.check(value, wanted);
                }
                body.leave(body.call(Op.NEW, receiver.type.id, 'R', body.parameters.subList(1, body.parameters.size())));
                return body.finish();
            });
            return call(Op.CALLV, copy, 'R', all);
        }

        // ---- match ----

        /** Also a match that is a statement, whose cases have bodies and which gives nothing. */
        private Operand match(Node node) {
            boolean statement = "MatchStatement".equals(node.kind());
            if (statement && node.property("result") != null) {
                matchResultStatement(node);
                return null;
            }
            Operand result = statement ? null : temporary(stored(node.child("type")));
            Operand subject = copy(expression(node.child("subject")));
            Operand tag = produce(Op.TAG, 'I', subject.register);
            Label end = new Label();
            List<Node> cases = node.children("cases");
            for (int i = 0; i < cases.size(); i++) {
                Node matchCase = cases.get(i);
                Type type = type(matchCase.target(), false);
                Label next = new Label();
                int[] top = top();
                // with every entry covered the last case needs no test
                if (i < cases.size() - 1 || node.child("elseValue") != null || node.child("elseBody") != null) {
                    jump(Op.JNE, next, tag.register, constant(type.tag).register);
                }
                destructure(subject, type, matchCase, next);
                if (statement) block(matchCase.child("body"));
                else {
                    expect(matchCase.child("value"), node.child("type"), environment);
                    branch(result, () -> expression(matchCase.child("value")));
                }
                reset(top);
                jumpTo(end);
                mark(next);
            }
            if (node.child("elseBody") != null) block(node.child("elseBody"));
            if (!statement) expect(node.child("elseValue"), node.child("type"), environment);
            if (node.child("elseValue") != null) branch(result, () -> expression(node.child("elseValue")));
            mark(end);
            return result;
        }

        /** Binds the values of a case; a nested case that does not fit jumps to next. */
        private void destructure(Operand subject, Type type, Node pattern, Label next) {
            List<Node> bindings = pattern.children("bindings");
            for (int k = 0; k < bindings.size(); k++) {
                Node binding = bindings.get(k);
                if ("EnumCase".equals(binding.kind())) {
                    Operand inner = field(subject, type, k);
                    Type innerType = type(binding.target(), false);
                    Operand tag = produce(Op.TAG, 'I', inner.register);
                    jump(Op.JNE, next, tag.register, constant(innerType.tag).register);
                    destructure(inner, innerType, binding, next);
                } else bind(binding, coerce(field(subject, type, k), kind(binding.child("typeAnnotation"))));
            }
        }

        private void matchResultStatement(Node node) {
            Operand subject = copy(expression(node.child("subject")));
            Label failed = new Label(), end = new Label();
            jump(Op.JF, failed, rt("succeeded", subject).register);
            for (String name : List.of("Success", "Failure")) {
                Node matchCase = node.children("cases").stream().filter(each -> name.equals(each.property("name"))).findFirst().orElse(null);
                int[] top = top();
                if (matchCase == null) block(node.child("elseBody"));
                else {
                    for (Node binding : matchCase.children("bindings")) {
                        bind(binding, coerce(rt("payload", subject), kind(binding.child("typeAnnotation"))));
                    }
                    block(matchCase.child("body"));
                }
                reset(top);
                if (name.equals("Success")) {
                    jumpTo(end);
                    mark(failed);
                }
            }
            mark(end);
        }

        private Operand matchResult(Node node) {
            Operand result = temporary(stored(node.child("resultType")));
            Operand subject = copy(expression(node.child("value")));
            Label failed = new Label(), end = new Label();
            jump(Op.JF, failed, rt("succeeded", subject).register);
            for (String role : List.of("successHandler", "failureHandler")) {
                Node handler = node.child(role), parameter = handler.child("params");
                branch(result, () -> {
                    bind(parameter, coerce(rt("payload", subject), kind(parameter.child("typeAnnotation"))));
                    return coerce(expression(handler.child("expressionBody")), result.kind);
                });
                if (role.equals("successHandler")) {
                    jumpTo(end);
                    mark(failed);
                }
            }
            mark(end);
            return result;
        }

        private Operand transformResult(Node node) {
            Operand result = temporary('R');
            Operand operand = copy(expression(node.child("operand")));
            Applied function = applied(node.child("function"));
            boolean onSuccess = !"ResultMapError".equals(node.kind());
            Label end = new Label();
            move(result, reading(operand));
            jump(onSuccess ? Op.JF : Op.JT, end, rt("succeeded", operand).register);
            branch(result, () -> {
                Operand answer = boxed(apply(function, rt("payload", operand)));
                return "ResultFlatMap".equals(node.kind()) ? answer : rt(onSuccess ? "success" : "failure", answer);
            });
            mark(end);
            return result;
        }

        // ---- types while running ----

        /** Whether the check is certain to succeed. */
        private boolean certain(Node operand, Node type) {
            if (type(operand) == null) return false;
            if (typed) return typing(() -> TypeRelations.subtype(closed(operand), close(type)));
            try {
                if (TypeArguments.mentionsTypeParameter(type, 0) || TypeArguments.mentionsTypeParameter(type(operand), 0)) {
                    return ObjectSupport.sameType(type(operand), type);
                }
                return TypeRelations.subtype(type(operand), type);
            } catch (RuntimeError undecided) {
                return false;
            }
        }

        private int test(Node type) {
            VmProgram.Test test = describe(typed ? close(type) : type);
            int index = program.tests.indexOf(test);
            if (index >= 0) return index;
            program.tests.add(test);
            return program.tests.size() - 1;
        }

        private VmProgram.Test describe(Node type) {
            return switch (type.kind()) {
                case "IntType" -> new VmProgram.Test('I', 0, null);
                case "DoubleType" -> new VmProgram.Test('D', 0, null);
                case "LongType" -> new VmProgram.Test('L', 0, null);
                case "BoolType" -> new VmProgram.Test('B', 0, null);
                case "StringType" -> new VmProgram.Test('S', 0, null);
                case "UnitType" -> new VmProgram.Test('U', 0, null);
                case "IntRangeType" -> new VmProgram.Test('G', 0, null);
                case "AnyType" -> new VmProgram.Test('*', 0, null);
                case "TaskType" -> new VmProgram.Test('T', 0, null);
                case "ResultType" -> {
                    List<Node> sides = type.children("typeArguments");
                    Node any = TypeInference.nullableAny();
                    int failure = test(sides.isEmpty() ? any : sides.get(1));
                    yield new VmProgram.Test('E', failure, describe(sides.isEmpty() ? any : sides.get(0)));
                }
                case "ArrayType" -> new VmProgram.Test('A', 0, describe(type.child("elementType")));
                case "NullableType" -> new VmProgram.Test('?', 0, describe(type.child("baseType")));
                case "RecordType", "ClassType", "InterfaceType", "EnumType" -> {
                    if (!type.children("typeArguments").isEmpty()) yield instantiated(type);
                    yield new VmProgram.Test('N', declaration(type.target()), null);
                }
                case "FunctionType", "NothingType", "TypeParameterType" -> instantiated(type);
                default -> throw new Unsupported("a check for " + type.kind().replace("Type", "") + " while running");
            };
        }

        /** Settled for every type of object at the end, when all of them are known. */
        private VmProgram.Test instantiated(Node type) {
            if (!typed) throw new NeedsTypes();
            Node first = wanted.computeIfAbsent(VmCompiler.this.text(type), key -> type);
            return new VmProgram.Test('N', declaration(first), null);
        }

        private Operand typeTest(Node node) {
            Operand value = boxed(expression(node.child("operand")));
            return produce(Op.IS, 'B', value.register, test(node.child("type")));
        }

        private Operand cast(Node node) {
            Node type = node.child("type");
            Operand value = expression(node.child("operand"));
            if (certain(node.child("operand"), type)) return kind(type) == 'R' ? boxed(value) : value;
            value = boxed(value);
            check(value, type);
            return coerce(value, kind(type));
        }

        void check(Operand value, Node type) {
            Label fine = new Label();
            jump(Op.JT, fine, produce(Op.IS, 'B', value.register, test(type)).register);
            emit(Op.FAIL, string("Type mismatch: expected " + (typed ? close(type) : type).kind()));
            mark(fine);
        }

        // ---- function values ----

        /** The variables around the body that it uses, in a fixed order. */
        private List<Node> captured(Node implementation) {
            List<Node> result = new ArrayList<>();
            captured(implementation, implementation, result);
            return result;
        }

        private void captured(Node node, Node implementation, List<Node> result) {
            if ("VariableReference".equals(node.kind()) && !globals.containsKey(node.target()) && !shared.contains(node.target())
                    && !result.contains(node.target())) {
                Node at = node.target();
                while (at != null && at != implementation) at = parents.get(at);
                if (at == null) result.add(node.target());
            }
            for (List<Node> children : ((SourceNode) node).children.values()) {
                for (Node child : children) captured(child, implementation, result);
            }
        }

        /** The object for a lambda: its fields are the captured variables, and this comes last where it is used. */
        private Operand closure(Type type, Node implementation, String params, char result) {
            List<Node> captured = captured(implementation);
            boolean usesThis = mentions(implementation, node -> "ThisExpression".equals(node.kind()));
            StringBuilder fields = new StringBuilder();
            List<Operand> values = new ArrayList<>();
            for (Node declaration : captured) {
                Slot slot = slot(declaration);
                own(slot, 0);
                char kind = slot.cell ? 'R' : slot.kind;
                fields.append(kind);
                values.add(new Operand(kind, slot.at, true, false));
            }
            if (usesThis) {
                if (self == null) throw new Unsupported("this here");
                fields.append('R');
                values.add(self);
            }
            type.fields = fields.toString();

            Body body = new Body(implementation, function.name, "R" + params, result, environment);
            for (int i = 0; i < captured.size(); i++) {
                Slot slot = slot(captured.get(i));
                Operand value = body.field(body.parameters.get(0), type, i);
                body.slots.put(captured.get(i), new Slot(slot.kind, value.register, slot.cell, false));
            }
            if (usesThis) body.self = body.field(body.parameters.get(0), type, captured.size());
            List<Node> parameters = implementation.children("params");
            for (int i = 0; i < parameters.size(); i++) {
                body.bind(parameters.get(i), body.coerce(body.parameters.get(i + 1), kind(type(parameters.get(i)))));
            }
            body.run(implementation);
            type.body = body.finish();
            return values.isEmpty() ? produce(Op.SINGLE, 'R', type.id) : call(Op.NEW, type.id, 'R', values);
        }

        private Operand lambda(Node node) {
            Node implementation = node.child("implementation");
            Type type = newType(VmProgram.FUNCTION, "", "");
            type.arity = implementation.children("params").size();
            if (typed) selves.put(type, signature(node));
            return closure(type, implementation, "R".repeat(type.arity), 'R');
        }

        private Node signature(Node lambda) {
            try {
                return close(FunctionTypes.signature(lambda, environment, parents, 0));
            } catch (RuntimeError unknown) {
                return closed(lambda);
            }
        }

        private Operand interfaceLambda(Node node) {
            Node contract = node.child("type").target(), single = ObjectSupport.sam(contract);
            VmProgram.Selector selector = program.selectors.get(selector(single, Map.of()));
            Type type = newType(VmProgram.LAMBDA, contract.property("name"), "");
            type.belongs = new int[] {declaration(contract)};
            Operand result = closure(type, node.child("implementation"), selector.params(), selector.result());
            if (typed) {
                Node self = close(node.child("type"));
                selves.put(type, self);
                receivers.add(new Receiver(type, ObjectSupport.methods(contract), bindings(self), single, type.body));
            } else type.methods = methods(ObjectSupport.methods(contract), single, type.body);
            type.body = -1;
            return result;
        }

        private Operand functionReference(Node node) {
            Node target = node.target();
            Type type = newType(VmProgram.FUNCTION, "", "");
            List<Node> parameters = target.children("params");
            type.arity = parameters.size();
            if (typed) selves.put(type, typing(() -> FunctionTypes.reference(target)));
            Body body = new Body(node, target.property("name"), "R" + "R".repeat(type.arity), 'R', environment);
            List<Operand> arguments = new ArrayList<>();
            for (int i = 0; i < type.arity; i++) {
                arguments.add(body.coerce(body.parameters.get(i + 1), stored(parameters.get(i).child("typeAnnotation"))));
            }
            body.leave("NativeFunctionDeclaration".equals(target.kind()) ? body.callNative(target, arguments)
                    : body.call(Op.CALL, function(target, Map.of()), stored(target.child("returnType")), arguments));
            type.body = body.finish();
            return produce(Op.SINGLE, 'R', type.id);
        }

        private Operand methodReference(Node node) {
            boolean bound = !"UnboundMethodReference".equals(node.kind());
            Node method = node.target(), owner = parents.get(method);
            if (!typed) return bound ? bound(node, methodReference(node, selector(method, Map.of()), true, null))
                    : produce(Op.SINGLE, 'R', methodReference(node, selector(method, Map.of()), false, null).id);
            Node type = bound ? receiver(node.child("receiver")) : close(node.child("type"));
            Map<Node, Node> all = new IdentityHashMap<>(bindings(type));
            Map<Node, Node> own = typing(() -> TypeInference.referenceArguments(node, all, environment, parents, bound ? 0 : 1, 0));
            all.putAll(own);
            int selector = selector(method, own);
            Node signature = typing(() -> Interpreter.methodSignature(method, all));
            if (!bound) {
                List<Node> types = new ArrayList<>(List.of(type));
                types.addAll(signature.children("parameterTypes"));
                return produce(Op.SINGLE, 'R', methodReference(node, selector, false,
                        FunctionTypes.of(types, signature.child("returnType"))).id);
            }
            boolean varies = varies(owner, method.child("returnType"))
                    || method.children("params").stream().anyMatch(each -> varies(owner, each.child("typeAnnotation")));
            if (!varies) return bound(node, methodReference(node, selector, true, signature));
            // the type of the function depends on the object, so the object makes it
            Environment here = environment;
            int maker = message(method.property("name"), "", 'R', ObjectSupport.slot(method), Map.of(), receiver -> {
                Map<Node, Node> found = new IdentityHashMap<>(receiver.bindings);
                found.putAll(own);
                Body body = new Body(node, method.property("name"), "R", 'R', here);
                Type made = body.methodReference(node, selector, true, typing(() -> Interpreter.methodSignature(method, found)));
                body.leave(body.call(Op.NEW, made.id, 'R', List.of(body.parameters.get(0))));
                return body.finish();
            });
            Operand receiver = boxed(expression(node.child("receiver")));
            if (!"SafeMethodReference".equals(node.kind())) return call(Op.CALLV, maker, 'R', List.of(receiver));
            return unlessNull(receiver, () -> call(Op.CALLV, maker, 'R', List.of(receiver)));
        }

        private Operand bound(Node node, Type type) {
            Operand receiver = boxed(expression(node.child("receiver")));
            if (!"SafeMethodReference".equals(node.kind())) return call(Op.NEW, type.id, 'R', List.of(receiver));
            return unlessNull(receiver, () -> call(Op.NEW, type.id, 'R', List.of(receiver)));
        }

        /** The type of the function values that send the message to their field, or to their first argument. */
        private Type methodReference(Node node, int selector, boolean bound, Node signature) {
            VmProgram.Selector wanted = program.selectors.get(selector);
            Type type = newType(VmProgram.FUNCTION, "", bound ? "R" : "");
            type.arity = wanted.params().length() + (bound ? 0 : 1);
            if (typed) selves.put(type, signature);
            Body body = new Body(node, wanted.name(), "R" + "R".repeat(type.arity), 'R', environment);
            List<Operand> arguments = new ArrayList<>();
            arguments.add(bound ? body.field(body.parameters.get(0), type, 0) : body.parameters.get(1));
            for (int i = 0; i < wanted.params().length(); i++) {
                arguments.add(body.coerce(body.parameters.get(i + (bound ? 1 : 2)), wanted.params().charAt(i)));
            }
            body.leave(body.call(Op.CALLV, selector, wanted.result(), arguments));
            type.body = body.finish();
            return type;
        }
    }
}
