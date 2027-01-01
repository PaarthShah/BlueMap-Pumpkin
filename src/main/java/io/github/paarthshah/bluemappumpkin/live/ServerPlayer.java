package io.github.paarthshah.bluemappumpkin.live;

import com.google.gson.JsonObject;
import de.bluecolored.bluemap.common.config.PluginConfig;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.mca.MCAWorld;

import java.util.UUID;

/**
 * An online player, as written by the Pumpkin plugin
 */
record ServerPlayer(
        UUID uuid, String name,
        String world, String dimension,
        double x, double y, double z,
        float pitch, float yaw,
        String gamemode,
        boolean sneaking, boolean invisible, boolean vanished,
        int skyLight, int blockLight
) {

    static ServerPlayer fromJson(JsonObject json) {
        return new ServerPlayer(
                UUID.fromString(json.get("uuid").getAsString()),
                json.get("name").getAsString(),
                json.get("world").getAsString(),
                json.get("dimension").getAsString(),
                json.get("x").getAsDouble(),
                json.get("y").getAsDouble(),
                json.get("z").getAsDouble(),
                json.get("pitch").getAsFloat(),
                json.get("yaw").getAsFloat(),
                json.get("gamemode").getAsString(),
                json.get("sneaking").getAsBoolean(),
                json.get("invisible").getAsBoolean(),
                json.get("vanished").getAsBoolean(),
                json.get("skyLight").getAsInt(),
                json.get("blockLight").getAsInt()
        );
    }

    /**
     * Same rules as in BlueMap's own PluginLivePlayerInfoTransformer
     */
    boolean isHidden(PluginConfig config) {
        if (config.isHideInvisible() && invisible) return true;
        if (config.isHideVanished() && vanished) return true;
        if (config.isHideSneaking() && sneaking) return true;
        if (config.getHiddenGameModes().contains(gamemode)) return true;
        return skyLight < config.getHideBelowSkyLight() &&
                blockLight < config.getHideBelowBlockLight();
    }

    /**
     * Pumpkin names its worlds after their folder
     */
    boolean isInWorld(MCAWorld mapWorld) {
        return mapWorld.getWorldFolder().toAbsolutePath().normalize().endsWith(world) &&
                mapWorld.getDimension().equals(Key.parse(dimension));
    }

}
