package com.withlocksmith.sdk;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The upstream's answer, with secrets taken out by the gateway. An error status is data here, not
 * an exception.
 *
 * @param status the upstream's HTTP status
 * @param headers the upstream's headers, in order
 * @param body the body
 */
public record RelayResponse(int status, List<Map.Entry<String, String>> headers, byte[] body) {
    /** Whether the status is 2xx. */
    public boolean isSuccess() {
        return status / 100 == 2;
    }

    /** The first header with this name, in any case. */
    public Optional<String> header(String name) {
        return headers.stream()
                .filter(header -> header.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue)
                .findFirst();
    }

    /** The body as UTF-8 text. */
    public String text() {
        return new String(body, StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return "RelayResponse[status=%d, headers=%d, body=%d bytes]"
                .formatted(status, headers.size(), body.length);
    }
}
