package com.selfheal.orchestrator.platform;

/** A command to the container platform failed, for example because the socket proxy is down (BP-15). */
public class PlatformException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;

    public PlatformException(String message) {
        this(message, 0, null);
    }

    public PlatformException(String message, Throwable cause) {
        this(message, 0, cause);
    }

    public PlatformException(String message, int status, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    /** The HTTP status from the platform, or 0 when there was no answer. */
    public int status() {
        return status;
    }

    public boolean notFound() {
        return status == 404;
    }
}
