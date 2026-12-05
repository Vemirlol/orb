package dev.vemir.orbital;

import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerPlayer;

public final class StrikeItem extends Item {
    private final StrikeType type;
    public StrikeItem(StrikeType type) {
        super(new Item.Properties().stacksTo(1).fireResistant().rarity(net.minecraft.world.item.Rarity.EPIC));
        this.type = type;
    }
    @Override public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (!(level instanceof net.minecraft.server.level.ServerLevel server)) return InteractionResult.PASS;
        var player = context.getPlayer();
        if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.PASS;
        boolean accepted = StrikeController.queue(server, context.getClickedPos(), context.getClickLocation(), type, serverPlayer);
        player.displayClientMessage(Component.literal(accepted
            ? "Orbital strike queued. Impact in 10 seconds."
            : "An orbital event is already running or queued."), true);
        return accepted ? InteractionResult.CONSUME : InteractionResult.FAIL;
    }
}
