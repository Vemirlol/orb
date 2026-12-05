package dev.vemir.orbital.network;

/**
 * Client-side snapshot of the latest server-authoritative event state.
 * Deliberately contains no client-rendering classes so this cache is safe to load on a dedicated server.
 */
public final class EventStateCache {
    private static volatile EventSyncPayload current;

    private EventStateCache() {}

    public static void accept(EventSyncPayload payload) {
        current = payload.active() ? payload : null;
    }

    public static EventSyncPayload current() {
        return current;
    }

    public static void clear() {
        current = null;
    }
}
