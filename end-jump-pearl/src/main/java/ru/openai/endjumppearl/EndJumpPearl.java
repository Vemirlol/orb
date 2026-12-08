package ru.openai.endjumppearl;

import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import ru.openai.endjumppearl.item.EndJumpItem;

@Mod(EndJumpPearl.MOD_ID)
public final class EndJumpPearl {
    public static final String MOD_ID = "endjumppearl";
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);

    public static final DeferredItem<Item> END_JUMP = ITEMS.register(
            "end_jump",
            () -> new EndJumpItem(new Item.Properties().stacksTo(16))
    );

    public EndJumpPearl(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
        modEventBus.addListener(this::addCreative);
    }

    private void addCreative(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(END_JUMP);
        }
    }
}
