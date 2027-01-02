package com.withlocksmith.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/** One request to an API, before the base URL and the credential are added. */
final class Call {
    final String method;
    final StringJoiner query = new StringJoiner("&", "?", "").setEmptyValue("");
    final String path;
    byte @Nullable [] body;
    @Nullable String contentType;
    boolean anonymous;

    /** How long the API may hold the answer back, on top of the client's timeout. */
    Duration wait = Duration.ZERO;

    Call(String method, String path) {
        this.method = method;
        this.path = path;
    }

    /** Adds a query parameter, unless it is null. */
    Call query(String name, @Nullable Object value) {
        if (value != null) {
            query.add(encode(name) + "=" + encode(value.toString()));
        }
        return this;
    }

    Call json(@Nullable Object value) {
        if (value != null) {
            body = Json.write(value);
            contentType = "application/json";
        }
        return this;
    }

    Call form(@Nullable Object value) {
        if (value != null) {
            var fields = new StringJoiner("&");
            JsonNode tree = Json.MAPPER.valueToTree(value);
            for (var field : tree.properties()) {
                if (!field.getValue().isNull()) {
                    fields.add(encode(field.getKey()) + "=" + encode(field.getValue().asText()));
                }
            }
            body = fields.toString().getBytes(StandardCharsets.UTF_8);
            contentType = "application/x-www-form-urlencoded";
        }
        return this;
    }

    /** Sends no credential. */
    Call anonymous() {
        anonymous = true;
        return this;
    }

    /** One path segment. An empty or dot segment would name another resource, so it is refused. */
    static String segment(Object value) {
        String text = value.toString();
        if (text.isEmpty() || text.equals(".") || text.equals("..")) {
            throw new IllegalArgumentException("An id must not be empty, \".\" or \"..\".");
        }
        return encode(text);
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
