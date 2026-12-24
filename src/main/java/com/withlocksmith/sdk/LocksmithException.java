package com.withlocksmith.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * A Locksmith API answered with an error or with something the SDK could not read, or could not be
 * reached ({@link #status()} is then 0). Its text never contains a credential. The SDK retries
 * nothing.
 */
public final class LocksmithException extends RuntimeException {
    private static final long serialVersionUID = 1;
    private static final int MAX_FIELD_LENGTH = 500;

    private final int status;
    private final @Nullable String title;
    private final @Nullable String detail;
    private final @Nullable String error;
    private final @Nullable String reason;
    private final @Nullable String requestId;

    LocksmithException(String message, int status) {
        this(message, status, null, null, null, null, null);
    }

    LocksmithException(String message, Throwable cause) {
        this(message, 0, null, null, null, null, null);
        initCause(cause);
    }

    private LocksmithException(
            String message,
            int status,
            @Nullable String title,
            @Nullable String detail,
            @Nullable String error,
            @Nullable String reason,
            @Nullable String requestId) {
        super(message);
        this.status = status;
        this.title = title;
        this.detail = detail;
        this.error = error;
        this.reason = reason;
        this.requestId = requestId;
    }

    /** The HTTP status, or 0 when there was no answer. */
    public int status() {
        return status;
    }

    /** Whether the call took longer than the client's timeout. */
    public boolean isTimeout() {
        return getCause() instanceof TimeoutException;
    }

    /** From the control plane: the problem's title. */
    public @Nullable String title() {
        return title;
    }

    /**
     * The problem's detail (control plane), the gateway's explanation of a refusal, or an OAuth
     * error description.
     */
    public @Nullable String detail() {
        return detail;
    }

    /** From the gateway: the error's name, such as {@code no_grant}. */
    public @Nullable String error() {
        return error;
    }

    /** From the gateway, for {@code bad_request}: which check failed. */
    public @Nullable String reason() {
        return reason;
    }

    /** From the gateway: the request's id, for support and the audit log. */
    public @Nullable String requestId() {
        return requestId;
    }

    /**
     * Reads an error answer. Only known fields are used, each is shortened, and the credential the
     * call carried is taken out in case the server echoes it.
     */
    static LocksmithException of(String api, int status, byte[] body, @Nullable String held) {
        JsonNode root;
        try {
            root = Json.MAPPER.readTree(body);
        } catch (IOException e) {
            root = Json.MAPPER.missingNode(); // Not JSON: the status says it all.
        }
        String title = field(root, "title", held);
        String detail = field(root, "detail", held);
        if (detail == null) {
            detail = field(root, "error_description", held);
        }
        if (detail == null) {
            detail = field(root, "message", held);
        }
        String error = field(root, "error", held);
        String reason = field(root, "reason", held);
        String requestId = field(root, "request_id", held);

        var message = new StringBuilder("Locksmith " + api + " returned HTTP " + status);
        if (title != null) {
            message.append(' ').append(title);
        }
        if (error != null) {
            message.append(" (").append(error).append(')');
        }
        if (reason != null) {
            message.append(", reason ").append(reason);
        }
        if (detail != null) {
            message.append(": ").append(detail);
        }
        if (requestId != null) {
            message.append(" [request ").append(requestId).append(']');
        }
        return new LocksmithException(
                message.toString(), status, title, detail, error, reason, requestId);
    }

    private static @Nullable String field(JsonNode root, String name, @Nullable String held) {
        String text = root.path(name).textValue();
        if (text == null || text.isEmpty()) {
            return null;
        }
        if (held != null) {
            text = text.replace(held, SecretString.REDACTED);
        }
        return text.length() > MAX_FIELD_LENGTH
                ? text.substring(0, MAX_FIELD_LENGTH) + "..."
                : text;
    }
}
