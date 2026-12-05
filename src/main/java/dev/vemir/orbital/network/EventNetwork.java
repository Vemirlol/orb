package dev.vemir.orbital.network;

import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Registration for server-to-client event-state synchronization. */
public final class EventNetwork {
    private EventNetwork() {}

    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playToClient(
            EventSyncPayload.TYPE,
            EventSyncPayload.STREAM_CODEC,
            (payload, context) -> EventStateCache.accept(payload)
        );
    }
}
