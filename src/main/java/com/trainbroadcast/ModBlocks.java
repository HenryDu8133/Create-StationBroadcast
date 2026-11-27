package com.trainbroadcast;

import com.trainbroadcast.block.SpeakerBlock;
import com.trainbroadcast.block.SpeakerBlockEntity;
import com.trainbroadcast.block.HornSpeakerBlock;
import com.trainbroadcast.block.WallHornSpeakerBlock;
import com.trainbroadcast.block.WallIntercomSpeakerBlock;
import com.trainbroadcast.block.BroadcastHostBlock;
import com.trainbroadcast.item.SpeakerItem;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;

import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registry holders for the broadcast speaker block, item and block entity.
 */
public final class ModBlocks {

    public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, TrainBroadcast.MODID);
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, TrainBroadcast.MODID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
        DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, TrainBroadcast.MODID);

    public static final DeferredHolder<Block, SpeakerBlock> SPEAKER = BLOCKS.register("speaker",
        () -> new SpeakerBlock(BlockBehaviour.Properties.of()
            .sound(SoundType.METAL)
            .strength(1.5F, 3.0F)
            .noOcclusion()));

    public static final DeferredHolder<Item, SpeakerItem> SPEAKER_ITEM = ITEMS.register("speaker",
        () -> new SpeakerItem(SPEAKER.get(), new Item.Properties()));

    public static final DeferredHolder<Block, com.trainbroadcast.block.CeilingSpeakerBlock> CEILING_SPEAKER =
        BLOCKS.register("ceiling_speaker", () -> new com.trainbroadcast.block.CeilingSpeakerBlock(
            BlockBehaviour.Properties.of()
                .sound(SoundType.METAL)
                .strength(1.5F, 3.0F)
                .noOcclusion()));

    public static final DeferredHolder<Item, SpeakerItem> CEILING_SPEAKER_ITEM = ITEMS.register("ceiling_speaker",
        () -> new SpeakerItem(CEILING_SPEAKER.get(), new Item.Properties()));

    public static final DeferredHolder<Block, HornSpeakerBlock> HORN_SPEAKER =
        BLOCKS.register("horn_speaker", () -> new HornSpeakerBlock(BlockBehaviour.Properties.of()
            .sound(SoundType.METAL)
            .strength(1.5F, 3.0F)
            .noOcclusion()));

    public static final DeferredHolder<Item, SpeakerItem> HORN_SPEAKER_ITEM = ITEMS.register("horn_speaker",
        () -> new SpeakerItem(HORN_SPEAKER.get(), new Item.Properties()));

    public static final DeferredHolder<Block, WallHornSpeakerBlock> WALL_HORN_SPEAKER =
        BLOCKS.register("wall_horn_speaker", () -> new WallHornSpeakerBlock(BlockBehaviour.Properties.of()
            .sound(SoundType.METAL)
            .strength(1.5F, 3.0F)
            .noOcclusion()));

    public static final DeferredHolder<Item, SpeakerItem> WALL_HORN_SPEAKER_ITEM = ITEMS.register("wall_horn_speaker",
        () -> new SpeakerItem(WALL_HORN_SPEAKER.get(), new Item.Properties()));

    public static final DeferredHolder<Block, WallIntercomSpeakerBlock> WALL_INTERCOM_SPEAKER =
        BLOCKS.register("wall_intercom_speaker", () -> new WallIntercomSpeakerBlock(BlockBehaviour.Properties.of()
            .sound(SoundType.METAL)
            .strength(1.5F, 3.0F)
            .noOcclusion()));

    public static final DeferredHolder<Item, SpeakerItem> WALL_INTERCOM_SPEAKER_ITEM = ITEMS.register("wall_intercom_speaker",
        () -> new SpeakerItem(WALL_INTERCOM_SPEAKER.get(), new Item.Properties()));

    public static final DeferredHolder<Block, BroadcastHostBlock> BROADCAST_HOST =
        BLOCKS.register("broadcast_host", () -> new BroadcastHostBlock(BlockBehaviour.Properties.of()
            .sound(SoundType.METAL)
            .strength(3.0F, 6.0F)
            .noOcclusion()));

    public static final DeferredHolder<Item, BlockItem> BROADCAST_HOST_ITEM =
        ITEMS.register("broadcast_host",
            () -> new BlockItem(BROADCAST_HOST.get(), new Item.Properties()));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<SpeakerBlockEntity>> SPEAKER_BE =
        BLOCK_ENTITIES.register("speaker",
            () -> BlockEntityType.Builder.of(SpeakerBlockEntity::new,
                SPEAKER.get(), HORN_SPEAKER.get(), WALL_HORN_SPEAKER.get(), WALL_INTERCOM_SPEAKER.get()).build(null));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<SpeakerBlockEntity>> CEILING_SPEAKER_BE =
        BLOCK_ENTITIES.register("ceiling_speaker",
            () -> BlockEntityType.Builder.of(SpeakerBlockEntity::new, CEILING_SPEAKER.get()).build(null));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<com.trainbroadcast.block.entity.BroadcastHostBlockEntity>> BROADCAST_HOST_BE =
        BLOCK_ENTITIES.register("broadcast_host",
            () -> BlockEntityType.Builder.of(com.trainbroadcast.block.entity.BroadcastHostBlockEntity::new, BROADCAST_HOST.get()).build(null));

    public static final DeferredHolder<Block, com.trainbroadcast.block.BroadcastConsoleBlock> BROADCAST_CONSOLE =
        BLOCKS.register("broadcast_console", () -> new com.trainbroadcast.block.BroadcastConsoleBlock(
            BlockBehaviour.Properties.of()
                .sound(SoundType.METAL)
                .strength(3.0F, 6.0F)
                .noOcclusion()));

    public static final DeferredHolder<Item, BlockItem> BROADCAST_CONSOLE_ITEM =
        ITEMS.register("broadcast_console",
            () -> new BlockItem(BROADCAST_CONSOLE.get(), new Item.Properties()));

    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity>> BROADCAST_CONSOLE_BE =
        BLOCK_ENTITIES.register("broadcast_console",
            () -> BlockEntityType.Builder.of(com.trainbroadcast.block.entity.BroadcastConsoleBlockEntity::new, BROADCAST_CONSOLE.get()).build(null));

    private ModBlocks() {
    }
}
