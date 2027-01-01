package io.github.paarthshah.bluemappumpkin.live;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import de.bluecolored.bluemap.core.logger.Logger;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The online players of one Pumpkin server, read from the file that the Pumpkin plugin keeps up to date
 */
class ServerPlayers {

    static final Path FILE = Path.of("plugins", "data", "bluemap-pumpkin", "players.json");

    private static final int FORMAT_VERSION = 1; // has to match the version in lib.rs
    private static final long TIMEOUT_MILLIS = 10_000;

    private final Path file;
    private @Nullable FileTime lastModified;
    private List<ServerPlayer> players = List.of();

    ServerPlayers(Path file) {
        this.file = file;
    }

    List<ServerPlayer> get() {
        return players;
    }

    void update() {
        try {
            FileTime modified = Files.getLastModifiedTime(file);

            // the file is written all the time, if it isn't then the server is not running (e.g. because it crashed)
            if (System.currentTimeMillis() - modified.toMillis() > TIMEOUT_MILLIS) {
                lastModified = null;
                players = List.of();
                return;
            }

            if (modified.equals(lastModified)) return;
            players = parse(Files.readString(file));
            lastModified = modified;
        } catch (NoSuchFileException ex) {
            lastModified = null;
            players = List.of();
        } catch (IOException | RuntimeException ex) {
            // don't keep showing players that might want to be hidden by now
            lastModified = null;
            players = List.of();
            Logger.global.noFloodWarning("bluemap-pumpkin-players", "Failed to read players from '%s': %s".formatted(file, ex));
        }
    }

    private static List<ServerPlayer> parse(String json) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        if (root.get("version").getAsInt() != FORMAT_VERSION)
            throw new JsonParseException("Unsupported version, make sure to use the same version of the BlueMap-addon and the Pumpkin plugin");

        List<ServerPlayer> players = new ArrayList<>();
        for (JsonElement player : root.getAsJsonArray("players"))
            players.add(ServerPlayer.fromJson(player.getAsJsonObject()));
        return players;
    }

    /**
     * Searches for the file, starting at the folder of a world
     */
    static @Nullable Path find(Path worldFolder) {
        Path file = findInParents(worldFolder.toAbsolutePath().normalize());
        if (file != null) return file;

        try {
            return findInParents(worldFolder.toRealPath()); // the world might be linked from somewhere else
        } catch (IOException ex) {
            return null;
        }
    }

    private static @Nullable Path findInParents(Path folder) {
        for (Path parent = folder.getParent(); parent != null; parent = parent.getParent()) {
            Path file = parent.resolve(FILE);
            if (Files.exists(file)) return file;
        }
        return null;
    }

}
