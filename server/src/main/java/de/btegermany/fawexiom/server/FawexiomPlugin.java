package de.btegermany.fawexiom.server;

import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extension.input.ParserContext;
import com.sk89q.worldedit.function.mask.Mask;
import com.sk89q.worldedit.function.operation.ForwardExtentCopy;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector2;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.regions.Polygonal2DRegion;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.regions.RegionSelector;
import com.sk89q.worldedit.regions.selector.CuboidRegionSelector;
import com.sk89q.worldedit.regions.selector.Polygonal2DRegionSelector;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.block.BlockTypes;
import de.btegermany.fawexiom.protocol.Wire;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Server authority for selection data and finalized FAWE operations. */
public final class FawexiomPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private static final String CHANNEL = Wire.CHANNEL;
    private static final double MAX_EDIT_DISTANCE = 256.0;
    private static final double MAX_POINT_DISTANCE = 0.65;
    private final Map<UUID, EditSession> sessions = new HashMap<>();
    private final PluginMessageListener incomingListener = this::onPayload;
    private int nextTransferId;

    @Override
    public void onEnable() {
        Bukkit.getMessenger().registerIncomingPluginChannel(this, CHANNEL, incomingListener);
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("editmask").setExecutor(this);
        getCommand("editmask").setTabCompleter(this);
    }

    @Override
    public void onDisable() {
        for (Map.Entry<UUID, EditSession> entry : new ArrayList<>(sessions.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) stopSession(player, entry.getValue());
        }
        Bukkit.getMessenger().unregisterIncomingPluginChannel(this, CHANNEL, incomingListener);
        Bukkit.getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        EditSession active = sessions.get(player.getUniqueId());
        if (active != null) {
            event.setCancelled(true);
            active.mode = switch (active.mode) {
                case MOVE -> {
                    active.clearDial();
                    yield Mode.COPY;
                }
                case COPY -> {
                    active.clearDial();
                    yield Mode.STACK;
                }
                case STACK -> null;
            };
            if (active.mode == null) {
                stopSession(player, active);
            } else {
                applyModeInventory(player, active);
                updateBossBar(player, active);
                sendMode(player, active.mode);
                sendSelection(player, active);
            }
            return;
        }

        if (player.getInventory().getItemInMainHand().getType() != Material.WOODEN_AXE) return;
        LocalSession local = getLocalSession(player);
        Region selection = currentSelection(local);
        if (!(selection instanceof CuboidRegion) && !(selection instanceof Polygonal2DRegion)) return;

        if (selection instanceof CuboidRegion cuboid) {
            org.bukkit.block.Block target = player.getTargetBlockExact(6);
            if (target != null && !cuboid.contains(BlockVector3.at(target.getX(), target.getY(), target.getZ()))) {
                if (expandCuboid(event, player, local, cuboid, target)) return;
            }
        } else if (editPolyPoint(event, player, local, (Polygonal2DRegion) selection)) {
            return;
        }

        if (isTooFar(player, selection)) {
            event.setCancelled(true);
            player.sendMessage("§cYou must be within 256 blocks of the selection center to enter Fawexiom edit mode.");
            return;
        }

        event.setCancelled(true);
        EditSession state = new EditSession(local, player, selection.clone());
        sessions.put(player.getUniqueId(), state);
        applyModeInventory(player, state);
        updateBossBar(player, state);
        send(player, Wire.SESSION_STARTED, output -> output.writeByte(state.mode.id));
        sendSelection(player, state);
        state.distanceCheck = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (sessions.get(player.getUniqueId()) != state) return;
            if (!player.isOnline() || isTooFar(player, state.selection)) {
                if (player.isOnline()) player.sendMessage("§cFawexiom edit mode ended because you moved too far from the selection.");
                stopSession(player, state);
            }
        }, 2L, 10L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrop(PlayerDropItemEvent event) {
        if (sessions.containsKey(event.getPlayer().getUniqueId())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onHotbar(PlayerItemHeldEvent event) {
        EditSession state = sessions.get(event.getPlayer().getUniqueId());
        if (state == null) return;
        event.setCancelled(true);
        Bukkit.getScheduler().runTask(this, () -> {
            if (sessions.get(event.getPlayer().getUniqueId()) == state && event.getPlayer().isOnline()) {
                event.getPlayer().getInventory().setHeldItemSlot(4);
            }
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        EditSession state = sessions.get(event.getPlayer().getUniqueId());
        if (state == null) return;
        Action action = event.getAction();
        if (action != Action.LEFT_CLICK_AIR && action != Action.LEFT_CLICK_BLOCK
                && action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) return;
        event.setCancelled(true);
        if (isTooFar(event.getPlayer(), state.selection)) {
            event.getPlayer().sendMessage("§cFawexiom edit mode ended because you moved too far from the selection.");
            stopSession(event.getPlayer(), state);
        } else if (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK) {
            stopSession(event.getPlayer(), state);
        } else {
            send(event.getPlayer(), Wire.REQUEST_COMMIT, output -> { });
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        EditSession state = sessions.get(event.getPlayer().getUniqueId());
        if (state != null) stopSession(event.getPlayer(), state);
    }

    @EventHandler
    public void onCommand(PlayerCommandPreprocessEvent event) {
        EditSession state = sessions.get(event.getPlayer().getUniqueId());
        if (state == null || event.getMessage().toLowerCase().startsWith("/editmask")) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (sessions.get(event.getPlayer().getUniqueId()) == state) {
                Region selection = currentSelection(state.localSession);
                if (selection instanceof CuboidRegion || selection instanceof Polygonal2DRegion) {
                    state.selection = selection.clone();
                    sendSelection(event.getPlayer(), state);
                }
            }
        }, 2L);
    }

    private void onPayload(String channel, Player player, byte[] bytes) {
        if (!CHANNEL.equals(channel)) return;
        try {
            DataInputStream input = Wire.reader(bytes);
            int type = input.readUnsignedByte();
            EditSession state = sessions.get(player.getUniqueId());
            if (type == Wire.REQUEST_SELECTION && state != null) {
                sendSelection(player, state);
            } else if (type == Wire.CANCEL && state != null) {
                stopSession(player, state);
            } else if (type == Wire.COMMIT && state != null) {
                applyCommit(player, state, input);
            }
        } catch (IOException | RuntimeException exception) {
            getLogger().warning("Rejected malformed Fawexiom payload from " + player.getName() + ": " + exception.getMessage());
        }
    }

    private void sendSelection(Player player, EditSession state) {
        Region current = currentSelection(state.localSession);
        if (!(current instanceof CuboidRegion) && !(current instanceof Polygonal2DRegion)) {
            sendResult(player, false, "WorldEdit selection is not supported.");
            return;
        }
        state.selection = current.clone();
        long volume = current.getVolume();
        if (volume > Wire.MAX_SELECTION_BLOCKS) {
            sendResult(player, false, "Selection exceeds the 100,000 block transfer limit.");
            return;
        }

        List<BlockVector2> points = current instanceof Polygonal2DRegion poly ? poly.getPoints() : List.of();
        long transferId = ++nextTransferId;
        BlockVector3 minimum = current.getMinimumPoint();
        BlockVector3 maximum = current.getMaximumPoint();
        int blockCount = (int) volume;
        send(player, Wire.SELECTION_HEADER, output -> {
            output.writeLong(transferId);
            output.writeUTF(BukkitAdapter.adapt(current.getWorld()).getKey().asString());
            output.writeByte(current instanceof CuboidRegion ? 0 : 1);
            writeVector(output, minimum);
            writeVector(output, maximum);
            output.writeInt(points.size());
            for (BlockVector2 point : points) {
                output.writeInt(point.x());
                output.writeInt(point.z());
            }
            output.writeInt(blockCount);
            output.writeByte(state.mode.id);
        });

        List<BlockRecord> chunk = new ArrayList<>(Wire.BLOCKS_PER_PACKET);
        for (BlockVector3 position : current) {
            BlockVector3 stable = BlockVector3.at(position.x(), position.y(), position.z());
            String blockState = current.getWorld().getBlock(stable).getAsString();
            boolean included = state.mask == null || state.mask.test(stable);
            chunk.add(new BlockRecord(stable, blockState, included));
            if (chunk.size() == Wire.BLOCKS_PER_PACKET) {
                sendBlockChunk(player, transferId, chunk);
                chunk.clear();
            }
        }
        if (!chunk.isEmpty()) sendBlockChunk(player, transferId, chunk);
        sendMask(player, state.maskExpression);
    }

    private void sendBlockChunk(Player player, long transferId, List<BlockRecord> records) {
        send(player, Wire.BLOCKS, output -> {
            output.writeLong(transferId);
            output.writeShort(records.size());
            for (BlockRecord record : records) {
                writeVector(output, record.position);
                output.writeUTF(record.state);
                output.writeBoolean(record.included);
            }
        });
    }

    private void applyCommit(Player player, EditSession state, DataInputStream input) throws IOException {
        int modeId = input.readUnsignedByte();
        if (modeId != state.mode.id) {
            sendResult(player, false, "Edit mode changed; try again.");
            return;
        }
        int[] move = readTriple(input);
        int[] copy = readTriple(input);
        int[] stack = readTriple(input);
        int transformCount = input.readUnsignedByte();
        if (transformCount > 64) throw new IOException("Too many transform operations");
        List<TransformOp> transforms = new ArrayList<>(transformCount);
        for (int i = 0; i < transformCount; i++) {
            int kind = input.readUnsignedByte();
            int axis = input.readByte();
            if (kind == Wire.ROTATE_CLOCKWISE) transforms.add(new TransformOp(true, -1));
            else if (kind == Wire.FLIP_AXIS && axis >= 0 && axis <= 2) transforms.add(new TransformOp(false, axis));
            else throw new IOException("Invalid transform operation");
        }

        Region selection = currentSelection(state.localSession);
        if (!(selection instanceof CuboidRegion) && !(selection instanceof Polygonal2DRegion)) {
            sendResult(player, false, "Selection is no longer available.");
            return;
        }
        state.selection = selection.clone();
        if (isTooFar(player, selection)) {
            sendResult(player, false, "You moved too far from the selection.");
            stopSession(player, state);
            return;
        }
        if (selection.getVolume() > Wire.MAX_SELECTION_BLOCKS) {
            sendResult(player, false, "Selection exceeds the 100,000 block edit limit.");
            return;
        }

        try {
            Region source = selection.clone();
            BlockVector3 offset = switch (state.mode) {
                case MOVE -> BlockVector3.at(move[0], move[1], move[2]);
                case COPY -> BlockVector3.at(copy[0], copy[1], copy[2]);
                case STACK -> BlockVector3.ZERO;
            };
            if (state.mode == Mode.COPY && (offset.equals(BlockVector3.ZERO) || state.acceptedCopies.contains(offset))) {
                sendResult(player, false, "No new copy at this offset; scroll to place another copy.");
                return;
            }

            var editSession = state.localSession.createEditSession(BukkitAdapter.adapt(player));
            try (editSession) {
                BlockArrayClipboard clipboard = createClipboard(source, state.mask);
                if (state.mode == Mode.MOVE) {
                    if (!transforms.isEmpty()) {
                        Map<BlockVector3, BlockData> sourceBlocks = captureBlocks(source, state.mask);
                        clearSource(editSession, source, state.mask);
                        for (Map.Entry<BlockVector3, BlockData> block : sourceBlocks.entrySet()) {
                            BlockVector3 target = transformPosition(block.getKey(), source, transforms).add(offset);
                            editSession.setBlock(target, BukkitAdapter.adapt(transformBlockData(block.getValue(), transforms)));
                        }
                    } else if (!offset.equals(BlockVector3.ZERO)) {
                        clearSource(editSession, source, state.mask);
                        pasteAt(editSession, clipboard, source.getMinimumPoint().add(offset), state.mask != null);
                    }
                } else if (state.mode == Mode.COPY) {
                    if (transforms.isEmpty()) {
                        pasteAt(editSession, clipboard, source.getMinimumPoint().add(offset), state.mask != null);
                    } else {
                        for (Map.Entry<BlockVector3, BlockData> block : captureBlocks(source, state.mask).entrySet()) {
                            BlockVector3 target = transformPosition(block.getKey(), source, transforms).add(offset);
                            editSession.setBlock(target, BukkitAdapter.adapt(transformBlockData(block.getValue(), transforms)));
                        }
                    }
                } else {
                    BlockVector3 dimensions = source.getDimensions();
                    List<Integer> xOffsets = stackOffsets(stack[0], dimensions.x());
                    List<Integer> yOffsets = stackOffsets(stack[1], dimensions.y());
                    List<Integer> zOffsets = stackOffsets(stack[2], dimensions.z());
                    long total = (long) source.getVolume() * xOffsets.size() * yOffsets.size() * zOffsets.size();
                    if (total > Wire.MAX_SELECTION_BLOCKS) {
                        sendResult(player, false, "Stack preview exceeds 100,000 blocks.");
                        return;
                    }
                    for (int x : xOffsets) for (int y : yOffsets) for (int z : zOffsets) {
                        if (x == 0 && y == 0 && z == 0) continue;
                        pasteAt(editSession, clipboard, source.getMinimumPoint().add(x, y, z), state.mask != null);
                    }
                }
            }
            player.getServer().getScheduler().runTaskLater(this, () -> {
                state.localSession.remember(editSession);
                state.localSession.save();
            }, 1L);

            if (state.mode == Mode.COPY) {
                state.acceptedCopies.add(offset);
                sendResult(player, true, "Copy placed.");
                sendSelection(player, state);
            } else {
                if (state.mode == Mode.MOVE && !offset.equals(BlockVector3.ZERO)) {
                    state.localSession.setRegionSelector(source.getWorld(), shiftedSelector(source, offset));
                    state.localSession.dispatchCUISelection(BukkitAdapter.adapt(player));
                }
                sendResult(player, true, "Edit applied.");
                stopSession(player, state);
            }
        } catch (Exception exception) {
            sendResult(player, false, "Could not apply edit: " + exception.getMessage());
        }
    }

    private void clearSource(com.sk89q.worldedit.EditSession editSession, Region source, Mask mask) throws Exception {
        if (mask == null) {
            editSession.setBlocks(source, BlockTypes.AIR.getDefaultState());
        } else {
            for (BlockVector3 position : source) {
                BlockVector3 stable = BlockVector3.at(position.x(), position.y(), position.z());
                if (mask.test(stable)) editSession.setBlock(stable, BlockTypes.AIR.getDefaultState());
            }
        }
    }

    private Map<BlockVector3, BlockData> captureBlocks(Region region, Mask mask) {
        Map<BlockVector3, BlockData> result = new HashMap<>();
        for (BlockVector3 position : region) {
            BlockVector3 stable = BlockVector3.at(position.x(), position.y(), position.z());
            if (mask != null && !mask.test(stable)) continue;
            result.put(stable, BukkitAdapter.adapt(region.getWorld().getBlock(stable)));
        }
        return result;
    }

    private BlockVector3 transformPosition(BlockVector3 original, Region region, List<TransformOp> operations) {
        int x = original.x(), y = original.y(), z = original.z();
        int sumX = region.getMinimumPoint().x() + region.getMaximumPoint().x();
        int sumY = region.getMinimumPoint().y() + region.getMaximumPoint().y();
        int sumZ = region.getMinimumPoint().z() + region.getMaximumPoint().z();
        for (TransformOp operation : operations) {
            if (operation.rotation) {
                int nextX = Math.floorDiv(sumX + sumZ - 2 * z, 2);
                z = Math.floorDiv(sumZ + 2 * x - sumX, 2);
                x = nextX;
            } else switch (operation.axis) {
                case 0 -> x = sumX - x;
                case 1 -> y = sumY - y;
                case 2 -> z = sumZ - z;
                default -> throw new IllegalArgumentException("Invalid mirror axis");
            }
        }
        return BlockVector3.at(x, y, z);
    }

    private BlockData transformBlockData(BlockData original, List<TransformOp> operations) {
        BlockData result = original.clone();
        for (TransformOp operation : operations) {
            if (operation.rotation) result.rotate(StructureRotation.CLOCKWISE_90);
            else if (operation.axis == 0) result.mirror(Mirror.FRONT_BACK);
            else if (operation.axis == 2) result.mirror(Mirror.LEFT_RIGHT);
            else {
                if (result instanceof Bisected bisected) {
                    bisected.setHalf(bisected.getHalf() == Bisected.Half.TOP ? Bisected.Half.BOTTOM : Bisected.Half.TOP);
                }
                if (result instanceof Directional directional) {
                    if (directional.getFacing() == BlockFace.UP) directional.setFacing(BlockFace.DOWN);
                    else if (directional.getFacing() == BlockFace.DOWN) directional.setFacing(BlockFace.UP);
                }
            }
        }
        return result;
    }

    private BlockArrayClipboard createClipboard(Region region, Mask mask) {
        BlockArrayClipboard clipboard = new BlockArrayClipboard(region);
        clipboard.setOrigin(region.getMinimumPoint());
        ForwardExtentCopy copy = new ForwardExtentCopy(region.getWorld(), region, region.getMinimumPoint(), clipboard, region.getMinimumPoint());
        copy.setCopyingEntities(false);
        if (mask != null) copy.setSourceMask(mask);
        Operations.complete(copy);
        return clipboard;
    }

    private void pasteAt(com.sk89q.worldedit.EditSession editSession, BlockArrayClipboard clipboard,
                         BlockVector3 destination, boolean ignoreAir) throws Exception {
        Operations.complete(new ClipboardHolder(clipboard).createPaste(editSession).to(destination)
                .ignoreAirBlocks(ignoreAir).build());
    }

    private List<Integer> stackOffsets(int count, int dimension) {
        List<Integer> offsets = new ArrayList<>();
        int sign = Integer.signum(count);
        for (int i = 0; i <= Math.abs(count); i++) offsets.add(i * dimension * sign);
        return offsets;
    }

    private RegionSelector shiftedSelector(Region region, BlockVector3 offset) {
        World world = region.getWorld();
        if (region instanceof CuboidRegion cuboid) {
            return new CuboidRegionSelector(world, cuboid.getPos1().add(offset), cuboid.getPos2().add(offset));
        }
        Polygonal2DRegion polygon = (Polygonal2DRegion) region;
        List<BlockVector2> points = polygon.getPoints().stream()
                .map(point -> BlockVector2.at(point.x() + offset.x(), point.z() + offset.z())).toList();
        return new Polygonal2DRegionSelector(world, points,
                polygon.getMinimumPoint().y() + offset.y(), polygon.getMaximumPoint().y() + offset.y());
    }

    private boolean expandCuboid(PlayerSwapHandItemsEvent event, Player player, LocalSession local,
                                 CuboidRegion selection, org.bukkit.block.Block target) {
        try {
            CuboidRegionSelector selector = (CuboidRegionSelector) local.getRegionSelector(local.getSelectionWorld());
            BlockVector3 point = BlockVector3.at(target.getX(), target.getY(), target.getZ());
            BlockVector3 first = selector.getPrimaryPosition();
            BlockVector3 second = selection.getPos2();
            int[] a = {first.x(), first.y(), first.z()}, b = {second.x(), second.y(), second.z()};
            int[] t = {point.x(), point.y(), point.z()};
            for (int i = 0; i < 3; i++) {
                if (t[i] < Math.min(a[i], b[i])) {
                    if (a[i] <= b[i]) a[i] = t[i]; else b[i] = t[i];
                } else if (t[i] > Math.max(a[i], b[i])) {
                    if (a[i] >= b[i]) a[i] = t[i]; else b[i] = t[i];
                }
            }
            event.setCancelled(true);
            local.setRegionSelector(selection.getWorld(), new CuboidRegionSelector(selection.getWorld(),
                    BlockVector3.at(a[0], a[1], a[2]), BlockVector3.at(b[0], b[1], b[2])));
            local.dispatchCUISelection(BukkitAdapter.adapt(player));
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean editPolyPoint(PlayerSwapHandItemsEvent event, Player player, LocalSession local, Polygonal2DRegion polygon) {
        List<BlockVector2> points = new ArrayList<>(polygon.getPoints());
        if (points.isEmpty()) return false;
        Location eye = player.getEyeLocation();
        Vector origin = eye.toVector(), direction = eye.getDirection().normalize();
        int selected = -1;
        double closest = MAX_POINT_DISTANCE * MAX_POINT_DISTANCE;
        for (int i = 0; i < points.size(); i++) {
            BlockVector2 point = points.get(i);
            Vector target = new Vector(point.x() + 0.5, polygon.getMinimumPoint().y() + 0.5, point.z() + 0.5);
            Vector relative = target.clone().subtract(origin);
            double along = relative.dot(direction);
            if (along < 0 || along > 6) continue;
            double distance = origin.clone().add(direction.clone().multiply(along)).distanceSquared(target);
            if (distance < closest) { selected = i; closest = distance; }
        }
        if (selected < 0) return false;
        event.setCancelled(true);
        if (selected == points.size() - 1) points.remove(selected);
        else java.util.Collections.rotate(points, -(selected + 1));
        local.setRegionSelector(polygon.getWorld(), new Polygonal2DRegionSelector(polygon.getWorld(), points,
                polygon.getMinimumPoint().y(), polygon.getMaximumPoint().y()));
        local.dispatchCUISelection(BukkitAdapter.adapt(player));
        return true;
    }

    private void applyModeInventory(Player player, EditSession state) {
        for (int slot = 0; slot < 9; slot++) player.getInventory().setItem(slot, null);
        for (int slot = 27; slot < 36; slot++) player.getInventory().setItem(slot, null);
        Material material = switch (state.mode) {
            case MOVE -> Material.IRON_AXE;
            case COPY -> Material.GOLDEN_AXE;
            case STACK -> Material.DIAMOND_AXE;
        };
        ItemStack axe = new ItemStack(material);
        ItemMeta meta = axe.getItemMeta();
        meta.setDisplayName(switch (state.mode) {
            case MOVE -> "§eMove Mode Axe";
            case COPY -> "§6Copy Mode Axe";
            case STACK -> "§bStack Mode Axe";
        });
        axe.setItemMeta(meta);
        player.getInventory().setItem(4, axe.clone());
        player.getInventory().setItem(31, axe);
        player.getInventory().setHeldItemSlot(4);
        player.updateInventory();
    }

    private void updateBossBar(Player player, EditSession state) {
        if (state.bossBar == null) {
            state.bossBar = Bukkit.createBossBar("", BarColor.BLUE, BarStyle.SOLID);
            state.bossBar.addPlayer(player);
        }
        state.bossBar.setTitle(switch (state.mode) {
            case MOVE -> "§eMOVE §7Scroll to move · Right click: apply · Left click: exit";
            case COPY -> "§6COPY §7Scroll to position · Right click: place · Left click: exit";
            case STACK -> "§bSTACK §7Scroll to stack · Right click: apply · Left click: exit";
        });
    }

    private void stopSession(Player player, EditSession state) {
        if (sessions.remove(player.getUniqueId(), state)) {
            if (state.distanceCheck != null) state.distanceCheck.cancel();
            if (state.bossBar != null) state.bossBar.removeAll();
            for (int slot = 0; slot < 9; slot++) player.getInventory().setItem(slot, copy(state.originalHotbar[slot]));
            for (int slot = 27; slot < 36; slot++) player.getInventory().setItem(slot, copy(state.originalBottomRow[slot - 27]));
            player.getInventory().setHeldItemSlot(state.originalHeldSlot);
            player.updateInventory();
            if (player.isOnline()) send(player, Wire.SESSION_STARTED, output -> output.writeByte(255));
        }
    }

    private ItemStack copy(ItemStack item) { return item == null ? null : item.clone(); }

    private void sendMode(Player player, Mode mode) { send(player, Wire.MODE_CHANGED, output -> output.writeByte(mode.id)); }

    private void sendMask(Player player, String expression) {
        send(player, Wire.MASK_CHANGED, output -> output.writeUTF(expression == null ? "" : expression));
    }

    private void sendResult(Player player, boolean success, String message) {
        send(player, Wire.EDIT_RESULT, output -> { output.writeBoolean(success); output.writeUTF(message); });
    }

    private void send(Player player, int type, Wire.PacketWriter writer) {
        if (player.isOnline()) player.sendPluginMessage(this, CHANNEL, Wire.packet(type, writer));
    }

    private static void writeVector(java.io.DataOutputStream output, BlockVector3 vector) throws IOException {
        output.writeInt(vector.x()); output.writeInt(vector.y()); output.writeInt(vector.z());
    }

    private static BlockVector3[] readVectorPair(DataInputStream input) throws IOException {
        return new BlockVector3[]{readVector(input), readVector(input)};
    }

    private static BlockVector3 readVector(DataInputStream input) throws IOException {
        return BlockVector3.at(input.readInt(), input.readInt(), input.readInt());
    }

    private static int[] readTriple(DataInputStream input) throws IOException {
        return new int[]{input.readInt(), input.readInt(), input.readInt()};
    }

    private LocalSession getLocalSession(Player player) {
        return WorldEdit.getInstance().getSessionManager().get(BukkitAdapter.adapt(player));
    }

    private Region currentSelection(LocalSession session) {
        try { return session.getSelection(session.getSelectionWorld()); }
        catch (Exception ignored) { return null; }
    }

    private boolean isTooFar(Player player, Region selection) {
        if (selection == null) return false;
        if (!BukkitAdapter.adapt(player.getWorld()).equals(selection.getWorld())) return true;
        BlockVector3 min = selection.getMinimumPoint(), max = selection.getMaximumPoint();
        Location center = new Location(player.getWorld(), (min.x() + max.x()) / 2.0 + 0.5,
                (min.y() + max.y()) / 2.0 + 0.5, (min.z() + max.z()) / 2.0 + 0.5);
        return player.getLocation().distanceSquared(center) > MAX_EDIT_DISTANCE * MAX_EDIT_DISTANCE;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
        EditSession state = sessions.get(player.getUniqueId());
        if (state == null) { player.sendMessage("§cEnter Fawexiom edit mode first."); return true; }
        Region selection = currentSelection(state.localSession);
        if (selection == null) { player.sendMessage("§cA selection is required."); return true; }
        if (args.length == 0) {
            state.mask = null;
            state.maskExpression = null;
            state.acceptedCopies.clear();
            sendMask(player, null);
            sendSelection(player, state);
            player.sendMessage("§aEdit mask cleared.");
            return true;
        }
        String expression = String.join(" ", args);
        try {
            ParserContext context = new ParserContext();
            context.setActor(BukkitAdapter.adapt(player));
            context.setWorld(selection.getWorld());
            state.mask = WorldEdit.getInstance().getMaskFactory().parseFromInput(expression, context);
            state.maskExpression = expression;
            state.acceptedCopies.clear();
            sendMask(player, expression);
            sendSelection(player, state);
            player.sendMessage("§aEdit mask set: §f" + expression);
        } catch (Exception exception) {
            player.sendMessage("§cInvalid mask: " + exception.getMessage());
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return List.of();
    }

    private enum Mode {
        MOVE(Wire.MOVE), COPY(Wire.COPY), STACK(Wire.STACK);
        private final int id;
        Mode(int id) { this.id = id; }
    }

    private record TransformOp(boolean rotation, int axis) { }
    private record BlockRecord(BlockVector3 position, String state, boolean included) { }

    private static final class EditSession {
        private final LocalSession localSession;
        private Region selection;
        private final ItemStack[] originalHotbar = new ItemStack[9];
        private final ItemStack[] originalBottomRow = new ItemStack[9];
        private final int originalHeldSlot;
        private final java.util.Set<BlockVector3> acceptedCopies = new java.util.HashSet<>();
        private final int[] move = new int[3], copy = new int[3], stack = new int[3];
        private Mode mode = Mode.MOVE;
        private Mask mask;
        private String maskExpression;
        private BossBar bossBar;
        private BukkitTask distanceCheck;

        private EditSession(LocalSession localSession, Player player, Region selection) {
            this.localSession = localSession;
            this.selection = selection;
            this.originalHeldSlot = player.getInventory().getHeldItemSlot();
            for (int i = 0; i < 9; i++) {
                originalHotbar[i] = cloneItem(player.getInventory().getItem(i));
                originalBottomRow[i] = cloneItem(player.getInventory().getItem(i + 27));
            }
        }

        private void clearDial() {
            Arrays.fill(move, 0); Arrays.fill(copy, 0); Arrays.fill(stack, 0);
            acceptedCopies.clear();
        }

        private static ItemStack cloneItem(ItemStack item) { return item == null ? null : item.clone(); }
    }
}
