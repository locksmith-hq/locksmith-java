package com.withlocksmith.sdk;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a list.
 *
 * @param items the items
 * @param next the cursor of the next page; null on the last one
 */
public record Page<T>(
        @JsonProperty("items") List<T> items, @JsonProperty("next") @Nullable String next) {}
