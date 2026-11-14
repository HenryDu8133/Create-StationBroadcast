package com.trainbroadcast.command;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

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

/**
 * 客户端侧活字印刷术音频管理命令。全部都是客户端操作，不写入服务器配置，
 * 只改玩家本地。
 *
 * <h3>子命令列表</h3>
 * <ul>
 *   <li>{@code /trainbroadcast audio status}  — 下载进度 / 成功数 / 失败数</li>
 *   <li>{@code /trainbroadcast audio rescan}  — 重建本地音频索引</li>
 *   <li>{@code /trainbroadcast audio clear}   — 清空 HTTP 缓存</li>
 *   <li>{@code /trainbroadcast audio get <token>} — 立即后台下载一个 token</li>
 *   <li>{@code /trainbroadcast audio repo show} — 查看当前仓库设置</li>
 *   <li>{@code /trainbroadcast audio repo set <baseUrl> [branch]} — 实时设置仓库（会话内生效）</li>
 *   <li>{@code /trainbroadcast audio repo save <baseUrl> [branch]} — 保存到
 *        {@code config/trainbroadcast/overrides.json}（持久化，重启仍有效）</li>
 *   <li>{@code /trainbroadcast audio repo open} — 在文件管理器打开音频缓存/自定义目录</li>
 * </ul>
 */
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
            Commands.literal("trainbroadcast")
                .then(Commands.literal("tb")
                    .executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(
                            "TrainBroadcast v" + TrainBroadcast.VERSION + " — 活字印刷术音频系统已就绪\n" +
                            "可用子命令: /trainbroadcast audio <status|rescan|clear|get|repo>"), false);
                        return Command.SINGLE_SUCCESS;
                    }))
                .then(Commands.literal("audio")
                    .then(Commands.literal("status").executes(ctx -> {
                        String base = TrainBroadcastConfig.AUDIO_REPO_BASE_URL.get();
                        String s = String.format(Locale.ROOT,
                            "音频仓库: %s  分支: %s\n已下载 %d 个，失败 %d 次，进行中 %d 个",
                            (base == null || base.isBlank() ? "（未设置）" : base),
                            TrainBroadcastConfig.AUDIO_REPO_BRANCH.get(),
                            AudioDownloader.successCount(),
                            AudioDownloader.failCount(),
                            AudioDownloader.inFlight());
                        ctx.getSource().sendSuccess(() -> Component.literal(s), false);
                        return Command.SINGLE_SUCCESS;
                    }))
                    .then(Commands.literal("rescan").executes(ctx -> {
                        AudioManager.rescan();
                        AudioDownloader.refreshParallelism();
                        ctx.getSource().sendSuccess(() -> Component.literal("音频索引已重建"), false);
                        return Command.SINGLE_SUCCESS;
                    }))
                    .then(Commands.literal("clear").executes(ctx -> {
                        int removed = AudioDownloader.clearCache();
                        AudioManager.rescan();
                        int finalRemoved = removed;
                        ctx.getSource().sendSuccess(() -> Component.literal("已清空 HTTP 缓存（" + finalRemoved + " 个文件）"), false);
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
                                ctx.getSource().sendSuccess(() ->
                                    Component.literal("正在后台下载 token：" + t + "（30 秒内完成）"), false);
                                return Command.SINGLE_SUCCESS;
                            })))
                    .then(Commands.literal("repo")
                        .then(Commands.literal("show").executes(ctx -> {
                            String base = TrainBroadcastConfig.AUDIO_REPO_BASE_URL.get();
                            String branch = TrainBroadcastConfig.AUDIO_REPO_BRANCH.get();
                            String tpl = TrainBroadcastConfig.AUDIO_FILE_URL_TEMPLATE.get();
                            String s = "音频仓库:\n" +
                                "  Base URL: " + (base == null || base.isBlank() ? "（空）" : base) + "\n" +
                                "  Branch : " + branch + "\n" +
                                "  模板   : " + tpl + "\n" +
                                "  缓存目录: " + TrainBroadcastConfig.AUDIO_CACHE_DIR.get();
                            ctx.getSource().sendSuccess(() -> Component.literal(s)
                                .withStyle(Style.EMPTY.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                    Component.literal("用 /trainbroadcast audio repo save <URL> [branch] 永久保存设置")))), false);
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("open").executes(ctx -> {
                            Path audio = FMLPaths.CONFIGDIR.get().resolve("trainbroadcast");
                            try { Files.createDirectories(audio); } catch (Exception ignored) {}
                            Util.getPlatform().openUri(audio.toUri());
                            ctx.getSource().sendSuccess(() -> Component.literal("已在系统文件管理器打开：" + audio), false);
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

        // In-memory application (NeoForge configs are immutable from the public
        // ConfigValue API; we set them via reflection-free writes into the
        // backing override JSON).
        TrainBroadcastConfig.AUDIO_REPO_BASE_URL.set(base);
        TrainBroadcastConfig.AUDIO_REPO_BRANCH.set(newBranch);
        AudioManager.rescan();
        AudioDownloader.refreshParallelism();

        String msg;
        if (persist) {
            Path overrides = FMLPaths.CONFIGDIR.get()
                .resolve("trainbroadcast").resolve("overrides.json");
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
                msg = "✓ 已保存音频仓库到 overrides.json：\n  " + base + "  (分支 " + newBranch + ")\n注意：要让这些设置完全生效，下一次启动游戏时 NeoForge 会读取 overrides.json。";
            } catch (Exception e) {
                msg = "✗ 保存 overrides.json 失败：" + e.getMessage() + "（本次会话内设置仍有效）";
            }
        } else {
            msg = "✓ 本次会话音频仓库已更新（下次启动失效）：\n  " + base + "  (分支 " + newBranch + ")\n使用 /trainbroadcast audio repo save … 以永久保存。";
        }

        final String finalMsg = msg;
        Component cmp = Component.literal(finalMsg)
            .withStyle(Style.EMPTY.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL,
                (base != null && base.startsWith("http")) ? base : "https://example.com"))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                Component.literal(persist ? "已写入 config/trainbroadcast/overrides.json"
                                          : "仅会话内有效，重启请再设置一次"))));
        ctx.sendSuccess(() -> cmp, false);
        return Command.SINGLE_SUCCESS;
    }
}
