package io.github.paarthshah.bluemappumpkin.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.common.BlueMapService;
import de.bluecolored.bluemap.common.api.BlueMapAPIImpl;
import de.bluecolored.bluemap.common.config.BlueMapConfigManager;
import de.bluecolored.bluemap.common.config.ConfigManager;
import de.bluecolored.bluemap.common.config.ConfigurationException;
import de.bluecolored.bluemap.common.config.PluginConfig;
import de.bluecolored.bluemap.core.logger.Logger;
import de.bluecolored.bluemap.core.map.BmMap;
import de.bluecolored.bluemap.core.world.mca.MCAWorld;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Does what the BlueMap plugins do for live-players, but for the BlueMap CLI and with the data from the Pumpkin plugin
 */
public class LivePlayers {

    private static final long UPDATE_INTERVAL_MILLIS = 250;
    private static final String PLUGIN_CONFIG_NAME = "plugin";
    private static final String SCRIPT = "bluemap-pumpkin.js";

    private final PluginConfig config;
    private final Collection<BmMap> maps;
    private final List<PlayerMap> playerMaps = new ArrayList<>();
    private final Map<Path, ServerPlayers> servers = new HashMap<>();
    private final PlayerSkins skins;
    private final RenderPause renderPause = new RenderPause();

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("BlueMap-Pumpkin-LivePlayers").factory()
    );

    LivePlayers(PluginConfig config, Collection<BmMap> maps) {
        this.config = config;
        this.maps = maps;
        this.skins = new PlayerSkins(maps);

        for (BmMap map : maps) {
            if (map.getWorld() instanceof MCAWorld world) playerMaps.add(new PlayerMap(map, world));
        }
    }

    public static void register() {
        BlueMapAPI.onEnable(api -> {
            try {
                enable(api);
            } catch (ConfigurationException ex) {
                ex.printLog(Logger.global);
            } catch (IOException | RuntimeException ex) {
                Logger.global.logError("Failed to enable live-players!", ex);
            }
        });
    }

    private static void enable(BlueMapAPI api) throws IOException, ConfigurationException {
        BlueMapService blueMap = ((BlueMapAPIImpl) api).blueMapService();
        PluginConfig config = loadPluginConfig(((BlueMapConfigManager) blueMap.getConfig()).getConfigManager());

        if (config.isLivePlayerMarkers() && blueMap.getConfig().getWebappConfig().isEnabled())
            registerScript(api);

        LivePlayers livePlayers = new LivePlayers(config, blueMap.getMaps().values());
        BlueMapAPI.onDisable(a -> livePlayers.stop());
        livePlayers.start();
    }

    /**
     * The BlueMap CLI doesn't use the plugin-config, so we have to load it
     */
    static PluginConfig loadPluginConfig(ConfigManager configManager) throws IOException, ConfigurationException {
        Path configFile = configManager.resolveConfigFile(PLUGIN_CONFIG_NAME);
        if (!Files.exists(configFile))
            Files.writeString(configFile, configManager.loadConfigTemplate(PLUGIN_CONFIG_NAME).build());
        return configManager.loadConfig(PLUGIN_CONFIG_NAME, PluginConfig.class);
    }

    private static void registerScript(BlueMapAPI api) throws IOException {
        byte[] script;
        try (InputStream in = Objects.requireNonNull(LivePlayers.class.getResourceAsStream("/" + SCRIPT))) {
            script = in.readAllBytes();
        }
        Files.write(api.getWebApp().getWebRoot().resolve(SCRIPT), script);

        // browsers cache the script, so the url has to change with its content
        api.getWebApp().registerScript(SCRIPT + "?" + Integer.toHexString(Arrays.hashCode(script)));
    }

    private void start() {
        if (config.getPlayerRenderLimit() > 0) maps.forEach(renderPause::attachTo);

        update(); // once before any rendering starts
        executor.scheduleWithFixedDelay(this::update, UPDATE_INTERVAL_MILLIS, UPDATE_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);

        int writeMarkersInterval = config.getWriteMarkersInterval();
        if (writeMarkersInterval > 0)
            executor.scheduleWithFixedDelay(() -> maps.forEach(BmMap::saveMarkerState), writeMarkersInterval, writeMarkersInterval, TimeUnit.SECONDS);
    }

    private void stop() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }

        renderPause.setPaused(false);
        for (PlayerMap map : playerMaps) map.write(List.of());
    }

    void update() {
        try {
            for (PlayerMap map : playerMaps) map.findServer();
            servers.values().forEach(ServerPlayers::update);

            Map<UUID, ServerPlayer> online = servers.values().stream()
                    .flatMap(server -> server.get().stream())
                    .collect(Collectors.toMap(ServerPlayer::uuid, player -> player, (a, b) -> a));

            int renderLimit = config.getPlayerRenderLimit();
            if (renderPause.setPaused(renderLimit > 0 && online.size() >= renderLimit))
                Logger.global.logInfo(online.size() >= renderLimit ?
                        "Pausing rendering, because there are %d players online".formatted(online.size()) :
                        "Resuming rendering");

            if (config.isSkinDownload()) skins.update(online.keySet());

            for (PlayerMap map : playerMaps) map.write(config.isLivePlayerMarkers() ? map.getPlayers() : List.of());
        } catch (RuntimeException ex) { // an exception would stop all further updates
            Logger.global.noFloodError("bluemap-pumpkin-update", "Failed to update live-players!", ex);
        }
    }

    private class PlayerMap {

        private final BmMap map;
        private final MCAWorld world;
        private @Nullable Path file;
        private @Nullable String lastWritten;

        PlayerMap(BmMap map, MCAWorld world) {
            this.map = map;
            this.world = world;
        }

        void findServer() {
            if (file != null) return;
            file = ServerPlayers.find(world.getWorldFolder()); // doesn't exist until the server has been started with the plugin
            if (file != null && servers.putIfAbsent(file, new ServerPlayers(file)) == null)
                Logger.global.logInfo("Reading live-players from: " + file);
        }

        List<ServerPlayer> getPlayers() {
            return file != null ? servers.get(file).get() : List.of();
        }

        /**
         * The CLI has no live-data for players, but its webserver falls back to what is in the storage
         */
        void write(List<ServerPlayer> players) {
            String json = toJson(players, world, config);
            if (json.equals(lastWritten)) return;
            try {
                map.getStorage().players().write((Writer writer) -> writer.write(json));
                lastWritten = json;
            } catch (IOException | RuntimeException ex) {
                Logger.global.noFloodError("bluemap-pumpkin-write", "Failed to save players for map '" + map.getId() + "'!", ex);
            }
        }

    }

    /**
     * Same format as in BlueMap's own LivePlayersDataSupplier
     */
    static String toJson(List<ServerPlayer> players, MCAWorld world, PluginConfig config) {
        JsonArray array = new JsonArray();
        for (ServerPlayer player : players) {
            boolean foreign = !player.isInWorld(world);
            if (foreign && config.isHideDifferentWorld()) continue;
            if (player.isHidden(config)) continue;

            JsonObject position = new JsonObject();
            position.addProperty("x", player.x());
            position.addProperty("y", player.y());
            position.addProperty("z", player.z());

            JsonObject rotation = new JsonObject();
            rotation.addProperty("pitch", player.pitch());
            rotation.addProperty("yaw", player.yaw());
            rotation.addProperty("roll", 0);

            JsonObject json = new JsonObject();
            json.addProperty("uuid", player.uuid().toString());
            json.addProperty("name", player.name());
            json.addProperty("foreign", foreign);
            json.add("position", position);
            json.add("rotation", rotation);
            array.add(json);
        }

        JsonObject root = new JsonObject();
        root.add("players", array);
        return root.toString();
    }

}
