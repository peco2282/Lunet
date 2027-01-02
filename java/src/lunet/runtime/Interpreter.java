package lunet.runtime;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.Objects;
import java.util.function.Consumer;

/** 一回の実行専用。共有状態やMPS repositoryを保持しません。 */
public final class Interpreter {
    /** The deepest evaluation a host may ask for; .ln programs run with this. */
    public static final int MAX_DEPTH = 10_000;
    static final int MAX_ARRAY = 10_000_000;
    /** Depths above this need more Java stack than a thread has by default. */
    private static final int DEFAULT_DEPTH = 128;
    static final long DEEP_STACK = 512L << 20;
    private final ParentMap parents = new ParentMap();
    private final Set<Node> functions = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> records = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Node> enums = Collections.newSetFromMap(new IdentityHashMap<>());
    private final int maxSteps;
    private final int maxDepth;
    private final Consumer<String> output;
    private int steps;
    private int depth;
    private Node file;
    private Environment globals;
    private java.util.concurrent.ExecutorService executor;
    private final List<Value.TaskValue> tasks = new ArrayList<>();
    private java.util.concurrent.atomic.AtomicBoolean cancellation;
    private int cleanupDepth;
    private final Set<Node> objectDeclarations = Collections.newSetFromMap(new IdentityHashMap<>());
    private NativeLibrary natives = NativeLibrary.standard();
    private final List<YieldFrame> yieldFrames = new ArrayList<>();

    public Interpreter() {
        this(100_000, 128, System.out::println);
    }

    public Interpreter(int maxSteps, int maxDepth) {
        this(maxSteps, maxDepth, System.out::println);
    }

    public Interpreter(Consumer<String> output) {
        this(100_000, 128, output);
    }

    /** Replaces the native functions that a {@code NativeFunctionDeclaration} may bind to by its symbol. */
    public Interpreter withNatives(NativeLibrary library) {
        this.natives = Objects.requireNonNull(library, "library");
        return this;
    }

    public Interpreter(int maxSteps, int maxDepth, Consumer<String> output) {
        if (maxSteps < 1 || maxDepth < 1 || maxDepth > MAX_DEPTH) {
            throw new IllegalArgumentException("Positive limits required; maxDepth <= " + MAX_DEPTH);
        }
        this.maxSteps = maxSteps;
        this.maxDepth = maxDepth;
        this.output = Objects.requireNonNull(output, "output");
    }

    /** One that only evaluates single operations for a compiled program, which counts no steps. */
    static Interpreter embedded() {
        Interpreter interpreter = new Interpreter(Integer.MAX_VALUE, MAX_DEPTH, text -> { });
        interpreter.held = new Value[0];
        return interpreter;
    }

    /** The operands of the operation being evaluated for a compiled program; null in an ordinary run. */
    private Value[] held;

    /** Stands where an operand was whose value is already known. */
    static final String HELD = "HeldValue";

    Value evaluateSite(Node node, Value[] operands) {
        Value[] outer = held;
        held = operands;
        steps = 0;
        try {
            return evaluateExpression(node, null);
        } finally {
            held = outer;
        }
    }

    Value combine(Value left, Value right, String operator) {
        steps = 0;
        return elementwise(left, right, operator);
    }

    public Map<String, Value> executeFile(Node root) {
        if (maxDepth <= DEFAULT_DEPTH) return execute(root);
        return onDeepStack(() -> execute(root));
    }

    static void onDeepStack(Runnable body) {
        onDeepStack(() -> { body.run(); return null; });
    }

    /** Runs the body on a thread with room for deep recursion and passes its error on. */
    private static <T> T onDeepStack(java.util.function.Supplier<T> body) {
        var run = new java.util.concurrent.FutureTask<>(() -> guarded(body));
        deepThread(run).start();
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return run.get();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } catch (java.util.concurrent.ExecutionException failure) {
                    if (failure.getCause() instanceof RuntimeException error) throw error;
                    if (failure.getCause() instanceof Error error) throw error;
                    throw new IllegalStateException(failure.getCause());
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static Thread deepThread(Runnable body) {
        Thread thread = new Thread(null, body, "lunet", DEEP_STACK);
        thread.setDaemon(true);
        return thread;
    }

    /** Running out of Java stack before the depth limit is reported like reaching it. */
    private static <T> T guarded(java.util.function.Supplier<T> body) {
        try {
            return body.get();
        } catch (StackOverflowError overflow) {
            throw new RuntimeError("Evaluation depth limit exceeded");
        }
    }

    private Map<String, Value> execute(Node root) {
        tasks.clear();
        executor = maxDepth <= DEFAULT_DEPTH ? java.util.concurrent.Executors.newFixedThreadPool(4)
                : java.util.concurrent.Executors.newFixedThreadPool(4, Interpreter::deepThread);
        Map<String, Value> result = null;
        RuntimeException pending = null;
        try { result = executeFileBody(root); }
        catch (RuntimeException failure) {
            pending = failure;
            for (Value.TaskValue task : tasks) task.cancelled.set(true);
        } finally {
            executor.shutdown();
            for (Value.TaskValue task : tasks) {
                boolean observed = task.observed;
                try { task.join(); }
                catch (RuntimeException failure) {
                    if (!observed && !task.cancelled.get()) {
                        if (pending == null) pending = failure;
                        else if (pending != failure) pending.addSuppressed(failure);
                    }
                }
            }
        }
        if (pending != null) throw pending;
        return result;
    }

    /** Checks the program as a whole, before any statement runs. */
    ParentMap prepare(Node root) {
        parents.clear();
        functions.clear();
        records.clear();
        enums.clear();
        objectDeclarations.clear();
        steps = 0;
        depth = 0;
        file = require(root, "File");
        if (!"File".equals(file.kind())) throw new RuntimeError("Expected File");
        Map<Node, List<Node>> modules = loadModules(file);
        for (Node module : modules.keySet()) index(module, null, 0);
        globals = new Environment(null);
        Map<Node, Node> declaringModules = new IdentityHashMap<>();
        for (Node module : modules.keySet()) registerDeclarations(module, declaringModules);
        ObjectSupport.validate(objectDeclarations);
        validateImports(modules, declaringModules);
        for (Node node : parents.keySet()) if ("TryExpression".equals(node.kind())) checkPropagation(node);
        return parents;
    }

    private Map<String, Value> executeFileBody(Node root) {
        prepare(root);
        Map<String, Value> result = new LinkedHashMap<>();
        List<Node> deferred = new ArrayList<>();
        RuntimeException pending = null;
        try {
            executeStatements(result, deferred);
        } catch (RuntimeException failure) {
            pending = failure;
        }
        try {
            cleanUp(deferred, globals, pending);
        } catch (ReturnSignal signal) {
            throw new RuntimeError("Return outside function");
        } catch (LoopSignal signal) {
            throw new RuntimeError("Loop control outside loop");
        }
        for (Node statement : file.children("statements")) {
            if ("MutableVariableDeclaration".equals(statement.kind())) {
                result.put(statement.property("name"), globals.get(statement));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private void executeStatements(Map<String, Value> result, List<Node> deferred) {
        for (Node constant : constants) executeStatement(constant, globals);
        for (Node statement : file.children("statements")) {
            if ("DeferStatement".equals(statement.kind())) {
                tick();
                deferred.add(require(statement.child("body"), "defer body"));
                continue;
            }
            executeStatement(statement, globals);
            if ("VariableDeclaration".equals(statement.kind())
                    || "MutableVariableDeclaration".equals(statement.kind())) {
                String name = statement.property("name");
                if (name == null || name.isEmpty() || result.containsKey(name)) {
                    throw new RuntimeError("Missing or duplicate variable name: " + name);
                }
                result.put(name, globals.get(statement));
            }
        }
    }

    /**
     * The entry File and everything it imports, directly or indirectly, each with its own direct imports. Imports
     * only bring declarations into view, so cycles are harmless and imported statements are not executed.
     */
    private static Map<Node, List<Node>> loadModules(Node entry) {
        Map<Node, List<Node>> modules = new IdentityHashMap<>();
        List<Node> pending = new ArrayList<>(List.of(entry));
        while (!pending.isEmpty()) {
            Node module = pending.remove(pending.size() - 1);
            if (modules.containsKey(module)) continue;
            List<Node> imports = new ArrayList<>();
            boolean otherStatement = false;
            for (Node statement : module.children("statements")) {
                require(statement, "statement");
                if (!"ImportDeclaration".equals(statement.kind())) { otherStatement = true; continue; }
                Node target = require(statement.target(), "import target");
                if (!"File".equals(target.kind())) throw new RuntimeError("Only a File can be imported");
                if (target == module) throw new RuntimeError("A File cannot import itself");
                if (otherStatement) throw new RuntimeError("Imports must precede other statements");
                if (imports.stream().anyMatch(previous -> previous == target)) throw new RuntimeError("Duplicate import");
                imports.add(target);
                pending.add(target);
            }
            modules.put(module, imports);
            if (modules.size() > 64) throw new RuntimeError("Too many imported Files");
        }
        return modules;
    }

    private void registerDeclarations(Node module, Map<Node, Node> declaringModules) {
        Set<String> recordNames = new HashSet<>(), typeNames = new HashSet<>();
        for (Node statement : module.children("statements")) {
            if ("FunctionDeclaration".equals(statement.kind()) || "NativeFunctionDeclaration".equals(statement.kind())) {
                functions.add(statement);
                validateNative(statement);
                declaringModules.put(statement, module);
            }
            if ("RecordDeclaration".equals(statement.kind())) {
                String name = statement.property("name");
                if (name == null || name.isEmpty() || !recordNames.add(name)) {
                    throw new RuntimeError("Missing or duplicate record name: " + name);
                }
                records.add(statement);
            }
        }
        for (Node declaration : module.children("statements")) {
            if ("EnumDeclaration".equals(declaration.kind())) {
                String name = declaration.property("name");
                if (name == null || name.isEmpty() || !typeNames.add(name)) throw new RuntimeError("Missing or duplicate type name");
                if (declaration.children("entries").isEmpty()) throw new RuntimeError("An enum needs at least one entry");
                checkNames(declaration.children("entries"), "EnumEntry");
                for (Node parameter : declaration.children("typeParameters")) {
                    if (TypeArguments.variance(parameter) != 0) throw new RuntimeError("Enum type parameters are invariant");
                }
                checkNames(declaration.children("typeParameters"), "TypeParameter");
                for (Node entry : declaration.children("entries")) {
                    for (Node field : entry.children("fields")) {
                        if (!"Parameter".equals(field.kind()) || field.child("typeAnnotation") == null || field.child("defaultValue") != null) {
                            throw new RuntimeError("An enum field needs a type and cannot have a default");
                        }
                    }
                }
                enums.add(declaration);
                declaringModules.put(declaration, module);
            }
            if (ObjectSupport.isClass(declaration) || ObjectSupport.isInterface(declaration) || "RecordDeclaration".equals(declaration.kind())) {
                String name = declaration.property("name");
                if (name == null || name.isEmpty() || !typeNames.add(name)) throw new RuntimeError("Missing or duplicate type name");
                objectDeclarations.add(declaration);
                declaringModules.put(declaration, module);
            }
        }
    }

    /**
     * A reference may only reach declarations of its own File or of a directly imported one, visible names must be
     * unique, and an imported declaration can use the top-level vals of its File but no var.
     */
    private void validateImports(Map<Node, List<Node>> modules, Map<Node, Node> declaringModules) {
        for (var module : modules.entrySet()) {
            if (module.getValue().isEmpty()) continue;
            Set<String> names = new HashSet<>();
            List<Node> visible = new ArrayList<>(module.getValue());
            visible.add(module.getKey());
            for (Node source : visible) {
                // a file may declare a name of the prelude itself
                if ("prelude.ln".equals(source.property("source"))) continue;
                // the parser of .ln knows more about names: some are private, or come after the name of an import
                if (module.getKey() instanceof SourceNode) continue;
                for (Node declaration : source.children("statements")) {
                    if (declaringModules.get(declaration) != source) continue;
                    String kind = functions.contains(declaration) ? "fn " : "type ";
                    if (!names.add(kind + declaration.property("name"))) {
                        throw new RuntimeError("Duplicate declaration name among File and imports: " + declaration.property("name"));
                    }
                }
            }
        }
        Map<Node, List<Node>> uses = new IdentityHashMap<>();
        List<Node> needed = new ArrayList<>();
        for (Node node : parents.keySet()) {
            if ("ImportDeclaration".equals(node.kind())) {
                if (!modules.containsKey(parents.get(node))) throw new RuntimeError("Import is only allowed directly in a File");
                continue;
            }
            Node target = node.target();
            if (target == null) continue;
            Node declaringModule = declaringModules.get(target);
            boolean variable = Set.of("VariableDeclaration", "MutableVariableDeclaration").contains(target.kind())
                    && modules.containsKey(parents.get(target));
            if (declaringModule == null && !variable) continue;
            Node top = node, module = node;
            for (Node parent = parents.get(node); parent != null; parent = parents.get(parent)) {
                top = module;
                module = parent;
            }
            // in .ln the parser already found the names, and the checker may have written a type that the file does not name
            if (declaringModule != null && declaringModule != module && !(node instanceof SourceNode)
                    && modules.get(module).stream().noneMatch(imported -> imported == declaringModule)) {
                throw new RuntimeError("Declaration is not imported: " + target.property("name"));
            }
            Node home = variable ? parents.get(target) : null;
            if (variable && home == file && module != file) {
                throw new RuntimeError("An imported File cannot use the variables of the File that runs: " + target.property("name"));
            }
            if (variable && home != file && (home == module || node instanceof SourceNode)) {
                uses.computeIfAbsent(top, key -> new ArrayList<>()).add(target);
                if (module == file || declaringModules.get(top) == module) needed.add(target);
            }
        }
        findConstants(modules, uses, needed);
    }

    /**
     * The top-level vals of imported Files that their declarations use, in the order in which they get their values:
     * what a File imports comes before the File itself. Nothing else at the top level of an imported File is executed.
     */
    private final List<Node> constants = new ArrayList<>();

    List<Node> constants() { return constants; }

    private void findConstants(Map<Node, List<Node>> modules, Map<Node, List<Node>> uses, List<Node> needed) {
        Set<Node> all = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Node> pending = new ArrayList<>(needed);
        while (!pending.isEmpty()) {
            Node variable = pending.remove(pending.size() - 1);
            if (!all.add(variable)) continue;
            if (!"VariableDeclaration".equals(variable.kind())) {
                throw new RuntimeError("Imported declarations cannot use a top-level var: " + variable.property("name"));
            }
            pending.addAll(uses.getOrDefault(variable, List.of()));
        }
        constants.clear();
        if (!all.isEmpty()) collectConstants(file, modules, all, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private void collectConstants(Node module, Map<Node, List<Node>> modules, Set<Node> all, Set<Node> seen) {
        if (!seen.add(module)) return;
        for (Node imported : modules.get(module)) collectConstants(imported, modules, all, seen);
        for (Node statement : module.children("statements")) if (all.contains(statement)) constants.add(statement);
    }

    private void index(Node node, Node parent, int nesting) {
        require(node, "AST node");
        if (nesting > 128) throw new RuntimeError("AST nesting limit exceeded");
        if (parents.containsKey(node)) throw new RuntimeError("Cyclic or shared containment");
        parents.put(node, parent);
        if ("File".equals(node.kind()) || "Block".equals(node.kind())) {
            checkNames(node.children("statements"), "VariableDeclaration");
        }
        if (ObjectSupport.callable(node)) checkNames(node.children("params"), "Parameter");
        if ("RecordDeclaration".equals(node.kind())) checkNames(node.children("fields"), "RecordField");
        if ("EnumEntry".equals(node.kind())) checkNames(node.children("fields"), "Parameter");
        if ("EnumCase".equals(node.kind())) checkPatternNames(node.children("bindings"));
        for (String role : List.of("statements", "params", "typeParameters", "typeArguments", "upperBound", "returnType", "body", "expressionBody", "elseBody",
                "condition", "value", "typeAnnotation", "left", "right", "operand", "arguments", "function", "parameterTypes",
                "elements", "array", "index", "iterable", "in", "start", "end", "defaultValue", "variable",
                "target", "fields", "receiver", "branches", "type", "trueValue", "falseValue", "baseType", "resultType",
                "updates", "parts", "expression", "initial", "successHandler", "failureHandler", "methods", "interfaces", "superType", "implementation",
                "entries", "subject", "cases", "elseValue", "bindings", "other")) {
            for (Node child : node.children(role)) index(child, node, nesting + 1);
        }
    }

    /** The names of a pattern, through its nested cases. */
    private static void checkPatternNames(List<Node> bindings) {
        for (Node binding : bindings) {
            if ("EnumCase".equals(binding.kind())) checkPatternNames(binding.children("bindings"));
            else checkNames(List.of(binding), "Parameter");
        }
    }

    /** The binding of that name in a pattern, through its nested cases; null when there is none. */
    private static Node patternBinding(List<Node> bindings, String name) {
        for (Node binding : bindings) {
            if ("EnumCase".equals(binding.kind())) {
                Node found = patternBinding(binding.children("bindings"), name);
                if (found != null) return found;
            } else if (name.equals(binding.property("name"))) return binding;
        }
        return null;
    }

    private static void checkNames(List<Node> declarations, String kind) {
        Set<String> names = new HashSet<>();
        for (Node declaration : declarations) {
            require(declaration, "declaration");
            if (!kind.equals(declaration.kind())
                    && !("VariableDeclaration".equals(kind) && "MutableVariableDeclaration".equals(declaration.kind()))) {
                continue;
            }
            String name = declaration.property("name");
            if (name == null || name.isEmpty() || !names.add(name)) {
                throw new RuntimeError("Missing or duplicate declaration name: " + name);
            }
        }
    }

    private void tick() {
        if (cancellation != null && cancellation.get() && cleanupDepth == 0) throw new RuntimeError("Task cancelled");
        if (++steps > maxSteps) throw new RuntimeError("Execution step limit exceeded");
    }

    /** For a loop that runs without interruption: 16 elements count as one step. */
    private void tick(long elements) {
        tick();
        if (steps + elements / 16 > maxSteps) throw new RuntimeError("Execution step limit exceeded");
        steps += (int) (elements / 16);
    }

    private void executeStatement(Node node, Environment env) {
        try {
            runStatement(node, env);
        } catch (RuntimeError error) {
            error.locate(place(node));
            throw error;
        }
    }

    /**
     * Text sources give the file, line and column, then the functions around them.
     * A saved model gives the named declarations around the node, then the node's kind.
     */
    private String place(Node node) {
        Node written = node;
        for (int level = 0; written != null && written.line() == 0 && level < 256; level++) written = parents.get(written);
        if (written != null && written.line() > 0) return sourcePlace(written);
        StringBuilder names = new StringBuilder();
        Node current = node;
        for (int level = 0; current != null && level < 256; level++, current = parents.get(current)) {
            String name = current.property("name");
            if (name != null && !name.isEmpty()) names.insert(0, name + " > ");
        }
        return node == null ? names.toString() : names.append(node.kind()).toString();
    }

    private String sourcePlace(Node node) {
        StringBuilder functions = new StringBuilder();
        String file = null;
        Node current = node;
        for (int level = 0; current != null && level < 256; level++, current = parents.get(current)) {
            if ("FunctionDeclaration".equals(current.kind())) {
                if (!functions.isEmpty()) functions.insert(0, " > ");
                functions.insert(0, current.property("name"));
            }
            if (current.property("source") != null) file = current.property("source");
        }
        String position = file == null ? "line " + node.line() + ", column " + node.column()
                : file + ":" + node.line() + ":" + node.column();
        return functions.isEmpty() ? position : position + " in " + functions;
    }

    private void runStatement(Node node, Environment env) {
        tick();
        require(node, "statement");
        switch (node.kind()) {
            case "VariableDeclaration" -> {
                Value value = evaluateExpression(node.child("value"), env);
                checkType(resolveDeclaredType(node.child("typeAnnotation"), env), value, false);
                env.define(node, value);
            }
            case "ImportDeclaration" -> {
                if (parents.get(node) != file) throw new RuntimeError("Import is only allowed directly in a File");
            }
            case "MutableVariableDeclaration" -> {
                Value value = evaluateExpression(node.child("value"), env);
                checkType(resolveDeclaredType(node.child("typeAnnotation"), env), value, false);
                env.define(node, value);
            }
            case "AssignmentStatement", "NullCoalescingAssignment" -> {
                Node target = node.child("target");
                if (target == null || !"VariableReference".equals(target.kind()) || target.target() == null) {
                    throw new RuntimeError("Assignment target is unresolved");
                }
                Node declaration = target.target();
                if (!"MutableVariableDeclaration".equals(declaration.kind())) {
                    throw new RuntimeError("Cannot assign to immutable variable");
                }
                if (!visible(target, declaration)) throw new RuntimeError("Assignment target is outside lexical scope");
                if ("NullCoalescingAssignment".equals(node.kind())) {
                    Node annotation = resolveDeclaredType(declaration.child("typeAnnotation"), env);
                    if (annotation != null && !"NullableType".equals(annotation.kind())) throw new RuntimeError("??= requires a nullable variable");
                    if (!(env.get(declaration) instanceof Value.NullValue)) break;
                }
                String compound = "AssignmentStatement".equals(node.kind()) ? node.property("operator") : null;
                // `x += f()` reads x before it runs f.
                Value current = compound == null ? null : env.get(declaration);
                Value value = evaluateExpression(node.child("value"), env);
                if (compound != null) {
                    value = node.property("broadcast") != null && current instanceof Value.ArrayValue
                            ? elementwise(current, value, compound.substring(0, 1)) : compoundValue(current, value, compound);
                }
                if ("NullCoalescingAssignment".equals(node.kind()) && value instanceof Value.NullValue) {
                    throw new RuntimeError("??= fallback must be non-null");
                }
                if ("NullCoalescingAssignment".equals(node.kind()) && env.get(declaration) instanceof Value.NullValue oldNull) {
                    Node annotation = resolveDeclaredType(declaration.child("typeAnnotation"), env);
                    if (annotation != null || !hasBroadElementType(declaration.child("value"), env, 0)) {
                        checkType(annotation != null ? annotation.child("baseType") : oldNull.baseType(), value, true);
                    }
                }
                checkType(resolveDeclaredType(declaration.child("typeAnnotation"), env), value, false);
                env.assign(declaration, value);
            }
            case "FunctionDeclaration", "NativeFunctionDeclaration" -> {
                if (!functions.contains(node)) throw new RuntimeError("Nested functions are not callable yet");
            }
            case "RecordDeclaration" -> {
                if (!records.contains(node)) throw new RuntimeError("Nested records are not supported");
            }
            case "EnumDeclaration" -> {
                if (!enums.contains(node)) throw new RuntimeError("Nested enums are not supported");
            }
            case "ClassDeclaration", "AbstractClassDeclaration", "InterfaceDeclaration", "FunctionalInterfaceDeclaration" -> {
                if (!objectDeclarations.contains(node)) throw new RuntimeError("Nested type declaration");
            }
            case "FieldAssignment" -> assignField(node, env);
            case "NullCoalescingFieldAssignment" -> assignFieldIfNull(node, env);
            case "Block" -> executeBlock(node, env);
            case "ReturnStatement" -> throw new ReturnSignal(evaluateExpression(node.child("value"), env));
            case "ExpressionStatement" -> evaluateExpression(require(node.child("value"), "expression"), env);
            case "PrintStatement" -> {
                String message = Value.display(evaluateExpression(node.child("value"), env));
                synchronized (output) { output.accept(message); }
            }
            case "CancelStatement" -> task(evaluateExpression(node.child("operand"), env)).cancelled.set(true);
            case "AssertStatement" -> {
                if (!bool(evaluateExpression(node.child("condition"), env))) {
                    throw new RuntimeError("Assertion failed");
                }
            }
            case "BreakStatement" -> throw new LoopSignal(true, out(node));
            case "YieldStatement" -> emitYield(node, env);
            case "DeferStatement" -> throw new RuntimeError("defer requires a containing Block");
            case "ContinueStatement" -> throw new LoopSignal(false, out(node));
            case "IfStatement" -> {
                boolean condition = bool(evaluateExpression(node.child("condition"), env));
                Node branch = node.child(condition ? "body" : "elseBody");
                if (condition) require(branch, "if body");
                if (branch != null) executeBlock(branch, env);
            }
            case "WhenStatement" -> {
                Node elseBody = require(node.child("elseBody"), "when else body");
                boolean matched = false;
                for (Node branch : node.children("branches")) {
                    if (!"WhenBranch".equals(branch.kind())) throw new RuntimeError("Expected when branch");
                    if (bool(evaluateExpression(branch.child("condition"), env))) {
                        executeBlock(branch.child("body"), env);
                        matched = true;
                        break;
                    }
                }
                if (!matched) executeBlock(elseBody, env);
            }
            case "MatchStatement" -> matchStatement(node, env);
            case "ForStatement" -> executeFor(node, env);
            case "WhileStatement" -> executeWhile(node, env);
            case "DoWhileStatement" -> {
                Node body = require(node.child("body"), "do body");
                Node condition = require(node.child("condition"), "do condition");
                do {
                    tick();
                    try { executeBlock(body, env); }
                    catch (LoopSignal signal) { if (signal.ends()) break; }
                } while (bool(evaluateExpression(condition, env)));
            }
            default -> throw new RuntimeError("Unsupported statement: " + node.kind());
        }
    }

    /** The binder has checked that the cases fit the value. */
    private void matchStatement(Node node, Environment env) {
        Value subject = evaluateExpression(require(node.child("subject"), "match subject"), env);
        String name;
        List<Value> fields;
        if (subject instanceof Value.ResultValue result && node.property("result") != null) {
            name = result.success() ? "Success" : "Failure";
            fields = List.of(result.value());
        } else if (subject instanceof Value.EnumValue constant && node.property("result") == null) {
            name = constant.entry().property("name");
            fields = constant.fields();
        } else throw new RuntimeError("match requires an enum or a Result");
        for (Node matchCase : node.children("cases")) {
            tick();
            Environment local = new Environment(env);
            if (!fits(matchCase, name, subject instanceof Value.EnumValue constant ? constant.entry() : null, fields, local)) continue;
            executeBlock(matchCase.child("body"), local);
            return;
        }
        executeBlock(require(node.child("elseBody"), "match else body"), env);
    }

    /**
     * Whether the case fits the entry, by identity where the case refers to one (saved models may only do that) and
     * otherwise by name, and through nested cases its fields; binds the names into local.
     */
    private boolean fits(Node matchCase, String name, Node entry, List<Value> fields, Environment local) {
        boolean same = matchCase.target() != null && entry != null ? matchCase.target() == entry : name.equals(matchCase.property("name"));
        if (!same) return false;
        List<Node> bindings = matchCase.children("bindings");
        for (int i = 0; i < bindings.size(); i++) {
            Node binding = bindings.get(i);
            Value field = fields.get(i);
            if ("EnumCase".equals(binding.kind())) {
                if (!(field instanceof Value.EnumValue inner) || !fits(binding, inner.entry().property("name"), inner.entry(), inner.fields(), local)) return false;
            } else {
                checkType(resolveDeclaredType(binding.child("typeAnnotation"), local), field, true);
                local.define(binding, field);
            }
        }
        return true;
    }

    private void executeWhile(Node node, Environment env) {
        Node condition = node.child("condition");
        Node body = node.child("body");
        require(condition, "while condition");
        require(body, "while body");
        while (bool(evaluateExpression(condition, env))) {
            tick();
            try {
                executeBlock(body, env);
            } catch (LoopSignal signal) {
                if (signal.ends()) break;
            }
        }
    }

    static int out(Node jump) { return jump.property("rank") == null ? 0 : Integer.parseInt(jump.property("rank")); }

    private void executeBlock(Node block, Environment parent) {
        require(block, "Block");
        if (!"Block".equals(block.kind())) throw new RuntimeError("Expected Block");
        Environment local = new Environment(parent);
        List<Node> deferred = new ArrayList<>();
        RuntimeException pending = null;
        try {
            for (Node statement : block.children("statements")) {
                if ("DeferStatement".equals(statement.kind())) {
                    tick();
                    deferred.add(require(statement.child("body"), "defer body"));
                } else {
                    executeStatement(statement, local);
                }
            }
        } catch (RuntimeException failure) {
            pending = failure;
        }
        cleanUp(deferred, local, pending);
    }

    /** Runs the deferred blocks from the last one, then goes on with whatever ended the block they belong to. */
    private void cleanUp(List<Node> deferred, Environment local, RuntimeException pending) {
        for (int i = deferred.size() - 1; i >= 0; i--) {
            cleanupDepth++;
            try {
                executeBlock(deferred.get(i), local);
            } catch (RuntimeException failure) {
                if (failure instanceof ReturnSignal || failure instanceof LoopSignal || failure instanceof YieldSignal) {
                    failure = new RuntimeError("Control flow cannot escape defer");
                }
                if (pending == null || pending instanceof ReturnSignal || pending instanceof LoopSignal || pending instanceof YieldSignal) {
                    pending = failure;
                } else {
                    pending.addSuppressed(failure);
                }
            } finally {
                cleanupDepth--;
            }
        }
        if (pending != null) throw pending;
    }

    private Value evaluateExpression(Node node, Environment env) {
        tick();
        require(node, "expression");
        if (++depth > maxDepth) {
            depth--;
            throw new RuntimeError("Evaluation depth limit exceeded");
        }
        try {
            return switch (node.kind()) {
                case HELD -> held[Integer.parseInt(node.property("index"))];
                case "IntLiteral" -> {
                    try {
                        yield new Value.IntValue(Integer.parseInt(node.property("value")));
                    } catch (NumberFormatException error) {
                        throw new RuntimeError("Invalid Int literal");
                    }
                }
                case "StringLiteral" -> new Value.StringValue(node.property("value"));
                case "DoubleLiteral" -> new Value.DoubleValue(Double.parseDouble(node.property("value")));
                case "LongLiteral" -> new Value.LongValue(Long.parseLong(node.property("value")));
                case "UnitLiteral" -> new Value.UnitValue();
                case "NumberOperation" -> numberOperation(node, env);
                case "StringTemplate" -> evaluateTemplate(node, env);
                case "BoolLiteral" -> {
                    String value = node.property("value");
                    if (!"true".equals(value) && !"false".equals(value)) {
                        throw new RuntimeError("Invalid Bool literal");
                    }
                    yield new Value.BoolValue(Boolean.parseBoolean(value));
                }
                case "NullLiteral" -> {
                    Node type = require(resolveDeclaredType(node.child("type"), env), "null type");
                    if (!"NullableType".equals(type.kind())) throw new RuntimeError("Null type must be nullable");
                    validateTypeShape(type, 0);
                    yield new Value.NullValue(require(type.child("baseType"), "null base type"));
                }
                case "ArrayLiteral" -> arrayLiteral(node, env);
                case "ArrayAccess" -> arrayAccess(node, env);
                case "ArrayReduction" -> reduceArray(node, env);
                case "ArrayReverse" -> reverseArray(node, env);
                case "ArrayAppend", "ArrayConcat", "ArrayUpdated" -> growArray(node, env);
                case "ArraySlice" -> sliceArray(node, env);
                case "ArrayTranspose" -> transposeArray(node, env);
                case "ArrayFlatten", "ArrayReshape" -> reshapeArray(node, env);
                case "ArrayAggregate" -> aggregateArray(node, env);
                case "ArraySelect" -> selectArray(node, env);
                case "ArrayColumn" -> columnOfArray(node, env);
                case "ArrayExtra" -> extraMember(node, env);
                case "ArrayNumeric" -> arrayNumeric(node, env);
                case "ArrayIndexOf" -> indexInArray(node, env);
                case "ArrayMap", "ArrayFilter" -> transformArray(node, env);
                case "ArrayAny", "ArrayAll", "ArrayFind" -> searchArray(node, env);
                case "ArrayFold" -> foldArray(node, env);
                case "StringTrim", "StringLowercase", "StringUppercase", "StringLength",
                        "StringIsBlank", "StringChars", "IntAbsolute", "IntSign", "ToStringExpression" -> utility(node, env);
                case "ArrayDistinct" -> distinctArray(node, env);
                case "ArraySorted" -> sortedArray(node, env);
                case "ArrayLength", "ArraySize" -> {
                    Value.ArrayValue array = array(evaluateExpression(firstChild(node, "array", "operand"), env));
                    yield new Value.IntValue(array.values().size());
                }
                case "RangeExpression", "IntRange" -> {
                    int start = integer(evaluateExpression(node.child("start"), env));
                    int end = integer(evaluateExpression(node.child("end"), env));
                    yield new Value.RangeValue(start, end);
                }
                case "VariableReference" -> {
                    if (!visible(node, node.target()) && !constants.contains(node.target())) throw new RuntimeError("Variable target is outside lexical scope");
                    yield env.get(node.target());
                }
                case "BinaryExpression" -> arithmetic(node, env);
                case "StringConcatenation" -> concatenate(node, env);
                case "AsyncExpression" -> startTask(node, env);
                case "TryExpression" -> propagate(node, env);
                case "ResultMap", "ResultMapError", "ResultFlatMap" -> transformResult(node, env);
                case "ResultUnwrapOr" -> unwrapOr(node, env);
                case "SuccessExpression" -> new Value.ResultValue(true, evaluateExpression(node.child("value"), env));
                case "FailureExpression" -> new Value.ResultValue(false, evaluateExpression(node.child("value"), env));
                case "ResultMatchExpression" -> matchResult(node, env);
                case "RecordUpdateExpression" -> updateRecord(node, env);
                case "CollectExpression", "TaskScopeExpression" -> evaluateYieldScope(node, env);
                case "PipelineCall" -> {
                    if (node.children("arguments").isEmpty()) throw new RuntimeError("Pipeline requires an input");
                    yield executeFunction(node, env);
                }
                case "AwaitExpression" -> {
                    Value value = task(evaluateExpression(node.child("operand"), env)).await();
                    checkType(resolveDeclaredType(node.child("resultType"), env), value, true);
                    yield value;
                }
                case "StringStartsWith", "StringEndsWith", "StringContains",
                        "StringRemovePrefix", "StringRemoveSuffix", "StringRepeat", "StringSplit", "ArrayJoin",
                        "RemainderExpression" -> textOperation(node, env);
                case "ComparisonExpression" -> comparison(node, env);
                case "NullCheckExpression" -> {
                    String nullOperator = node.property("operator");
                    if (!"==".equals(nullOperator) && !"!=".equals(nullOperator)) throw new RuntimeError("Invalid null check operator");
                    boolean isNull = evaluateExpression(require(node.child("operand"), "null check operand"), env) instanceof Value.NullValue;
                    yield new Value.BoolValue("==".equals(nullOperator) == isNull);
                }
                case "TypeTestExpression" -> typeTest(node, env);
                case "LetExpression" -> {
                    Environment local = new Environment(env);
                    executeStatement(node.child("variable"), local);
                    yield evaluateExpression(node.child("expression"), local);
                }
                case "ConditionalExpression", "IfExpression" -> {
                    boolean condition = bool(evaluateExpression(node.child("condition"), env));
                    yield evaluateExpression(node.child(condition ? "trueValue" : "falseValue"), env);
                }
                case "ElvisExpression" -> {
                    Value left = evaluateExpression(node.child("left"), env);
                    if (left instanceof Value.NullValue nullValue) {
                        Value fallback = evaluateExpression(node.child("right"), env);
                        if (fallback instanceof Value.NullValue) throw new RuntimeError("Elvis fallback must be non-null");
                        checkType(nullValue.baseType(), fallback, true);
                        yield fallback;
                    }
                    yield left;
                }
                case "InExpression" -> contains(node, env);
                case "NegateExpression" -> {
                    Value negated = evaluateExpression(node.child("operand"), env);
                    if (negated instanceof Value.ArrayValue items && node.property("broadcast") != null) yield negate(items);
                    if (negated instanceof Value.DoubleValue number) yield new Value.DoubleValue(-number.value());
                    if (negated instanceof Value.LongValue) yield longOperation(new Value.LongValue(0), negated, "-");
                    int operand = integer(negated);
                    if (operand == Integer.MIN_VALUE) throw new RuntimeError("Integer overflow");
                    yield new Value.IntValue(-operand);
                }
                case "MaskExpression" -> elementwise(evaluateExpression(node.child("left"), env),
                        evaluateExpression(node.child("right"), env), operator(node));
                case "MaskNot" -> not(evaluateExpression(node.child("operand"), env));
                case "LogicalNotExpression" -> new Value.BoolValue(!bool(evaluateExpression(node.child("operand"), env)));
                case "LogicalBinaryExpression" -> {
                    boolean left = bool(evaluateExpression(node.child("left"), env));
                    yield new Value.BoolValue(switch (operator(node)) {
                        case "&&" -> left && bool(evaluateExpression(node.child("right"), env));
                        case "||" -> left || bool(evaluateExpression(node.child("right"), env));
                        default -> throw new RuntimeError("Unknown logical operator");
                    });
                }
                case "FunctionCall", "GenericFunctionCall" -> executeFunction(node, env);
                case "RecordConstruction" -> constructRecord(node, env);
                case "ClassConstruction" -> constructObject(node, env);
                case "MethodCall" -> callMethod(node, env);
                case "SafeMethodCall" -> callMethod(node, env);
                case "LambdaExpression" -> createLambda(node, env);
                case "FunctionLambdaExpression" -> createFunctionLambda(node, env);
                case "FunctionReference" -> createFunctionReference(node);
                case "MethodReference", "SafeMethodReference" -> createMethodReference(node, env);
                case "EnumValue" -> enumValue(node, env);
                case "EnumMatch" -> enumMatch(node, env);
                case "UnboundMethodReference" -> createUnboundReference(node, env);
                case "FunctionValueCall" -> callFunctionValue(node, env);
                case "SafeFunctionValueCall" -> callFunctionValue(node, env);
                case "ThisExpression" -> {
                    Value receiver = env.receiver();
                    checkType(resolveDeclaredType(node.child("type"), env), receiver, true);
                    yield receiver;
                }
                case "CheckedCastExpression" -> {
                    Value value = evaluateExpression(node.child("operand"), env);
                    checkType(resolveDeclaredType(node.child("type"), env), value, true);
                    yield value;
                }
                case "RecordFieldAccess" -> accessRecordField(node, env);
                case "SafeFieldAccess" -> safeField(node, env);
                default -> throw new RuntimeError("Unsupported expression: " + node.kind());
            };
        } catch (RuntimeError error) {
            // a compiled program knows its places itself
            if (held == null) error.locate(place(node));
            throw error;
        } finally {
            depth--;
        }
    }

    private static final class YieldFrame {
        final Node owner;
        final Node type;
        final boolean collecting;
        final List<Value> values = new ArrayList<>();
        YieldFrame(Node owner, Node type, boolean collecting) {
            this.owner = owner; this.type = type; this.collecting = collecting;
        }
    }

    private static final class YieldSignal extends RuntimeException {
        final YieldFrame frame;
        YieldSignal(YieldFrame frame) { super(null, null, false, false); this.frame = frame; }
    }

    private void emitYield(Node node, Environment env) {
        Node owner = parents.get(node);
        while (owner != null && !List.of("CollectExpression", "TaskScopeExpression").contains(owner.kind()) && !ObjectSupport.callable(owner)) {
            owner = parents.get(owner);
        }
        if (yieldFrames.isEmpty() || yieldFrames.get(yieldFrames.size() - 1).owner != owner) {
            throw new RuntimeError("yield outside its lexical collect/taskScope");
        }
        YieldFrame frame = yieldFrames.get(yieldFrames.size() - 1);
        Value value = evaluateExpression(node.child("value"), env);
        checkType(frame.type, value, true);
        frame.values.add(value);
        if (!frame.collecting) throw new YieldSignal(frame);
    }

    private Value evaluateYieldScope(Node node, Environment env) {
        boolean collecting = "CollectExpression".equals(node.kind());
        Node annotation = require(resolveDeclaredType(node.child("resultType"), env), "scope result type");
        if (collecting && !"ArrayType".equals(annotation.kind())) throw new RuntimeError("collect requires Array result type");
        YieldFrame frame = new YieldFrame(node, collecting ? typeChild(annotation) : annotation, collecting);
        int firstTask = tasks.size();
        RuntimeException pending = null;
        yieldFrames.add(frame);
        try {
            executeBlock(node.child("body"), env);
            if (!collecting) pending = new RuntimeError("taskScope completed without yield");
        } catch (YieldSignal signal) {
            if (signal.frame != frame) pending = signal;
        } catch (RuntimeException failure) {
            pending = failure;
        } finally {
            yieldFrames.remove(yieldFrames.size() - 1);
        }
        // the block of a case of match does not wait for the tasks it starts
        if (!collecting && !"block".equals(node.property("operator"))) {
            if (pending != null) for (int i = firstTask; i < tasks.size(); i++) tasks.get(i).cancelled.set(true);
            for (int i = firstTask; i < tasks.size(); i++) {
                Value.TaskValue task = tasks.get(i);
                boolean observed = task.observed;
                try { task.join(); }
                catch (RuntimeException failure) {
                    if (!observed && !task.cancelled.get()) {
                        if (pending == null) pending = failure;
                        else if (pending != failure) pending.addSuppressed(failure);
                        for (int j = i + 1; j < tasks.size(); j++) tasks.get(j).cancelled.set(true);
                    }
                }
            }
        }
        if (pending != null) throw pending;
        return collecting ? new Value.ArrayValue(frame.values) : frame.values.get(0);
    }

    private Value updateRecord(Node node, Environment env) {
        Value value = evaluateExpression(node.child("receiver"), env);
        if (!(value instanceof Value.RecordValue record)) throw new RuntimeError("Expected record receiver");
        List<Value> fields = new ArrayList<>(record.fields());
        Set<Node> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Node update : node.children("updates")) {
            tick();
            if (!"RecordFieldUpdate".equals(update.kind())) throw new RuntimeError("Expected field update");
            Node field = update.target();
            int index = identityIndex(record.declaration().children("fields"), field);
            if (index < 0) throw new RuntimeError("Field does not belong to record");
            if (!seen.add(field)) throw new RuntimeError("Duplicate field update");
            Value replacement = evaluateExpression(update.child("value"), env);
            checkType(fieldType(record.declaration(), record.typeArguments(), field), replacement, true);
            fields.set(index, replacement);
        }
        return new Value.RecordValue(record.declaration(), record.typeArguments(), fields);
    }

    /** {@code operand?}: the payload of a success; a failure leaves the enclosing function as its result. */
    private Value propagate(Node node, Environment env) {
        Value value = evaluateExpression(require(node.child("operand"), "? operand"), env);
        if (!(value instanceof Value.ResultValue result)) throw new RuntimeError("? requires a Result");
        if (result.success()) return result.value();
        throw new ReturnSignal(result);
    }

    /** A {@code ?} needs a function to return from: one that returns a Result, not a default, task or cleanup. */
    private void checkPropagation(Node node) {
        for (Node child = node, owner = parents.get(node); owner != null; child = owner, owner = parents.get(owner)) {
            if (Set.of("AsyncExpression", "DeferStatement").contains(owner.kind()) || "Parameter".equals(owner.kind())) {
                throw new RuntimeError("? cannot leave a default value, task or deferred block");
            }
            if (ObjectSupport.callable(owner) && !ObjectSupport.matchCase(owner, parents)) {
                Node declared = owner.child("returnType");
                if (declared != null && !"ResultType".equals(declared.kind())) throw new RuntimeError("? requires a function returning Result");
                return;
            }
        }
        throw new RuntimeError("? outside function");
    }

    /** map and flatMap act on a success, mapError on a failure; the other side passes through unchanged. */
    private Value transformResult(Node node, Environment env) {
        Value.ResultValue result = resultValue(evaluateExpression(require(node.child("operand"), "Result operand"), env));
        Value function = functionValue(evaluateExpression(require(node.child("function"), "function"), env));
        boolean onSuccess = !"ResultMapError".equals(node.kind());
        if (result.success() != onSuccess) return result;
        Value answer = applyFunction(function, result.value());
        if ("ResultFlatMap".equals(node.kind())) return resultValue(answer);
        return new Value.ResultValue(onSuccess, answer);
    }

    /** The fallback is evaluated only for a failure. */
    private Value unwrapOr(Node node, Environment env) {
        Value.ResultValue result = resultValue(evaluateExpression(require(node.child("operand"), "Result operand"), env));
        if (result.success()) return result.value();
        Value fallback = evaluateExpression(require(node.child("value"), "fallback"), env);
        Node operand = env.resolveType(TypeInference.typeOf(node.child("operand"), env, parents, 0));
        if (operand != null && operand.children("typeArguments").size() == 2
                && !"NothingType".equals(operand.children("typeArguments").get(0).kind())) {
            checkType(operand.children("typeArguments").get(0), fallback, true);
        }
        return fallback;
    }

    private static Value.ResultValue resultValue(Value value) {
        if (value instanceof Value.ResultValue result) return result;
        throw new RuntimeError("Expected a Result");
    }

    private Value matchResult(Node node, Environment env) {
        Value value = evaluateExpression(node.child("value"), env);
        if (!(value instanceof Value.ResultValue result)) throw new RuntimeError("match requires Result");
        Node handler = require(node.child(result.success() ? "successHandler" : "failureHandler"), "match handler");
        if (!"FunctionDeclaration".equals(handler.kind()) || handler.children("params").size() != 1) {
            throw new RuntimeError("Match handler requires one parameter");
        }
        Node parameter = handler.children("params").get(0);
        checkType(resolveDeclaredType(parameter.child("typeAnnotation"), env), result.value(), true);
        Environment local = new Environment(env);
        local.define(parameter, result.value());
        Value answer;
        // a value may hold a return, which leaves the function around the match
        if (handler.child("expressionBody") != null) answer = evaluateExpression(handler.child("expressionBody"), local);
        else try {
            executeBlock(handler.child("body"), local);
            throw new RuntimeError("Match handler completed without return");
        } catch (ReturnSignal returned) { answer = returned.value; }
        catch (LoopSignal control) { throw new RuntimeError("Loop control outside loop"); }
        checkType(resolveDeclaredType(handler.child("returnType"), env), answer, true);
        checkType(resolveDeclaredType(node.child("resultType"), env), answer, true);
        return answer;
    }

    private static Value.TaskValue task(Value value) {
        if (value instanceof Value.TaskValue task) return task;
        throw new RuntimeError("Expected Task");
    }

    private Value startTask(Node node, Environment env) {
        if (cancellation != null) throw new RuntimeError("Nested async is not supported");
        if (tasks.size() >= 32) throw new RuntimeError("Task limit exceeded (32)");
        Node expression = require(node.child("operand"), "async operand");
        Interpreter worker = new Interpreter(maxSteps, maxDepth, output).withNatives(natives);
        worker.parents.putAll(parents);
        worker.functions.addAll(functions);
        worker.records.addAll(records);
        worker.enums.addAll(enums);
        worker.objectDeclarations.addAll(objectDeclarations);
        worker.file = file;
        IdentityHashMap<Environment, Environment> copies = new IdentityHashMap<>();
        IdentityHashMap<Value, Value> copiedValues = new IdentityHashMap<>();
        worker.globals = globals.snapshot(copies, copiedValues);
        Environment captured = env.snapshot(copies, copiedValues);
        Value.TaskValue task = new Value.TaskValue();
        worker.cancellation = task.cancelled;
        task.future = executor.submit(() -> guarded(() -> worker.evaluateExpression(expression, captured)));
        tasks.add(task);
        return task;
    }

    private Value textOperation(Node node, Environment env) {
        Value left = evaluateExpression(node.child("left"), env);
        Value right = evaluateExpression(node.child("right"), env);
        if ("RemainderExpression".equals(node.kind())) {
            if (left instanceof Value.DoubleValue) return doubleOperation(left, right, "%");
            int dividend = integer(left);
            int divisor = integer(right);
            if (divisor == 0) throw new RuntimeError("Remainder by zero");
            return new Value.IntValue(dividend % divisor);
        }
        if ("StringRepeat".equals(node.kind())) {
            if (!(left instanceof Value.StringValue text)) throw new RuntimeError("repeat requires a String receiver");
            int count = integer(right);
            if (count < 0) throw new RuntimeError("repeat count must not be negative");
            if ((long) text.value().length() * count > 1_000_000) throw new RuntimeError("String is too long");
            return new Value.StringValue(text.value().repeat(count));
        }
        if ("ArrayJoin".equals(node.kind())) {
            if (!(left instanceof Value.ArrayValue array) || !(right instanceof Value.StringValue separator)) {
                throw new RuntimeError("join requires an Array<String> and a String separator");
            }
            StringBuilder joined = new StringBuilder();
            for (int i = 0; i < array.values().size(); i++) {
                tick();
                if (!(array.values().get(i) instanceof Value.StringValue element)) throw new RuntimeError("join requires String elements");
                if (i > 0) joined.append(separator.value());
                joined.append(element.value());
                if (joined.length() > 1_000_000) throw new RuntimeError("String is too long");
            }
            return new Value.StringValue(joined.toString());
        }
        if (!(left instanceof Value.StringValue a) || !(right instanceof Value.StringValue b)) {
            throw new RuntimeError("String operation requires String operands");
        }
        if ("StringSplit".equals(node.kind())) {
            List<Value> parts = new ArrayList<>();
            String text = a.value(), separator = b.value();
            if (separator.isEmpty()) throw new RuntimeError("split separator must not be empty");
            int from = 0;
            for (int at = text.indexOf(separator); at >= 0; at = text.indexOf(separator, from)) {
                tick();
                parts.add(new Value.StringValue(text.substring(from, at)));
                from = at + separator.length();
            }
            parts.add(new Value.StringValue(text.substring(from)));
            return new Value.ArrayValue(parts);
        }
        String text = a.value(), part = b.value();
        return switch (node.kind()) {
            case "StringStartsWith" -> new Value.BoolValue(text.startsWith(part));
            case "StringEndsWith" -> new Value.BoolValue(text.endsWith(part));
            case "StringContains" -> new Value.BoolValue(text.contains(part));
            case "StringRemovePrefix" -> new Value.StringValue(text.startsWith(part) ? text.substring(part.length()) : text);
            case "StringRemoveSuffix" -> new Value.StringValue(text.endsWith(part) ? text.substring(0, text.length() - part.length()) : text);
            default -> throw new RuntimeError("Unknown string operation");
        };
    }

    private Value concatenate(Node node, Environment env) {
        Value left = evaluateExpression(node.child("left"), env);
        Value right = evaluateExpression(node.child("right"), env);
        if (!(left instanceof Value.StringValue a) || !(right instanceof Value.StringValue b)) {
            throw new RuntimeError("String concatenation requires String operands");
        }
        return new Value.StringValue(a.value() + b.value());
    }

    private Value typeTest(Node node, Environment env) {
        Value value = evaluateExpression(node.child("operand"), env);
        Node type = require(resolveDeclaredType(node.child("type"), env), "type test type");
        if ("RecordType".equals(type.kind()) && !records.contains(type.target())) {
            throw new RuntimeError("Unresolved or out-of-file record target");
        }
        if (List.of("ClassType", "InterfaceType").contains(type.kind()) && !objectDeclarations.contains(type.target())) {
            throw new RuntimeError("Unresolved or out-of-file type target");
        }
        if ("EnumType".equals(type.kind()) && !enums.contains(type.target())) {
            throw new RuntimeError("Unresolved or out-of-file enum target");
        }
        if (!List.of("AnyType", "DoubleType", "LongType", "UnitType", "IntType", "IntRangeType", "StringType", "BoolType", "ArrayType", "RecordType", "NullableType", "ClassType", "InterfaceType", "EnumType",
                        "FunctionType", "ResultType", "TaskType", "NothingType")
                .contains(type.kind())) {
            throw new RuntimeError("Unsupported type test: " + type.kind());
        }
        return new Value.BoolValue(matchesType(type, value));
    }

    private Value enumValue(Node node, Environment env) {
        Node written = require(node.child("type"), "enum type");
        Node declaration = written.target();
        if (!"EnumType".equals(written.kind()) || !enums.contains(declaration)) throw new RuntimeError("Unresolved or out-of-file enum target");
        Node type = env.resolveType(written);
        TypeArguments.requireClosed(type, 0);
        List<Node> typeArguments = type.children("typeArguments");
        Environment instantiated = new Environment(null);
        instantiated.bindTypes(ObjectSupport.bindings(declaration, typeArguments));
        Node entry = require(node.target(), "enum entry");
        if (declaration.children("entries").stream().noneMatch(e -> e == entry)) throw new RuntimeError("Entry does not belong to the enum");
        List<Node> fields = entry.children("fields"), arguments = node.children("arguments");
        if (fields.size() != arguments.size()) throw new RuntimeError("Enum value argument count mismatch");
        List<Value> values = new ArrayList<>(fields.size());
        for (int i = 0; i < fields.size(); i++) {
            Node fieldType = instantiated.resolveType(require(fields.get(i).child("typeAnnotation"), "enum field type"));
            Value value = evaluateArgument(arguments.get(i), fieldType, env);
            checkType(fieldType, value, true);
            values.add(value);
        }
        return new Value.EnumValue(declaration, entry, typeArguments, values);
    }

    /** The cases are checked as a whole before one is chosen: no foreign or repeated entry, and none missing. */
    private Value enumMatch(Node node, Environment env) {
        Value subject = evaluateExpression(require(node.child("subject"), "match subject"), env);
        if (!(subject instanceof Value.EnumValue constant)) throw new RuntimeError("match requires a non-null enum value");
        Node resultType = require(resolveDeclaredType(node.child("type"), env), "match result type");
        List<Node> entries = constant.declaration().children("entries");
        Environment instantiated = new Environment(null);
        instantiated.bindTypes(ObjectSupport.bindings(constant.declaration(), constant.typeArguments()));
        Node chosen = null;
        Environment branch = env;
        Set<Node> covered = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean nested = false;
        for (Node matchCase : node.children("cases")) {
            tick();
            Node entry = require(matchCase.target(), "case entry");
            if (entries.stream().noneMatch(e -> e == entry)) throw new RuntimeError("Case does not belong to the matched enum");
            // a case of names only takes every value of its entry, so the same entry is not reached again;
            // with nested cases the checker has looked at the rest
            if (covered.contains(entry)) throw new RuntimeError("Duplicate case: " + entry.property("name"));
            List<Node> bindings = matchCase.children("bindings"), fields = entry.children("fields");
            if (!bindings.isEmpty()) {
                if (bindings.size() != fields.size()) throw new RuntimeError("Case binding count mismatch: " + entry.property("name"));
                for (int i = 0; i < bindings.size(); i++) {
                    if ("EnumCase".equals(bindings.get(i).kind())) continue;
                    Node bound = require(bindings.get(i).child("typeAnnotation"), "binding type");
                    if (!sameType(env.resolveType(bound), instantiated.resolveType(fields.get(i).child("typeAnnotation")))) {
                        throw new RuntimeError("Case binding type mismatch");
                    }
                }
            }
            if (bindings.stream().allMatch(b -> "Parameter".equals(b.kind()))) covered.add(entry);
            else nested = true;
            if (chosen != null) continue;
            Environment local = new Environment(env);
            if (fits(matchCase, constant.entry().property("name"), constant.entry(), constant.fields(), local)) {
                chosen = require(matchCase.child("value"), "case value");
                branch = local;
            }
        }
        Node otherwise = node.child("elseValue");
        if (otherwise == null && !nested) {
            for (Node entry : entries) {
                if (!covered.contains(entry)) throw new RuntimeError("match is not exhaustive: missing " + entry.property("name"));
            }
        }
        if (chosen == null && otherwise == null) throw new RuntimeError("match is not exhaustive: missing " + constant.entry().property("name"));
        Value result = evaluateArgument(chosen != null ? chosen : otherwise, resultType, branch);
        checkType(resultType, result, true);
        return result;
    }

    private Value constructRecord(Node node, Environment env) {
        Node type = node.child("type");
        if (type == null || !"RecordType".equals(type.kind())) throw new RuntimeError("Missing record type");
        type = env.resolveType(type);
        Node declaration = type.target();
        if (!records.contains(declaration)) throw new RuntimeError("Unresolved or out-of-file record target");
        List<Node> fields = declaration.children("fields");
        List<Node> arguments = node.children("arguments");
        if (fields.size() != arguments.size()) throw new RuntimeError("Record argument count does not match field count");
        type = TypeInference.constructionType(node, type, fields, env, parents);
        List<Node> typeArguments = type.children("typeArguments");
        // Type arguments and bounds are checked before any value argument is evaluated.
        TypeArguments.recordBindings(declaration, typeArguments, env);
        typeArguments = typeArguments.stream().map(env::resolveType).toList();
        typeArguments.forEach(argument -> TypeArguments.requireClosed(argument, 0));
        List<Value> values = new ArrayList<>();
        for (int i = 0; i < fields.size(); i++) {
            Node expected = fieldType(declaration, typeArguments, fields.get(i));
            Value value = evaluateArgument(arguments.get(i), expected, env);
            checkType(expected, value, true);
            values.add(value);
        }
        return new Value.RecordValue(declaration, typeArguments, values);
    }

    /** Declared field type with the record's type arguments substituted. */
    private static Node fieldType(Node declaration, List<Node> typeArguments, Node field) {
        return memberType(declaration, typeArguments, field.child("typeAnnotation"));
    }

    static Node memberType(Node declaration, List<Node> typeArguments, Node type) {
        Map<Node, Node> bindings = ObjectSupport.bindings(declaration, typeArguments);
        if (bindings.isEmpty()) return type;
        Environment instantiated = new Environment(null);
        instantiated.bindTypes(bindings);
        return instantiated.resolveType(type);
    }

    /** Parts are evaluated left to right; values are shown the same way print shows them. */
    private Value evaluateTemplate(Node node, Environment env) {
        StringBuilder text = new StringBuilder();
        for (Node part : node.children("parts")) {
            tick();
            String piece = switch (part.kind()) {
                case "TemplateText" -> part.property("value") == null ? "" : part.property("value");
                case "TemplateExpression" -> Value.display(evaluateExpression(part.child("expression"), env));
                default -> throw new RuntimeError("Unsupported template part: " + part.kind());
            };
            if (text.length() + (long) piece.length() > 1_000_000) throw new RuntimeError("String template is too long");
            text.append(piece);
        }
        return new Value.StringValue(text.toString());
    }

    private Value safeField(Node node, Environment env) {
        Node field = require(node.target(), "safe field target");
        Node resultType = require(field.child("typeAnnotation"), "field type");
        Value receiver = evaluateExpression(node.child("receiver"), env);
        if (receiver instanceof Value.NullValue nullable) {
            Node base = nullable.baseType();
            if (!("RecordType".equals(base.kind()) || "ClassType".equals(base.kind())) || base.target() == null
                    || !ObjectSupport.fields(base.target()).contains(field)) {
                throw new RuntimeError("Field does not belong to nullable record or class");
            }
            resultType = fieldType(base.target(), base.children("typeArguments"), field);
            validateTypeShape(resultType, 0);
            return new Value.NullValue("NullableType".equals(resultType.kind()) ? resultType.child("baseType") : resultType);
        }
        if (receiver instanceof Value.ObjectValue object) {
            if (!object.fields.containsKey(field)) throw new RuntimeError("Field does not belong to class");
            return object.fields.get(field);
        }
        if (!(receiver instanceof Value.RecordValue record)) throw new RuntimeError("Safe field access requires a record or class");
        int index = record.declaration().children("fields").indexOf(field);
        if (index < 0) throw new RuntimeError("Field does not belong to record");
        return record.fields().get(index);
    }

    private Value accessRecordField(Node node, Environment env) {
        Value receiver = evaluateExpression(node.child("receiver"), env);
        if (receiver instanceof Value.ObjectValue object) {
            if (!object.fields.containsKey(node.target())) throw new RuntimeError("Field does not belong to class");
            return object.fields.get(node.target());
        }
        if (!(receiver instanceof Value.RecordValue record)) throw new RuntimeError("Expected record receiver");
        Node field = node.target();
        List<Node> fields = record.declaration().children("fields");
        int index = -1;
        for (int i = 0; i < fields.size(); i++) {
            if (fields.get(i) == field) {
                index = i;
                break;
            }
        }
        if (index < 0) throw new RuntimeError("Field does not belong to record");
        return record.fields().get(index);
    }

    private Value constructObject(Node node, Environment env) {
        Node type = env.resolveType(require(node.child("type"), "class type"));
        Node declaration = type.target();
        if (!"ClassType".equals(type.kind()) || !objectDeclarations.contains(declaration) || !ObjectSupport.isClass(declaration)) {
            throw new RuntimeError("Unresolved or out-of-file class");
        }
        if ("AbstractClassDeclaration".equals(declaration.kind())) throw new RuntimeError("Cannot instantiate abstract class");
        List<Node> fields = ObjectSupport.fields(declaration);
        List<Node> arguments = node.children("arguments");
        if (fields.size() != arguments.size()) throw new RuntimeError("Constructor argument count mismatch");
        Value.ObjectValue object = new Value.ObjectValue(declaration);
        type = TypeInference.constructionType(node, type, fields, env, parents);
        List<Node> typeArguments = type.children("typeArguments");
        // Type arguments and bounds are checked before any value argument is evaluated.
        TypeArguments.recordBindings(declaration, typeArguments, env);
        object.typeArguments = typeArguments.stream().map(env::resolveType).toList();
        object.typeArguments.forEach(argument -> TypeArguments.requireClosed(argument, 0));
        ObjectSupport.bindings(declaration, object.typeArguments);
        for (int i = 0; i < fields.size(); i++) {
            Node expected = fieldType(declaration, object.typeArguments, fields.get(i));
            Value value = evaluateArgument(arguments.get(i), expected, env);
            checkType(expected, value, true);
            object.fields.put(fields.get(i), value);
        }
        return object;
    }

    private void assignField(Node node, Environment env) {
        Value receiver = evaluateExpression(node.child("receiver"), env);
        Node field = node.target();
        if (!(receiver instanceof Value.ObjectValue object) || !object.fields.containsKey(field)) {
            throw new RuntimeError("Field does not belong to class");
        }
        if (!"MutableField".equals(field.kind())) throw new RuntimeError("Cannot assign immutable field");
        String compound = node.property("operator");
        // as with variables, the field is read before the right side runs
        Value current = compound == null ? null : object.fields.get(field);
        Value value = evaluateExpression(node.child("value"), env);
        if (compound != null) {
            value = current instanceof Value.ArrayValue ? elementwise(current, value, compound.substring(0, 1))
                    : compoundValue(current, value, compound);
        }
        checkType(fieldType(object.declaration, object.typeArguments, field), value, true);
        object.fields.put(field, value);
    }

    private void assignFieldIfNull(Node node, Environment env) {
        Value receiver = evaluateExpression(node.child("receiver"), env);
        Node field = node.target();
        if (!(receiver instanceof Value.ObjectValue object) || !object.fields.containsKey(field)) {
            throw new RuntimeError("Field does not belong to class");
        }
        if (!"MutableField".equals(field.kind())) throw new RuntimeError("??= requires a mutable field");
        Node type = require(fieldType(object.declaration, object.typeArguments, field), "field type");
        if (!"NullableType".equals(type.kind())) throw new RuntimeError("??= requires a nullable field");
        if (!(object.fields.get(field) instanceof Value.NullValue)) return;
        Value value = evaluateExpression(node.child("value"), env);
        if (value instanceof Value.NullValue) throw new RuntimeError("??= fallback must be non-null");
        checkType(type.child("baseType"), value, true);
        object.fields.put(field, value);
    }

    private Value evaluateArgument(Node expression, Node expected, Environment caller) {
        if (expression != null && expected != null && ("FunctionLambdaExpression".equals(expression.kind())
                || expression.kind().endsWith("MethodReference"))) {
            Environment contextual = new Environment(caller);
            contextual.bindContextualTypes(Map.of(expression, expected));
            return evaluateExpression(expression, contextual);
        }
        return evaluateExpression(expression, caller);
    }

    private Value createFunctionLambda(Node node, Environment env) {
        Node implementation = require(node.child("implementation"), "function lambda implementation");
        if (!"LambdaBody".equals(implementation.kind()) || !ObjectSupport.concrete(implementation)
                || (implementation.child("body") != null && implementation.child("expressionBody") != null)) {
            throw new RuntimeError("Invalid function lambda body");
        }
        if (!implementation.children("typeParameters").isEmpty()
                || implementation.children("params").stream().anyMatch(p -> !"Parameter".equals(p.kind()) || p.child("defaultValue") != null)) {
            throw new RuntimeError("Function lambda parameters do not support defaults or type parameters");
        }
        return new Value.FunctionValue(FunctionTypes.signature(node, env, parents, 0), implementation, env);
    }

    /** A named, non-generic File-level function (user-written or native) as a first-class value. */
    private Value createFunctionReference(Node node) {
        Node target = require(node.target(), "function reference target");
        if (!functions.contains(target)) throw new RuntimeError("Unresolved or out-of-file function reference");
        return new Value.FunctionValue(FunctionTypes.reference(target), target, globals);
    }

    /**
     * A bound method as a first-class value: the receiver is evaluated once, the implementation is chosen by its
     * runtime class (virtual dispatch) and the generic class bindings of the receiver are kept with it. Omitted
     * method type arguments are inferred from the expected function type. A safe reference ({@code ::x?.m}) of a
     * null receiver is a typed null.
     */
    private Value createMethodReference(Node node, Environment env) {
        boolean safe = "SafeMethodReference".equals(node.kind());
        Node contract = referenceTarget(node);
        Value receiver = evaluateExpression(require(node.child("receiver"), "method reference receiver"), env);
        Node contractOwner = parents.get(contract);
        if (receiver instanceof Value.NullValue nullable) {
            if (!safe) throw new RuntimeError("Method reference receiver is null");
            Node base = nullable.baseType();
            validateTypeShape(base, 0);
            Node declaration = base.target();
            if (!declares(base, contractOwner)) throw new RuntimeError("Method does not belong to nullable receiver");
            Map<Node, Node> bindings = new IdentityHashMap<>(ObjectSupport.bindings(declaration, base.children("typeArguments")));
            bindings.putAll(TypeInference.referenceArguments(node, bindings, env, parents, 0, 0));
            return new Value.NullValue(methodSignature(contract, bindings));
        }
        Map<Node, Node> classBindings = receiverBindings(receiver);
        return bindMethod(contract, receiver, TypeInference.referenceArguments(node, classBindings, env, parents, 0, 0));
    }

    /** {@code ::Type.method}: the receiver is supplied by each call, which also decides the implementation. */
    private Value createUnboundReference(Node node, Environment env) {
        Node contract = referenceTarget(node);
        Node owner = require(env.resolveType(require(node.child("type"), "method reference type")), "method reference type");
        validateTypeShape(owner, 0);
        Node declaration = owner.target();
        if (!declares(owner, parents.get(contract))) throw new RuntimeError("Method does not belong to the referenced type");
        Map<Node, Node> classBindings = ObjectSupport.bindings(declaration, owner.children("typeArguments"));
        Map<Node, Node> methodBindings = TypeInference.referenceArguments(node, classBindings, env, parents, 1, 0);
        Map<Node, Node> bindings = new IdentityHashMap<>(classBindings);
        bindings.putAll(methodBindings);
        Node bound = methodSignature(contract, bindings);
        List<Node> types = new ArrayList<>();
        types.add(owner);
        types.addAll(bound.children("parameterTypes"));
        Value.FunctionValue function = new Value.FunctionValue(FunctionTypes.of(types, bound.child("returnType")), node, globals);
        function.methodBindings = methodBindings;
        return function;
    }

    private Node referenceTarget(Node node) {
        Node contract = require(node.target(), "method reference target");
        if (contract.children("params").stream().anyMatch(p -> p.child("defaultValue") != null)) {
            throw new RuntimeError("Methods with defaults cannot be referenced as values");
        }
        return contract;
    }

    private static boolean declares(Node type, Node methodOwner) {
        Node declaration = type.target();
        return declaration != null && switch (type.kind()) {
            case "ClassType", "RecordType" -> ObjectSupport.lineage(declaration).contains(methodOwner)
                    || ObjectSupport.interfaces(declaration).contains(methodOwner);
            case "InterfaceType" -> declaration == methodOwner;
            default -> false;
        };
    }

    private static Map<Node, Node> receiverBindings(Value receiver) {
        if (receiver instanceof Value.ObjectValue object) return ObjectSupport.bindings(object.declaration, object.typeArguments);
        if (receiver instanceof Value.RecordValue record) return ObjectSupport.bindings(record.declaration(), record.typeArguments());
        if (receiver instanceof Value.LambdaValue lambda && !lambda.declaration.children("typeParameters").isEmpty()) {
            return ObjectSupport.bindings(lambda.declaration, lambda.typeArguments);
        }
        return Map.of();
    }

    private Value.FunctionValue bindMethod(Node contract, Value receiver, Map<Node, Node> methodBindings) {
        Node contractOwner = parents.get(contract);
        Node implementation;
        Environment captured;
        if (receiver instanceof Value.LambdaValue lambda) {
            if (contractOwner != lambda.declaration) throw new RuntimeError("Method does not belong to receiver");
            boolean single = contract == ObjectSupport.sam(lambda.declaration);
            implementation = single ? lambda.implementation : contract;
            captured = new Environment(single ? lambda.captured : globals);
            // a lambda keeps the lexical receiver captured in its parent environment
            if (!single) captured.bindReceiver(receiver);
        } else {
            Node declaration = ObjectSupport.declaration(receiver);
            if (declaration == null || (!ObjectSupport.lineage(declaration).contains(contractOwner)
                    && !ObjectSupport.interfaces(declaration).contains(contractOwner))) throw new RuntimeError("Method does not belong to receiver");
            implementation = ObjectSupport.methods(declaration).get(ObjectSupport.slot(contract));
            captured = new Environment(globals);
            captured.bindReceiver(receiver);
        }
        if (implementation == null || !ObjectSupport.concrete(implementation)) throw new RuntimeError("Unimplemented abstract method");
        if (implementation.children("params").size() != contract.children("params").size()) throw new RuntimeError("Method argument count mismatch");
        Map<Node, Node> bindings = new IdentityHashMap<>(receiverBindings(receiver));
        bindings.putAll(methodBindings);
        captured.bindTypes(bindings);
        return new Value.FunctionValue(methodSignature(contract, bindings), implementation, captured);
    }

    /** Calls an unbound method reference: the first argument is the receiver. */
    private Value invokeUnbound(Value.FunctionValue function, List<Value> values) {
        tick();
        Value.FunctionValue bound = bindMethod(function.implementation.target(), values.get(0), function.methodBindings);
        return applyFunction(bound, values.subList(1, values.size()).toArray(Value[]::new));
    }

    private static boolean isUnbound(Node implementation) {
        return "UnboundMethodReference".equals(implementation.kind());
    }

    /** Declared parameter and result types of a method with all class and method type arguments substituted. */
    static Node methodSignature(Node contract, Map<Node, Node> bindings) {
        Environment instance = new Environment(null);
        instance.bindTypes(bindings);
        List<Node> types = new ArrayList<>();
        for (Node parameter : contract.children("params")) {
            types.add(require(resolveDeclaredType(parameter.child("typeAnnotation"), instance), "Missing parameter type"));
        }
        Node signature = FunctionTypes.of(types, require(resolveDeclaredType(contract.child("returnType"), instance), "Missing return type"));
        TypeArguments.requireClosed(signature, 0);
        return signature;
    }

    private Value invokeNative(Node function, List<Value> values) {
        tick();
        Value result = natives.find(function.property("symbol")).call(values);
        checkType(function.child("returnType"), result, true);
        return result;
    }

    private Value callFunctionValue(Node node, Environment env) {
        Value value = evaluateExpression(node.child("function"), env);
        boolean safe = "SafeFunctionValueCall".equals(node.kind());
        Node contract = env.resolveType(TypeInference.typeOf(node.child("function"), env, parents, 0));
        if (safe && contract != null && "NullableType".equals(contract.kind())) contract = contract.child("baseType");
        if (contract == null || !"FunctionType".equals(contract.kind())) throw new RuntimeError("Expected function type");
        validateTypeShape(contract, 0);
        if (safe && value instanceof Value.NullValue nullable) {
            if (!TypeRelations.subtype(nullable.baseType(), contract)) throw new RuntimeError("Null function type mismatch");
            Node resultType = contract.child("returnType");
            return new Value.NullValue("NullableType".equals(resultType.kind()) ? resultType.child("baseType") : resultType);
        }
        if (!(value instanceof Value.FunctionValue function)) throw new RuntimeError("Expected function value");
        List<Node> args = node.children("arguments"), params = function.implementation.children("params");
        boolean unbound = isUnbound(function.implementation);
        int arity = unbound ? function.type.children("parameterTypes").size() : params.size();
        if (args.size() != arity || args.size() != contract.children("parameterTypes").size()) {
            throw new RuntimeError("Function value argument count mismatch");
        }
        Environment local = new Environment(function.captured);
        List<Value> supplied = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            if ("NamedArgument".equals(args.get(i).kind())) throw new RuntimeError("Function values require positional arguments");
            Value argument = evaluateArgument(args.get(i), contract.children("parameterTypes").get(i), env);
            checkType(contract.children("parameterTypes").get(i), argument, true);
            checkType(function.type.children("parameterTypes").get(i), argument, true);
            if (!unbound) local.define(params.get(i), argument);
            supplied.add(argument);
        }
        if (unbound) {
            Value unboundResult = invokeUnbound(function, supplied);
            checkType(contract.child("returnType"), unboundResult, true);
            return unboundResult;
        }
        if (isNative(function.implementation)) {
            Value nativeResult = invokeNative(function.implementation, supplied);
            checkType(contract.child("returnType"), nativeResult, true);
            return nativeResult;
        }
        Value result;
        try {
            Node expression = function.implementation.child("expressionBody");
            if (expression != null) result = evaluateExpression(expression, local);
            else {
                executeBlock(function.implementation.child("body"), local);
                throw new RuntimeError("Function lambda completed without return");
            }
        } catch (ReturnSignal signal) { result = signal.value; }
        catch (LoopSignal signal) { throw new RuntimeError("Loop control outside function lambda"); }
        checkType(function.type.child("returnType"), result, true);
        checkType(contract.child("returnType"), result, true);
        return result;
    }

    private Value createLambda(Node node, Environment env) {
        Node written = require(node.child("type"), "lambda interface type");
        if (!"InterfaceType".equals(written.kind()) || !objectDeclarations.contains(written.target())) throw new RuntimeError("Unresolved lambda interface");
        Node type = written;
        List<Node> typeArguments = List.of();
        Map<Node, Node> lambdaBindings = Map.of();
        if (!written.target().children("typeParameters").isEmpty()) {
            type = env.resolveType(written);
            typeArguments = type.children("typeArguments");
            TypeArguments.recordBindings(type.target(), typeArguments, env);
            typeArguments = typeArguments.stream().map(env::resolveType).toList();
            typeArguments.forEach(argument -> TypeArguments.requireClosed(argument, 0));
            lambdaBindings = ObjectSupport.bindings(type.target(), typeArguments);
        }
        Node contract = ObjectSupport.sam(type.target());
        Node implementation = require(node.child("implementation"), "lambda implementation");
        if (!Set.of("FunctionDeclaration", "LambdaBody").contains(implementation.kind()) || !ObjectSupport.concrete(implementation)
                || !ObjectSupport.lambdaSignature(contract, implementation, lambdaBindings)) throw new RuntimeError("Lambda signature mismatch");
        if (implementation.child("body") != null && implementation.child("expressionBody") != null) throw new RuntimeError("Multiple lambda bodies");
        if (implementation.children("params").stream().anyMatch(p -> !"Parameter".equals(p.kind()) || p.child("defaultValue") != null)) {
            throw new RuntimeError("Lambda parameters do not support defaults");
        }
        Value.LambdaValue created = new Value.LambdaValue(type.target(), implementation, env);
        created.typeArguments = typeArguments;
        return created;
    }

    private Value callMethod(Node node, Environment env) {
        Value receiver = evaluateExpression(node.child("receiver"), env);
        Node contract = require(node.target(), "method target");
        Node contractOwner = parents.get(contract);
        if ("SafeMethodCall".equals(node.kind()) && receiver instanceof Value.NullValue nullable) {
            Node base = nullable.baseType();
            validateTypeShape(base, 0);
            Node declaration = base.target();
            boolean belongs = declaration != null && switch (base.kind()) {
                case "ClassType", "RecordType" -> ObjectSupport.lineage(declaration).contains(contractOwner)
                        || ObjectSupport.interfaces(declaration).contains(contractOwner);
                case "InterfaceType" -> declaration == contractOwner;
                default -> false;
            };
            if (!belongs) throw new RuntimeError("Method does not belong to nullable receiver");
            Node resultType = require(contract.child("returnType"), "method return type");
            if (contract.children("typeParameters").isEmpty()) {
                resultType = memberType(declaration, base.children("typeArguments"), resultType);
            } else {
                // Inferred from declared argument types; the arguments themselves stay unevaluated.
                Map<Node, Node> bindings = new IdentityHashMap<>(ObjectSupport.bindings(declaration, base.children("typeArguments")));
                bindings.putAll(TypeInference.methodArguments(node, bindings, env, parents));
                Environment instantiated = new Environment(env);
                instantiated.bindTypes(bindings);
                resultType = instantiated.resolveType(resultType);
            }
            validateTypeShape(resultType, 0);
            return new Value.NullValue("NullableType".equals(resultType.kind()) ? resultType.child("baseType") : resultType);
        }
        Node implementation;
        Environment parent = globals;
        if (receiver instanceof Value.LambdaValue lambda) {
            if (contractOwner != lambda.declaration) throw new RuntimeError("Method does not belong to receiver");
            if (contract == ObjectSupport.sam(lambda.declaration)) {
                implementation = lambda.implementation;
                parent = lambda.captured;
            } else implementation = contract;
        } else {
            Node declaration = ObjectSupport.declaration(receiver);
            if (declaration == null || (!ObjectSupport.lineage(declaration).contains(contractOwner)
                    && !ObjectSupport.interfaces(declaration).contains(contractOwner))) throw new RuntimeError("Method does not belong to receiver");
            implementation = ObjectSupport.methods(declaration).get(ObjectSupport.slot(contract));
        }
        if (implementation == null || !ObjectSupport.concrete(implementation)) throw new RuntimeError("Unimplemented abstract method");
        List<Node> params = implementation.children("params");
        List<Node> args = node.children("arguments");
        if (params.size() != args.size()) throw new RuntimeError("Method argument count mismatch");
        Environment instance = new Environment(null);
        Map<Node, Node> classBindings = receiver instanceof Value.ObjectValue object
                ? ObjectSupport.bindings(object.declaration, object.typeArguments)
                : receiver instanceof Value.RecordValue record
                ? ObjectSupport.bindings(record.declaration(), record.typeArguments())
                : receiver instanceof Value.LambdaValue typed && !typed.declaration.children("typeParameters").isEmpty()
                ? ObjectSupport.bindings(typed.declaration, typed.typeArguments) : Map.of();
        if (!implementation.children("typeParameters").isEmpty() || !node.children("typeArguments").isEmpty()) {
            // Method type arguments and bounds are settled before any value argument is evaluated.
            Map<Node, Node> all = new IdentityHashMap<>(classBindings);
            all.putAll(TypeInference.methodArguments(node, classBindings, env, parents));
            classBindings = all;
        }
        instance.bindTypes(classBindings);
        List<Value> supplied = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            Node expected = resolveDeclaredType(contract.children("params").get(i).child("typeAnnotation"), instance);
            Value value = evaluateArgument(args.get(i), expected, env);
            checkType(expected, value, true);
            Node annotation = resolveDeclaredType(params.get(i).child("typeAnnotation"), instance);
            if (annotation != null || !(receiver instanceof Value.LambdaValue)) checkType(annotation, value, true);
            supplied.add(value);
        }
        Environment local = new Environment(parent);
        local.bindTypes(classBindings);
        // A lambda keeps the lexical receiver captured in its parent environment.
        if (!(receiver instanceof Value.LambdaValue) || implementation == contract) local.bindReceiver(receiver);
        for (int i = 0; i < params.size(); i++) local.define(params.get(i), supplied.get(i));
        Value result;
        try {
            if (implementation.child("expressionBody") != null) result = evaluateExpression(implementation.child("expressionBody"), local);
            else {
                executeBlock(implementation.child("body"), local);
                throw new RuntimeError("Method completed without return");
            }
        } catch (ReturnSignal signal) { result = signal.value; }
        catch (LoopSignal signal) { throw new RuntimeError("Loop control outside method"); }
        if (implementation.child("returnType") != null || !(receiver instanceof Value.LambdaValue)) {
            checkType(resolveDeclaredType(implementation.child("returnType"), instance), result, true);
        }
        checkType(resolveDeclaredType(contract.child("returnType"), instance), result, true);
        return result;
    }

    private Value executeFunction(Node call, Environment caller) {
        Node function = call.target();
        if (!functions.contains(function)) throw new RuntimeError("Unresolved or out-of-file function target");
        List<Node> params = function.children("params");
        List<Node> args = call.children("arguments");
        boolean generic = "GenericFunctionCall".equals(call.kind()) || !function.children("typeParameters").isEmpty();
        Map<Node, Node> typeArguments = Map.of();
        if (generic) {
            typeArguments = TypeInference.arguments(call, caller, parents);
        }
        boolean hasNamed = args.stream().anyMatch(argument -> "NamedArgument".equals(argument.kind()));
        boolean hasDefaults = params.stream().anyMatch(parameter -> parameter.child("defaultValue") != null);
        if (!hasNamed && !hasDefaults && args.size() != params.size()) {
            throw new RuntimeError("Function argument count does not match parameter count");
        }
        Map<Node, Node> supplied = new IdentityHashMap<>();
        int next = 0;
        boolean named = false;
        for (Node argument : args) {
            Node parameter = "NamedArgument".equals(argument.kind()) ? argument.target() : null;
            Node valueNode = "NamedArgument".equals(argument.kind()) ? argument.child("value") : argument;
            if (parameter != null) {
                named = true;
                if (!params.contains(parameter) || supplied.put(parameter, valueNode) != null) {
                    throw new RuntimeError("Duplicate or unknown named argument");
                }
            } else {
                if (named || next >= params.size()) throw new RuntimeError("Positional argument after named argument");
                if (supplied.put(params.get(next++), valueNode) != null) throw new RuntimeError("Duplicate argument");
            }
        }
        for (Node parameter : params) {
            if (!supplied.containsKey(parameter) && parameter.child("defaultValue") == null) {
                throw new RuntimeError("Missing required argument");
            }
        }
        Environment parameters = new Environment(globals);
        parameters.bindTypes(typeArguments);
        for (Node parameter : params) {
            Node expression = supplied.get(parameter);
            Node parameterType = parameters.resolveType(parameter.child("typeAnnotation"));
            // a default belongs to the function, so it sees the parameters before it and nothing of the caller
            Value value = expression == null ? evaluateArgument(parameter.child("defaultValue"), parameterType, parameters)
                    : evaluateArgument(expression, parameterType, caller);
            if (generic) TypeArguments.requireClosed(parameterType, 0);
            checkType(parameterType, value, true);
            parameters.define(parameter, value);
        }
        if (isNative(function)) {
            tick();
            List<Value> values = new ArrayList<>();
            for (Node parameter : params) values.add(parameters.get(parameter));
            Value result = natives.find(function.property("symbol")).call(values);
            checkType(parameters.resolveType(function.child("returnType")), result, true);
            return result;
        }
        try {
            Node expressionBody = function.child("expressionBody");
            if (expressionBody != null) {
                Value value = evaluateExpression(expressionBody, parameters);
                checkType(parameters.resolveType(function.child("returnType")), value, true);
                return value;
            }
            executeBlock(function.child("body"), parameters);
        } catch (ReturnSignal signal) {
            checkType(parameters.resolveType(function.child("returnType")), signal.value, true);
            return signal.value;
        } catch (LoopSignal signal) {
            throw new RuntimeError("Loop control outside loop");
        }
        throw new RuntimeError("Function completed without return: " + function.property("name"));
    }

    private static boolean isNative(Node function) {
        return "NativeFunctionDeclaration".equals(function.kind());
    }

    /** A native declaration states the signature of one registered function and has no body. */
    private void validateNative(Node function) {
        if (!isNative(function)) return;
        String symbol = function.property("symbol");
        NativeFunction target = natives.find(symbol == null ? "" : symbol);
        if (target == null) throw new RuntimeError("Unknown native function: " + symbol);
        if (function.child("body") != null || function.child("expressionBody") != null) {
            throw new RuntimeError("Native function cannot have a body: " + symbol);
        }
        if (!function.children("typeParameters").isEmpty()) throw new RuntimeError("Native functions cannot be generic: " + symbol);
        List<Node> params = function.children("params");
        if (params.size() != target.parameterTypes().size()) throw new RuntimeError("Native parameter count mismatch: " + symbol);
        for (int i = 0; i < params.size(); i++) {
            Node type = params.get(i).child("typeAnnotation");
            if (params.get(i).child("defaultValue") != null) throw new RuntimeError("Native parameters do not support defaults: " + symbol);
            if (type == null || !target.parameterTypes().get(i).equals(descriptor(type, 0))) {
                throw new RuntimeError("Native parameter type mismatch: " + symbol);
            }
        }
        Node result = function.child("returnType");
        if (result == null || !target.returnType().equals(descriptor(result, 0))) throw new RuntimeError("Native return type mismatch: " + symbol);
    }

    /** The textual form of a type a native function may use, or null for any other type. */
    private static String descriptor(Node type, int depth) {
        if (type == null || depth > 4) return null;
        return switch (type.kind()) {
            case "IntType" -> "Int";
            case "StringType" -> "String";
            case "BoolType" -> "Bool";
            case "DoubleType" -> "Double";
            case "LongType" -> "Long";
            case "ArrayType" -> {
                String element = descriptor(type.child("elementType"), depth + 1);
                yield element == null ? null : "Array<" + element + ">";
            }
            default -> null;
        };
    }

    private boolean visible(Node reference, Node target) {
        if (target == null) return false;
        String name = target.property("name");
        if (name == null || name.isEmpty()) return false;
        Node current = reference;
        while (parents.get(current) != null) {
            Node parent = parents.get(current);
            if ("Block".equals(parent.kind()) || "File".equals(parent.kind())) {
                List<Node> siblings = parent.children("statements");
                for (int i = identityIndex(siblings, current) - 1; i >= 0; i--) {
                    Node candidate = siblings.get(i);
                    if (("VariableDeclaration".equals(candidate.kind())
                            || "MutableVariableDeclaration".equals(candidate.kind()))
                            && name.equals(candidate.property("name"))) {
                        return candidate == target;
                    }
                }
            }
            if (ObjectSupport.callable(parent)) {
                for (Node param : parent.children("params")) {
                    if (name.equals(param.property("name"))) return param == target;
                }
            }
            if ("EnumCase".equals(parent.kind()) && (current == parent.child("value") || current == parent.child("body"))) {
                Node bound = patternBinding(parent.children("bindings"), name);
                if (bound != null) return bound == target;
            }
            if (Set.of("ForStatement", "LetExpression").contains(parent.kind()) && parent.child("variable") == target) {
                return current == parent.child("ForStatement".equals(parent.kind()) ? "body" : "expression");
            }
            current = parent;
        }
        return false;
    }

    private static int identityIndex(List<Node> nodes, Node node) {
        for (int i = 0; i < nodes.size(); i++) if (nodes.get(i) == node) return i;
        return -1;
    }

    private Value arithmetic(Node node, Environment env) {
        Value leftValue = evaluateExpression(node.child("left"), env);
        Value rightValue = evaluateExpression(node.child("right"), env);
        if (node.property("broadcast") != null
                && (leftValue instanceof Value.ArrayValue || rightValue instanceof Value.ArrayValue)) {
            return elementwise(leftValue, rightValue, operator(node));
        }
        if (leftValue instanceof Value.ArrayValue left) return arrayArithmetic(left, rightValue, operator(node));
        if (rightValue instanceof Value.ArrayValue) throw new RuntimeError("Array arithmetic requires an Int or Array<Int>");
        if (leftValue instanceof Value.LongValue) return longOperation(leftValue, rightValue, operator(node));
        if (leftValue instanceof Value.DoubleValue) return doubleOperation(leftValue, rightValue, operator(node));
        int left = integer(leftValue);
        int right = integer(rightValue);
        try {
            return new Value.IntValue(switch (operator(node)) {
                case "+" -> Math.addExact(left, right);
                case "-" -> Math.subtractExact(left, right);
                case "*" -> Math.multiplyExact(left, right);
                case "/" -> {
                    if (right == 0) throw new RuntimeError("Division by zero");
                    if (left == Integer.MIN_VALUE && right == -1) throw new ArithmeticException();
                    yield left / right;
                }
                case "%" -> {
                    if (right == 0) throw new RuntimeError("Remainder by zero");
                    yield left % right;
                }
                case "**" -> powerOf(left, right);
                default -> throw new RuntimeError("Unknown arithmetic operator");
            });
        } catch (ArithmeticException error) {
            throw new RuntimeError("Int overflow");
        }
    }

    private Value arrayArithmetic(Value.ArrayValue left, Value right, String operator) {
        List<Value> result = new ArrayList<>();
        if (right instanceof Value.IntValue scalar) {
            for (Value element : left.values()) result.add(intOperation(integer(element), scalar.value(), operator));
        } else if (right instanceof Value.ArrayValue array) {
            if (left.values().size() != array.values().size()) throw new RuntimeError("Array lengths differ");
            for (int i = 0; i < left.values().size(); i++) {
                result.add(intOperation(integer(left.values().get(i)), integer(array.values().get(i)), operator));
            }
        } else throw new RuntimeError("Array arithmetic requires an Int or Array<Int>");
        return new Value.ArrayValue(result);
    }

    private static double number(Value value) {
        if (value instanceof Value.DoubleValue number) return number.value();
        throw new RuntimeError("Expected Double");
    }

    static long longValue(Value value) {
        if (value instanceof Value.LongValue number) return number.value();
        throw new RuntimeError("Expected Long");
    }

    static Value longOperation(Value leftValue, Value rightValue, String operator) {
        long left = longValue(leftValue), right = longValue(rightValue);
        try {
            return new Value.LongValue(switch (operator) {
                case "+" -> Math.addExact(left, right);
                case "-" -> Math.subtractExact(left, right);
                case "*" -> Math.multiplyExact(left, right);
                case "/" -> {
                    if (right == 0) throw new RuntimeError("Division by zero");
                    if (left == Long.MIN_VALUE && right == -1) throw new ArithmeticException();
                    yield left / right;
                }
                case "%" -> {
                    if (right == 0) throw new RuntimeError("Remainder by zero");
                    yield right == -1 ? 0 : left % right;
                }
                default -> throw new RuntimeError("This operator is not for Long");
            });
        } catch (ArithmeticException error) {
            throw new RuntimeError("Long overflow");
        }
    }

    private static Value doubleOperation(Value leftValue, Value rightValue, String operator) {
        double left = number(leftValue), right = number(rightValue);
        if ((operator.equals("/") || operator.equals("%")) && right == 0) {
            throw new RuntimeError(operator.equals("/") ? "Division by zero" : "Remainder by zero");
        }
        return new Value.DoubleValue(switch (operator) {
            case "+" -> left + right;
            case "-" -> left - right;
            case "*" -> left * right;
            case "/" -> left / right;
            case "%" -> left % right;
            case "**" -> powerOf(left, right);
            default -> throw new RuntimeError("Unknown arithmetic operator");
        });
    }

    /** Conversions and functions of Int and Double. */
    private Value numberOperation(Node node, Environment env) {
        Value value = evaluateExpression(node.child("operand"), env);
        return numberOperation(value, node.property("operation"));
    }

    /** Applied to a number, or to every number in an array of any depth. */
    private Value numberOperation(Value value, String operation) {
        if (value instanceof Value.ArrayValue items) {
            tick(items.size());
            Value.ArrayValue mapped = switch (operation) {
                case "toDouble" -> NumberArrays.toDoubles(items);
                case "abs" -> NumberArrays.map(items, Math::abs);
                case "exp" -> NumberArrays.map(items, Math::exp);
                case "sin" -> NumberArrays.map(items, Math::sin);
                case "cos" -> NumberArrays.map(items, Math::cos);
                case "sqrt" -> NumberArrays.map(items, Interpreter::squareRoot);
                case "log" -> NumberArrays.map(items, Interpreter::logarithm);
                default -> null;
            };
            return mapped != null ? mapped
                    : new Value.ArrayValue(items.values().stream().map(v -> numberOperation(v, operation)).toList());
        }
        if ("toLong".equals(operation)) {
            if (value instanceof Value.IntValue whole) return new Value.LongValue(whole.value());
            double real = number(value);
            if (!(real > -9223372036854775809.0 && real < 9223372036854775808.0)) throw new RuntimeError("Double does not fit into Long");
            return new Value.LongValue((long) real);
        }
        if (value instanceof Value.LongValue big) {
            return switch (operation) {
                case "toInt" -> {
                    if (big.value() != (int) big.value()) throw new RuntimeError("Long does not fit into Int: " + big.value());
                    yield new Value.IntValue((int) big.value());
                }
                case "toDouble" -> new Value.DoubleValue((double) big.value());
                case "abs" -> {
                    if (big.value() == Long.MIN_VALUE) throw new RuntimeError("Long overflow");
                    yield new Value.LongValue(Math.abs(big.value()));
                }
                case "sign" -> new Value.IntValue(Long.signum(big.value()));
                default -> throw new RuntimeError("Unknown number operation");
            };
        }
        if ("toDouble".equals(operation)) return new Value.DoubleValue(integer(value));
        if ("abs".equals(operation) && value instanceof Value.IntValue whole) {
            if (whole.value() == Integer.MIN_VALUE) throw new RuntimeError("Integer overflow in abs");
            return new Value.IntValue(Math.abs(whole.value()));
        }
        double number = number(value);
        return switch (operation) {
            case "abs" -> new Value.DoubleValue(Math.abs(number));
            case "sqrt" -> new Value.DoubleValue(squareRoot(number));
            case "exp" -> new Value.DoubleValue(Math.exp(number));
            case "log" -> new Value.DoubleValue(logarithm(number));
            case "sin" -> new Value.DoubleValue(Math.sin(number));
            case "cos" -> new Value.DoubleValue(Math.cos(number));
            case "toInt" -> wholeNumber(number < 0 ? Math.ceil(number) : Math.floor(number));
            case "floor" -> wholeNumber(Math.floor(number));
            case "ceil" -> wholeNumber(Math.ceil(number));
            // halves go up, as in Math.round
            case "round" -> wholeNumber(Math.floor(number + 0.5));
            default -> throw new RuntimeError("Unknown number operation");
        };
    }

    static double squareRoot(double number) {
        if (number < 0) throw new RuntimeError("sqrt requires a non-negative value");
        return Math.sqrt(number);
    }

    static double logarithm(double number) {
        if (number <= 0) throw new RuntimeError("log requires a positive value");
        return Math.log(number);
    }

    private static Value wholeNumber(double number) {
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) throw new RuntimeError("Int overflow");
        return new Value.IntValue((int) number);
    }

    private static Value compoundValue(Value current, Value value, String operator) {
        if (current instanceof Value.DoubleValue) return doubleOperation(current, value, operator.substring(0, 1));
        if (current instanceof Value.LongValue) return longOperation(current, value, operator.substring(0, 1));
        if (operator.equals("+=") && current instanceof Value.StringValue text && value instanceof Value.StringValue more) return text.concat(more);
        int left = integer(current);
        int right = integer(value);
        return switch (operator) {
            case "+=", "-=", "*=", "/=" -> intOperation(left, right, operator.substring(0, 1));
            case "%=" -> {
                if (right == 0) throw new RuntimeError("Remainder by zero");
                yield new Value.IntValue(left % right);
            }
            default -> throw new RuntimeError("Unknown assignment operator");
        };
    }

    private static Value.IntValue intOperation(int left, int right, String operator) {
        try {
            return new Value.IntValue(switch (operator) {
                case "+" -> Math.addExact(left, right);
                case "-" -> Math.subtractExact(left, right);
                case "*" -> Math.multiplyExact(left, right);
                case "/" -> {
                    if (right == 0) throw new RuntimeError("Division by zero");
                    if (left == Integer.MIN_VALUE && right == -1) throw new ArithmeticException();
                    yield left / right;
                }
                case "%" -> {
                    if (right == 0) throw new RuntimeError("Remainder by zero");
                    yield left % right;
                }
                case "**" -> powerOf(left, right);
                default -> throw new RuntimeError("Unknown arithmetic operator");
            });
        } catch (ArithmeticException error) { throw new RuntimeError("Int overflow"); }
    }

    /**
     * Combines arrays as NumPy does: dimensions are matched from the innermost one, a missing dimension or
     * one of length 1 is repeated, and a single value is applied to every element.
     */
    private Value elementwise(Value left, Value right, String operator) {
        return broadcast(left, rank(left), right, rank(right), operator);
    }

    private Value broadcast(Value left, int leftRank, Value right, int rightRank, String operator) {
        if (leftRank == 0 && rightRank == 0) return scalarOperation(left, right, operator);
        if (leftRank <= 1 && rightRank <= 1) {
            Value fast = NumberArrays.elementwise(left, right, operator);
            if (fast != null) {
                tick(((Value.ArrayValue) fast).size());
                return fast;
            }
        }
        // only the operand with at least as many dimensions is taken apart
        List<Value> first = leftRank >= rightRank ? array(left).values() : null;
        List<Value> second = rightRank >= leftRank ? array(right).values() : null;
        int size;
        if (first == null) size = second.size();
        else if (second == null) size = first.size();
        else if (first.size() == second.size() || second.size() == 1) size = first.size();
        else if (first.size() == 1) size = second.size();
        else throw new RuntimeError("Array lengths differ: " + first.size() + " and " + second.size());
        if (size > MAX_ARRAY) throw new RuntimeError("Array is too long");
        List<Value> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            if (i % 16 == 0) tick();
            Value a = first == null ? left : first.get(first.size() == 1 ? 0 : i);
            Value b = second == null ? right : second.get(second.size() == 1 ? 0 : i);
            result.add(broadcast(a, first == null ? leftRank : leftRank - 1,
                    b, second == null ? rightRank : rightRank - 1, operator));
        }
        return new Value.ArrayValue(result);
    }

    /** How deeply arrays are nested; an empty array counts as one level. */
    private static int rank(Value value) {
        int rank = 0;
        while (value instanceof Value.ArrayValue items) {
            rank++;
            if (items.values().isEmpty()) break;
            value = items.values().get(0);
        }
        return rank;
    }

    /** The elements in row order; `depth` is the number of array levels the static type says there are. */
    private List<Value> flatten(Value value, int depth) {
        if (depth <= 1) {
            tick();
            return array(value).values();
        }
        List<Value.ArrayValue> parts = new ArrayList<>();
        long size = flatten(array(value), depth, parts, 0);
        tick(size);
        return Value.ArrayValue.concat(parts).values();
    }

    private long flatten(Value.ArrayValue source, int depth, List<Value.ArrayValue> parts, long size) {
        tick();
        if (depth <= 1) {
            parts.add(source);
            size += source.size();
        } else for (Value part : source.values()) size = flatten(array(part), depth - 1, parts, size);
        if (size > MAX_ARRAY) throw new RuntimeError("Array is too long");
        return size;
    }

    private Value reshapeArray(Node node, Environment env) {
        List<Value> values = flatten(evaluateExpression(node.child("array"), env),
                Integer.parseInt(node.property("rank")));
        if ("ArrayFlatten".equals(node.kind())) return new Value.ArrayValue(values);
        int[] sizes = ArrayShapes.sizes(evaluateExpression(node.child("value"), env), values.size(), MAX_ARRAY);
        long parts = 1;
        for (int i = 0; i + 1 < sizes.length; i++) tick(parts *= sizes[i]);
        return ArrayShapes.nested(new Value.ArrayValue(values), sizes, sizes.length);
    }

    /** sum, mean, min or max: of every element, or along some axes (0 gives one value per column of a matrix). */
    private Value aggregateArray(Node node, Environment env) {
        Value source = evaluateExpression(node.child("array"), env);
        String operation = node.property("operation");
        boolean doubles = "DoubleType".equals(node.property("element"));
        Node axisNode = node.child("value");
        if (axisNode == null) {
            return aggregate(flatten(source, Integer.parseInt(node.property("rank"))), operation, doubles);
        }
        int rank = Integer.parseInt(node.property("rank"));
        int[] axes = ArrayShapes.axes(evaluateExpression(axisNode, env), rank);
        if ("cumsum".equals(operation)) return cumulated(array(source), axes, rank);
        if (rank != 2 || axes.length != 1) return aggregateAxes(array(source), axes, rank, operation, doubles);
        int axis = axes[0];
        List<Value> rows = array(source).values();
        int width = rows.isEmpty() ? 0 : array(rows.get(0)).values().size();
        for (Value row : rows) {
            if (array(row).values().size() != width) throw new RuntimeError("Array shapes differ");
        }
        List<Value> result = new ArrayList<>();
        if (axis == 1) {
            for (Value row : rows) result.add(aggregate(array(row).values(), operation, doubles));
        } else {
            for (int column = 0; column < width; column++) {
                Value.ArrayValue down = NumberArrays.column(rows, column);
                if (down != null) {
                    result.add(aggregate(down.values(), operation, doubles));
                    continue;
                }
                List<Value> values = new ArrayList<>(rows.size());
                for (Value row : rows) values.add(array(row).values().get(column));
                result.add(aggregate(values, operation, doubles));
            }
        }
        return new Value.ArrayValue(result);
    }

    /** The running sums along one axis: it becomes the last one, and goes back to its place afterwards. */
    private Value cumulated(Value.ArrayValue source, int[] axes, int rank) {
        int[] shape = ArrayShapes.shape(source, rank), order = ArrayShapes.last(axes, rank), ordered = ArrayShapes.ordered(shape, order);
        List<Value> values = ArrayShapes.permuted(new Value.ArrayValue(flatten(source, rank)), shape, order).values();
        int size = shape[axes[0]];
        int[] back = new int[rank];
        for (int i = 0; i < rank; i++) back[order[i]] = i;
        List<Value> result = new ArrayList<>(values.size());
        for (int i = 0; i < values.size(); i += size) {
            Value total = null;
            for (Value item : values.subList(i, i + size)) {
                tick();
                total = total == null ? item : scalarOperation(total, item, "+");
                result.add(total);
            }
        }
        return ArrayShapes.nested(ArrayShapes.permuted(new Value.ArrayValue(result), ordered, back), shape, rank);
    }

    private Value aggregateAxes(Value.ArrayValue source, int[] axes, int rank, String operation, boolean doubles) {
        int[] shape = ArrayShapes.shape(source, rank), order = ArrayShapes.last(axes, rank), ordered = ArrayShapes.ordered(shape, order);
        List<Value> values = ArrayShapes.permuted(new Value.ArrayValue(flatten(source, rank)), shape, order).values();
        int left = rank - axes.length, count = 1, size = 1;
        for (int i = 0; i < left; i++) count *= ordered[i];
        for (int i = left; i < rank; i++) size *= ordered[i];
        List<Value> result = new ArrayList<>();
        for (int i = 0; i < count; i++) result.add(aggregate(values.subList(i * size, (i + 1) * size), operation, doubles));
        return left == 0 ? result.get(0) : ArrayShapes.nested(new Value.ArrayValue(result), ordered, left);
    }

    private Value aggregate(List<Value> values, String operation, boolean doubles) {
        if ("product".equals(operation)) {
            Value total = !values.isEmpty() && values.get(0) instanceof Value.LongValue ? new Value.LongValue(1)
                    : doubles ? new Value.DoubleValue(1) : new Value.IntValue(1);
            for (Value value : values) {
                tick();
                total = scalarOperation(total, value, "*");
            }
            return total;
        }
        if (values.isEmpty() && !"sum".equals(operation)) {
            throw new RuntimeError(operation + " of an empty array");
        }
        if (operation.startsWith("arg")) return new Value.IntValue(extreme(values, operation));
        Value.ArrayValue plain = new Value.ArrayValue(values);
        Value fast = NumberArrays.fold(plain, operation);
        if (fast != null) {
            tick(values.size());
            return fast;
        }
        if (plain.doubles != null) {
            tick(values.size());
            return new Value.DoubleValue(statistic(Arrays.copyOf(plain.doubles, plain.size()), operation));
        }
        if ("mean".equals(operation) || "variance".equals(operation) || "std".equals(operation)
                || "median".equals(operation)) {
            double[] numbers = new double[values.size()];
            for (int i = 0; i < numbers.length; i++) {
                tick();
                numbers[i] = doubles ? number(values.get(i)) : integer(values.get(i));
            }
            return new Value.DoubleValue(statistic(numbers, operation));
        }
        Value result = "sum".equals(operation)
                ? (!values.isEmpty() && values.get(0) instanceof Value.LongValue ? new Value.LongValue(0)
                        : doubles ? new Value.DoubleValue(0) : new Value.IntValue(0)) : values.get(0);
        for (Value value : values) {
            tick();
            if ("sum".equals(operation)) result = scalarOperation(result, value, "+");
            else if (((Value.BoolValue) scalarOperation(value, result, "min".equals(operation) ? "<" : ">")).value()) {
                result = value;
            }
        }
        return result;
    }

    private int extreme(List<Value> items, String operation) {
        int best = 0;
        for (int i = 1; i < items.size(); i++) {
            int order = order(items.get(i), items.get(best));
            if ("argmax".equals(operation) ? order > 0 : order < 0) best = i;
        }
        return best;
    }

    /** Variance and standard deviation are of the whole population, as NumPy does by default. */
    private static double statistic(double[] numbers, String operation) {
        if ("median".equals(operation)) {
            java.util.Arrays.sort(numbers);
            int middle = numbers.length / 2;
            return numbers.length % 2 == 1 ? numbers[middle] : numbers[middle - 1] / 2 + numbers[middle] / 2;
        }
        double total = 0;
        for (double number : numbers) total += number;
        double mean = total / numbers.length;
        if ("mean".equals(operation)) return mean;
        double squares = 0;
        for (double number : numbers) squares += (number - mean) * (number - mean);
        double variance = squares / numbers.length;
        return "std".equals(operation) ? Math.sqrt(variance) : variance;
    }

    private int order(Value left, Value right) {
        tick();
        if (left instanceof Value.IntValue a && right instanceof Value.IntValue b) {
            return Integer.compare(a.value(), b.value());
        }
        if (left instanceof Value.DoubleValue a && right instanceof Value.DoubleValue b) {
            return Double.compare(a.value(), b.value());
        }
        if (left instanceof Value.LongValue a && right instanceof Value.LongValue b) {
            return Long.compare(a.value(), b.value());
        }
        if (left instanceof Value.StringValue a && right instanceof Value.StringValue b) {
            return a.value().compareTo(b.value());
        }
        throw new RuntimeError("sorted requires matching element types");
    }

    /** The members of `.ln` that share the ArrayExtra node; `array` is the receiver, a number for pow and format. */
    private static int within(int index, int size) {
        if (index < 0 || index >= size) throw new RuntimeError("Array index out of bounds: " + index);
        return index;
    }

    /** `a[index] = value` for the elements that a mask or a list of indexes chooses. */
    private Value putArray(Node node, Environment env) {
        Value index = evaluateExpression(node.child("index"), env), value = evaluateExpression(node.child("value"), env);
        Value target = evaluateExpression(node.child("array"), env);
        List<Value> given = node.property("broadcast") != null ? null : array(value).values();
        int[] count = {0};
        java.util.function.Supplier<Value> next = () -> {
            int at = count[0]++;
            return given == null ? value : at < given.size() ? given.get(at) : null;
        };
        Value result = put(target, index, Integer.parseInt(node.property("rank")), next);
        if (given != null && count[0] != given.size()) throw new RuntimeError("Array lengths differ: " + count[0] + " and " + given.size());
        return result;
    }

    private Value put(Value target, Value index, int rank, java.util.function.Supplier<Value> next) {
        List<Value> items = new ArrayList<>(array(target).values()), chosen = array(index).values();
        tick(items.size());
        if (!chosen.isEmpty() && chosen.get(0) instanceof Value.IntValue) {
            for (Value each : chosen) {
                tick();
                items.set(within(integer(each), items.size()), next.get());
            }
            return new Value.ArrayValue(replaced(items, target));
        }
        // an empty list of indexes changes nothing, and so does an empty mask
        if (chosen.isEmpty()) return target;
        if (items.size() != chosen.size()) throw new RuntimeError("Array lengths differ: " + items.size() + " and " + chosen.size());
        for (int i = 0; i < items.size(); i++) {
            if (rank > 1) items.set(i, put(items.get(i), chosen.get(i), rank - 1, next));
            else if (bool(chosen.get(i))) items.set(i, next.get());
        }
        return new Value.ArrayValue(replaced(items, target));
    }

    /** Too few values were given if one is missing, which the caller reports. */
    private static List<Value> replaced(List<Value> items, Value target) {
        return items.contains(null) ? array(target).values() : items;
    }

    private Value extraMember(Node node, Environment env) {
        String operation = node.property("operation");
        if (operation.equals("put")) return putArray(node, env);
        if (operation.equals("putAxes")) {
            List<Value> axes = array(evaluateExpression(node.child("index"), env)).values();
            Value value = evaluateExpression(node.child("value"), env);
            Value.ArrayValue target = array(evaluateExpression(node.child("array"), env));
            tick(flatten(target, axes.size() / 3).size());
            return ArrayShapes.replaced(target, axes, 0, value, node.property("broadcast") != null);
        }
        Value receiver = evaluateExpression(node.child("array"), env);
        Node valueNode = node.child("value"), functionNode = node.child("function");
        Value argument = valueNode == null ? null : evaluateExpression(valueNode, env);
        switch (operation) {
            case "toArray" -> {
                if (!(receiver instanceof Value.RangeValue range)) throw new RuntimeError("Expected a range");
                long size = Math.max(0, (long) range.end() - range.start());
                if (size > MAX_ARRAY) throw new RuntimeError("Array is too long");
                List<Value> numbers = new ArrayList<>((int) size);
                for (int i = 0; i < size; i++) {
                    tick();
                    numbers.add(new Value.IntValue(range.start() + i));
                }
                return new Value.ArrayValue(numbers);
            }
            case "pow" -> {
                return power(receiver, number(argument));
            }
            case "format" -> {
                int digits = integer(argument);
                if (digits < 0 || digits > 100) throw new RuntimeError("format takes 0 to 100 digits");
                return new Value.StringValue(new java.math.BigDecimal(number(receiver))
                        .setScale(digits, java.math.RoundingMode.HALF_UP).toPlainString());
            }
            case "axes" -> {
                Value chosen = ArrayShapes.chosen(array(receiver), array(argument).values(), 0);
                int left = Integer.parseInt(node.property("rank"));
                if (left > 0) flatten(chosen, left);
                return chosen;
            }
            case "permute" -> {
                int rank = array(argument).size();
                int[] shape = ArrayShapes.shape(array(receiver), rank), order = ArrayShapes.axes(argument, rank);
                return ArrayShapes.nested(ArrayShapes.permuted(new Value.ArrayValue(flatten(receiver, rank)), shape, order),
                        ArrayShapes.ordered(shape, order), rank);
            }
            case "pick" -> {
                List<Value> items = array(receiver).values(), result = new ArrayList<>();
                for (Value each : array(argument).values()) {
                    tick();
                    result.add(items.get(within(integer(each), items.size())));
                }
                return new Value.ArrayValue(result);
            }
            case "columns" -> {
                if (!(argument instanceof Value.RangeValue range)) throw new RuntimeError("Expected a range");
                List<Value> rows = new ArrayList<>();
                for (Value row : array(receiver).values()) {
                    tick();
                    List<Value> cells = array(row).values();
                    if (range.start() < 0 || range.start() > range.end() || range.end() > cells.size()) {
                        throw new RuntimeError("columns out of range: " + range.start() + " to " + range.end());
                    }
                    rows.add(new Value.ArrayValue(cells.subList(range.start(), range.end())));
                }
                return new Value.ArrayValue(rows);
            }
            default -> {
            }
        }
        if (receiver instanceof Value.StringValue string) return stringMember(string.value(), operation, argument);
        if ("count".equals(operation) && functionNode == null) {
            int total = 0;
            for (Value item : flatten(receiver, Integer.parseInt(node.property("rank")))) {
                tick();
                if (bool(item)) total++;
            }
            return new Value.IntValue(total);
        }
        List<Value> items = array(receiver).values();
        Value function = functionNode == null ? null
                : functionValue(evaluateExpression(functionNode, env));
        for (int i = 0; i < items.size(); i += 16) tick();
        switch (operation) {
            case "count" -> {
                int total = 0;
                for (Value item : items) {
                    tick();
                    if (bool(applyFunction(function, item))) total++;
                }
                return new Value.IntValue(total);
            }
            case "contains" -> {
                return new Value.BoolValue(position(array(receiver), argument) >= 0);
            }
            case "take", "drop" -> {
                // like a slice, but asking for more than there is takes what there is
                int size = Math.min(integer(argument), items.size());
                if (size < 0) throw new RuntimeError(operation + " needs a size of 0 or more");
                return new Value.ArrayValue("take".equals(operation)
                        ? items.subList(0, size) : items.subList(size, items.size()));
            }
            case "join" -> {
                StringBuilder text = new StringBuilder();
                for (int i = 0; i < items.size(); i++) {
                    tick();
                    if (i > 0) text.append(((Value.StringValue) argument).value());
                    text.append(Value.display(items.get(i)));
                    if (text.length() > 1_000_000) throw new RuntimeError("String is too long");
                }
                return new Value.StringValue(text.toString());
            }
            case "reduce" -> {
                if (items.isEmpty()) throw new RuntimeError("reduce of an empty array");
                Value result = items.get(0);
                for (Value item : items.subList(1, items.size())) {
                    tick();
                    result = applyFunction(function, result, item);
                }
                return result;
            }
            case "sortedBy" -> {
                // the key of each element is computed once
                List<Map.Entry<Value, Value>> keyed = new ArrayList<>(items.size());
                for (Value item : items) {
                    tick();
                    keyed.add(Map.entry(applyFunction(function, item), item));
                }
                keyed.sort((left, right) -> order(left.getKey(), right.getKey()));
                return new Value.ArrayValue(keyed.stream().map(Map.Entry::getValue).toList());
            }
            case "cumsum", "product" -> {
                boolean sum = "cumsum".equals(operation);
                Node type = require(node.child("resultType"), "result type");
                if ("ArrayType".equals(type.kind())) type = type.child("elementType");
                Value total = "DoubleType".equals(type.kind()) ? new Value.DoubleValue(sum ? 0 : 1)
                        : "LongType".equals(type.kind()) ? new Value.LongValue(sum ? 0 : 1) : new Value.IntValue(sum ? 0 : 1);
                Value.ArrayValue totals = sum ? NumberArrays.cumulative(new Value.ArrayValue(items)) : null;
                if (totals != null) return totals;
                List<Value> running = new ArrayList<>(sum ? items.size() : 0);
                for (Value item : items) {
                    tick();
                    total = scalarOperation(total, item, sum ? "+" : "*");
                    if (sum) running.add(total);
                }
                return sum ? new Value.ArrayValue(running) : total;
            }
            case "argmax", "argmin" -> {
                if (items.isEmpty()) throw new RuntimeError(operation + " of an empty array");
                return new Value.IntValue(extreme(items, operation));
            }
            default -> throw new RuntimeError("Unknown array member: " + operation);
        }
    }

    /** Positions count code points, as `length()` does. */
    private Value stringMember(String text, String operation, Value argument) {
        tick();
        switch (operation) {
            case "indexOf" -> {
                if (!(argument instanceof Value.StringValue part)) throw new RuntimeError("Expected String");
                int at = text.indexOf(part.value());
                return new Value.IntValue(at < 0 ? -1 : text.codePointCount(0, at));
            }
            case "reversed" -> {
                return new Value.StringValue(new StringBuilder(text).reverse().toString());
            }
            case "toInt", "toIntOrNull" -> {
                try {
                    return new Value.IntValue(Integer.parseInt(text));
                } catch (NumberFormatException error) {
                    if (operation.endsWith("OrNull")) return new Value.NullValue(TypeInference.named("IntType"));
                    throw new RuntimeError("Not an Int: " + text);
                }
            }
            case "toLong", "toLongOrNull" -> {
                try {
                    return new Value.LongValue(Long.parseLong(text));
                } catch (NumberFormatException error) {
                    if (operation.endsWith("OrNull")) return new Value.NullValue(TypeInference.named("LongType"));
                    throw new RuntimeError("Not a Long: " + text);
                }
            }
            case "toDouble", "toDoubleOrNull" -> {
                if (text.matches("-?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?")) {
                    double number = Double.parseDouble(text);
                    if (Double.isFinite(number)) return new Value.DoubleValue(number == 0 ? 0 : number);
                }
                if (operation.endsWith("OrNull")) return new Value.NullValue(TypeInference.named("DoubleType"));
                throw new RuntimeError("Not a Double: " + text);
            }
            default -> throw new RuntimeError("Unknown String member: " + operation);
        }
    }

    private Value power(Value base, double exponent) {
        tick();
        if (base instanceof Value.ArrayValue items) {
            Value fast = items.doubles == null ? null : NumberArrays.map(items, number -> powerOf(number, exponent));
            if (fast != null) {
                tick(items.size());
                return fast;
            }
            return new Value.ArrayValue(items.values().stream().map(item -> power(item, exponent)).toList());
        }
        return new Value.DoubleValue(powerOf(number(base), exponent));
    }

    /** Throws ArithmeticException on overflow. */
    static int powerOf(int base, int exponent) {
        if (exponent < 0) throw new RuntimeError("** on Ints needs an exponent of 0 or more");
        // these never leave the range, however large the exponent is
        if (base == 0 || base == 1) return exponent == 0 ? 1 : base;
        if (base == -1) return exponent % 2 == 0 ? 1 : -1;
        int result = 1;
        for (int i = 0; i < exponent; i++) result = Math.multiplyExact(result, base);
        return result;
    }

    static double powerOf(double base, double exponent) {
        double result = Math.pow(base, exponent);
        if (!Double.isFinite(result)) throw new RuntimeError("Double out of range");
        return result;
    }

    private Value columnOfArray(Node node, Environment env) {
        List<Value> rows = array(evaluateExpression(node.child("array"), env)).values();
        int column = integer(evaluateExpression(node.child("value"), env));
        Value.ArrayValue fast = NumberArrays.column(rows, column);
        if (fast != null) {
            tick(rows.size());
            return fast;
        }
        List<Value> result = new ArrayList<>(rows.size());
        for (Value row : rows) {
            tick();
            List<Value> cells = array(row).values();
            if (column < 0 || column >= cells.size()) throw new RuntimeError("Array index out of bounds: " + column);
            result.add(cells.get(column));
        }
        return new Value.ArrayValue(result);
    }

    /** The elements where the mask, of the same shape, is true. */
    private Value selectArray(Node node, Environment env) {
        int rank = Integer.parseInt(node.property("rank"));
        List<Value> values = flatten(evaluateExpression(node.child("array"), env), rank);
        List<Value> mask = flatten(evaluateExpression(node.child("value"), env), rank);
        if (values.size() != mask.size()) {
            throw new RuntimeError("Array lengths differ: " + values.size() + " and " + mask.size());
        }
        List<Value> result = new ArrayList<>();
        for (int i = 0; i < values.size(); i++) {
            tick();
            if (bool(mask.get(i))) result.add(values.get(i));
        }
        return new Value.ArrayValue(result);
    }

    /** Rows and columns change places. */
    private Value transposeArray(Node node, Environment env) {
        List<Value> rows = array(evaluateExpression(node.child("array"), env)).values();
        int width = rows.isEmpty() ? 0 : array(rows.get(0)).values().size();
        for (Value row : rows) {
            if (array(row).values().size() != width) throw new RuntimeError("Array shapes differ");
        }
        List<Value> columns = new ArrayList<>(width);
        for (int i = 0; i < width; i++) {
            Value.ArrayValue fast = NumberArrays.column(rows, i);
            if (fast != null) {
                tick(rows.size());
                columns.add(fast);
                continue;
            }
            List<Value> column = new ArrayList<>(rows.size());
            for (Value row : rows) column.add(array(row).values().get(i));
            tick();
            columns.add(new Value.ArrayValue(column));
        }
        return new Value.ArrayValue(columns);
    }

    private static Value scalarOperation(Value left, Value right, String operator) {
        if (operator.equals("&")) return new Value.BoolValue(bool(left) & bool(right));
        if (operator.equals("|")) return new Value.BoolValue(bool(left) | bool(right));
        if (operator.equals("==") || operator.equals("!=")) {
            return new Value.BoolValue(operator.equals("==") == sameValue(left, right));
        }
        if (operator.startsWith("<") || operator.startsWith(">")) {
            int order = left instanceof Value.DoubleValue ? Double.compare(number(left), number(right))
                    : left instanceof Value.LongValue || right instanceof Value.LongValue ? Long.compare(longValue(left), longValue(right))
                    : Integer.compare(integer(left), integer(right));
            return new Value.BoolValue(ordered(operator, order));
        }
        if (left instanceof Value.LongValue || right instanceof Value.LongValue) return longOperation(left, right, operator);
        return left instanceof Value.DoubleValue ? doubleOperation(left, right, operator)
                : intOperation(integer(left), integer(right), operator);
    }

    private Value negate(Value value) {
        if (value instanceof Value.ArrayValue items) {
            tick(items.size());
            Value fast = NumberArrays.map(items, number -> -number);
            return fast != null ? fast : new Value.ArrayValue(items.values().stream().map(this::negate).toList());
        }
        if (value instanceof Value.DoubleValue number) return new Value.DoubleValue(-number.value());
        if (value instanceof Value.LongValue) return longOperation(new Value.LongValue(0), value, "-");
        return intOperation(0, integer(value), "-");
    }

    private Value not(Value value) {
        if (value instanceof Value.ArrayValue items) {
            tick();
            return new Value.ArrayValue(items.values().stream().map(this::not).toList());
        }
        return new Value.BoolValue(!bool(value));
    }

    private Value toDoubles(Value value) {
        if (value instanceof Value.ArrayValue items) {
            tick(items.size());
            Value fast = NumberArrays.toDoubles(items);
            return fast != null ? fast : new Value.ArrayValue(items.values().stream().map(this::toDoubles).toList());
        }
        if (value instanceof Value.LongValue big) return new Value.DoubleValue((double) big.value());
        return new Value.DoubleValue(integer(value));
    }

    private Value arrayNumeric(Node node, Environment env) {
        List<Value> source = array(evaluateExpression(node.child("array"), env)).values();
        String operation = node.property("operation");
        if ("toDouble".equals(operation)) return toDoubles(new Value.ArrayValue(source));
        if ("mean".equals(operation)) {
            if (source.isEmpty()) throw new RuntimeError("mean of an empty array");
            double total = 0;
            for (Value element : source) {
                tick();
                total += element instanceof Value.DoubleValue number ? number.value() : integer(element);
            }
            return new Value.DoubleValue(total / source.size());
        }
        List<Value> other = array(evaluateExpression(node.child("other"), env)).values();
        Node result = require(node.child("resultType"), "dot result type");
        if (!"ArrayType".equals(result.kind())) return dot(source, other, result);
        Value.ArrayValue product = NumberArrays.product(source, other);
        if (product != null) {
            tick((long) source.size() * other.size() * array(other.get(0)).size());
            return product;
        }
        // a matrix product: each row of the left with each column of the right
        int width = other.isEmpty() ? 0 : array(other.get(0)).values().size();
        List<Value> rows = new ArrayList<>();
        for (Value row : source) {
            List<Value> cells = new ArrayList<>();
            for (int column = 0; column < width; column++) {
                List<Value> down = new ArrayList<>();
                for (Value line : other) {
                    List<Value> values = array(line).values();
                    if (values.size() != width) throw new RuntimeError("Array shapes differ");
                    down.add(values.get(column));
                }
                cells.add(dot(array(row).values(), down, result.child("elementType").child("elementType")));
            }
            if (array(row).values().size() != other.size()) throw new RuntimeError("Array lengths differ");
            rows.add(new Value.ArrayValue(cells));
        }
        return new Value.ArrayValue(rows);
    }

    private Value dot(List<Value> left, List<Value> right, Node type) {
        if (left.size() != right.size()) throw new RuntimeError("Array lengths differ");
        Value fast = NumberArrays.dot(new Value.ArrayValue(left), new Value.ArrayValue(right));
        if (fast != null) {
            tick(left.size());
            return fast;
        }
        Value total = "DoubleType".equals(type.kind()) ? new Value.DoubleValue(0) : new Value.IntValue(0);
        for (int i = 0; i < left.size(); i++) {
            tick();
            total = scalarOperation(total, scalarOperation(left.get(i), right.get(i), "*"), "+");
        }
        return total;
    }

    private void executeFor(Node node, Environment parent) {
        Node variable = require(node.child("variable"), "for variable");
        Value iterable = evaluateExpression(firstChild(node, "iterable", "in"), parent);
        Node body = require(node.child("body"), "for body");
        if (iterable instanceof Value.ArrayValue array) {
            for (Value value : array.values()) {
                if (executeIteration(variable, body, value, parent)) break;
            }
        } else if (iterable instanceof Value.RangeValue range) {
            for (int i = range.start(); i < range.end(); i++) {
                if (executeIteration(variable, body, new Value.IntValue(i), parent)) break;
            }
        } else {
            throw new RuntimeError("Expected Array or range");
        }
    }

    private boolean executeIteration(Node variable, Node body, Value value, Environment parent) {
        tick();
        Environment iteration = new Environment(parent);
        checkType(resolveDeclaredType(variable.child("typeAnnotation"), iteration), value, false);
        iteration.define(variable, value);
        try {
            executeBlock(body, iteration);
        } catch (LoopSignal signal) {
            return signal.ends();
        }
        return false;
    }

    private Value contains(Node node, Environment env) {
        Value item = evaluateExpression(node.child("left"), env);
        Value container = evaluateExpression(node.child("right"), env);
        if (container instanceof Value.RangeValue range) {
            int number = integer(item);
            return new Value.BoolValue(number >= range.start() && number < range.end());
        }
        if (container instanceof Value.ArrayValue array) {
            List<Value> values = array.values();
            // a search in an array whose elements are all alike, for one more of them, needs no closer look
            boolean alike = !values.isEmpty() && plainKind(item) && sameRuntimeType(array.get(0), item)
                    && array.uniform(Interpreter::sameRuntimeType);
            if (alike) {
                tick();
                return new Value.BoolValue(array.indexOf(item, Interpreter::sameValue) >= 0);
            }
            if (!values.isEmpty() && !hasBroadElementType(node.child("left"), env, 0)) {
                List<Value> compared = new ArrayList<>(values);
                compared.add(item);
                try {
                    checkArrayElementTypes(compared, 0);
                } catch (RuntimeError error) {
                    if ("Array elements have different types".equals(error.getMessage())) {
                        throw new RuntimeError("Membership type mismatch");
                    }
                    throw error;
                }
            }
            for (Value value : values) {
                tick();
                if (sameValue(value, item)) return new Value.BoolValue(true);
            }
            return new Value.BoolValue(false);
        }
        throw new RuntimeError("Membership requires Array or range");
    }

    /** Neither absent nor a container, so that being alike the first element means being alike every other one. */
    private static boolean plainKind(Value value) {
        return value instanceof Value.IntValue || value instanceof Value.DoubleValue || value instanceof Value.StringValue
                || value instanceof Value.BoolValue || value instanceof Value.RecordValue || value instanceof Value.EnumValue;
    }

    /** The first position of an equal element, or -1. */
    private int position(Value.ArrayValue source, Value wanted) {
        tick();
        if (wanted instanceof Value.NullValue) {
            for (int i = 0; i < source.size(); i++) if (equalValues(source.get(i), wanted, 0)) return i;
            return -1;
        }
        return source.indexOf(wanted, (left, right) -> equalValues(left, right, 0));
    }

    private static boolean sameValue(Value left, Value right) {
        if (left instanceof Value.NullValue a && right instanceof Value.NullValue b) {
            return sameType(a.baseType(), b.baseType());
        }
        if (left instanceof Value.ArrayValue a && right instanceof Value.ArrayValue b) {
            if (a.values().size() != b.values().size()) return false;
            for (int i = 0; i < a.values().size(); i++) {
                if (!sameValue(a.values().get(i), b.values().get(i))) return false;
            }
            return true;
        }
        if (left instanceof Value.RecordValue a && right instanceof Value.RecordValue b) {
            if (a.declaration() != b.declaration() || a.fields().size() != b.fields().size()) return false;
            for (int i = 0; i < a.fields().size(); i++) {
                if (!sameValue(a.fields().get(i), b.fields().get(i))) return false;
            }
            return true;
        }
        return left.equals(right);
    }

    private Value arrayLiteral(Node node, Environment env) {
        List<Node> elements = node.children("elements");
        List<Value> values = new ArrayList<>();
        for (Node element : elements) values.add(evaluateExpression(element, env));
        if (!values.isEmpty() && values.stream().allMatch(v -> v instanceof Value.FunctionValue)
                && !elements.stream().allMatch(e -> hasBroadElementType(e, env, 0))) {
            Node first = env.resolveType(TypeInference.typeOf(elements.get(0), env, parents, 0));
            for (Node element : elements) {
                Node actual = env.resolveType(TypeInference.typeOf(element, env, parents, 0));
                if (!ObjectSupport.sameType(first, actual)) throw new RuntimeError("Array elements have different function types");
            }
        } else if (elements.isEmpty() || !elements.stream().allMatch(e -> hasBroadElementType(e, env, 0))) {
            checkArrayElementTypes(values, 0);
        }
        return new Value.ArrayValue(values);
    }

    private boolean hasBroadElementType(Node expression, Environment env, int nesting) {
        if (expression == null || nesting >= 128) return false;
        Node type = null;
        if ("VariableReference".equals(expression.kind()) && expression.target() != null) {
            Node declaration = expression.target();
            type = declaration.child("typeAnnotation");
            if (type == null && Set.of("VariableDeclaration", "MutableVariableDeclaration").contains(declaration.kind())
                    && !"ForStatement".equals(parents.get(declaration) == null ? "" : parents.get(declaration).kind())) {
                return hasBroadElementType(declaration.child("value"), env, nesting + 1);
            }
            if (type == null && "Parameter".equals(declaration.kind())) {
                Node implementation = parents.get(declaration);
                Node lambda = parents.get(implementation);
                if (lambda != null && "LambdaExpression".equals(lambda.kind()) && lambda.child("type") != null) {
                    int index = implementation.children("params").indexOf(declaration);
                    if (index >= 0) type = ObjectSupport.lambdaParameterType(lambda, index, env);
                }
            }
        } else if (expression.target() != null && ("GenericFunctionCall".equals(expression.kind())
                || (Set.of("FunctionCall", "PipelineCall").contains(expression.kind())
                    && !expression.target().children("typeParameters").isEmpty()))) {
            Node function = expression.target();
            Environment instantiated = new Environment(null);
            instantiated.bindTypes(TypeInference.arguments(expression, env, parents));
            type = instantiated.resolveType(function.child("returnType"));
        } else if (Set.of("FunctionCall", "MethodCall").contains(expression.kind()) && expression.target() != null) {
            type = expression.target().child("returnType");
        } else if ("CheckedCastExpression".equals(expression.kind()) || "NullLiteral".equals(expression.kind())) {
            type = expression.child("type");
        } else if (Set.of("RecordFieldAccess", "SafeFieldAccess").contains(expression.kind()) && expression.target() != null) {
            type = expression.target().child("typeAnnotation");
        }
        type = env.resolveType(type);
        if (type != null && "NullableType".equals(type.kind())) type = type.child("baseType");
        return type != null && "AnyType".equals(type.kind());
    }

    static void checkArrayElementTypes(List<Value> values, int depth) {
        if (values.isEmpty()) return;
        if (depth >= 128) throw new RuntimeError("Array type nesting limit exceeded");
        // Null carries its declared base type; non-null values erase nullable annotations.
        // Use that witness before comparing Java value classes (including nullable arrays).
        Value.NullValue witness = null;
        for (Value value : values) {
            if (value instanceof Value.NullValue candidate) { witness = candidate; break; }
        }
        if (witness != null) {
            for (Value value : values) {
                boolean compatible = value instanceof Value.NullValue other
                        ? sameType(witness.baseType(), other.baseType())
                        : matchesType(witness.baseType(), value);
                if (!compatible) throw new RuntimeError("Array elements have different types");
            }
            return;
        }
        Value first = values.get(0);
        if (first instanceof Value.ArrayValue) {
            // Empty rows carry no element type. Inspect all populated rows rather
            // than allowing the first empty row to hide incompatible later rows.
            List<Value> elements = new ArrayList<>();
            for (Value value : values) {
                if (!(value instanceof Value.ArrayValue row)) {
                    throw new RuntimeError("Array elements have different types");
                }
                elements.addAll(row.values());
            }
            checkArrayElementTypes(elements, depth + 1);
        } else if (values.stream().anyMatch(value -> !sameRuntimeType(first, value))) {
            throw new RuntimeError("Array elements have different types");
        }
    }

    private static boolean sameRuntimeType(Value left, Value right) {
        if (left instanceof VmObject && right instanceof VmObject) return true;
        if (left.getClass() != right.getClass()) return false;
        if (left instanceof Value.ObjectValue a && right instanceof Value.ObjectValue b) return a.declaration == b.declaration;
        if (left instanceof Value.LambdaValue a && right instanceof Value.LambdaValue b) return a.declaration == b.declaration;
        if (left instanceof Value.FunctionValue a && right instanceof Value.FunctionValue b) return ObjectSupport.sameType(a.type, b.type);
        if (left instanceof Value.RecordValue a && right instanceof Value.RecordValue b) {
            return a.declaration() == b.declaration();
        }
        if (left instanceof Value.NullValue a && right instanceof Value.NullValue b) {
            return sameType(a.baseType(), b.baseType());
        }
        if (left instanceof Value.ArrayValue a && right instanceof Value.ArrayValue b) {
            return a.values().isEmpty() || b.values().isEmpty()
                    || sameRuntimeType(a.values().get(0), b.values().get(0));
        }
        return true;
    }

    private Value arrayAccess(Node node, Environment env) {
        boolean late = "late".equals(node.property("operator"));
        Value source = late ? null : evaluateExpression(firstChild(node, "array", "operand"), env);
        Value position = evaluateExpression(node.child("index"), env);
        if (late) source = evaluateExpression(node.child("array"), env);
        if (position instanceof Value.RangeValue range) tick(Math.max(0, (long) range.end() - range.start()));
        return access(source, position);
    }

    static Value access(Value source, Value position) {
        // .ln also takes a range as the index, and indexes strings by character
        if (source instanceof Value.StringValue text) return characters(text, position);
        Value.ArrayValue array = array(source);
        if (position instanceof Value.RangeValue range) {
            checkRange(range, array.values().size());
            return array.slice(range.start(), range.end());
        }
        int index = integer(position);
        if (index < 0 || index >= array.size()) throw new RuntimeError("Array index out of bounds");
        return array.get(index);
    }

    private static void checkRange(Value.RangeValue range, int size) {
        if (range.start() < 0 || range.start() > range.end() || range.end() > size) {
            throw new RuntimeError("Range out of bounds: " + range.start() + "..<" + range.end() + " of " + size);
        }
    }

    /** One character or a range of them, counted like length(). */
    private static Value characters(Value.StringValue source, Value position) {
        if (position instanceof Value.IntValue index) return source.at(index.value());
        String text = source.value();
        int size = source.points();
        int from, to;
        if (position instanceof Value.RangeValue range) {
            checkRange(range, size);
            from = range.start();
            to = range.end();
        } else {
            throw new RuntimeError("Expected Int");
        }
        int start = text.offsetByCodePoints(0, from);
        return new Value.StringValue(text.substring(start, text.offsetByCodePoints(start, to - from)));
    }

    private Value reduceArray(Node node, Environment env) {
        Value.ArrayValue array = array(evaluateExpression(node.child("array"), env));
        String operation = node.property("operation");
        if (!"sum".equals(operation) && !"min".equals(operation) && !"max".equals(operation)) {
            throw new RuntimeError("Unknown array reduction");
        }
        if (array.values().isEmpty() && !"sum".equals(operation)) {
            throw new RuntimeError("Cannot reduce empty array with " + operation);
        }
        if ("LongType".equals(node.property("element")) || !array.values().isEmpty() && array.values().get(0) instanceof Value.LongValue) {
            return "sum".equals(operation) ? VmRuntime.longsSum(array) : "min".equals(operation) ? VmRuntime.longsMin(array) : VmRuntime.longsMax(array);
        }
        boolean doubles = array.values().isEmpty()
                ? "DoubleType".equals(node.property("element")) : array.values().get(0) instanceof Value.DoubleValue;
        if (doubles) {
            double total = 0;
            for (int i = 0; i < array.values().size(); i++) {
                tick();
                double value = number(array.values().get(i));
                total = "sum".equals(operation) ? total + value : i == 0 ? value
                        : "min".equals(operation) ? Math.min(total, value) : Math.max(total, value);
            }
            return new Value.DoubleValue(total);
        }
        int result = 0;
        boolean first = true;
        for (Value element : array.values()) {
            tick();
            int value = integer(element);
            try {
                result = switch (operation) {
                    case "sum" -> Math.addExact(result, value);
                    case "min" -> first ? value : Math.min(result, value);
                    case "max" -> first ? value : Math.max(result, value);
                    default -> throw new RuntimeError("Unknown array reduction");
                };
            } catch (ArithmeticException error) {
                throw new RuntimeError("Integer overflow");
            }
            first = false;
        }
        return new Value.IntValue(result);
    }

    private Value distinctArray(Node node, Environment env) {
        Value.ArrayValue source = array(evaluateExpression(node.child("array"), env));
        Value.ArrayValue result = new Value.ArrayValue(List.of());
        for (Value candidate : source.values()) {
            tick();
            if (result.indexOf(candidate, Interpreter::sameValue) < 0) result = result.append(candidate);
        }
        return result;
    }

    private Value sortedArray(Node node, Environment env) {
        Value.ArrayValue source = array(evaluateExpression(node.child("array"), env));
        Value.ArrayValue fast = NumberArrays.sorted(source);
        if (fast != null) {
            tick(source.size());
            return fast;
        }
        List<Value> result = new ArrayList<>(source.values());
        for (Value value : result) {
            tick();
            if (!(value instanceof Value.IntValue) && !(value instanceof Value.StringValue)
                    && !(value instanceof Value.DoubleValue) && !(value instanceof Value.LongValue)) {
                throw new RuntimeError("sorted requires numbers or Strings");
            }
        }
        result.sort(this::order);
        return new Value.ArrayValue(result);
    }

    private Value utility(Node node, Environment env) {
        Value value = evaluateExpression(node.child("operand"), env);
        if ("ToStringExpression".equals(node.kind())) return new Value.StringValue(Value.display(value));
        if ("IntAbsolute".equals(node.kind())) {
            int number = integer(value);
            if (number == Integer.MIN_VALUE) throw new RuntimeError("Integer overflow in abs");
            return new Value.IntValue(Math.abs(number));
        }
        if ("IntSign".equals(node.kind())) return new Value.IntValue(Integer.signum(integer(value)));
        if (!(value instanceof Value.StringValue string)) throw new RuntimeError("Expected String");
        String text = string.value();
        return switch (node.kind()) {
            case "StringTrim" -> new Value.StringValue(text.strip());
            case "StringLowercase" -> new Value.StringValue(text.toLowerCase(java.util.Locale.ROOT));
            case "StringUppercase" -> new Value.StringValue(text.toUpperCase(java.util.Locale.ROOT));
            case "StringChars" -> {
                if (text.length() > MAX_ARRAY) throw new RuntimeError("Array is too long");
                yield new Value.ArrayValue(text.codePoints()
                        .mapToObj(c -> (Value) Value.StringValue.character(c)).toList());
            }
            case "StringLength" -> new Value.IntValue(text.codePointCount(0, text.length()));
            case "StringIsBlank" -> new Value.BoolValue(text.isBlank());
            default -> throw new RuntimeError("Unknown utility");
        };
    }

    /** Evaluates the array, then the function once, then applies it to each element in order. */
    private Value transformArray(Node node, Environment env) {
        Value.ArrayValue array = array(evaluateExpression(node.child("array"), env));
        Value function = functionValue(evaluateExpression(node.child("function"), env));
        boolean filter = "ArrayFilter".equals(node.kind());
        List<Value> results = new ArrayList<>();
        for (Value element : array.values()) {
            tick();
            Value result = applyFunction(function, element);
            if (!filter) results.add(result);
            else if (bool(result)) results.add(element);
        }
        return new Value.ArrayValue(results);
    }

    /** any / all / find stop at the first element that decides the answer. */
    private Value searchArray(Node node, Environment env) {
        Value.ArrayValue array = array(evaluateExpression(node.child("array"), env));
        Value function = functionValue(evaluateExpression(node.child("function"), env));
        boolean all = "ArrayAll".equals(node.kind()), find = "ArrayFind".equals(node.kind());
        for (Value element : array.values()) {
            tick();
            if (bool(applyFunction(function, element)) != all) return find ? element : new Value.BoolValue(!all);
        }
        if (!find) return new Value.BoolValue(all);
        if (!(function instanceof Value.FunctionValue typed)) return VmRuntime.nothing();
        Node type = typed.type.children("parameterTypes").get(0);
        return new Value.NullValue("NullableType".equals(type.kind()) ? type.child("baseType") : type);
    }

    private Value foldArray(Node node, Environment env) {
        Value.ArrayValue array = array(evaluateExpression(node.child("array"), env));
        Value accumulator = evaluateExpression(node.child("initial"), env);
        Value function = functionValue(evaluateExpression(node.child("function"), env));
        for (Value element : array.values()) {
            tick();
            accumulator = applyFunction(function, accumulator, element);
        }
        return accumulator;
    }

    private static Value functionValue(Value value) {
        if (value instanceof Value.FunctionValue || value instanceof VmObject) return value;
        throw new RuntimeError("Expected function value");
    }

    private Value applyFunction(Value callable, Value... arguments) {
        if (!(callable instanceof Value.FunctionValue function)) return VmRuntime.call(callable, arguments);
        if (isUnbound(function.implementation)) {
            if (function.type.children("parameterTypes").size() != arguments.length) {
                throw new RuntimeError("Array operation function parameter count mismatch");
            }
            for (int i = 0; i < arguments.length; i++) checkType(function.type.children("parameterTypes").get(i), arguments[i], true);
            return invokeUnbound(function, Arrays.asList(arguments));
        }
        List<Node> params = function.implementation.children("params");
        if (params.size() != arguments.length) throw new RuntimeError("Array operation function parameter count mismatch");
        Environment local = new Environment(function.captured);
        for (int i = 0; i < arguments.length; i++) {
            checkType(function.type.children("parameterTypes").get(i), arguments[i], true);
            local.define(params.get(i), arguments[i]);
        }
        if (isNative(function.implementation)) return invokeNative(function.implementation, List.of(arguments));
        Value result;
        try {
            Node expression = function.implementation.child("expressionBody");
            if (expression != null) result = evaluateExpression(expression, local);
            else {
                executeBlock(function.implementation.child("body"), local);
                throw new RuntimeError("Function lambda completed without return");
            }
        } catch (ReturnSignal signal) { result = signal.value; }
        catch (LoopSignal signal) { throw new RuntimeError("Loop control outside function lambda"); }
        checkType(function.type.child("returnType"), result, true);
        return result;
    }

    /** Arrays stay immutable: each of these makes a new one. Only .ln programs have them. */
    private Value growArray(Node node, Environment env) {
        if ("late".equals(node.property("operator"))) {
            // written as a[i] = v
            int index = integer(evaluateExpression(node.child("index"), env));
            Value value = evaluateExpression(node.child("value"), env);
            Value.ArrayValue source = array(evaluateExpression(node.child("array"), env));
            if (index < 0 || index >= source.size()) throw new RuntimeError("Array index out of bounds: " + index);
            tick(source.size());
            return source.updated(index, value);
        }
        Value.ArrayValue source = array(evaluateExpression(node.child("array"), env));
        if ("ArrayConcat".equals(node.kind())) {
            Value.ArrayValue other = array(evaluateExpression(node.child("other"), env));
            if ((long) source.size() + other.size() > MAX_ARRAY) throw new RuntimeError("Array is too long");
            tick(source.size() + other.size());
            return Value.ArrayValue.concat(List.of(source, other));
        }
        if ("ArrayUpdated".equals(node.kind())) {
            int index = integer(evaluateExpression(node.child("index"), env));
            if (index < 0 || index >= source.size()) throw new RuntimeError("Array index out of bounds: " + index);
            Value value = evaluateExpression(node.child("value"), env);
            tick(source.size());
            return source.updated(index, value);
        }
        Value value = evaluateExpression(node.child("value"), env);
        if (source.size() >= MAX_ARRAY) throw new RuntimeError("Array is too long");
        tick();
        return source.append(value);
    }

    private Value sliceArray(Node node, Environment env) {
        List<Value> source = array(evaluateExpression(node.child("array"), env)).values();
        int start = integer(evaluateExpression(node.child("start"), env));
        int end = integer(evaluateExpression(node.child("end"), env));
        if (start < 0 || start > end || end > source.size()) {
            throw new RuntimeError("slice out of range: " + start + " to " + end);
        }
        for (int i = start; i < end; i += 16) tick();
        return new Value.ArrayValue(source.subList(start, end));
    }

    private Value indexInArray(Node node, Environment env) {
        Value.ArrayValue source = array(evaluateExpression(node.child("array"), env));
        return new Value.IntValue(position(source, evaluateExpression(node.child("value"), env)));
    }

    private Value reverseArray(Node node, Environment env) {
        Value.ArrayValue array = array(evaluateExpression(node.child("array"), env));
        tick(array.size());
        return array.reversed();
    }

    private static Node firstChild(Node node, String... roles) {
        for (String role : roles) if (node.child(role) != null) return node.child(role);
        throw new RuntimeError("Missing expression");
    }

    private static Value.ArrayValue array(Value value) {
        if (value instanceof Value.ArrayValue array) return array;
        throw new RuntimeError("Expected Array");
    }

    private static boolean composite(Value value) {
        return value instanceof Value.RecordValue || value instanceof Value.ObjectValue || value instanceof Value.EnumValue
                || value instanceof Value.NullValue absent
                && Set.of("RecordType", "ClassType", "InterfaceType", "EnumType").contains(absent.baseType().kind());
    }

    /** Records compare within one declaration, class instances among themselves; null for an absent interface value. */
    private static Object compositeKind(Value value) {
        if (value instanceof Value.RecordValue record) return record.declaration();
        if (value instanceof Value.ObjectValue) return "class";
        if (value instanceof Value.EnumValue constant) return constant.declaration();
        if (value instanceof Value.NullValue absent) {
            return switch (absent.baseType().kind()) {
                case "RecordType", "EnumType" -> absent.baseType().target();
                case "ClassType" -> "class";
                case "InterfaceType" -> null;
                default -> "scalar";
            };
        }
        return "scalar";
    }

    /** Records are equal by their fields, class instances only when they are the same object. */
    private boolean equalValues(Value left, Value right, int depth) {
        tick();
        if (depth > 64) throw new RuntimeError("Comparison nesting limit exceeded");
        if (left instanceof Value.NullValue || right instanceof Value.NullValue) {
            return left instanceof Value.NullValue && right instanceof Value.NullValue;
        }
        if (left instanceof Value.ObjectValue || right instanceof Value.ObjectValue) return left == right;
        if (left instanceof VmObject || right instanceof VmObject) return VmRuntime.equal(left, right);
        if (left instanceof Value.EnumValue a && right instanceof Value.EnumValue b) {
            return a.entry() == b.entry() && sameArguments(a.typeArguments(), b.typeArguments())
                    && equalElements(a.fields(), b.fields(), depth);
        }
        if (left instanceof Value.RecordValue a && right instanceof Value.RecordValue b) {
            return a.declaration() == b.declaration() && equalElements(a.fields(), b.fields(), depth);
        }
        if (left instanceof Value.ArrayValue a && right instanceof Value.ArrayValue b) {
            return equalElements(a.values(), b.values(), depth);
        }
        if (left instanceof Value.IntValue || left instanceof Value.StringValue || left instanceof Value.BoolValue
                || left instanceof Value.DoubleValue || left instanceof Value.LongValue) {
            return left.equals(right);
        }
        if (left.getClass() != right.getClass()) return false;
        throw new RuntimeError("Comparison does not support this kind of value");
    }

    private static boolean sameArguments(List<Node> left, List<Node> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) if (!ObjectSupport.sameType(left.get(i), right.get(i))) return false;
        return true;
    }

    private boolean equalElements(List<Value> left, List<Value> right, int depth) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) if (!equalValues(left.get(i), right.get(i), depth + 1)) return false;
        return true;
    }

    /** The scalar type a comparison operand has, whether or not its value is present. */
    private static String comparedType(Value value) {
        if (value instanceof Value.IntValue) return "IntType";
        if (value instanceof Value.StringValue) return "StringType";
        if (value instanceof Value.BoolValue) return "BoolType";
        if (value instanceof Value.DoubleValue) return "DoubleType";
        if (value instanceof Value.NullValue absent && Set.of("IntType", "StringType", "BoolType", "DoubleType").contains(absent.baseType().kind())) {
            return absent.baseType().kind();
        }
        throw new RuntimeError("Comparison supports Int, String and Bool values");
    }

    private Value comparison(Node node, Environment env) {
        Value left = evaluateExpression(node.child("left"), env);
        Value right = evaluateExpression(node.child("right"), env);
        String operator = operator(node);
        // .ln compares whole arrays element by element; its checker marks these with the result type
        if (node.child("resultType") != null
                && (left instanceof Value.ArrayValue || right instanceof Value.ArrayValue)) {
            return elementwise(left, right, operator);
        }
        if (composite(left) || composite(right)) {
            if (!operator.equals("==") && !operator.equals("!=")) {
                throw new RuntimeError("Ordering comparisons require non-null Int operands");
            }
            Object leftKind = compositeKind(left), rightKind = compositeKind(right);
            if (leftKind != null && rightKind != null && leftKind != rightKind) {
                throw new RuntimeError("Comparison operands must have the same type");
            }
            return new Value.BoolValue(operator.equals("==") == equalValues(left, right, 0));
        }
        if (left instanceof Value.NullValue || right instanceof Value.NullValue) {
            // two absent values are equal and an absent value differs from every present one
            if (!operator.equals("==") && !operator.equals("!=")) {
                throw new RuntimeError("Ordering comparisons require non-null Int operands");
            }
            if (!comparedType(left).equals(comparedType(right))) throw new RuntimeError("Comparison operands must have the same type");
            boolean equal = left instanceof Value.NullValue && right instanceof Value.NullValue;
            return new Value.BoolValue(operator.equals("==") == equal);
        }
        if (left instanceof Value.StringValue leftString && right instanceof Value.StringValue rightString) {
            // only .ln orders strings; its checker marks the comparison
            if (!operator.equals("==") && !operator.equals("!=") && node.property("textOrder") == null) {
                throw new RuntimeError("String comparison supports only == and !=");
            }
            int order = leftString.value().compareTo(rightString.value());
            return new Value.BoolValue(ordered(operator, order));
        }
        if (left instanceof Value.BoolValue leftBool && right instanceof Value.BoolValue rightBool) {
            if (!operator.equals("==") && !operator.equals("!=")) {
                throw new RuntimeError("Bool comparison supports only == and !=");
            }
            boolean equal = leftBool.value() == rightBool.value();
            return new Value.BoolValue(operator.equals("==") == equal);
        }
        if (left instanceof Value.DoubleValue a && right instanceof Value.DoubleValue b) {
            return new Value.BoolValue(ordered(operator, Double.compare(a.value(), b.value())));
        }
        if (left instanceof Value.LongValue a && right instanceof Value.LongValue b) {
            return new Value.BoolValue(ordered(operator, Long.compare(a.value(), b.value())));
        }
        return new Value.BoolValue(ordered(operator, Integer.compare(integer(left), integer(right))));
    }

    private static boolean ordered(String operator, int order) {
        return switch (operator) {
            case "==" -> order == 0;
            case "!=" -> order != 0;
            case "<" -> order < 0;
            case "<=" -> order <= 0;
            case ">" -> order > 0;
            case ">=" -> order >= 0;
            default -> throw new RuntimeError("Unknown comparison operator");
        };
    }

    private static String operator(Node node) {
        String operator = node.property("operator");
        if (operator == null) throw new RuntimeError("Missing operator");
        return operator;
    }

    private static int integer(Value value) {
        if (value instanceof Value.IntValue integer) return integer.value();
        throw new RuntimeError("Expected Int");
    }

    private static boolean bool(Value value) {
        if (value instanceof Value.BoolValue bool) return bool.value();
        throw new RuntimeError("Expected Bool");
    }

    private static Node resolveDeclaredType(Node type, Environment environment) {
        if (type == null) return null;
        validateTypeShape(type, 0);
        return containsTypeParameter(type, 0) ? environment.resolveType(type) : type;
    }

    private static boolean containsTypeParameter(Node type, int depth) {
        if (depth >= 128) throw new RuntimeError("Type nesting limit exceeded");
        return switch (type.kind()) {
            case "TypeParameterType" -> true;
            case "RecordType", "ClassType", "InterfaceType", "EnumType", "ResultType" -> type.children("typeArguments").stream().anyMatch(t -> containsTypeParameter(t, depth + 1));
            case "FunctionType" -> type.children("parameterTypes").stream().anyMatch(t -> containsTypeParameter(t, depth + 1))
                    || containsTypeParameter(type.child("returnType"), depth + 1);
            case "ArrayType" -> containsTypeParameter(typeChild(type), depth + 1);
            case "NullableType" -> containsTypeParameter(type.child("baseType"), depth + 1);
            default -> false;
        };
    }

    private static void checkType(Node type, Value value, boolean mandatory) {
        if (type == null && !mandatory) return;
        require(type, "type annotation");
        validateTypeShape(type, 0);
        boolean matches = switch (type.kind()) {
            case "AnyType" -> !(value instanceof Value.NullValue);
            case "FunctionType" -> value instanceof Value.FunctionValue function && TypeRelations.subtype(function.type, type);
            case "ClassType", "InterfaceType" -> ObjectSupport.matches(type, value);
            case "ResultType" -> value instanceof Value.ResultValue result && (type.children("typeArguments").isEmpty()
                    || matchesType(type.children("typeArguments").get(result.success() ? 0 : 1), result.value()));
            case "TaskType" -> value instanceof Value.TaskValue;
            case "IntType" -> value instanceof Value.IntValue;
            case "DoubleType" -> value instanceof Value.DoubleValue;
            case "LongType" -> value instanceof Value.LongValue;
            case "UnitType" -> value instanceof Value.UnitValue;
            case "IntRangeType" -> value instanceof Value.RangeValue;
            case "StringType" -> value instanceof Value.StringValue;
            case "BoolType" -> value instanceof Value.BoolValue;
            case "EnumType" -> value instanceof Value.EnumValue constant && constant.declaration() == type.target()
                    && sameArguments(constant.typeArguments(), type.children("typeArguments"));
            case "ArrayType" -> value instanceof Value.ArrayValue array
                    && array.conforms(typeChild(type), element -> matchesType(typeChild(type), element));
            case "RecordType" -> value instanceof Value.RecordValue record && record.declaration() == type.target()
                    && ObjectSupport.conforms(type.target(), record.typeArguments(), type.children("typeArguments"));
            case "NullableType" -> value instanceof Value.NullValue nullValue
                    ? "AnyType".equals(require(type.child("baseType"), "null base type").kind()) || TypeRelations.subtype(nullValue.baseType(), type.child("baseType"))
                    : matchesType(require(type.child("baseType"), "nullable base type"), value);
            default -> false;
        };
        if (!matches) throw new RuntimeError("Type mismatch: expected " + type.kind());
    }

    private static Node typeChild(Node type) {
        if (type.child("elementType") != null) return type.child("elementType");
        if (type.child("type") != null) return type.child("type");
        throw new RuntimeError("Missing array element type");
    }

    private static boolean matchesType(Node type, Value value) {
        validateTypeShape(type, 0);
        return switch (type.kind()) {
            case "AnyType" -> !(value instanceof Value.NullValue);
            case "FunctionType" -> value instanceof Value.FunctionValue function && TypeRelations.subtype(function.type, type);
            case "ClassType", "InterfaceType" -> ObjectSupport.matches(type, value);
            case "ResultType" -> value instanceof Value.ResultValue result && (type.children("typeArguments").isEmpty()
                    || matchesType(type.children("typeArguments").get(result.success() ? 0 : 1), result.value()));
            case "TaskType" -> value instanceof Value.TaskValue;
            case "IntType" -> value instanceof Value.IntValue;
            case "DoubleType" -> value instanceof Value.DoubleValue;
            case "LongType" -> value instanceof Value.LongValue;
            case "UnitType" -> value instanceof Value.UnitValue;
            case "IntRangeType" -> value instanceof Value.RangeValue;
            case "StringType" -> value instanceof Value.StringValue;
            case "BoolType" -> value instanceof Value.BoolValue;
            case "EnumType" -> value instanceof Value.EnumValue constant && constant.declaration() == type.target()
                    && sameArguments(constant.typeArguments(), type.children("typeArguments"));
            case "ArrayType" -> value instanceof Value.ArrayValue array
                    && array.conforms(typeChild(type), element -> matchesType(typeChild(type), element));
            case "RecordType" -> value instanceof Value.RecordValue record && record.declaration() == type.target()
                    && ObjectSupport.conforms(type.target(), record.typeArguments(), type.children("typeArguments"));
            case "NullableType" -> value instanceof Value.NullValue nullValue
                    ? "AnyType".equals(require(type.child("baseType"), "null base type").kind()) || TypeRelations.subtype(nullValue.baseType(), type.child("baseType"))
                    : matchesType(require(type.child("baseType"), "nullable base type"), value);
            default -> false;
        };
    }

    private static void validateTypeShape(Node type, int depth) {
        require(type, "type annotation");
        if (depth >= 128) throw new RuntimeError("Type nesting limit exceeded");
        if ("NullableType".equals(type.kind())) {
            Node base = require(type.child("baseType"), "null base type");
            if ("NullableType".equals(base.kind())) throw new RuntimeError("Repeated nullable wrapper is not supported");
            validateTypeShape(base, depth + 1);
        } else if ("ArrayType".equals(type.kind())) {
            validateTypeShape(typeChild(type), depth + 1);
        } else if (("RecordType".equals(type.kind()) || "ClassType".equals(type.kind()) || "InterfaceType".equals(type.kind())
                || "EnumType".equals(type.kind())) && type.target() != null) {
            if (type.target().children("typeParameters").size() != type.children("typeArguments").size()) {
                throw new RuntimeError("Type argument count mismatch");
            }
            for (Node argument : type.children("typeArguments")) validateTypeShape(argument, depth + 1);
        } else if ("ResultType".equals(type.kind())) {
            List<Node> arguments = type.children("typeArguments");
            if (!arguments.isEmpty() && arguments.size() != 2) throw new RuntimeError("Result takes a value type and an error type");
            for (Node argument : arguments) validateTypeShape(argument, depth + 1);
        } else if ("FunctionType".equals(type.kind())) {
            for (Node parameter : type.children("parameterTypes")) validateTypeShape(parameter, depth + 1);
            validateTypeShape(type.child("returnType"), depth + 1);
        }
    }

    private static boolean sameType(Node left, Node right) {
        require(left, "nullable base type");
        require(right, "null base type");
        if (!left.kind().equals(right.kind())) return false;
        return switch (left.kind()) {
            case "IntType", "IntRangeType", "StringType", "BoolType", "AnyType", "DoubleType", "UnitType" -> true;
            case "TaskType", "NothingType" -> true;
            case "ResultType" -> ObjectSupport.sameType(left, right);
            case "FunctionType" -> ObjectSupport.sameType(left, right);
            case "ClassType", "RecordType", "InterfaceType" -> ObjectSupport.sameType(left, right);
            case "EnumType" -> ObjectSupport.sameType(left, right);
            case "ArrayType" -> sameType(typeChild(left), typeChild(right));
            case "NullableType" -> sameType(left.child("baseType"), right.child("baseType"));
            default -> false;
        };
    }

    private static Node require(Node node, String role) {
        if (node == null) throw new RuntimeError("Missing " + role);
        return node;
    }

    private static final class ReturnSignal extends RuntimeException {
        private final Value value;

        private ReturnSignal(Value value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    private static final class LoopSignal extends RuntimeException {
        private final boolean breaking;
        /** How many loops around the innermost one it leaves too. */
        private final int out;

        private LoopSignal(boolean breaking, int out) {
            super(null, null, false, false);
            this.breaking = breaking;
            this.out = out;
        }

        /** Whether the loop that it has reached ends; it goes on to the next one if it is meant for that. */
        private boolean ends() {
            if (out > 0) throw new LoopSignal(breaking, out - 1);
            return breaking;
        }
    }
}
