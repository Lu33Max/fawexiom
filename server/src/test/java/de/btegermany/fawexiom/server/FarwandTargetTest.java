package de.btegermany.fawexiom.server;

import com.sk89q.worldedit.LocalConfiguration;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.command.tool.DistanceWand;
import com.sk89q.worldedit.entity.Player;
import com.sk89q.worldedit.extension.platform.Platform;
import com.sk89q.worldedit.function.mask.Mask;
import com.sk89q.worldedit.math.BlockVector3;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FarwandTargetTest {
    @Test
    void capturesTheWandsTargetWithoutSelectingIt() {
        BlockVector3 target = BlockVector3.at(200, 80, -40);
        DistanceWand wand = new DistanceWand() {
            @Override
            public boolean actPrimary(Platform platform, LocalConfiguration config, Player player, LocalSession session) {
                session.getRegionSelector(null).selectSecondary(target, null);
                return true;
            }
        };
        assertEquals(target, FarwandTarget.trace(wand, null, null));
    }

    @Test
    void returnsNullWhenTheWandFindsNoTarget() {
        DistanceWand wand = new DistanceWand() {
            @Override
            public boolean actPrimary(Platform platform, LocalConfiguration config, Player player, LocalSession session) {
                return true;
            }
        };
        assertNull(FarwandTarget.trace(wand, null, null));
    }

    @Test
    void usesTheActualWandTraceRangeAndMask() {
        AtomicReference<Object[]> trace = new AtomicReference<>();
        Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getBlockTrace")) {
                        trace.set(args);
                        throw new TraceObserved();
                    }
                    throw new AssertionError(method.getName());
                });
        DistanceWand wand = new DistanceWand();
        assertThrows(TraceObserved.class, () -> FarwandTarget.trace(wand, player, null));
        assertEquals(500, trace.get()[0]);
        assertEquals(false, trace.get()[1]);

        Mask mask = (Mask) Proxy.newProxyInstance(Mask.class.getClassLoader(), new Class<?>[]{Mask.class},
                (proxy, method, args) -> { throw new AssertionError(method.getName()); });
        wand.setRange(17);
        wand.setTraceMask(mask);
        assertThrows(TraceObserved.class, () -> FarwandTarget.trace(wand, player, null));
        assertEquals(17, trace.get()[0]);
        assertEquals(true, trace.get()[1]);
        assertSame(mask, trace.get()[2]);
    }

    private static final class TraceObserved extends RuntimeException { }
}
