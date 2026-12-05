package dev.vemir.orbital;

import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.neoforge.registries.DeferredItem;

@Mod(OrbitalEvents.MOD_ID)
public final class OrbitalEvents {
    public static final String MOD_ID = "orbital_events";
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MOD_ID);
    public static final DeferredItem<Item> MOTHERSHIP = ITEMS.register("mothership", () -> new StrikeItem(StrikeType.MOTHERSHIP));
    public static final DeferredItem<Item> DOWNFALL = ITEMS.register("downfall", () -> new StrikeItem(StrikeType.DOWNFALL));
    public static final DeferredItem<Item> CRYSTAL_BLOOM = ITEMS.register("crystal_bloom", () -> new StrikeItem(StrikeType.CRYSTAL_BLOOM));
    public static final DeferredItem<Item> TSUNAMI = ITEMS.register("tsunami", () -> new StrikeItem(StrikeType.TSUNAMI));

    public OrbitalEvents(IEventBus modBus, ModContainer container) {
        ITEMS.register(modBus);
        EventSounds.SOUNDS.register(modBus);
        modBus.addListener(this::addCreative);
        StrikeController.register(modBus);
        modBus.addListener(dev.vemir.orbital.network.EventNetwork::register);
    }
    private void addCreative(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(MOTHERSHIP); event.accept(DOWNFALL); event.accept(CRYSTAL_BLOOM); event.accept(TSUNAMI);
        }
    }
}
