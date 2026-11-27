package com.trainbroadcast;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class ModCreativeTabs {

    public static final DeferredRegister<CreativeModeTab> TABS =
        DeferredRegister.create(Registries.CREATIVE_MODE_TAB, TrainBroadcast.MODID);

    public static final DeferredHolder<CreativeModeTab, CreativeModeTab> TRAIN_BROADCAST =
        TABS.register("train_broadcast", () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup.trainbroadcast"))
            .icon(() -> new ItemStack(ModBlocks.SPEAKER_ITEM.get()))
            .displayItems((parameters, output) -> {
                output.accept(ModBlocks.SPEAKER_ITEM.get());
                output.accept(ModBlocks.CEILING_SPEAKER_ITEM.get());
                output.accept(ModBlocks.HORN_SPEAKER_ITEM.get());
                output.accept(ModBlocks.WALL_HORN_SPEAKER_ITEM.get());
                output.accept(ModBlocks.WALL_INTERCOM_SPEAKER_ITEM.get());
                output.accept(ModBlocks.BROADCAST_HOST_ITEM.get());
                output.accept(ModBlocks.BROADCAST_CONSOLE_ITEM.get());
            })
            .build());

    private ModCreativeTabs() {
    }
}
