package dev.vemir.orbital.network;

import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Registration for server-to-client event-state synchronization. */
public final class EventNetwork {
    private EventNetwork() {}

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1");
        registrar.playToClient(
            EventSyncPayload.TYPE,
            EventSyncPayload.STREAM_CODEC,
            (payload, context) -> EventStateCache.accept(payload)
        );
        registrar.playToClient(
            CrystalBloomSoundPayload.TYPE,
            CrystalBloomSoundPayload.STREAM_CODEC,
            (payload, context) -> context.enqueueWork(() -> {
                if (net.neoforged.fml.loading.FMLEnvironment.dist
                    == net.neoforged.api.distmarker.Dist.CLIENT) {
                    dev.vemir.orbital.client.CrystalBloomSoundClient.play(payload);
                }
            })
        );
    }
}
