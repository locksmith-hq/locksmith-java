package com.withlocksmith.sdk;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.jspecify.annotations.Nullable;

/** Walks the pages of a list operation. */
public final class Paging {
    private Paging() {}

    /**
     * Every item of every page, fetched as the stream is read:
     *
     * <pre>{@code
     * Paging.stream(cursor -> client.listAgents(
     *         ListAgentsQuery.builder().cursor(cursor).build()))
     * }</pre>
     *
     * A server that repeats a cursor raises a {@link LocksmithException}.
     *
     * @param fetch gets the page at a cursor; the first cursor is null
     */
    public static <T> Stream<T> stream(Function<@Nullable String, Page<T>> fetch) {
        var items =
                Spliterators.spliteratorUnknownSize(
                        new Pages<>(fetch), Spliterator.ORDERED | Spliterator.NONNULL);
        return StreamSupport.stream(items, false);
    }

    private static final class Pages<T> implements Iterator<T> {
        private final Function<@Nullable String, Page<T>> fetch;
        private final Set<String> seen = new HashSet<>();
        private final Deque<T> ready = new ArrayDeque<>();
        private @Nullable String cursor;
        private boolean last;

        Pages(Function<@Nullable String, Page<T>> fetch) {
            this.fetch = fetch;
        }

        @Override
        public boolean hasNext() {
            while (ready.isEmpty() && !last) {
                Page<T> page = fetch.apply(cursor);
                ready.addAll(page.items());
                cursor = page.next();
                last = cursor == null || cursor.isEmpty();
                if (!last && !seen.add(cursor)) {
                    throw new LocksmithException(
                            "Locksmith control plane returned a cursor it already gave", 200);
                }
            }
            return !ready.isEmpty();
        }

        @Override
        public T next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            return ready.remove();
        }
    }
}
