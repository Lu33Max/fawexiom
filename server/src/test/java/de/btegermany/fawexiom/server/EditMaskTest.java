package de.btegermany.fawexiom.server;

import com.sk89q.worldedit.function.mask.Mask;
import com.sk89q.worldedit.extension.input.ParserContext;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.world.World;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditMaskTest {
    @Test
    void completesWorldEditMasksForTheCurrentArgument() {
        ParserContext context = new ParserContext();
        var first = FawexiomPlugin.maskSuggestions(new String[] { "#ex" }, context);
        assertTrue(first.contains("#existing"));
        assertEquals(first, FawexiomPlugin.maskSuggestions(new String[] { "stone", "#ex" }, context));
        assertTrue(FawexiomPlugin.maskSuggestions(new String[] { "#existing,!#ex" }, context)
                .contains("#existing,!#existing"));
        assertTrue(FawexiomPlugin.maskSuggestions(new String[] { "#existing&" }, context)
                .contains("#existing&#existing"));
        assertTrue(FawexiomPlugin.maskSuggestions(new String[] { "stone", "" }, context).contains("#existing"));
    }

    @Test
    void captureIncludesOnlyMatchingSourceBlocksAndResetIncludesAll() {
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getFullBlock")) return null;
                    if (method.getName().equals("getMinY")) return -64;
                    if (method.getName().equals("getMaxY")) return 319;
                    throw new AssertionError(method.getName());
                });
        var first = BlockVector3.at(0, 0, 0);
        var second = BlockVector3.at(1, 0, 0);
        var region = new CuboidRegion(world, first, second);
        Mask mask = new Mask() {
            @Override
            public boolean test(BlockVector3 position) {
                return position.equals(first);
            }

            @Override
            public Mask copy() {
                return this;
            }
        };

        assertEquals(Set.of(first), FawexiomPlugin.captureBlocks(region, mask).keySet());
        assertEquals(Set.of(first, second), FawexiomPlugin.captureBlocks(region, null).keySet());
    }
}
