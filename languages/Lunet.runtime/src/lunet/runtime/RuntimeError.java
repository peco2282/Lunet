package lunet.runtime;

public final class RuntimeError extends RuntimeException {
    public RuntimeError(String message) {
        super(message);
    }
}