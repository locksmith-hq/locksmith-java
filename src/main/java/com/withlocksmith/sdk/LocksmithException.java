package com.withlocksmith.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private static final Set<String> EXPLANATIONS = Set.of("error_description", "message");

    /** What is read from an error's body, in order: the first explanation found is the detail. */
    private static final List<String> FIELDS =
            List.of(
                    "title",
                    "detail",
                    "error_description",
                    "message",
                    "error",
                    "reason",
                    "request_id",
                    "approval_id",
                    "approval_url");

    private final int status;
    private final @Nullable String title;
    private final @Nullable String detail;
    private final @Nullable String error;
    private final @Nullable String reason;
    private final @Nullable String requestId;
    private final @Nullable String approvalId;
    private final @Nullable String approvalUrl;

    LocksmithException(String message, int status) {
        this(message, status, Map.of());
    }

    LocksmithException(String message, Throwable cause) {
        this(message, 0);
        initCause(cause);
    }

    /** An error with the fields of the answer's body, by their names there. */
    private LocksmithException(String message, int status, Map<String, String> fields) {
        super(message);
        this.status = status;
        this.title = fields.get("title");
        this.detail = fields.get("detail");
        this.error = fields.get("error");
        this.reason = fields.get("reason");
        this.requestId = fields.get("request_id");
        this.approvalId = fields.get("approval_id");
        this.approvalUrl = fields.get("approval_url");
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
     * From the gateway, for {@code approval_required}: the approval a person must give first. Ask
     * about it with {@link LocksmithAgent#approvalStatus}.
     */
    public @Nullable String approvalId() {
        return approvalId;
    }

    /** From the gateway, for {@code approval_required}: the page where a person gives it. */
    public @Nullable String approvalUrl() {
        return approvalUrl;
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
        Map<String, String> fields = new HashMap<>();
        for (String name : FIELDS) {
            String text = field(root, name, held);
            if (text != null) {
                // An OAuth error and the gateway have their own names for the explanation.
                fields.putIfAbsent(EXPLANATIONS.contains(name) ? "detail" : name, text);
            }
        }

        var message = new StringBuilder("Locksmith " + api + " returned HTTP " + status);
        append(message, " ", fields.get("title"), "");
        append(message, " (", fields.get("error"), ")");
        append(message, ", reason ", fields.get("reason"), "");
        append(message, ": ", fields.get("detail"), "");
        append(message, " [request ", fields.get("request_id"), "]");
        return new LocksmithException(message.toString(), status, fields);
    }

    private static void append(
            StringBuilder message, String before, @Nullable String field, String after) {
        if (field != null) {
            message.append(before).append(field).append(after);
        }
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
