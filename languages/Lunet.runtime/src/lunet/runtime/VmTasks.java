package lunet.runtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 命令列で動くプログラムの async／await／taskScope です。タスクは、開始時に捕捉した値とグローバル変数の複写だけを使います。
 * 結果も複写して受け取るので、スレッドの間で共有するのはタスクそのものと出力だけです。
 */
final class VmTasks {
    static final int LIMIT = 32, WORKERS = 4;

    /** One way of running instructions, with the global variables of one thread. */
    interface Engine {
        /** The same for another thread, with its own copy of the global variables. */
        Engine fork(Copier copier);
        /** A new object with the same fields that belongs to this engine. */
        VmObject duplicate(VmObject object);
        /** What the generated code asks for its variables. */
        Object globals();
        RuntimeError locate(Throwable problem);
    }

    /** Every thread that runs a program with tasks. */
    static final class Worker extends Thread {
        private final VmTasks tasks;
        Engine engine;
        Object globals;
        /** null for the program itself. */
        private AtomicBoolean cancelled;
        /** How many deferred blocks are running, during which a cancellation waits. */
        private int quiet;
        private Map<Value.TaskValue, Value> results = new IdentityHashMap<>();

        private Worker(VmTasks tasks, Runnable body) {
            super(null, body, "lunet", Interpreter.DEEP_STACK);
            this.tasks = tasks;
            setDaemon(true);
        }

        private void enter(Engine next) {
            engine = next;
            globals = next.globals();
        }
    }

    private final ExecutorService executor = Executors.newFixedThreadPool(WORKERS, body -> new Worker(this, body));
    private final List<Value.TaskValue> started = new ArrayList<>();
    private final boolean polled;

    private VmTasks(boolean polled) { this.polled = polled; }

    static Worker current() { return (Worker) Thread.currentThread(); }

    static void run(VmProgram program, Engine engine, Runnable main) {
        VmTasks tasks = new VmTasks(program.calls("poll"));
        var run = new FutureTask<Void>(() -> {
            current().enter(engine);
            tasks.runAll(main);
            return null;
        });
        new Worker(tasks, run).start();
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    run.get();
                    return;
                } catch (InterruptedException ignored) {
                    interrupted = true;
                } catch (ExecutionException failure) {
                    if (failure.getCause() instanceof RuntimeException error) throw error;
                    if (failure.getCause() instanceof Error error) throw error;
                    throw new IllegalStateException(failure.getCause());
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void runAll(Runnable main) {
        try {
            try {
                main.run();
            } catch (RuntimeException | StackOverflowError problem) {
                for (Value.TaskValue task : started) task.cancelled.set(true);
                // a program that never looks whether it is cancelled is not waited for
                if (polled) join(0, true);
                throw problem instanceof RuntimeException error ? error : new RuntimeError("Evaluation depth limit exceeded");
            }
            join(0, false);
        } finally {
            executor.shutdown();
        }
    }

    static Value start(Value function) {
        Worker me = current();
        if (me.cancelled != null) throw new RuntimeError("Nested async is not supported");
        return me.tasks.begin(me, (VmObject) function);
    }

    private Value begin(Worker me, VmObject function) {
        if (started.size() >= LIMIT) throw new RuntimeError("Task limit exceeded (" + LIMIT + ")");
        Copier copier = new Copier();
        Engine engine = me.engine.fork(copier);
        copier.engine = engine;
        VmObject body = (VmObject) copier.copy(function);
        copier.finish();
        Value.TaskValue task = new Value.TaskValue();
        task.future = executor.submit(() -> {
            Worker worker = current();
            worker.enter(engine);
            worker.cancelled = task.cancelled;
            worker.quiet = 0;
            worker.results = new IdentityHashMap<>();
            try {
                return body.call0();
            } catch (RuntimeException | StackOverflowError | OutOfMemoryError problem) {
                throw engine.locate(problem);
            }
        });
        started.add(task);
        return task;
    }

    private static Value.TaskValue task(Value value) {
        if (value instanceof Value.TaskValue task) return task;
        throw new RuntimeError("Expected Task");
    }

    static Value await(Value value) {
        Value.TaskValue task = task(value);
        Worker me = current();
        Value result = task.await(), known = me.results.get(task);
        if (known != null) return known;
        Copier copier = new Copier();
        copier.engine = me.engine;
        known = copier.copy(result);
        copier.finish();
        me.results.put(task, known);
        return known;
    }

    static void cancel(Value value) { task(value).cancelled.set(true); }

    static int count() { return current().tasks.started.size(); }

    /** Waits for the tasks from the given one on. The first failure that nobody has seen stops the others. */
    static void joinFrom(int first, boolean failing) { current().tasks.join(first, failing); }

    private void join(int first, boolean failing) {
        // tasks start none themselves, so a scope in one has none to wait for
        if (current().cancelled != null) return;
        RuntimeException pending = null;
        if (failing) for (int i = first; i < started.size(); i++) started.get(i).cancelled.set(true);
        for (int i = first; i < started.size(); i++) {
            Value.TaskValue task = started.get(i);
            boolean observed = task.observed;
            try {
                task.join();
            } catch (RuntimeException failure) {
                if (failing || observed || task.cancelled.get()) continue;
                if (pending == null) pending = failure;
                // without a look at the cancellation the others might never end
                if (!polled) break;
                for (int k = i + 1; k < started.size(); k++) started.get(k).cancelled.set(true);
            }
        }
        if (pending != null) throw pending;
    }

    static void poll() {
        Worker me = current();
        if (me.cancelled != null && me.quiet == 0 && me.cancelled.get()) throw new RuntimeError("Task cancelled");
    }

    static void quiet(int change) { current().quiet += change; }

    /** Copies values with everything they lead to, and keeps what was shared between them shared. */
    static final class Copier {
        Engine engine;
        private final Map<Value, Value> copies = new IdentityHashMap<>();
        private final Deque<Value> open = new ArrayDeque<>();

        Value copy(Value value) {
            if (!(value instanceof VmObject || value instanceof VmObject.Cell || value instanceof Value.ArrayValue
                    || value instanceof Value.ResultValue)) return value;
            Value known = copies.get(value);
            if (known != null) return known;
            Value result;
            if (value instanceof VmObject object) result = engine.duplicate(object);
            else if (value instanceof VmObject.Cell cell) {
                VmObject.Cell other = new VmObject.Cell();
                other.i = cell.i;
                other.d = cell.d;
                other.r = cell.r;
                result = other;
            } else if (value instanceof Value.ResultValue outcome) {
                result = new Value.ResultValue(outcome.success(), copy(outcome.value()));
                copies.put(value, result);
                return result;
            } else {
                Value.ArrayValue array = (Value.ArrayValue) value;
                int n = array.size;
                result = Value.ArrayValue.prefix(array.ints == null ? null : java.util.Arrays.copyOf(array.ints, n),
                        array.doubles == null ? null : java.util.Arrays.copyOf(array.doubles, n),
                        array.items == null ? null : java.util.Arrays.copyOf(array.items, n), n);
            }
            copies.put(value, result);
            open.add(result);
            return result;
        }

        /** Copies what the copies still refer to. */
        void finish() {
            for (Value next = open.poll(); next != null; next = open.poll()) {
                if (next instanceof VmObject object) {
                    String fields = object.type.fields;
                    for (int i = 0; i < fields.length(); i++) if (fields.charAt(i) == 'R') object.set(i, copy(object.field(i)));
                } else if (next instanceof VmObject.Cell cell) cell.r = copy(cell.r);
                else {
                    Value[] items = ((Value.ArrayValue) next).items;
                    if (items != null) for (int i = 0; i < items.length; i++) items[i] = copy(items[i]);
                }
            }
        }
    }
}
