package lunet.runtime;

import java.util.List;

/**
 * One explicitly registered host function. A Lunet function declaration reaches it only through
 * the {@code symbol} of a {@code NativeFunctionDeclaration}; the runtime never looks anything up by reflection.
 */
public interface NativeFunction {
    /** Unique dotted name such as {@code math.max}. */
    String symbol();

    /** Types of the parameters: {@code Int}, {@code String}, {@code Bool} or {@code Array<T>} of those. */
    List<String> parameterTypes();

    /** Type of the result, from the same set. */
    String returnType();

    /** Arguments are already checked against {@link #parameterTypes()}; failures are {@link RuntimeError}s. */
    Value call(List<Value> arguments);
}
