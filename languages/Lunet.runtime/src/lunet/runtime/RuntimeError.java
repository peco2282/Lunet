package lunet.runtime;

public final class RuntimeError extends RuntimeException {
    public RuntimeError(String message) {
        super(message);
    }

    private String location;

    /** Where in the program evaluation stopped, outermost first; null when no statement was running. */
    public String location() { return location; }

    /** The message, followed by the location when one is known. */
    public String describe() { return location == null ? getMessage() : getMessage() + "\n  at " + location; }

    /** The innermost place wins, so callers further out leave it alone. */
    void locate(String place) { if (location == null) location = place; }
}