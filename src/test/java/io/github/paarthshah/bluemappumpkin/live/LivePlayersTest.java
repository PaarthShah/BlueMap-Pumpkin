package io.github.paarthshah.bluemappumpkin.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.bluecolored.bluemap.common.config.ConfigManager;
import de.bluecolored.bluemap.common.config.PluginConfig;
import de.bluecolored.bluemap.core.resources.pack.PackVersion;
import de.bluecolored.bluemap.core.resources.pack.datapack.DataPack;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.mca.MCAWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class LivePlayersTest {

    private static final String VISIBLE = """
            {"uuid":"069a79f4-44e9-4726-a5be-fca90e38aaf5","name":"Player","world":"world","dimension":"minecraft:overworld",\
            "x":1.5,"y":64.0,"z":-3.25,"pitch":10.0,"yaw":-90.0,"gamemode":"survival",\
            "sneaking":false,"invisible":false,"vanished":false,"skyLight":7,"blockLight":3}""";

    @TempDir
    Path root;

    private MCAWorld world;

    @BeforeEach
    public void setup() throws Exception {
        world = world("world", DataPack.DIMENSION_OVERWORLD);
    }

    @Test
    public void testDefaultConfig() throws Exception {
        PluginConfig config = config("");
        assertTrue(Files.exists(root.resolve("config/plugin.conf")));
        assertEquals(List.of("spectator"), config.getHiddenGameModes());

        assertShown(config, VISIBLE);
        assertShown(config, VISIBLE.replace("\"sneaking\":false", "\"sneaking\":true"));
        assertHidden(config, VISIBLE.replace("\"invisible\":false", "\"invisible\":true"));
        assertHidden(config, VISIBLE.replace("\"vanished\":false", "\"vanished\":true"));
        assertHidden(config, VISIBLE.replace("survival", "spectator"));
    }

    @Test
    public void testChangedConfig() throws Exception {
        PluginConfig config = config("""
                hidden-game-modes: ["creative"]
                hide-vanished: false
                hide-invisible: false
                hide-sneaking: true
                """);
        assertShown(config, VISIBLE);
        assertHidden(config, VISIBLE.replace("\"sneaking\":false", "\"sneaking\":true"));
        assertShown(config, VISIBLE.replace("\"invisible\":false", "\"invisible\":true"));
        assertShown(config, VISIBLE.replace("\"vanished\":false", "\"vanished\":true"));
        assertShown(config, VISIBLE.replace("survival", "spectator"));
        assertHidden(config, VISIBLE.replace("survival", "creative"));
    }

    @Test
    public void testLightThresholds() throws Exception {
        // the player has sky-light 7 and block-light 3, both have to be below to hide the player
        assertHidden(config("hide-below-sky-light: 8, hide-below-block-light: 4"), VISIBLE);
        assertShown(config("hide-below-sky-light: 7, hide-below-block-light: 4"), VISIBLE);
        assertShown(config("hide-below-sky-light: 8, hide-below-block-light: 3"), VISIBLE);
        assertShown(config("hide-below-sky-light: 16"), VISIBLE);
    }

    @Test
    public void testOtherWorlds() throws Exception {
        PluginConfig config = config("");
        assertFalse(json(config, world, VISIBLE).get("foreign").getAsBoolean());

        MCAWorld nether = world("world", DataPack.DIMENSION_THE_NETHER);
        assertTrue(json(config, nether, VISIBLE).get("foreign").getAsBoolean());

        // worlds that are created by plugins are inside the main world
        MCAWorld arena = world("world/arena", DataPack.DIMENSION_OVERWORLD);
        assertTrue(json(config, arena, VISIBLE).get("foreign").getAsBoolean());
        assertFalse(json(config, arena, VISIBLE.replace("\"world\":\"world\"", "\"world\":\"arena\"")).get("foreign").getAsBoolean());

        PluginConfig hide = config("hide-different-world: true");
        assertEquals(1, LivePlayers.toJson(read(VISIBLE), world, hide).split("uuid").length - 1);
        assertEquals("{\"players\":[]}", LivePlayers.toJson(read(VISIBLE), nether, hide));
    }

    @Test
    public void testJsonFormat() throws Exception {
        assertEquals(JsonParser.parseString("""
                {"uuid":"069a79f4-44e9-4726-a5be-fca90e38aaf5","name":"Player","foreign":false,
                "position":{"x":1.5,"y":64.0,"z":-3.25},"rotation":{"pitch":10.0,"yaw":-90.0,"roll":0}}
                """), json(config(""), world, VISIBLE));
    }

    @Test
    public void testFileIsFoundAndTimesOut() throws IOException {
        assertNull(ServerPlayers.find(world.getWorldFolder()));
        Path file = write("{\"version\":1,\"players\":[" + VISIBLE + "]}");
        assertEquals(file, ServerPlayers.find(world.getWorldFolder()));
        assertEquals(file, ServerPlayers.find(world.getWorldFolder().resolve("arena")));

        ServerPlayers players = new ServerPlayers(file);
        players.update();
        assertEquals(1, players.get().size());

        // the server crashed
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().minusSeconds(60)));
        players.update();
        assertEquals(0, players.get().size());

        // and is running again
        Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
        players.update();
        assertEquals(1, players.get().size());

        // and is stopped
        Files.delete(file);
        players.update();
        assertEquals(0, players.get().size());
    }

    @Test
    public void testInvalidFile() throws IOException {
        String valid = "{\"version\":1,\"players\":[" + VISIBLE + "]}";
        for (String invalid : List.of("", "{}", "{\"version\":1", valid.replace("\"version\":1", "\"version\":2"), valid.replace("\"name\":\"Player\",", ""))) {
            ServerPlayers players = new ServerPlayers(write(valid));
            players.update();
            assertEquals(1, players.get().size());

            Files.setLastModifiedTime(write(invalid), FileTime.from(Instant.now().plusMillis(5)));
            players.update();
            assertEquals(0, players.get().size(), invalid);
        }
    }

    @Test
    public void testRenderPause() throws Exception {
        RenderPause pause = new RenderPause();
        assertFalse(pause.setPaused(false));
        assertTrue(pause.setPaused(true));
        assertFalse(pause.setPaused(true));

        Thread renderThread = new Thread(pause::awaitResume);
        renderThread.start();
        assertFalse(renderThread.join(Duration.ofMillis(200)));

        assertTrue(pause.setPaused(false));
        assertTrue(renderThread.join(Duration.ofSeconds(5)));
    }

    private MCAWorld world(String folder, Key dimension) throws Exception {
        Path worldFolder = root.resolve("server").resolve(folder);
        Files.createDirectories(worldFolder.resolve("dimensions/minecraft").resolve(dimension.getValue()));
        return MCAWorld.load(worldFolder, dimension, null, new DataPack(new PackVersion(0, 0)));
    }

    private PluginConfig config(String content) throws Exception {
        Path folder = Files.createDirectories(root.resolve("config"));
        Files.deleteIfExists(folder.resolve("plugin.conf"));
        if (!content.isEmpty()) Files.writeString(folder.resolve("plugin.conf"), content);
        return LivePlayers.loadPluginConfig(new ConfigManager(folder));
    }

    private Path write(String content) throws IOException {
        Path file = root.resolve("server").resolve(ServerPlayers.FILE);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }

    private List<ServerPlayer> read(String player) throws IOException {
        ServerPlayers players = new ServerPlayers(write("{\"version\":1,\"players\":[" + player + "]}"));
        players.update();
        assertEquals(1, players.get().size());
        return players.get();
    }

    private JsonObject json(PluginConfig config, MCAWorld world, String player) throws IOException {
        JsonArray players = JsonParser.parseString(LivePlayers.toJson(read(player), world, config)).getAsJsonObject().getAsJsonArray("players");
        assertEquals(1, players.size());
        return players.get(0).getAsJsonObject();
    }

    private void assertShown(PluginConfig config, String player) throws IOException {
        assertFalse(read(player).getFirst().isHidden(config));
    }

    private void assertHidden(PluginConfig config, String player) throws IOException {
        assertTrue(read(player).getFirst().isHidden(config));
    }

}
