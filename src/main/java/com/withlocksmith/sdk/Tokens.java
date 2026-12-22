package com.withlocksmith.sdk;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** Keeps an agent token fresh. Callers that need one at the same time share one exchange. */
final class Tokens {
    /** A token with less than this left is exchanged again before use. */
    private static final Duration MARGIN = Duration.ofSeconds(60);

    private final Supplier<Minted> exchange;
    private final Clock clock;
    private final Duration timeout;
    private final Object lock = new Object();
    private @Nullable Token current;
    private @Nullable CompletableFuture<Token> running;

    Tokens(Supplier<Minted> exchange, Clock clock, Duration timeout) {
        this.exchange = exchange;
        this.clock = clock;
        this.timeout = timeout;
    }

    /** What an exchange gives. */
    record Minted(String token, long expiresIn) {}

    /** A token in use; compared by identity. */
    static final class Token {
        final String value;
        private final Instant refreshAt;

        Token(String value, Instant refreshAt) {
            this.value = value;
            this.refreshAt = refreshAt;
        }
    }

    /**
     * The current token, or the result of one exchange. The exchange has a thread of its own, so
     * interrupting one caller does not stop it for the others.
     */
    Token get() {
        CompletableFuture<Token> shared;
        synchronized (lock) {
            if (current != null && clock.instant().isBefore(current.refreshAt)) {
                return current;
            }
            if (running == null) {
                running = start();
            }
            shared = running;
        }
        try {
            return shared.get();
        } catch (InterruptedException e) {
            throw Transport.interrupted(e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof TimeoutException cause) {
                throw new LocksmithException("The token exchange did not finish in time", cause);
            }
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException("The token exchange failed.", e.getCause());
        }
    }

    /** Drops a token the gateway refused, unless a newer one took its place. */
    void refused(Token token) {
        synchronized (lock) {
            if (current == token) {
                current = null;
            }
        }
    }

    private CompletableFuture<Token> start() {
        // The token's life counts from before the exchange, on this machine's clock: expires_at is
        // the server's, which may disagree.
        Instant start = clock.instant();
        var minted = new CompletableFuture<Minted>();
        var thread =
                new Thread(
                        () -> {
                            try {
                                minted.complete(exchange.get());
                            } catch (Throwable e) {
                                minted.completeExceptionally(e);
                            }
                        },
                        "locksmith-token-exchange");
        thread.setDaemon(true);
        var result = new CompletableFuture<Token>();
        minted.orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS)
                .whenComplete((fresh, error) -> {
                    if (error != null) {
                        thread.interrupt();
                        finish(null);
                        result.completeExceptionally(error);
                        return;
                    }
                    // One that is already due is still used by the calls that waited.
                    Instant refreshAt = start.plusSeconds(fresh.expiresIn()).minus(MARGIN);
                    var token = new Token(fresh.token(), refreshAt);
                    finish(token);
                    result.complete(token);
                });
        thread.start();
        return result;
    }

    private void finish(@Nullable Token fresh) {
        synchronized (lock) {
            running = null;
            if (fresh != null) {
                current = fresh;
            }
        }
    }
}
