package io.github.paarthshah.bluemappumpkin;

import de.bluecolored.bluemap.core.util.Key;
import de.bluecolored.bluemap.core.world.mca.region.RegionType;

/**
 * Entrypoint, called by BlueMap when the addon is loaded
 */
public class BlueMapPumpkinAddon implements Runnable {

    public static final RegionType PUMP = new RegionType.Impl(
            new Key("pumpkin", "pump"),
            PumpRegion::new,
            PumpRegion::getRegionFileName,
            PumpRegion.FILE_PATTERN
    );

    @Override
    public void run() {
        RegionType.REGISTRY.register(PUMP);
    }

}
