package ru.openai.endjumppearl.item;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

public final class EndJumpItem extends Item {
    private static final String TELEPORT_COMMAND =
            "execute in minecraft:the_end run tp @s 4000 100 4000";

    public EndJumpItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(
            Level level,
            net.minecraft.world.entity.player.Player player,
            InteractionHand hand
    ) {
        ItemStack stack = player.getItemInHand(hand);

        if (level.isClientSide) {
            return InteractionResultHolder.success(stack);
        }

        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResultHolder.fail(stack);
        }

        // Run the requested vanilla command as this player, with permission
        // elevated internally so the item works in an ordinary survival world.
        serverPlayer.getServer().getCommands().performPrefixedCommand(
                serverPlayer.createCommandSourceStack().withPermission(4),
                TELEPORT_COMMAND
        );

        // Preserve the 10-second levitation effect from the original request.
        serverPlayer.addEffect(new MobEffectInstance(
                MobEffects.LEVITATION, 200, 0, false, true, true
        ));
        serverPlayer.level().playSound(
                null,
                serverPlayer.blockPosition(),
                SoundEvents.ENDERMAN_TELEPORT,
                SoundSource.PLAYERS,
                1.0F,
                1.0F
        );

        if (!serverPlayer.getAbilities().instabuild) {
            stack.shrink(1);
        }

        return InteractionResultHolder.consume(stack);
    }
}
