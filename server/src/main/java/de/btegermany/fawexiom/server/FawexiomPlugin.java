package de.btegermany.fawexiom.server;

import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.EmptyClipboardException;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.transform.BlockTransformExtent;
import com.sk89q.worldedit.math.Vector3;
import com.sk89q.worldedit.math.transform.Transform;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.command.tool.DistanceWand;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extension.input.ParserContext;
import com.sk89q.worldedit.extension.input.InputParseException;
import com.sk89q.worldedit.function.mask.Mask;
import com.sk89q.worldedit.math.BlockVector2;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.regions.Polygonal2DRegion;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.regions.RegionSelector;
import com.sk89q.worldedit.regions.selector.CuboidRegionSelector;
import com.sk89q.worldedit.regions.selector.Polygonal2DRegionSelector;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockTypes;
import de.btegermany.fawexiom.protocol.Wire;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Server authority for selection data and finalized FAWE operations. */
public final class FawexiomPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private static final String CHANNEL = Wire.CHANNEL;
    private static final double MAX_EDIT_DISTANCE = 256.0;
    private static final long MAX_CLIPBOARD_SCAN_VOLUME = 4_000_000L;
    private final Map<UUID, EditSession> sessions = new HashMap<>();
    private final PluginMessageListener incomingListener = this::onPayload;
    private int nextTransferId;
    private final Map<UUID, ClipboardPreview> clipboardPreviews = new HashMap<>();
    private BukkitTask clipboardPoll;

    @Override
    public void onEnable() {
        Bukkit.getMessenger().registerIncomingPluginChannel(this, CHANNEL, incomingListener);
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("editmask").setExecutor(this);
        getCommand("editmask").setTabCompleter(this);
        clipboardPoll = Bukkit.getScheduler().runTaskTimer(this, this::pollClipboards, 5L, 5L);
    }

    @Override
    public void onDisable() {
        if (clipboardPoll != null) clipboardPoll.cancel();
        clipboardPreviews.clear();
        for (Map.Entry<UUID, EditSession> entry : new ArrayList<>(sessions.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) stopSession(player, entry.getValue());
        }
        Bukkit.getMessenger().unregisterIncomingPluginChannel(this, CHANNEL, incomingListener);
        Bukkit.getMessenger().unregisterOutgoingPluginChannel(this, CHANNEL);
    }

    private void startSession(Player player) {
        if (sessions.containsKey(player.getUniqueId())) return;
        if (!player.getInventory().getItemInMainHand().getType().name().endsWith("_AXE")) return;
        LocalSession local = getLocalSession(player);
        Region selection = currentSelection(local);
        if (!(selection instanceof CuboidRegion) && !(selection instanceof Polygonal2DRegion)) {
            sendResult(player, false, "A supported WorldEdit selection is required.");
            return;
        }
        if (isTooFar(player, selection)) {
            sendResult(player, false, "You must be within 256 blocks of the selection center to enter Fawexiom edit mode.");
            return;
        }
        EditSession state = new EditSession(local, selection.clone());
        sessions.put(player.getUniqueId(), state);
        send(player, Wire.SESSION_STARTED, output -> output.writeByte(Mode.MOVE.id));
        sendSelection(player, state);
        if (sessions.get(player.getUniqueId()) != state) return;
        state.distanceCheck = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (sessions.get(player.getUniqueId()) != state) return;
            if (!player.isOnline() || isTooFar(player, state.selection)) {
                if (player.isOnline()) sendResult(player, false, "Fawexiom edit mode ended because you moved too far from the selection.");
                stopSession(player, state);
            }
        }, 2L, 10L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clipboardPreviews.remove(event.getPlayer().getUniqueId());
        EditSession state = sessions.get(event.getPlayer().getUniqueId());
        if (state != null) stopSession(event.getPlayer(), state);
    }

    @EventHandler
    public void onCommand(PlayerCommandPreprocessEvent event) {
        EditSession state = sessions.get(event.getPlayer().getUniqueId());
        String label = event.getMessage().split(" ", 2)[0];
        if (state == null || label.equalsIgnoreCase("/editmask") || label.equalsIgnoreCase("/emask")
                || label.equalsIgnoreCase("//editmask") || label.equalsIgnoreCase("//emask")) return;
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
            if (type == Wire.START_EDIT && state == null) {
                startSession(player);
            } else if (type == Wire.REQUEST_SELECTION && state != null) {
                sendSelection(player, state);
            } else if (type == Wire.CANCEL && state != null) {
                stopSession(player, state);
            } else if (type == Wire.COMMIT && state != null) {
                applyCommit(player, state, input);
            } else if (type == Wire.EXPAND_SELECTION) {
                expandSelection(player, BlockVector3.at(input.readInt(), input.readInt(), input.readInt()), false);
            } else if (type == Wire.EXPAND_SELECTION_CLICK) {
                BlockVector3 clicked = input.readBoolean()
                        ? BlockVector3.at(input.readInt(), input.readInt(), input.readInt()) : null;
                expandSelection(player, clicked, true);
            } else if (type == Wire.CLIPBOARD_PREVIEW) {
                if (input.readBoolean()) {
                    ClipboardPreview preview = new ClipboardPreview();
                    clipboardPreviews.put(player.getUniqueId(), preview);
                    sendClipboard(player, preview);
                } else {
                    clipboardPreviews.remove(player.getUniqueId());
                }
            }
        } catch (IOException | RuntimeException exception) {
            getLogger().warning("Rejected malformed Fawexiom payload from " + player.getName() + ": " + exception.getMessage());
        }
    }

    private void expandSelection(Player player, BlockVector3 clicked, boolean useFarwand) {
        Bukkit.getScheduler().runTask(this, () -> {
            if (!player.isOnline()) return;
            EditSession state = sessions.get(player.getUniqueId());
            String wand = WorldEdit.getInstance().getConfiguration().wandItem;
            var held = player.getInventory().getItemInMainHand();
            if (held.getType().isAir() || !BukkitAdapter.asItemType(held.getType()).id().equals(wand)) return;
            var actor = BukkitAdapter.adapt(player);
            LocalSession local = getLocalSession(player);
            BlockVector3 targetBlock = clicked;
            if (useFarwand && local.getTool(actor) instanceof DistanceWand distanceWand) {
                if (!distanceWand.canUse(actor)) {
                    sendResult(player, false, "You cannot use the farwand.");
                    return;
                }
                targetBlock = FarwandTarget.trace(distanceWand, actor, WorldEdit.getInstance().getConfiguration());
            } else if (targetBlock != null) {
                Location target = new Location(player.getWorld(), targetBlock.x() + 0.5, targetBlock.y() + 0.5, targetBlock.z() + 0.5);
                if (player.getLocation().distanceSquared(target) > MAX_EDIT_DISTANCE * MAX_EDIT_DISTANCE) return;
            }
            if (targetBlock == null) return;
            World world = BukkitAdapter.adapt(player.getWorld());
            RegionSelector selector = local.getRegionSelector(world);
            RegionSelector result;
            try {
                if (selector instanceof Polygonal2DRegionSelector poly) {
                    result = expandPolygon(poly, world, targetBlock, local, actor);
                } else if (selector instanceof CuboidRegionSelector cuboid) {
                    if (cuboid.isDefined()) {
                        CuboidRegion region = cuboid.getIncompleteRegion();
                        BlockVector3 min = region.getMinimumPoint().getMinimum(targetBlock);
                        BlockVector3 max = region.getMaximumPoint().getMaximum(targetBlock);
                        result = new CuboidRegionSelector(world, min, max);
                    } else {
                        cuboid.selectPrimary(targetBlock, com.sk89q.worldedit.extension.platform.permission.ActorSelectorLimits.forActor(actor));
                        cuboid.explainPrimarySelection(actor, local, targetBlock);
                        return;
                    }
                } else {
                    sendResult(player, false, "Only cuboid and polygon selections can be expanded.");
                    return;
                }
            } catch (RuntimeException exception) {
                sendResult(player, false, "Could not expand the selection.");
                return;
            }
            local.setRegionSelector(world, result);
            result.learnChanges();
            result.explainRegionAdjust(actor, local);
            if (state != null) {
                Region updated = currentSelection(local);
                if (updated instanceof CuboidRegion || updated instanceof Polygonal2DRegion) {
                    state.selection = updated.clone();
                    send(player, Wire.SELECTION_EXPANDED, output -> { });
                    sendSelection(player, state);
                }
            }
        });
    }

    private RegionSelector expandPolygon(Polygonal2DRegionSelector selector, World world, BlockVector3 clicked,
                                         LocalSession local, com.sk89q.worldedit.extension.platform.Actor actor) {
        var limits = com.sk89q.worldedit.extension.platform.permission.ActorSelectorLimits.forActor(actor);
        if (!selector.isDefined()) {
            selector.selectSecondary(clicked, limits);
            return selector;
        }
        Polygonal2DRegion region = selector.getRegion();
        List<BlockVector2> points = new ArrayList<>(region.getPoints());
        int index = -1;
        for (int i = points.size() - 1; i >= 0; i--) {
            if (points.get(i).x() == clicked.x() && points.get(i).z() == clicked.z()) { index = i; break; }
        }
        if (index < 0) {
            selector.selectSecondary(clicked, limits);
            return selector;
        }
        if (index == points.size() - 1) {
            points.remove(index);
        } else {
            List<BlockVector2> rotated = new ArrayList<>(points.subList(index + 1, points.size()));
            rotated.addAll(points.subList(0, index + 1));
            points = rotated;
        }
        if (points.isEmpty()) {
            return new Polygonal2DRegionSelector(world);
        }
        return new Polygonal2DRegionSelector(world, points, region.getMinimumY(), region.getMaximumY());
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
        Mask mask;
        try {
            mask = parseMask(player, state.localSession, current.getWorld(), maskExpression(player));
        } catch (InputParseException exception) {
            sendResult(player, false, "Could not apply edit mask: " + exception.getMessage());
            stopSession(player, state);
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
            output.writeByte(Mode.MOVE.id);
        });

        List<BlockRecord> chunk = new ArrayList<>(Wire.BLOCKS_PER_PACKET);
        for (BlockVector3 position : current) {
            BlockVector3 stable = BlockVector3.at(position.x(), position.y(), position.z());
            String blockState = current.getWorld().getBlock(stable).getAsString();
            boolean included = mask == null || mask.test(stable);
            chunk.add(new BlockRecord(stable, blockState, included));
            if (chunk.size() == Wire.BLOCKS_PER_PACKET) {
                sendBlockChunk(player, transferId, chunk);
                chunk.clear();
            }
        }
        if (!chunk.isEmpty()) sendBlockChunk(player, transferId, chunk);
        sendMask(player, maskExpression(player));
    }

    private void pollClipboards() {
        for (Map.Entry<UUID, ClipboardPreview> entry : new ArrayList<>(clipboardPreviews.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null) clipboardPreviews.remove(entry.getKey());
            else sendClipboard(player, entry.getValue());
        }
    }

    /** Sends the transformed clipboard, relative to the paste position, if it changed since the last send. */
    private void sendClipboard(Player player, ClipboardPreview preview) {
        ClipboardHolder holder = null;
        try {
            holder = getLocalSession(player).getClipboard();
        } catch (EmptyClipboardException ignored) { }
        Clipboard clipboard = holder == null ? null : holder.getClipboard();
        List<Vector3> signature = new ArrayList<>();
        if (holder != null) {
            Transform transform = holder.getTransform();
            for (Vector3 probe : List.of(Vector3.ZERO, Vector3.UNIT_X, Vector3.UNIT_Y, Vector3.UNIT_Z)) {
                signature.add(transform.apply(probe));
            }
        }
        if (clipboard == preview.clipboard && signature.equals(preview.signature)) return;
        preview.clipboard = clipboard;
        preview.signature = signature;

        List<BlockRecord> records = new ArrayList<>();
        boolean tooLarge = false;
        try {
            if (clipboard != null) tooLarge = !collectClipboard(clipboard, holder.getTransform(), records);
        } catch (RuntimeException exception) {
            getLogger().warning("Could not read clipboard of " + player.getName() + ": " + exception.getMessage());
            records.clear();
        }
        long transferId = ++nextTransferId;
        int total = tooLarge ? -1 : records.size();
        send(player, Wire.CLIPBOARD_HEADER, output -> {
            output.writeLong(transferId);
            output.writeInt(total);
        });
        for (int start = 0; start < records.size(); start += Wire.BLOCKS_PER_PACKET) {
            List<BlockRecord> chunk = records.subList(start, Math.min(records.size(), start + Wire.BLOCKS_PER_PACKET));
            send(player, Wire.CLIPBOARD_BLOCKS, output -> {
                output.writeLong(transferId);
                output.writeShort(chunk.size());
                for (BlockRecord record : chunk) {
                    writeVector(output, record.position);
                    output.writeUTF(record.state);
                }
            });
        }
    }

    /** Returns false when the transformed clipboard is too large to preview. */
    private boolean collectClipboard(Clipboard clipboard, Transform transform, List<BlockRecord> records) {
        Region region = clipboard.getRegion();
        BlockVector3 origin = clipboard.getOrigin();
        BlockVector3 min = region.getMinimumPoint().subtract(origin), max = region.getMaximumPoint().subtract(origin);
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int x : new int[]{min.x(), max.x()}) for (int y : new int[]{min.y(), max.y()}) for (int z : new int[]{min.z(), max.z()}) {
            Vector3 corner = transform.apply(Vector3.at(x, y, z));
            minX = Math.min(minX, (int) Math.round(corner.x())); maxX = Math.max(maxX, (int) Math.round(corner.x()));
            minY = Math.min(minY, (int) Math.round(corner.y())); maxY = Math.max(maxY, (int) Math.round(corner.y()));
            minZ = Math.min(minZ, (int) Math.round(corner.z())); maxZ = Math.max(maxZ, (int) Math.round(corner.z()));
        }
        long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        if (volume > MAX_CLIPBOARD_SCAN_VOLUME) return false;
        Transform inverse = transform.inverse();
        for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) for (int z = minZ; z <= maxZ; z++) {
            Vector3 source = inverse.apply(Vector3.at(x, y, z));
            BlockVector3 position = BlockVector3.at((int) Math.round(source.x()), (int) Math.round(source.y()),
                    (int) Math.round(source.z())).add(origin);
            if (!region.contains(position)) continue;
            var block = BlockTransformExtent.transform(clipboard.getBlock(position), transform);
            if (block.getBlockType().getMaterial().isAir()) continue;
            if (records.size() >= Wire.MAX_SELECTION_BLOCKS) return false;
            records.add(new BlockRecord(BlockVector3.at(x, y, z), block.getAsString(), true));
        }
        return true;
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
        Mode mode = switch (modeId) {
            case Wire.MOVE -> Mode.MOVE;
            case Wire.COPY -> Mode.COPY;
            case Wire.STACK -> Mode.STACK;
            default -> null;
        };
        if (mode == null) throw new IOException("Invalid edit mode");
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
        boolean copyAir = input.readBoolean();
        boolean keepExisting = input.readBoolean();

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
            Mask mask = parseMask(player, state.localSession, source.getWorld(), maskExpression(player));
            BlockVector3 offset = switch (mode) {
                case MOVE -> BlockVector3.at(move[0], move[1], move[2]);
                case COPY -> BlockVector3.at(copy[0], copy[1], copy[2]);
                case STACK -> BlockVector3.ZERO;
            };
            if (mode == Mode.COPY && ((offset.equals(BlockVector3.ZERO) && transforms.isEmpty())
                    || state.acceptedCopies.contains(offset))) {
                sendResult(player, false, "No new copy at this offset; scroll to place another copy.");
                return;
            }

            var editSession = state.localSession.createEditSession(BukkitAdapter.adapt(player));
            try (editSession) {
                if (mode == Mode.MOVE) {
                    if (!transforms.isEmpty() || !offset.equals(BlockVector3.ZERO)) {
                        Map<BlockVector3, BaseBlock> sourceBlocks = captureBlocks(source, mask);
                        clearSource(editSession, source, mask, sourceBlocks.keySet());
                        java.util.Set<BlockVector3> clearedSources = sourceBlocks.keySet();
                        for (Map.Entry<BlockVector3, BaseBlock> block : sourceBlocks.entrySet()) {
                            BlockVector3 target = (transforms.isEmpty() ? block.getKey()
                                    : transformPosition(block.getKey(), source, transforms)).add(offset);
                            BaseBlock transformed = transforms.isEmpty() ? block.getValue()
                                    : transformBlock(block.getValue(), transforms);
                            placeBlock(editSession, target, transformed, copyAir, keepExisting, clearedSources);
                        }
                    }
                } else if (mode == Mode.COPY) {
                    for (Map.Entry<BlockVector3, BaseBlock> block : captureBlocks(source, mask).entrySet()) {
                        BlockVector3 target = (transforms.isEmpty() ? block.getKey()
                                : transformPosition(block.getKey(), source, transforms)).add(offset);
                        BaseBlock transformed = transforms.isEmpty() ? block.getValue()
                                : transformBlock(block.getValue(), transforms);
                        placeBlock(editSession, target, transformed, copyAir, keepExisting, java.util.Set.of());
                    }
                } else {
                    BlockVector3 dimensions = source.getDimensions();
                    Map<BlockVector3, BaseBlock> sourceBlocks = captureBlocks(source, mask);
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
                        for (Map.Entry<BlockVector3, BaseBlock> block : sourceBlocks.entrySet()) {
                            BlockVector3 target = block.getKey().add(x, y, z);
                            placeBlock(editSession, target, block.getValue(), copyAir, keepExisting, java.util.Set.of());
                        }
                    }
                }
            }
            player.getServer().getScheduler().runTaskLater(this, () -> {
                state.localSession.remember(editSession);
                state.localSession.save();
            }, 1L);

            if (mode == Mode.COPY) {
                state.acceptedCopies.add(offset);
                sendResult(player, true, "Copy placed.");
                sendSelection(player, state);
            } else {
                if (mode == Mode.MOVE && (!offset.equals(BlockVector3.ZERO) || !transforms.isEmpty())) {
                    state.localSession.setRegionSelector(source.getWorld(), transformedSelector(source, offset, transforms));
                    state.localSession.dispatchCUISelection(BukkitAdapter.adapt(player));
                }
                sendResult(player, true, "Edit applied.");
                stopSession(player, state);
            }
        } catch (Exception exception) {
            sendResult(player, false, "Could not apply edit: " + exception.getMessage());
        }
    }

    private void clearSource(com.sk89q.worldedit.EditSession editSession, Region source, Mask mask,
                             java.util.Set<BlockVector3> included) throws Exception {
        if (mask == null) {
            editSession.setBlocks(source, BlockTypes.AIR.getDefaultState());
        } else {
            for (BlockVector3 position : included) editSession.setBlock(position, BlockTypes.AIR.getDefaultState());
        }
    }

    static Map<BlockVector3, BaseBlock> captureBlocks(Region region, Mask mask) {
        Map<BlockVector3, BaseBlock> result = new HashMap<>();
        for (BlockVector3 position : region) {
            BlockVector3 stable = BlockVector3.at(position.x(), position.y(), position.z());
            if (mask != null && !mask.test(stable)) continue;
            result.put(stable, region.getWorld().getFullBlock(stable));
        }
        return result;
    }

    private void placeBlock(com.sk89q.worldedit.EditSession editSession, BlockVector3 target, BaseBlock data,
                            boolean copyAir, boolean keepExisting, java.util.Set<BlockVector3> clearedSources) throws Exception {
        if (!copyAir && data.getBlockType().getMaterial().isAir()) return;
        if (keepExisting && !clearedSources.contains(target)
                && !editSession.getBlock(target).getBlockType().getMaterial().isAir()) return;
        editSession.setBlock(target, data);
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

    private BaseBlock transformBlock(BaseBlock original, List<TransformOp> operations) {
        BlockData data = transformBlockData(BukkitAdapter.adapt(original.toImmutableState()), operations);
        var state = BukkitAdapter.adapt(data);
        return original.getNbtReference() != null ? state.toBaseBlock(original.getNbtReference()) : state.toBaseBlock();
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

    private List<Integer> stackOffsets(int count, int dimension) {
        List<Integer> offsets = new ArrayList<>();
        int sign = Integer.signum(count);
        for (int i = 0; i <= Math.abs(count); i++) offsets.add(i * dimension * sign);
        return offsets;
    }

    private RegionSelector transformedSelector(Region region, BlockVector3 offset, List<TransformOp> transforms) {
        World world = region.getWorld();
        if (region instanceof CuboidRegion cuboid) {
            BlockVector3 minimum = region.getMinimumPoint(), maximum = region.getMaximumPoint();
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (int x : new int[]{minimum.x(), maximum.x()})
                for (int y : new int[]{minimum.y(), maximum.y()})
                    for (int z : new int[]{minimum.z(), maximum.z()}) {
                        BlockVector3 point = transformPosition(BlockVector3.at(x, y, z), region, transforms).add(offset);
                        minX = Math.min(minX, point.x()); minY = Math.min(minY, point.y()); minZ = Math.min(minZ, point.z());
                        maxX = Math.max(maxX, point.x()); maxY = Math.max(maxY, point.y()); maxZ = Math.max(maxZ, point.z());
                    }
            return new CuboidRegionSelector(world, BlockVector3.at(minX, minY, minZ), BlockVector3.at(maxX, maxY, maxZ));
        }
        Polygonal2DRegion polygon = (Polygonal2DRegion) region;
        List<BlockVector2> points = polygon.getPoints().stream()
                .map(point -> {
                    BlockVector3 transformed = transformPosition(BlockVector3.at(point.x(), polygon.getMinimumPoint().y(), point.z()), region, transforms).add(offset);
                    return BlockVector2.at(transformed.x(), transformed.z());
                }).toList();
        BlockVector3 low = transformPosition(polygon.getMinimumPoint(), region, transforms).add(offset);
        BlockVector3 high = transformPosition(polygon.getMaximumPoint(), region, transforms).add(offset);
        return new Polygonal2DRegionSelector(world, points,
                Math.min(low.y(), high.y()), Math.max(low.y(), high.y()));
    }

    private void stopSession(Player player, EditSession state) {
        if (sessions.remove(player.getUniqueId(), state)) {
            if (state.distanceCheck != null) state.distanceCheck.cancel();
            if (player.isOnline()) send(player, Wire.SESSION_STARTED, output -> output.writeByte(255));
        }
    }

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
        if (args.length == 0) {
            try {
                saveMask(player, null);
            } catch (IOException exception) {
                player.sendMessage("§cCould not save edit mask: " + exception.getMessage());
                return true;
            }
            if (state != null) {
                state.acceptedCopies.clear();
                sendSelection(player, state);
            }
            player.sendMessage("§aEdit mask cleared.");
            return true;
        }
        String expression = String.join(" ", args);
        try {
            LocalSession local = state == null ? getLocalSession(player) : state.localSession;
            parseMask(player, local, BukkitAdapter.adapt(player.getWorld()), expression);
            saveMask(player, expression);
            if (state != null) {
                state.acceptedCopies.clear();
                sendSelection(player, state);
            }
            player.sendMessage("§aEdit mask set: §f" + expression);
        } catch (InputParseException exception) {
            player.sendMessage("§cInvalid mask: " + exception.getMessage());
        } catch (IOException exception) {
            player.sendMessage("§cCould not save edit mask: " + exception.getMessage());
        }
        return true;
    }

    private String maskExpression(Player player) {
        return getConfig().getString("edit-masks." + player.getUniqueId());
    }

    private void saveMask(Player player, String expression) throws IOException {
        String path = "edit-masks." + player.getUniqueId();
        String previous = getConfig().getString(path);
        getConfig().set(path, expression);
        try {
            Files.createDirectories(getDataFolder().toPath());
            getConfig().save(new java.io.File(getDataFolder(), "config.yml"));
        } catch (IOException exception) {
            getConfig().set(path, previous);
            throw exception;
        }
    }

    private Mask parseMask(Player player, LocalSession local, World world, String expression) throws InputParseException {
        if (expression == null) return null;
        return WorldEdit.getInstance().getMaskFactory().parseFromInput(expression, maskParserContext(player, local, world));
    }

    private ParserContext maskParserContext(Player player, LocalSession local, World world) {
        ParserContext context = new ParserContext();
        context.setActor(BukkitAdapter.adapt(player));
        context.setSession(local);
        context.setWorld(world);
        return context;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!(sender instanceof Player player) || args.length == 0) return List.of();
        LocalSession local = getLocalSession(player);
        return maskSuggestions(args, maskParserContext(player, local, BukkitAdapter.adapt(player.getWorld())));
    }

    static List<String> maskSuggestions(String[] args, ParserContext context) {
        String argument = args[args.length - 1];
        int depth = 0;
        int start = 0;
        for (int i = 0; i < argument.length(); i++) {
            char character = argument.charAt(i);
            if (character == '[') depth++;
            else if (character == ']') depth = Math.max(0, depth - 1);
            else if (depth == 0 && (character == ',' || character == '&' || character == '!')) start = i + 1;
        }
        String prefix = argument.substring(0, start);
        return WorldEdit.getInstance().getMaskFactory().getSuggestions(argument.substring(start), context)
                .stream().map(suggestion -> prefix + suggestion).toList();
    }

    private enum Mode {
        MOVE(Wire.MOVE), COPY(Wire.COPY), STACK(Wire.STACK);
        private final int id;
        Mode(int id) { this.id = id; }
    }

    private record TransformOp(boolean rotation, int axis) { }
    private record BlockRecord(BlockVector3 position, String state, boolean included) { }

    private static final class ClipboardPreview {
        private Clipboard clipboard;
        private List<Vector3> signature;
    }

    private static final class EditSession {
        private final LocalSession localSession;
        private Region selection;
        private final java.util.Set<BlockVector3> acceptedCopies = new java.util.HashSet<>();
        private BukkitTask distanceCheck;

        private EditSession(LocalSession localSession, Region selection) {
            this.localSession = localSession;
            this.selection = selection;
        }
    }
}
