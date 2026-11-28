package com.trainbroadcast;

import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.trainbroadcast.announcement.TemplateManager;
import com.trainbroadcast.client.AudioDownloader;
import com.trainbroadcast.network.PlayAnnouncementPacket;
import com.trainbroadcast.network.BroadcastHostOpenPacket;
import com.trainbroadcast.network.BroadcastHostAudioIndexDataPacket;
import com.trainbroadcast.network.BroadcastHostAudioIndexRequestPacket;
import com.trainbroadcast.network.BroadcastHostBindSpeakersPacket;
import com.trainbroadcast.network.BroadcastHostConfigDataPacket;
import com.trainbroadcast.network.BroadcastHostPlayPacket;
import com.trainbroadcast.network.BroadcastHostSaveTemplatePacket;
import com.trainbroadcast.network.BroadcastHostTemplateDataPacket;
import com.trainbroadcast.network.BroadcastHostTemplateRequestPacket;
import com.trainbroadcast.network.BroadcastHostUpdateConfigPacket;
import com.trainbroadcast.network.SpeakerConfigOpenPacket;
import com.trainbroadcast.network.UpdateSpeakerPacket;
import com.trainbroadcast.network.AnnouncementFinishedPacket;
import com.trainbroadcast.network.BroadcastHostSpeakerStatusPacket;
import com.trainbroadcast.network.BroadcastHostSpeakerStatusRequestPacket;
import com.trainbroadcast.network.BroadcastHostSetVolumePacket;
import com.trainbroadcast.network.BroadcastHostSetSpeakerEnabledPacket;

import org.slf4j.Logger;
import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import de.mrjulsen.crn.api.event.RailwayBackendEvents;

@Mod(TrainBroadcast.MODID)
public class TrainBroadcast {

    public static final String MODID = "trainbroadcast";
    /**
     * 手动广播的优先级基数：手动广播最终优先级 = 基数 + 0~3 档位，
     * 因此任何手动广播都高于自动播报（自动播报只使用 0~3）。
     */
    public static final int MANUAL_PRIORITY_BASE = 100;
    
    // Create a singleton instance of the detector
    public static final AnnouncementDetector DETECTOR = new AnnouncementDetector();
    public static final String VERSION = "0.2.1";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new Gson();

    public TrainBroadcast(IEventBus modEventBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, TrainBroadcastConfig.SPEC);

        // Load player-specific overrides saved via /trainbroadcast audio repo save
        // BEFORE NeoForge parses the spec so the saved values win.
        loadRepoOverridesEarly();

        // Deferred registries (blocks, items, block entities).
        ModBlocks.BLOCKS.register(modEventBus);
        ModBlocks.ITEMS.register(modEventBus);
        ModBlocks.BLOCK_ENTITIES.register(modEventBus);
        ModCreativeTabs.TABS.register(modEventBus);

        // Game event bus handlers: detector, speaker interactions, and the
        // template-manager (datapack reload + server-start station file load).
        NeoForge.EVENT_BUS.register(DETECTOR);
        
        // Register to CRN RailwayBackendEvents
        RailwayBackendEvents.register(DETECTOR);
        NeoForge.EVENT_BUS.register(new SpeakerEvents());
        NeoForge.EVENT_BUS.register(TemplateManager.INSTANCE);
        NeoForge.EVENT_BUS.addListener(TrainAudioReporter::onServerTick);
        NeoForge.EVENT_BUS.addListener(AutoPlayManager::onServerTick);
        NeoForge.EVENT_BUS.addListener(TrainBroadcast::onServerStopping);

        // When NeoForge finishes loading the config from disk/toml, re-apply the
        // user's saved overrides on top (the toml defaults would otherwise
        // win otherwise on a fresh install).
        modEventBus.addListener(TrainBroadcast::onConfigLoaded);

        // Network payloads (mod event bus).
        modEventBus.addListener(TrainBroadcast::registerPayloads);

        // Client-only setup.
        if (FMLEnvironment.dist.isClient()) {
            modEventBus.addListener(com.trainbroadcast.client.BroadcastHostBlockEntityRenderer::register);
            NeoForge.EVENT_BUS.register(new com.trainbroadcast.client.AnnouncementClientEvents());
        }
    }

    public static void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        StationAudioMapping.clear();
        BroadcastLog.clear();
        BroadcastHostRegistry.clear();
        BroadcastConsoleRegistry.clear();
        SpeakerRegistry.clear();
        AutoPlayManager.clear();
        DETECTOR.clear();
    }

    public static void registerPayloads(final RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar("1");
        registrar.playToClient(
            PlayAnnouncementPacket.TYPE,
            PlayAnnouncementPacket.STREAM_CODEC,
            PlayAnnouncementPacket::handle);
        registrar.playToClient(
            com.trainbroadcast.network.AnnouncementVolumePacket.TYPE,
            com.trainbroadcast.network.AnnouncementVolumePacket.STREAM_CODEC,
            com.trainbroadcast.network.AnnouncementVolumePacket::handle);
        registrar.playToClient(
            com.trainbroadcast.network.AnnouncementStopPacket.TYPE,
            com.trainbroadcast.network.AnnouncementStopPacket.STREAM_CODEC,
            com.trainbroadcast.network.AnnouncementStopPacket::handle);
        registrar.playToClient(
            BroadcastHostSpeakerStatusPacket.TYPE,
            BroadcastHostSpeakerStatusPacket.STREAM_CODEC,
            BroadcastHostSpeakerStatusPacket::handle);
        registrar.playToClient(
            SpeakerConfigOpenPacket.TYPE,
            SpeakerConfigOpenPacket.STREAM_CODEC,
            SpeakerConfigOpenPacket::handle);
        registrar.playToClient(
            BroadcastHostOpenPacket.TYPE,
            BroadcastHostOpenPacket.STREAM_CODEC,
            BroadcastHostOpenPacket::handle);
        registrar.playToClient(
            BroadcastHostTemplateDataPacket.TYPE,
            BroadcastHostTemplateDataPacket.STREAM_CODEC,
            BroadcastHostTemplateDataPacket::handle);
        registrar.playToClient(
            BroadcastHostAudioIndexDataPacket.TYPE,
            BroadcastHostAudioIndexDataPacket.STREAM_CODEC,
            BroadcastHostAudioIndexDataPacket::handle);
        registrar.playToClient(
            BroadcastHostConfigDataPacket.TYPE,
            BroadcastHostConfigDataPacket.STREAM_CODEC,
            BroadcastHostConfigDataPacket::handle);
        registrar.playToServer(
            UpdateSpeakerPacket.TYPE,
            UpdateSpeakerPacket.STREAM_CODEC,
            UpdateSpeakerPacket::handle);
        registrar.playToServer(
            BroadcastHostTemplateRequestPacket.TYPE,
            BroadcastHostTemplateRequestPacket.STREAM_CODEC,
            BroadcastHostTemplateRequestPacket::handle);
        registrar.playToServer(
            BroadcastHostAudioIndexRequestPacket.TYPE,
            BroadcastHostAudioIndexRequestPacket.STREAM_CODEC,
            BroadcastHostAudioIndexRequestPacket::handle);
        registrar.playToServer(
            BroadcastHostBindSpeakersPacket.TYPE,
            BroadcastHostBindSpeakersPacket.STREAM_CODEC,
            BroadcastHostBindSpeakersPacket::handle);
        registrar.playToServer(
            BroadcastHostSaveTemplatePacket.TYPE,
            BroadcastHostSaveTemplatePacket.STREAM_CODEC,
            BroadcastHostSaveTemplatePacket::handle);
        registrar.playToServer(
            BroadcastHostUpdateConfigPacket.TYPE,
            BroadcastHostUpdateConfigPacket.STREAM_CODEC,
            BroadcastHostUpdateConfigPacket::handle);
        registrar.playToClient(
            com.trainbroadcast.network.BroadcastConsoleOpenPacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleOpenPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleOpenPacket::handle);
        registrar.playToClient(
            com.trainbroadcast.network.UiToastPacket.TYPE,
            com.trainbroadcast.network.UiToastPacket.STREAM_CODEC,
            com.trainbroadcast.network.UiToastPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastConsoleBindPacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleBindPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleBindPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastConsoleStopPacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleStopPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleStopPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastConsoleAnnouncePacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleAnnouncePacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleAnnouncePacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastConsoleAutoPlayPacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleAutoPlayPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleAutoPlayPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastConsoleAutoPlayTestPacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleAutoPlayTestPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleAutoPlayTestPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastConsoleDelayPacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleDelayPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleDelayPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastConsoleTtsPacket.TYPE,
            com.trainbroadcast.network.BroadcastConsoleTtsPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastConsoleTtsPacket::handle);
        registrar.playToServer(
            BroadcastHostPlayPacket.TYPE,
            BroadcastHostPlayPacket.STREAM_CODEC,
            BroadcastHostPlayPacket::handle);
        registrar.playToServer(
            AnnouncementFinishedPacket.TYPE,
            AnnouncementFinishedPacket.STREAM_CODEC,
            AnnouncementFinishedPacket::handle);
        registrar.playToServer(
            BroadcastHostSpeakerStatusRequestPacket.TYPE,
            BroadcastHostSpeakerStatusRequestPacket.STREAM_CODEC,
            BroadcastHostSpeakerStatusRequestPacket::handle);
        registrar.playToServer(
            BroadcastHostSetVolumePacket.TYPE,
            BroadcastHostSetVolumePacket.STREAM_CODEC,
            BroadcastHostSetVolumePacket::handle);
        registrar.playToServer(
            BroadcastHostSetSpeakerEnabledPacket.TYPE,
            BroadcastHostSetSpeakerEnabledPacket.STREAM_CODEC,
            BroadcastHostSetSpeakerEnabledPacket::handle);
        registrar.playToClient(
            com.trainbroadcast.network.BroadcastHostTrainStatusPacket.TYPE,
            com.trainbroadcast.network.BroadcastHostTrainStatusPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastHostTrainStatusPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastHostTrainStatusRequestPacket.TYPE,
            com.trainbroadcast.network.BroadcastHostTrainStatusRequestPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastHostTrainStatusRequestPacket::handle);
        registrar.playToServer(
            com.trainbroadcast.network.BroadcastHostSetMappingPacket.TYPE,
            com.trainbroadcast.network.BroadcastHostSetMappingPacket.STREAM_CODEC,
            com.trainbroadcast.network.BroadcastHostSetMappingPacket::handle);
    }

    // -------- Override persistence (supports repo set/save commands) --------

    private static final Path OVERRIDES_JSON = FMLPaths.CONFIGDIR.get()
        .resolve("trainbroadcast").resolve("overrides.json");

    static void onConfigLoaded(ModConfigEvent.Loading event) {
        if (event.getConfig().getModId().equals(MODID))
            applySavedOverrides();
    }

    private static void loadRepoOverridesEarly() {
        try {
            applySavedOverrides();
        } catch (Exception e) {
            LOGGER.debug("Early repo-override load skipped (not critical): {}", e.toString());
        }
    }

    /**
     * Reads {@code config/trainbroadcast/overrides.json} and applies the two
     * repo-related settings on top of the (possibly yet-unloaded) config.
     * Runs twice: once before NeoForge loads the toml, and once after the
     * toml is fully loaded. Idempotent so double-application is harmless.
     */
    public static void applySavedOverrides() {
        if (!Files.isRegularFile(OVERRIDES_JSON)) return;
        try {
            JsonObject o = GSON.fromJson(Files.readString(OVERRIDES_JSON), JsonObject.class);
            if (o == null) return;
            if (o.has("audioRepoBaseUrl") && !o.get("audioRepoBaseUrl").isJsonNull())
                TrainBroadcastConfig.AUDIO_REPO_BASE_URL.set(o.get("audioRepoBaseUrl").getAsString());
            if (o.has("audioRepoBranch") && !o.get("audioRepoBranch").isJsonNull())
                TrainBroadcastConfig.AUDIO_REPO_BRANCH.set(o.get("audioRepoBranch").getAsString());
            if (o.has("audioFileUrlTemplate") && !o.get("audioFileUrlTemplate").isJsonNull())
                TrainBroadcastConfig.AUDIO_FILE_URL_TEMPLATE.set(o.get("audioFileUrlTemplate").getAsString());
            if (o.has("language") && !o.get("language").isJsonNull())
                TrainBroadcastConfig.LANGUAGE.set(o.get("language").getAsString());
            if (FMLEnvironment.dist.isClient())
                AudioDownloader.refreshParallelism();
        } catch (Exception e) {
            LOGGER.debug("Failed to apply saved repo overrides", e);
        }
    }
}
