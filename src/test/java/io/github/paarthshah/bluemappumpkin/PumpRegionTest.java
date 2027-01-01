package io.github.paarthshah.bluemappumpkin;

import com.flowpowered.math.vector.Vector2i;
import de.bluecolored.bluemap.core.resources.pack.PackVersion;
import de.bluecolored.bluemap.core.resources.pack.datapack.DataPack;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.BlockState;
import de.bluecolored.bluemap.core.world.Chunk;
import de.bluecolored.bluemap.core.world.ChunkConsumer;
import de.bluecolored.bluemap.core.world.Entity;
import de.bluecolored.bluemap.core.world.LightData;
import de.bluecolored.bluemap.core.world.Region;
import de.bluecolored.bluemap.core.world.mca.MCAWorld;
import de.bluecolored.bluemap.core.world.mca.entity.chunk.MCAEntityChunk;
import de.bluecolored.bluemap.core.world.mca.entity.chunk.MCAEntityChunkLoader;
import de.bluecolored.bluemap.core.world.mca.region.RegionType;
import io.airlift.compress.zstd.ZstdCompressor;
import net.jpountz.xxhash.XXHashFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class PumpRegionTest {

    private static final int STATUS_FULL = 9;

    @TempDir
    Path worldFolder;

    private Path regionFolder;
    private MCAWorld world;

    @BeforeAll
    public static void loadAddon() {
        new BlueMapPumpkinAddon().run();
    }

    @BeforeEach
    public void setup() throws Exception {
        regionFolder = worldFolder.resolve("dimensions/minecraft/overworld/region");
        Files.createDirectories(regionFolder);
        world = MCAWorld.load(worldFolder, DataPack.DIMENSION_OVERWORLD, null, new DataPack(new PackVersion(0, 0)));
    }

    @Test
    public void testChunkData() throws IOException {
        // chunk (-1, -2) is in region (-1, -1) and has the local position (31, 30)
        writeRegion(-1, -1, Map.of(30 << 5 | 31, frame(chunk(4, STATUS_FULL, 1234))));

        Chunk chunk = world.getChunk(-1, -2);
        assertTrue(chunk.isGenerated());
        assertTrue(chunk.hasLightData());
        assertEquals(1234, chunk.getInhabitedTime());
        assertEquals(-64, chunk.getMinY(0, 0));
        assertEquals(-17, chunk.getMaxY(0, 0));

        // heightmaps
        assertTrue(chunk.hasWorldSurfaceHeights());
        assertFalse(chunk.hasOceanFloorHeights());
        assertEquals(5 - 64, chunk.getWorldSurfaceY(0, 0));
        assertEquals(-64, chunk.getWorldSurfaceY(1, 0));

        // section 0: homogeneous, uniform sky-light
        BlockState log = new BlockState(Key.minecraft("oak_log"), Map.of("axis", "y"));
        assertEquals(log, chunk.getBlockState(-3, -64, -20));
        assertEquals(log, chunk.getBlockState(-16, -49, -32));
        assertLight(chunk, 0, -64, 0, 15, 0);

        // section 1: indexed (index = y,z,x), full block-light, dark sky
        assertEquals(new BlockState(Key.minecraft("stone")), chunk.getBlockState(0, -48, 0));
        assertEquals(log, chunk.getBlockState(1, -46, 3));
        assertLight(chunk, 0, -48, 0, 0, 0x3);
        assertLight(chunk, 1, -48, 0, 0, 0xA);

        // section 2: dense
        assertEquals(log, chunk.getBlockState(1, -30, 3));
        assertEquals(new BlockState(Key.minecraft("stone")), chunk.getBlockState(2, -30, 3));

        // outside
        assertEquals(BlockState.AIR, chunk.getBlockState(0, 0, 0));
        assertEquals(BlockState.AIR, chunk.getBlockState(0, -65, 0));

        // block-entities
        assertNotNull(chunk.getBlockEntity(-3, -60, -20));
        assertEquals(Key.minecraft("chest"), chunk.getBlockEntity(-3, -60, -20).getId());

        // not existing chunk
        assertFalse(world.getChunk(-2, -2).isGenerated());
    }

    @Test
    public void testLightIsOnlyUsedFromFullChunks() throws IOException {
        writeRegion(0, 0, Map.of(0, frame(chunk(4, 5, 0))));
        assertTrue(world.getChunk(0, 0).isGenerated());
        assertFalse(world.getChunk(0, 0).hasLightData());
    }

    @Test
    public void testChangeDetection() throws IOException {
        writeRegion(0, 0, Map.of(0, frame(chunk(4, STATUS_FULL, 1)), 33, frame(chunk(4, STATUS_FULL, 1))));
        Map<Integer, Integer> before = listChunks();
        assertEquals(before, listChunks());

        writeRegion(0, 0, Map.of(0, frame(chunk(4, STATUS_FULL, 2)), 33, frame(chunk(4, STATUS_FULL, 1))));
        Map<Integer, Integer> after = listChunks();

        assertEquals(before.keySet(), after.keySet());
        assertNotEquals(before.get(0), after.get(0));
        assertEquals(before.get(33), after.get(33));
    }

    @Test
    public void testFingerprintChangesWhenSectorsAreReused() throws IOException {
        Path file = writeRegion(0, 0, Map.of(0, frame(chunk(4, STATUS_FULL, 1))));
        long before = loadUncachedRegion().fingerprint();
        assertEquals(before, loadUncachedRegion().fingerprint());

        // same location-table, different time
        Files.setLastModifiedTime(file, FileTime.fromMillis(12345));
        assertNotEquals(before, loadUncachedRegion().fingerprint());
    }

    @Test
    public void testInvalidData() throws IOException {
        byte[] corrupted = frame(chunk(4, STATUS_FULL, 1));
        corrupted[5] ^= 1; // checksum
        writeRegion(0, 0, Map.of(
                0, corrupted,
                1, frame(chunk(5, STATUS_FULL, 1)),
                2, frame(Arrays.copyOf(chunk(4, STATUS_FULL, 1), 300)),
                3, frame(chunk(4, STATUS_FULL, 1))
        ));

        Region<Chunk> region = world.getRegion(0, 0);
        assertThrows(IOException.class, () -> region.loadChunk(0, 0));
        assertTrue(assertThrows(IOException.class, () -> region.loadChunk(1, 0)).getMessage().contains("version 5"));
        assertThrows(IOException.class, () -> region.loadChunk(2, 0));

        // broken chunks don't prevent other chunks from being loaded
        List<Integer> loaded = new ArrayList<>();
        List<Integer> failed = new ArrayList<>();
        region.iterateAllChunks(new ChunkConsumer<>() {
            @Override
            public void accept(int chunkX, int chunkZ, Chunk chunk) {
                loaded.add(chunkX);
            }

            @Override
            public void fail(int chunkX, int chunkZ, IOException exception) {
                failed.add(chunkX);
            }
        });
        assertEquals(List.of(3), loaded);
        assertEquals(List.of(0, 1, 2), failed);

        Files.write(regionFolder.resolve("r.1.0.pump"), new byte[10000]);
        assertThrows(IOException.class, () -> world.getRegion(1, 0).loadChunk(32, 0));
    }

    @Test
    public void testTerrainInEntityFolder() throws IOException {
        writeRegion(0, 0, Map.of(0, frame(chunk(4, STATUS_FULL, 1))));
        assertThrows(IOException.class, () -> loadUncachedRegion().loadChunk(0, 0));
    }

    @Test
    public void testRegionIsListed() throws IOException {
        writeRegion(-2, 3, Map.of(0, frame(chunk(4, STATUS_FULL, 1))));
        assertEquals(List.of(new Vector2i(-2, 3)), List.copyOf(world.listRegions()));
        assertInstanceOf(PumpRegion.class, world.getRegion(-2, 3));
    }

    @Test
    public void testEntities() throws IOException {
        writeRegion(0, 0, Map.of(0, frame(entities(false)), 1, frame(entities(true))));

        Region<MCAEntityChunk> region = loadUncachedRegion();
        for (int x = 0; x < 2; x++) {
            Entity[] entities = region.loadChunk(x, 0).getEntities();
            assertEquals(1, entities.length);
            assertEquals(Key.minecraft("pig"), entities[0].getId());
        }
    }

    /** always creates a new (not cached) region-instance */
    private Region<MCAEntityChunk> loadUncachedRegion() {
        return RegionType.loadRegion(new MCAEntityChunkLoader(), regionFolder, 0, 0);
    }

    private void assertLight(Chunk chunk, int x, int y, int z, int sky, int block) {
        LightData light = chunk.getLightData(x, y, z, new LightData(-1, -1));
        assertEquals(sky, light.getSkyLight());
        assertEquals(block, light.getBlockLight());
    }

    private Map<Integer, Integer> listChunks() throws IOException {
        Map<Integer, Integer> chunks = new HashMap<>();
        world.getRegion(0, 0).iterateAllChunks((ChunkConsumer.ListOnly<Chunk>) (x, z, hash) -> chunks.put(z << 5 | x, hash));
        return chunks;
    }

    private Path writeRegion(int x, int z, Map<Integer, byte[]> frames) throws IOException {
        ByteBuffer file = ByteBuffer.allocate(1 << 20);
        file.put("PUMP".getBytes()).putInt(1).putInt(x).putInt(z);

        int sector = 33;
        for (Map.Entry<Integer, byte[]> entry : frames.entrySet()) {
            int index = entry.getKey();
            byte[] frame = entry.getValue();
            file.putInt(256 + index * 8, sector);
            file.putInt(256 + index * 8 + 4, frame.length);
            file.put(sector * 256, frame);
            sector += Math.ceilDiv(frame.length, 256);
        }

        return Files.write(regionFolder.resolve("r." + x + "." + z + ".pump"), Arrays.copyOf(file.array(), sector * 256));
    }

    private static byte[] frame(byte[] data) {
        ZstdCompressor compressor = new ZstdCompressor();
        byte[] compressed = new byte[compressor.maxCompressedLength(data.length)];
        int size = compressor.compress(data, 0, data.length, compressed, 0, compressed.length);
        return ByteBuffer.allocate(12 + size)
                .putInt(data.length)
                .putLong(XXHashFactory.safeInstance().hash64().hash(data, 0, data.length, 0))
                .put(compressed, 0, size)
                .array();
    }

    private static byte[] chunk(int version, int status, long inhabitedTime) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);

        out.writeBytes("PCHK");
        out.writeByte(version);
        out.writeInt(5141);
        out.writeInt(0);
        out.writeInt(0);
        out.writeInt(-64);
        out.writeByte(status);
        out.writeByte(0x31);
        out.writeLong(inhabitedTime);

        // heightmaps
        out.writeByte(2);
        out.writeByte(4); // not used by bluemap
        out.writeShort(1);
        out.writeLong(99);
        out.writeByte(0);
        out.writeShort(37);
        out.writeLong(5);
        for (int i = 1; i < 37; i++) out.writeLong(0);

        // tables
        out.writeShort(2);
        out.writeUTF("minecraft:stone");
        out.writeByte(0);
        out.writeUTF("minecraft:oak_log");
        out.writeByte(1);
        out.writeUTF("axis");
        out.writeUTF("y");
        out.writeShort(2);
        out.writeUTF("minecraft:plains");
        out.writeUTF("minecraft:desert");
        out.writeShort(1);
        out.writeUTF("minecraft:stone");
        out.writeShort(0);

        // sections
        int logIndex = 2 << 8 | 3 << 4 | 1;
        out.writeShort(3);

        // section 0: homogeneous blocks, homogeneous biome, uniform sky-light
        out.writeByte(0);
        out.writeShort(1);
        out.writeByte(0);
        out.writeShort(0);
        out.writeByte(0x08);
        out.writeByte(15);

        // section 1: indexed blocks, indexed biomes, full block-light
        byte[] indices = new byte[4096];
        indices[logIndex] = 1;
        out.writeByte(1);
        out.writeShort(2);
        out.writeShort(0);
        out.writeShort(1);
        out.write(indices);
        out.writeByte(1);
        out.writeByte(2);
        out.writeShort(0);
        out.writeShort(1);
        out.write(new byte[64]);
        out.writeByte(0x01);
        byte[] light = new byte[2048];
        light[0] = (byte) 0xA3;
        out.write(light);

        // section 2: dense blocks, homogeneous biome, no light
        out.writeByte(2);
        for (int i = 0; i < 4096; i++) out.writeShort(i == logIndex ? 1 : 0);
        out.writeByte(0);
        out.writeShort(1);
        out.writeByte(0);

        // ticks
        out.writeInt(2);
        out.write(new byte[2 * 19]);
        out.writeInt(0);

        // block-entities
        byte[] blockEntity = blockEntity();
        out.writeInt(1);
        out.writeInt(blockEntity.length);
        out.write(blockEntity);

        // custom-data and preserved tags
        for (int i = 0; i < 2; i++) {
            out.writeInt(2);
            out.writeShort(0x0A00);
        }

        return bytes.toByteArray();
    }

    private static byte[] blockEntity() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10);
        out.writeByte(8);
        out.writeUTF("id");
        out.writeUTF("minecraft:chest");
        writeIntTag(out, "x", -3);
        writeIntTag(out, "y", -60);
        writeIntTag(out, "z", -20);
        out.writeByte(0);
        return bytes.toByteArray();
    }

    private static void writeIntTag(DataOutputStream out, String name, int value) throws IOException {
        out.writeByte(3);
        out.writeUTF(name);
        out.writeInt(value);
    }

    private static byte[] entities(boolean namedRoot) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10);
        if (namedRoot) out.writeUTF("");
        out.writeByte(9);
        out.writeUTF("Entities");
        out.writeByte(10);
        out.writeInt(1);
        out.writeByte(8);
        out.writeUTF("id");
        out.writeUTF("minecraft:pig");
        out.writeByte(0);
        out.writeByte(0);
        return bytes.toByteArray();
    }

}
