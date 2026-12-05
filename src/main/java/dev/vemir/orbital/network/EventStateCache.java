package dev.vemir.orbital.network;

/**
 * Client-side snapshot of the latest server-authoritative event state.
 * Deliberately contains no client-rendering classes so this cache is safe to load on a dedicated server.
 */
public final class EventStateCache {
    private static volatile EventSyncPayload current;
    private static volatile EventSyncPayload latest;

    private EventStateCache() {}

    public static void accept(EventSyncPayload payload) {
        latest = payload;
        current = payload.active() ? payload : null;
    }

    public static EventSyncPayload current() {
        return current;
    }

    /** Includes stop packets, allowing client renderers to release retained event visuals. */
    public static EventSyncPayload latest() {
        return latest;
    }

    public static void clear() {
        current = null;
        latest = null;
    }
}
