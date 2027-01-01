package io.github.paarthshah.bluemappumpkin;

import de.bluecolored.bluemap.core.logger.Logger;
import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.BlockEntity;
import de.bluecolored.bluemap.core.world.BlockState;
import de.bluecolored.bluemap.core.world.DimensionType;
import de.bluecolored.bluemap.core.world.LightData;
import de.bluecolored.bluemap.core.world.biome.Biome;
import de.bluecolored.bluemap.core.world.mca.MCAUtil;
import de.bluecolored.bluemap.core.world.mca.MCAWorld;
import de.bluecolored.bluemap.core.world.mca.PackedIntArrayAccess;
import de.bluecolored.bluemap.core.world.mca.chunk.MCAChunk;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import static de.bluecolored.bluemap.core.world.mca.MCAUtil.ceilLog2;
import static de.bluecolored.bluemap.core.world.mca.MCAUtil.chunkIndex16;
import static de.bluecolored.bluemap.core.world.mca.MCAUtil.linearIndex16;
import static de.bluecolored.bluemap.core.world.mca.MCAUtil.linearIndex4;

/**
 * The binary (non-nbt) chunk-format "PCHK", used in the region-files of the Pumpkin server-software.
 * @see PumpRegion
 * @see <a href="https://github.com/Pumpkin-MC/pump-spec/blob/master/SPEC.md#chapter-5-native-chunk-payload-schema-pchk-v4">PUMP Format Specification, Chapter 5</a>
 */
public class PumpChunk extends MCAChunk {

    private static final int MAGIC = 0x5043484B; // "PCHK"
    private static final int SUPPORTED_VERSION = 4;
    private static final int HEADER_SIZE = 4 + 1 + 4; // magic, version, data-version

    private static final int STATUS_EMPTY = 0;
    private static final int STATUS_FULL = 9;

    private static final int HEIGHTMAP_WORLD_SURFACE = 0;
    private static final int HEIGHTMAP_OCEAN_FLOOR = 2;

    private static final int BLOCK_LIGHT_FULL = 0x01;
    private static final int SKY_LIGHT_FULL = 0x02;
    private static final int BLOCK_LIGHT_UNIFORM = 0x04;
    private static final int SKY_LIGHT_UNIFORM = 0x08;
    private static final int LIGHT_ARRAY_SIZE = BLOCKS_PER_SECTION / 2;

    private static final byte[][] UNIFORM_LIGHT = new byte[16][LIGHT_ARRAY_SIZE]; // shared, never modified
    static {
        for (int level = 0; level < UNIFORM_LIGHT.length; level++)
            Arrays.fill(UNIFORM_LIGHT[level], (byte) (level << 4 | level));
    }

    private static final int SCHEDULED_TICK_SIZE = 19;

    private final boolean generated;
    private final boolean hasLightData;
    private final long inhabitedTime;

    private final int skyLight;
    private final int worldMinY;

    private final PackedIntArrayAccess worldSurfaceHeights;
    private final PackedIntArrayAccess oceanFloorHeights;

    private final Section[] sections;
    private final int sectionMin;

    private final Map<Long, BlockEntity> blockEntities;

    private PumpChunk(MCAWorld world, int dataVersion, ByteBuffer data) throws IOException {
        super(world, new Data() {
            @Override
            public int getDataVersion() {
                return dataVersion;
            }
        });

        data.getInt(); // x
        data.getInt(); // z
        this.sectionMin = data.getInt() >> 4;

        int status = readUByte(data);
        this.generated = status != STATUS_EMPTY;
        this.hasLightData = status == STATUS_FULL;

        data.get(); // flags
        this.inhabitedTime = data.getLong();

        DimensionType dimensionType = world.getDimensionType();
        this.worldMinY = dimensionType.getMinY();
        this.skyLight = dimensionType.hasSkylight() ? 15 : 0;

        // heightmaps
        long[] worldSurface = EMPTY_LONG_ARRAY;
        long[] oceanFloor = EMPTY_LONG_ARRAY;
        int heightmapCount = readUByte(data);
        for (int i = 0; i < heightmapCount; i++) {
            int type = readUByte(data);
            long[] heights = new long[readUShort(data)];
            for (int j = 0; j < heights.length; j++) heights[j] = data.getLong();

            if (type == HEIGHTMAP_WORLD_SURFACE) worldSurface = heights;
            else if (type == HEIGHTMAP_OCEAN_FLOOR) oceanFloor = heights;
        }

        int bitsPerHeightmapElement = ceilLog2(dimensionType.getHeight() + 1);
        this.worldSurfaceHeights = new PackedIntArrayAccess(bitsPerHeightmapElement, worldSurface);
        this.oceanFloorHeights = new PackedIntArrayAccess(bitsPerHeightmapElement, oceanFloor);

        // tables
        BlockState[] blockStates = new BlockState[readUShort(data)];
        for (int i = 0; i < blockStates.length; i++) blockStates[i] = readBlockState(data);

        Biome[] biomes = new Biome[readUShort(data)];
        for (int i = 0; i < biomes.length; i++) {
            Biome biome = world.getDataPack().getBiome(readKey(data));
            biomes[i] = biome != null ? biome : Biome.DEFAULT;
        }

        for (int i = 0; i < 2; i++) { // block- and fluid-tick targets
            int count = readUShort(data);
            for (int j = 0; j < count; j++) skip(data, readUShort(data));
        }

        // sections
        this.sections = new Section[readUShort(data)];
        for (int i = 0; i < sections.length; i++) sections[i] = new Section(data, blockStates, biomes);

        for (int i = 0; i < 2; i++) // scheduled block- and fluid-ticks
            skip(data, Integer.toUnsignedLong(data.getInt()) * SCHEDULED_TICK_SIZE);

        // block-entities
        this.blockEntities = new HashMap<>();
        int blockEntityCount = data.getInt();
        for (int i = 0; i < blockEntityCount; i++) {
            BlockEntity blockEntity = readBlockEntity(data);
            if (blockEntity == null) continue;
            blockEntities.put(chunkIndex16(blockEntity.getX(), blockEntity.getY(), blockEntity.getZ()), blockEntity);
        }

        // (ignoring custom-data and preserved tags)
    }

    @Override
    public boolean isGenerated() {
        return generated;
    }

    @Override
    public boolean hasLightData() {
        return hasLightData;
    }

    @Override
    public long getInhabitedTime() {
        return inhabitedTime;
    }

    @Override
    public BlockState getBlockState(int x, int y, int z) {
        Section section = getSection(y >> 4);
        return section != null ? section.getBlockState(x, y, z) : BlockState.AIR;
    }

    @Override
    public Biome getBiome(int x, int y, int z) {
        Section section = getSection(y >> 4);
        return section != null ? section.getBiome(x, y, z) : Biome.DEFAULT;
    }

    @Override
    public LightData getLightData(int x, int y, int z, LightData target) {
        if (!hasLightData) return target.set(skyLight, 0);

        int sectionY = y >> 4;
        Section section = getSection(sectionY);
        if (section == null) return (sectionY < sectionMin) ? target.set(0, 0) : target.set(skyLight, 0);

        return section.getLightData(x, y, z, target);
    }

    @Override
    public int getMinY(int x, int z) {
        return sectionMin * 16;
    }

    @Override
    public int getMaxY(int x, int z) {
        return (sectionMin + sections.length) * 16 - 1;
    }

    @Override
    public boolean hasWorldSurfaceHeights() {
        return worldSurfaceHeights.isCorrectSize(VALUES_PER_HEIGHTMAP);
    }

    @Override
    public int getWorldSurfaceY(int x, int z) {
        return worldSurfaceHeights.get(linearIndex16(x, z)) + worldMinY;
    }

    @Override
    public boolean hasOceanFloorHeights() {
        return oceanFloorHeights.isCorrectSize(VALUES_PER_HEIGHTMAP);
    }

    @Override
    public int getOceanFloorY(int x, int z) {
        return oceanFloorHeights.get(linearIndex16(x, z)) + worldMinY;
    }

    @Override
    public @Nullable BlockEntity getBlockEntity(int x, int y, int z) {
        return blockEntities.get(chunkIndex16(x, y, z));
    }

    @Override
    public void iterateBlockEntities(Consumer<BlockEntity> consumer) {
        blockEntities.values().forEach(consumer);
    }

    private @Nullable Section getSection(int y) {
        y -= sectionMin;
        if (y < 0 || y >= this.sections.length) return null;
        return this.sections[y];
    }

    /**
     * Checks if the given (uncompressed) chunk-data is in this format
     */
    public static boolean isPumpChunk(byte[] data) {
        return data.length >= HEADER_SIZE && ByteBuffer.wrap(data).getInt() == MAGIC;
    }

    /**
     * Reads only the minecraft data-version of the given chunk-data
     */
    public static int readDataVersion(byte[] data) {
        return ByteBuffer.wrap(data).getInt(Integer.BYTES + 1);
    }

    public static PumpChunk load(MCAWorld world, byte[] data) throws IOException {
        try {
            ByteBuffer buffer = ByteBuffer.wrap(data);
            buffer.getInt(); // magic

            int version = readUByte(buffer);
            if (version != SUPPORTED_VERSION)
                throw new IOException("Unsupported PCHK-version %d (supported: %d), %s".formatted(version, SUPPORTED_VERSION,
                        version < SUPPORTED_VERSION ?
                                "start the world once with an up-to-date Pumpkin server to upgrade it" :
                                "check for an update of the BlueMap-Pumpkin addon"
                ));

            return new PumpChunk(world, buffer.getInt(), buffer);
        } catch (IOException | RuntimeException ex) {
            throw new IOException("Failed to parse chunk-data: " + ex, ex);
        }
    }

    private static @Nullable BlockEntity readBlockEntity(ByteBuffer data) {
        byte[] blockEntityData = readBytes(data, data.getInt());
        try {
            return MCAUtil.BLUENBT.read(new ByteArrayInputStream(PumpRegion.ensureNamedRoot(blockEntityData)), BlockEntity.class);
        } catch (IOException | RuntimeException ex) {
            Logger.global.logDebug("Failed to parse block-entity: " + ex);
            return null;
        }
    }

    private static BlockState readBlockState(ByteBuffer data) {
        Key id = readKey(data);
        int propertyCount = readUByte(data);
        if (propertyCount == 0) return new BlockState(id);

        Map<String, String> properties = LinkedHashMap.newLinkedHashMap(propertyCount);
        for (int i = 0; i < propertyCount; i++) properties.put(readString(data), readString(data));
        return new BlockState(id, properties);
    }

    private static Key readKey(ByteBuffer data) {
        return Key.parse(readString(data));
    }

    private static String readString(ByteBuffer data) {
        return new String(readBytes(data, readUShort(data)), StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(ByteBuffer data, int length) {
        if (length < 0 || length > data.remaining())
            throw new IllegalArgumentException("Invalid length: " + length);
        byte[] bytes = new byte[length];
        data.get(bytes);
        return bytes;
    }

    private static void skip(ByteBuffer data, long length) {
        data.position(Math.toIntExact(data.position() + length));
    }

    private static int readUByte(ByteBuffer data) {
        return Byte.toUnsignedInt(data.get());
    }

    private static int readUShort(ByteBuffer data) {
        return Short.toUnsignedInt(data.getShort());
    }

    private static class Section {

        private final BlockState[] blockPalette;
        private final byte[] blocks; // empty if there is only one block-state
        private final Biome[] biomePalette;
        private final byte[] biomes; // empty if there is only one biome
        private final byte[] blockLight;
        private final byte[] skyLight;

        public Section(ByteBuffer data, BlockState[] blockStates, Biome[] biomes) throws IOException {
            int blockMode = readUByte(data);
            switch (blockMode) {
                case 0 -> { // homogeneous
                    this.blockPalette = readPalette(data, blockStates, 1);
                    this.blocks = EMPTY_BYTE_ARRAY;
                }
                case 1 -> { // indexed
                    this.blockPalette = readPalette(data, blockStates, readUShort(data));
                    this.blocks = readBytes(data, BLOCKS_PER_SECTION);
                }
                case 2 -> { // dense
                    this.blockPalette = readPalette(data, blockStates, BLOCKS_PER_SECTION);
                    this.blocks = EMPTY_BYTE_ARRAY;
                }
                default -> throw new IOException("Unknown block-palette mode: " + blockMode);
            }

            int biomeMode = readUByte(data);
            switch (biomeMode) {
                case 0 -> { // homogeneous
                    this.biomePalette = readPalette(data, biomes, 1);
                    this.biomes = EMPTY_BYTE_ARRAY;
                }
                case 1 -> { // indexed
                    this.biomePalette = readPalette(data, biomes, readUByte(data));
                    this.biomes = readBytes(data, BIOMES_PER_SECTION);
                }
                default -> throw new IOException("Unknown biome-palette mode: " + biomeMode);
            }

            int lightFlags = readUByte(data);
            this.blockLight = readLight(data, lightFlags, BLOCK_LIGHT_FULL, BLOCK_LIGHT_UNIFORM);
            this.skyLight = readLight(data, lightFlags, SKY_LIGHT_FULL, SKY_LIGHT_UNIFORM);
        }

        private static <T> T[] readPalette(ByteBuffer data, T[] table, int size) {
            T[] palette = Arrays.copyOf(table, size); // only to get an array of the same type
            for (int i = 0; i < size; i++) palette[i] = table[readUShort(data)];
            return palette;
        }

        private static byte[] readLight(ByteBuffer data, int lightFlags, int fullFlag, int uniformFlag) {
            if ((lightFlags & fullFlag) != 0) return readBytes(data, LIGHT_ARRAY_SIZE);
            if ((lightFlags & uniformFlag) != 0) return UNIFORM_LIGHT[data.get() & 0xF];
            return EMPTY_BYTE_ARRAY;
        }

        public BlockState getBlockState(int x, int y, int z) {
            if (blockPalette.length == 1) return blockPalette[0];

            int index = linearIndex16(x, y, z);
            return blockPalette[blocks.length == 0 ? index : Byte.toUnsignedInt(blocks[index])];
        }

        public Biome getBiome(int x, int y, int z) {
            if (biomePalette.length == 1) return biomePalette[0];
            return biomePalette[Byte.toUnsignedInt(biomes[linearIndex4(x, y, z)])];
        }

        public LightData getLightData(int x, int y, int z, LightData target) {
            int index = linearIndex16(x, y, z);
            return target.set(getLight(skyLight, index), getLight(blockLight, index));
        }

        private static int getLight(byte[] light, int index) {
            if (light.length == 0) return 0;
            return MCAUtil.getByteHalf(light[index >> 1], (index & 0x1) != 0);
        }

    }

}
