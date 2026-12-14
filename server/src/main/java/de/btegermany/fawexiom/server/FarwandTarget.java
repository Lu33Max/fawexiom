package de.btegermany.fawexiom.server;

import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.LocalConfiguration;
import com.sk89q.worldedit.command.tool.DistanceWand;
import com.sk89q.worldedit.entity.Player;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.RegionSelector;
import com.sk89q.worldedit.regions.selector.CuboidRegionSelector;
import com.sk89q.worldedit.regions.selector.limit.SelectorLimits;
import com.sk89q.worldedit.world.World;

final class FarwandTarget {
    private FarwandTarget() { }

    static BlockVector3 trace(DistanceWand wand, Player player, LocalConfiguration config) {
        TargetSelector selector = new TargetSelector();
        LocalSession session = new LocalSession() {
            @Override
            public RegionSelector getRegionSelector(World world) {
                return selector;
            }
        };
        // Let the actual wand resolve its range and trace mask without changing the player's selection.
        wand.actPrimary(null, config, player, session);
        return selector.target;
    }

    private static final class TargetSelector extends CuboidRegionSelector {
        private BlockVector3 target;

        @Override
        public boolean selectSecondary(BlockVector3 position, SelectorLimits limits) {
            target = position;
            return false;
        }
    }
}
