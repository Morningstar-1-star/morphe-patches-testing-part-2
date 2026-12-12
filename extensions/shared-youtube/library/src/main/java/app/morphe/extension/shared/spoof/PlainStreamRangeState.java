/*
 * Copyright 2026 Morphe.
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to this code.
 */

package app.morphe.extension.shared.spoof;

import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Tracks {@code PriorityDataSource} open markers with exit cleanup + TTL expiration,
 * and tracks per-{@code CronetDataSource} deferred limited-range exhaustion so the final
 * read chunk returns its {@code bytesRead} before throwing {@code PriorityTooLowException}.
 */
public final class PlainStreamRangeState {

    /** Auto-expire orphan open state if an uncaught exception skips the exit hook. */
    public static final long PRIORITY_OPEN_TTL_MS = 5_000L;

    private final ThreadLocal<Long> priorityOpenTimestampMs = new ThreadLocal<>();
    private final Set<Object> limitedDataSources =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<Object> exhaustedLimitedDataSources =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    public void markPriorityDataSourceOpen(long nowMs) {
        priorityOpenTimestampMs.set(nowMs);
    }

    public void clearPriorityDataSourceOpen() {
        priorityOpenTimestampMs.remove();
    }

    public boolean consumePriorityDataSourceOpen(long nowMs) {
        Long openedAt = priorityOpenTimestampMs.get();
        priorityOpenTimestampMs.remove();
        return openedAt != null && nowMs - openedAt <= PRIORITY_OPEN_TTL_MS && nowMs >= openedAt;
    }

    public void markDataSourceLimited(@Nullable Object dataSource) {
        if (dataSource != null) {
            limitedDataSources.add(dataSource);
        }
    }

    public boolean consumeDataSourceLimited(@Nullable Object dataSource) {
        return dataSource != null && limitedDataSources.remove(dataSource);
    }

    public void markLimitedRangeExhausted(@Nullable Object dataSource) {
        if (dataSource != null) {
            exhaustedLimitedDataSources.add(dataSource);
        }
    }

    public boolean consumeLimitedRangeExhausted(@Nullable Object dataSource) {
        return dataSource != null && exhaustedLimitedDataSources.remove(dataSource);
    }
}
