package com.trainbroadcast.command;

import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.trainbroadcast.TrainBroadcast;
import com.trainbroadcast.TrainBroadcastConfig;
import com.trainbroadcast.client.AudioDownloader;
import com.trainbroadcast.client.AudioManager;

import net.minecraft.Util;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

@EventBusSubscriber(value = Dist.CLIENT, modid = TrainBroadcast.MODID)
public final class TrainBroadcastClientCommands {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private TrainBroadcastClientCommands() {}

    @SubscribeEvent
    public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
        register(event.getDispatcher());
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
            Commands.literal("create_stationbroadcast")
                .then(Commands.literal("tb")
                    .executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.translatable(
                            "create_stationbroadcast.command.tb_help", TrainBroadcast.VERSION), false);
                        return Command.SINGLE_SUCCESS;
                    }))
                .then(Commands.literal("audio")
                    .then(Commands.literal("status").executes(ctx -> {
                        String base = TrainBroadcastConfig.AUDIO_REPO_BASE_URL.get();
                        String baseDisplay = (base == null || base.isBlank())
                            ? Component.translatable("create_stationbroadcast.command.repo_unset").getString()
                            : base;
                        ctx.getSource().sendSuccess(() -> Component.translatable(
                            "create_stationbroadcast.command.audio_status",
                            baseDisplay,
                            TrainBroadcastConfig.AUDIO_REPO_BRANCH.get(),
                            AudioDownloader.successCount(),
                            AudioDownloader.failCount(),
                            AudioDownloader.inFlight()), false);
                        return Command.SINGLE_SUCCESS;
                    }))
                    .then(Commands.literal("rescan").executes(ctx -> {
                        AudioManager.rescan();
                        AudioDownloader.refreshParallelism();
                        ctx.getSource().sendSuccess(() -> Component.translatable(
                            "create_stationbroadcast.command.audio_rescan_done"), false);
                        return Command.SINGLE_SUCCESS;
                    }))
                    .then(Commands.literal("clear").executes(ctx -> {
                        int removed = AudioDownloader.clearCache();
                        AudioManager.rescan();
                        int finalRemoved = removed;
                        ctx.getSource().sendSuccess(() -> Component.translatable(
                            "create_stationbroadcast.command.audio_cache_cleared", finalRemoved), false);
                        return Command.SINGLE_SUCCESS;
                    }))
                    .then(Commands.literal("get")
                        .then(Commands.argument("token",
                                StringArgumentType.greedyString())
                            .executes(ctx -> {
                                String t = StringArgumentType.getString(ctx, "token");
                                new Thread(() -> {
                                    AudioDownloader.fetchBlocking(t, 30_000L);
                                    AudioManager.rescan();
                                }, "TrainBroadcastCmdPrefetch").start();
                                ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "create_stationbroadcast.command.audio_get_started", t), false);
                                return Command.SINGLE_SUCCESS;
                            })))
                    .then(Commands.literal("repo")
                        .then(Commands.literal("show").executes(ctx -> {
                            String base = TrainBroadcastConfig.AUDIO_REPO_BASE_URL.get();
                            String branch = TrainBroadcastConfig.AUDIO_REPO_BRANCH.get();
                            String tpl = TrainBroadcastConfig.AUDIO_FILE_URL_TEMPLATE.get();
                            String baseDisplay = (base == null || base.isBlank())
                                ? Component.translatable("create_stationbroadcast.command.repo_empty").getString()
                                : base;
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                    "create_stationbroadcast.command.repo_show",
                                    baseDisplay, branch, tpl, TrainBroadcastConfig.AUDIO_CACHE_DIR.get())
                                .withStyle(Style.EMPTY.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                    Component.translatable("create_stationbroadcast.command.repo_show_hover")))), false);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("open").executes(ctx -> {
                            Path audio = FMLPaths.CONFIGDIR.get().resolve("create_stationbroadcast");
                            try { Files.createDirectories(audio); } catch (Exception ignored) {}
                            Util.getPlatform().openUri(audio.toUri());
                            ctx.getSource().sendSuccess(() -> Component.translatable(
                                "create_stationbroadcast.command.repo_opened", audio.toString()), false);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("set")
                            .then(Commands.argument("baseUrl",
                                    StringArgumentType.string())
                                .executes(ctx -> setRepo(ctx.getSource(),
                                    StringArgumentType.getString(ctx, "baseUrl"),
                                    null, false))
                                .then(Commands.argument("branch",
                                        StringArgumentType.string())
                                    .executes(ctx -> setRepo(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "baseUrl"),
                                        StringArgumentType.getString(ctx, "branch"),
                                        false)))))
                        .then(Commands.literal("save")
                            .then(Commands.argument("baseUrl",
                                    StringArgumentType.string())
                                .executes(ctx -> setRepo(ctx.getSource(),
                                    StringArgumentType.getString(ctx, "baseUrl"),
                                    null, true))
                                .then(Commands.argument("branch",
                                        StringArgumentType.string())
                                    .executes(ctx -> setRepo(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "baseUrl"),
                                        StringArgumentType.getString(ctx, "branch"),
                                        true))))))));
    }

    private static int setRepo(CommandSourceStack ctx, String base, String branch, boolean persist) {
        String newBranch = (branch == null || branch.isBlank())
            ? TrainBroadcastConfig.AUDIO_REPO_BRANCH.get() : branch;

        TrainBroadcastConfig.AUDIO_REPO_BASE_URL.set(base);
        TrainBroadcastConfig.AUDIO_REPO_BRANCH.set(newBranch);
        AudioManager.rescan();
        AudioDownloader.refreshParallelism();

        String msg;
        if (persist) {
            Path overrides = FMLPaths.CONFIGDIR.get()
                .resolve("create_stationbroadcast").resolve("overrides.json");
            try {
                Files.createDirectories(overrides.getParent());
                JsonObject root = new JsonObject();
                if (Files.isRegularFile(overrides)) {
                    String existing = Files.readString(overrides);
                    try {
                        JsonObject ex = GSON.fromJson(existing, JsonObject.class);
                        if (ex != null) root = ex;
                    } catch (Exception ignored) {}
                }
                root.addProperty("audioRepoBaseUrl", base);
                root.addProperty("audioRepoBranch", newBranch);
                Files.writeString(overrides, GSON.toJson(root));
                msg = Component.translatable("create_stationbroadcast.command.repo_save_persist_done",
                    base, newBranch).getString();
            } catch (Exception e) {
                msg = Component.translatable("create_stationbroadcast.command.repo_save_failed",
                    e.getMessage()).getString();
            }
        } else {
            msg = Component.translatable("create_stationbroadcast.command.repo_session_updated",
                base, newBranch).getString();
        }

        final String finalMsg = msg;
        Component cmp = Component.literal(finalMsg)
            .withStyle(Style.EMPTY.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL,
                (base != null && base.startsWith("http")) ? base : "https://example.com"))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                Component.translatable(persist
                    ? "create_stationbroadcast.command.repo_hover_persist"
                    : "create_stationbroadcast.command.repo_hover_session"))));
        ctx.sendSuccess(() -> cmp, false);
        return Command.SINGLE_SUCCESS;
    }
}
