package io.flowforge.worker;

/** The task failed in a way that a retry cannot fix, such as invalid configuration. */
public class PermanentTaskException extends Exception {

    public PermanentTaskException(String message) {
        super(message);
    }

    public PermanentTaskException(String message, Throwable cause) {
        super(message, cause);
    }
}
