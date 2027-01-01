package io.github.paarthshah.bluemappumpkin.live;

import de.bluecolored.bluemap.common.plugin.skins.DefaultPlayerIconFactory;
import de.bluecolored.bluemap.common.plugin.skins.MojangSkinProvider;
import de.bluecolored.bluemap.core.BlueMap;
import de.bluecolored.bluemap.core.logger.Logger;
import de.bluecolored.bluemap.core.map.BmMap;
import de.bluecolored.bluemap.core.storage.ItemStorage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Downloads the skins of joining players, like BlueMap's own PlayerSkinUpdater
 * (which can't be used here since it needs BlueMap to be a plugin)
 */
class PlayerSkins {

    private static final long UPDATE_INTERVAL_MILLIS = TimeUnit.HOURS.toMillis(1);

    private final Collection<BmMap> maps;
    private final MojangSkinProvider skinProvider = new MojangSkinProvider();
    private final DefaultPlayerIconFactory iconFactory = new DefaultPlayerIconFactory();

    private final Map<UUID, Long> lastUpdates = new HashMap<>();
    private Set<UUID> online = Set.of();

    PlayerSkins(Collection<BmMap> maps) {
        this.maps = maps;
    }

    void update(Set<UUID> nowOnline) {
        long now = System.currentTimeMillis();
        lastUpdates.values().removeIf(lastUpdate -> now - lastUpdate > UPDATE_INTERVAL_MILLIS);

        for (UUID player : nowOnline) {
            if (!online.contains(player) && lastUpdates.putIfAbsent(player, now) == null)
                BlueMap.THREAD_POOL.execute(() -> updateSkin(player));
        }

        online = new HashSet<>(nowOnline);
    }

    private void updateSkin(UUID player) {
        try {
            Optional<BufferedImage> skin = skinProvider.load(player);
            BufferedImage head = skin.isPresent() ? iconFactory.apply(player, skin.get()) : null;

            for (BmMap map : maps) {
                ItemStorage storage = map.getStorage().asset("playerheads/" + player + ".png");
                if (head != null) storage.write((OutputStream out) -> ImageIO.write(head, "png", out));
                else storage.delete();
            }
        } catch (IOException | RuntimeException ex) {
            Logger.global.logError("Failed to update the skin of player: " + player, ex);
        }
    }

}
