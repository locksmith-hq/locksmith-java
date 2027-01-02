package com.withlocksmith.sdk;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;

/** Sends calls to one API: no redirects, a time limit on the whole answer, errors as exceptions. */
final class Transport {
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    private final String api;
    private final String baseUrl;
    private final HttpClient http;
    private final Duration timeout;

    Transport(String api, URI baseUrl, HttpClient http, Duration timeout) {
        this.api = api;
        this.baseUrl = baseUrl.toString().replaceAll("/+$", "");
        this.http = http;
        this.timeout = timeout;
    }

    URI uri(String pathAndQuery) {
        return URI.create(baseUrl + pathAndQuery);
    }

    /**
     * Sends a call and returns the body of its 2xx answer.
     *
     * @param token the bearer token, if any
     * @param held the credential to keep out of an error, whether it is the token or in the body
     */
    byte[] send(Call call, String accept, @Nullable String token, @Nullable String held) {
        return send(call, accept, token, held, null);
    }

    byte[] send(
            Call call,
            String accept,
            @Nullable String token,
            @Nullable String held,
            @Nullable String orgId) {
        var request = HttpRequest.newBuilder(uri(call.path + call.query)).header("Accept", accept);
        if (call.body == null) {
            request.method(call.method, HttpRequest.BodyPublishers.noBody());
        } else {
            request.method(call.method, HttpRequest.BodyPublishers.ofByteArray(call.body));
            request.header("Content-Type", call.contentType);
        }
        if (token != null) {
            request.header("Authorization", bearer(token));
        }
        if (orgId != null) {
            request.header("X-Locksmith-Org", orgId);
        }

        HttpResponse<byte[]> response = await(request.build(), timeout.plus(call.wait));
        if (response.statusCode() / 100 != 2) {
            throw LocksmithException.of(api, response.statusCode(), response.body(), held);
        }
        return response.body();
    }

    /** The JDK refuses a header with a line break and quotes it, so check it here first. */
    static String bearer(String token) {
        if (!token.chars().allMatch(c -> c > ' ' && c < 0x7f)) {
            throw new IllegalArgumentException("The token has characters a header cannot carry.");
        }
        return "Bearer " + token;
    }

    /** {@link HttpRequest.Builder#timeout} stops at the headers; this covers the body as well. */
    private HttpResponse<byte[]> await(HttpRequest request, Duration limit) {
        CompletableFuture<HttpResponse<byte[]>> answer =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return answer.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            answer.cancel(true);
            throw new LocksmithException("Locksmith " + api + " did not answer in time", e);
        } catch (InterruptedException e) {
            answer.cancel(true);
            throw interrupted(e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException cause) {
                throw new LocksmithException("Locksmith " + api + " could not be reached", cause);
            }
            throw new IllegalStateException("The HTTP client failed.", e.getCause());
        }
    }

    static LocksmithException interrupted(InterruptedException cause) {
        Thread.currentThread().interrupt();
        return new LocksmithException("The call was interrupted", cause);
    }

    /** The caller's HTTP client, or a new one. It must not follow redirects. */
    static HttpClient client(@Nullable HttpClient given) {
        if (given == null) {
            return HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .connectTimeout(DEFAULT_TIMEOUT)
                    .build();
        }
        if (given.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException(
                    "The HTTP client follows redirects, which could send a credential to another"
                            + " address. Build it with Redirect.NEVER.");
        }
        return given;
    }

    static URI baseUrl(@Nullable URI url, String name) {
        if (url == null
                || url.getHost() == null
                || !("https".equalsIgnoreCase(url.getScheme())
                        || "http".equalsIgnoreCase(url.getScheme()))) {
            throw new IllegalArgumentException(name + " must be an absolute http or https URL.");
        }
        return url;
    }

    static Duration timeout(Duration timeout) {
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("The timeout must be positive.");
        }
        return timeout;
    }

    static String notEmpty(String value, String name) {
        if (value.isEmpty()) {
            throw new IllegalArgumentException("The " + name + " is empty.");
        }
        return value;
    }
}
