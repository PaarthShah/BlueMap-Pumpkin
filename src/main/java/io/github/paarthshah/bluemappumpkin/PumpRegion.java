package io.github.paarthshah.bluemappumpkin;

import com.flowpowered.math.vector.Vector2i;
import de.bluecolored.bluemap.core.storage.compression.Compression;
import de.bluecolored.bluemap.core.world.ChunkConsumer;
import de.bluecolored.bluemap.core.world.Region;
import de.bluecolored.bluemap.core.world.mca.ChunkLoader;
import de.bluecolored.bluemap.core.world.mca.MCAWorld;
import de.bluecolored.bluemap.core.world.mca.chunk.MCAChunk;
import io.airlift.compress.zstd.ZstdDecompressor;
import net.jpountz.xxhash.XXHash64;
import net.jpountz.xxhash.XXHashFactory;
import org.jetbrains.annotations.Nullable;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.regex.Pattern;

/**
 * The region-format of the <a href="https://pumpkinmc.org/">Pumpkin</a> server-software.
 * @see <a href="https://github.com/Pumpkin-MC/pump-spec/blob/master/SPEC.md">PUMP Format Specification</a>
 */
public class PumpRegion<T> implements Region<T> {

    public static final String FILE_SUFFIX = ".pump";
    public static final Pattern FILE_PATTERN = Pattern.compile("^r\\.(-?\\d+)\\.(-?\\d+)\\.pump$");

    private static final long SIGNATURE = 0x50554D50_00000001L; // "PUMP" + container-version 1

    private static final int CHUNK_COUNT = 32 * 32;
    private static final int SECTOR_SIZE = 256;
    private static final int HEADER_SECTORS = 33; // superblock + location-table
    private static final int HEADER_SIZE = HEADER_SECTORS * SECTOR_SIZE;
    private static final int FRAME_HEADER_SIZE = Integer.BYTES + Long.BYTES;
    private static final int MAX_CHUNK_SIZE = 64 * 1024 * 1024;

    private static final long FINGERPRINT_CACHE_MILLIS = 10_000;

    private static final XXHash64 XX_HASH = XXHashFactory.fastestJavaInstance().hash64();

    private final Path regionFile;
    private final ChunkLoader<T> chunkLoader;
    private final Vector2i regionPos;

    private volatile @Nullable MCAWorld world;

    private long lastFingerprintUpdate;
    private long lastFingerprint;

    public PumpRegion(ChunkLoader<T> chunkLoader, Path regionFile) throws IllegalArgumentException {
        this.chunkLoader = chunkLoader;
        this.regionFile = regionFile;

        String[] filenameParts = regionFile.getFileName().toString().split("\\.");
        int rX = Integer.parseInt(filenameParts[1]);
        int rZ = Integer.parseInt(filenameParts[2]);

        this.regionPos = new Vector2i(rX, rZ);
    }

    @Override
    public T loadChunk(int chunkX, int chunkZ) throws IOException {
        if (isMissingOrEmpty()) return emptyChunk();

        try (FileChannel channel = FileChannel.open(regionFile, StandardOpenOption.READ)) {
            return loadChunk(channel, chunkX, chunkZ);
        } catch (IOException | RuntimeException ex) {
            throw new IOException("Exception trying to read chunk (%d,%d) from region '%s': %s".formatted(chunkX, chunkZ, regionFile, ex), ex);
        }
    }

    @Override
    public void iterateAllChunks(ChunkConsumer<T> consumer) throws IOException {
        if (isMissingOrEmpty()) return;

        try (FileChannel channel = FileChannel.open(regionFile, StandardOpenOption.READ)) {
            iterateAllChunks(channel, consumer);
        } catch (IOException | RuntimeException ex) {
            throw new IOException("Exception trying to iterate chunks in region '%s': %s".formatted(regionFile, ex), ex);
        }
    }

    @Override
    public long fingerprint() throws IOException {
        long now = System.currentTimeMillis();
        if (now - lastFingerprintUpdate > FINGERPRINT_CACHE_MILLIS) {
            lastFingerprint = updateFingerprint();
            lastFingerprintUpdate = now;
        }

        return lastFingerprint;
    }

    private long updateFingerprint() throws IOException {
        if (isMissingOrEmpty()) return 0;

        try (FileChannel channel = FileChannel.open(regionFile, StandardOpenOption.READ)) {
            return calculateFingerprint(channel);
        } catch (IOException | RuntimeException ex) {
            throw new IOException("Exception trying to fingerprint region '%s': %s".formatted(regionFile, ex), ex);
        }
    }

    @Override
    public T emptyChunk() {
        return chunkLoader.emptyChunk();
    }

    @Override
    public boolean exists() {
        return Files.exists(regionFile);
    }

    private boolean isMissingOrEmpty() throws IOException {
        return Files.notExists(regionFile) || Files.size(regionFile) == 0;
    }

    private T loadChunk(FileChannel channel, int chunkX, int chunkZ) throws IOException {
        ByteBuffer header = readHeader(channel);
        int index = (chunkZ & 0b11111) << 5 | (chunkX & 0b11111);
        if (!hasChunk(header, index)) return emptyChunk();
        return loadChunk(readFrame(channel, header, index, false), new ZstdDecompressor());
    }

    private void iterateAllChunks(FileChannel channel, ChunkConsumer<T> consumer) throws IOException {
        int chunkStartX = regionPos.getX() * 32;
        int chunkStartZ = regionPos.getY() * 32;

        ByteBuffer header = readHeader(channel);
        ZstdDecompressor decompressor = new ZstdDecompressor();

        for (int index = 0; index < CHUNK_COUNT; index++) {
            if (!hasChunk(header, index)) continue;

            int chunkX = chunkStartX + (index & 0b11111);
            int chunkZ = chunkStartZ + (index >> 5);

            try {
                if (consumer.filter(chunkX, chunkZ, readChunkHash(readFrame(channel, header, index, true))))
                    consumer.accept(chunkX, chunkZ, loadChunk(readFrame(channel, header, index, false), decompressor));
            } catch (IOException ex) {
                consumer.fail(chunkX, chunkZ, ex);
            } catch (Exception ex) {
                consumer.fail(chunkX, chunkZ, new IOException(ex));
            }
        }
    }

    private ByteBuffer readHeader(FileChannel channel) throws IOException {
        ByteBuffer header = read(channel, 0, HEADER_SIZE);
        if (header.getLong(0) != SIGNATURE)
            throw new IOException("Not a pump-file, or an unsupported version of the pump-format");
        return header;
    }

    private long calculateFingerprint(FileChannel channel) throws IOException {
        // sectors get reused, so the header alone might look the same after a change
        ByteBuffer header = readHeader(channel);
        long hash = Files.getLastModifiedTime(regionFile).toMillis();
        while (header.remaining() >= Long.BYTES)
            hash = 31 * hash + header.getLong();
        return hash;
    }

    private T loadChunk(ByteBuffer frame, ZstdDecompressor decompressor) throws IOException {
        int chunkSize = frame.getInt();
        long checksum = frame.getLong();
        if (chunkSize < 0 || chunkSize > MAX_CHUNK_SIZE)
            throw new IOException("Invalid uncompressed chunk-size: " + Integer.toUnsignedString(chunkSize));

        byte[] data = new byte[chunkSize];
        int size = decompressor.decompress(
                frame.array(), frame.position(), frame.remaining(),
                data, 0, chunkSize
        );

        // also fails if the server replaced the chunk while we were reading it
        if (size != chunkSize || XX_HASH.hash(data, 0, chunkSize, 0) != checksum)
            throw new IOException("Chunk-data does not match its checksum");

        if (PumpChunk.isPumpChunk(data))
            return asChunk(PumpChunk.load(getWorld(PumpChunk.readDataVersion(data)), data));

        // entity-chunks are stored as nbt, where the root-tag might not have a name
        data = ensureNamedRoot(data);
        return chunkLoader.load(data, 0, data.length, Compression.NONE);
    }

    @SuppressWarnings("unchecked") // only the loader for terrain-chunks creates MCAChunks, see getWorld
    private T asChunk(PumpChunk chunk) {
        return (T) chunk;
    }

    /**
     * Terrain-chunks need to know their world, but BlueMap only tells it to the chunk-loader.
     * So we let the loader load an otherwise empty chunk, and get the world from there.
     */
    private MCAWorld getWorld(int dataVersion) throws IOException {
        MCAWorld world = this.world;
        if (world == null) {
            byte[] name = "DataVersion".getBytes(StandardCharsets.UTF_8);
            byte[] data = ByteBuffer.allocate(3 + 3 + name.length + Integer.BYTES + 1)
                    .put((byte) 0x0A).putShort((short) 0) // compound without a name
                    .put((byte) 0x03).putShort((short) name.length).put(name).putInt(dataVersion)
                    .put((byte) 0x00)
                    .array();

            if (!(chunkLoader.load(data, 0, data.length, Compression.NONE) instanceof MCAChunk chunk))
                throw new IOException("Found a terrain-chunk where none was expected");
            this.world = world = chunk.getWorld();
        }
        return world;
    }

    /**
     * There are no chunk-timestamps in this format, but since they are only used to detect changes,
     * (a part of) the checksum of the chunk-data does the job as well.
     */
    private static int readChunkHash(ByteBuffer frameHeader) {
        int hash = (int) frameHeader.getLong(Integer.BYTES);
        return hash != 0 ? hash : 1; // 0 is used for chunks that don't exist
    }

    private static boolean hasChunk(ByteBuffer header, int index) {
        return header.getLong(SECTOR_SIZE + index * Long.BYTES) != 0;
    }

    private static ByteBuffer readFrame(FileChannel channel, ByteBuffer header, int index, boolean headerOnly) throws IOException {
        int entry = SECTOR_SIZE + index * Long.BYTES;
        long sector = Integer.toUnsignedLong(header.getInt(entry));
        long length = Integer.toUnsignedLong(header.getInt(entry + Integer.BYTES));
        long position = sector * SECTOR_SIZE;
        if (sector < HEADER_SECTORS || length <= FRAME_HEADER_SIZE || length > Integer.MAX_VALUE || position + length > channel.size())
            throw new IOException("Invalid chunk-location (sector: %d, length: %d)".formatted(sector, length));
        return read(channel, position, headerOnly ? FRAME_HEADER_SIZE : (int) length);
    }

    private static ByteBuffer read(FileChannel channel, long position, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, position + buffer.position()) < 0)
                throw new EOFException("Unexpected end of region-file");
        }
        return buffer.flip();
    }

    /**
     * Adds an empty name to the root-compound of the given (uncompressed) nbt-data if it doesn't have one.<br>
     * Any other data is returned as is.
     */
    static byte[] ensureNamedRoot(byte[] data) {
        final byte compoundTag = 0x0A;
        if (data.length < 2 || data[0] != compoundTag) return data;

        // an unnamed root is directly followed by the tag-type of its first element, which is only 0 if the compound is empty
        if (data.length > 2 && data[1] == 0) return data;

        byte[] named = new byte[data.length + 2];
        named[0] = compoundTag;
        System.arraycopy(data, 1, named, 3, data.length - 1);
        return named;
    }

    public static String getRegionFileName(int regionX, int regionZ) {
        return "r." + regionX + "." + regionZ + FILE_SUFFIX;
    }

}
