package dev.friendai.agent.llm.model;

/** A failed LLM call. The message never contains the API key. */
public final class LlmException extends RuntimeException {
    private final LlmErrorKind kind;
    private final int httpStatus;
    /** The provider's machine-readable error code or type, empty when it did not say. */
    private final String errorCode;

    public LlmException(LlmErrorKind kind, String message, int httpStatus, String errorCode) {
        super(message);
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.errorCode = errorCode == null ? "" : errorCode;
    }

    public LlmException(LlmErrorKind kind, String message, int httpStatus) {
        this(kind, message, httpStatus, "");
    }

    public LlmException(LlmErrorKind kind, String message) {
        this(kind, message, -1, "");
    }

    public LlmErrorKind kind() {
        return kind;
    }

    /** The HTTP status, or -1 if the failure was not an HTTP response. */
    public int httpStatus() {
        return httpStatus;
    }

    /** The provider's machine-readable error code or type, empty when absent. */
    public String errorCode() {
        return errorCode;
    }
}
