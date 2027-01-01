package io.github.paarthshah.bluemappumpkin.live;

import com.flowpowered.math.vector.Vector2i;
import de.bluecolored.bluemap.core.map.BmMap;

import java.util.function.Predicate;

/**
 * Pauses the rendering of maps.<br>
 * BlueMap's render-manager can't be reached from here, but it asks the tile-filter before rendering each tile.
 * So to pause, we just let it wait for the answer.
 */
class RenderPause {

    private boolean paused = false;

    void attachTo(BmMap map) {
        Predicate<Vector2i> tileFilter = map.getTileFilter();
        map.setTileFilter(tile -> {
            awaitResume();
            return tileFilter.test(tile);
        });
    }

    /**
     * @return true if this changed something
     */
    synchronized boolean setPaused(boolean paused) {
        if (this.paused == paused) return false;
        this.paused = paused;
        notifyAll();
        return true;
    }

    synchronized void awaitResume() {
        try {
            while (paused) wait();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

}
