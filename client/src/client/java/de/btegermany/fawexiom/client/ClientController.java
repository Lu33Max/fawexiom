package de.btegermany.fawexiom.client;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.btegermany.fawexiom.client.network.WirePayload;
import de.btegermany.fawexiom.protocol.Wire;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.core.component.DataComponents;
import net.minecraft.ChatFormatting;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Local dial state and protocol bridge. No per-scroll movement is sent to the server. */
public final class ClientController {
    private static boolean active;
    private static boolean starting;
    private static int mode = Wire.MOVE;
    private static int activeSlot;
    private static boolean copyAir;
    private static boolean keepExisting;
    private static int[] move = new int[3], copy = new int[3], stack = new int[3];
    private static final List<TransformOp> transforms = new ArrayList<>();
    private static final Map<Position, BlockEntry> blocks = new HashMap<>();
    private static Header header;
    private static long transferId = -1;
    private static int receivedBlocks;
    private static String maskExpression = "";
    private static double scrollRemainder;
    private static boolean previewTooLarge;
    private static List<PreviewRenderer.PreviewBlock> previewCache = List.of();

    public static KeyMapping clipboardKey;
    private static boolean clipboardEnabled;
    private static long clipboardTransferId = -1;
    private static int clipboardExpected;
    private static List<Position> clipboardPendingPositions = new ArrayList<>();
    private static List<BlockState> clipboardPendingStates = new ArrayList<>();
    private static List<Position> clipboardPositions = List.of();
    private static List<BlockState> clipboardStates = List.of();
    private static boolean clipboardDirty;
    private static BlockPos clipboardBase;
    private static List<PreviewRenderer.PreviewBlock> clipboardCache = List.of();

    private ClientController() { }

    public static boolean isActive() { return active; }
    public static int mode() { return mode; }
    public static boolean previewTooLarge() { return previewTooLarge; }
    public static boolean copyAirEnabled() { return copyAir; }
    public static boolean keepExistingEnabled() { return keepExisting; }
    public static int activeHudSlot() { return activeSlot; }

    public static ItemStack hudItem(int index) {
        return switch (index) {
            case 0 -> namedItem(switch (mode) {
                case Wire.MOVE -> Items.IRON_AXE;
                case Wire.COPY -> Items.GOLDEN_AXE;
                default -> Items.DIAMOND_AXE;
            }, switch (mode) {
                case Wire.MOVE -> "Move";
                case Wire.COPY -> "Copy";
                default -> "Stack";
            }, switch (mode) {
                case Wire.MOVE -> ChatFormatting.YELLOW;
                case Wire.COPY -> ChatFormatting.GOLD;
                default -> ChatFormatting.AQUA;
            });
            case 1 -> namedItem(Items.BARRIER, "Copy Air: " + (copyAir ? "ON" : "OFF"), copyAir ? ChatFormatting.GREEN : ChatFormatting.GRAY);
            case 2 -> namedItem(Items.GRASS_BLOCK, "Keep Existing: " + (keepExisting ? "ON" : "OFF"), keepExisting ? ChatFormatting.GREEN : ChatFormatting.GRAY);
            default -> ItemStack.EMPTY;
        };
    }

    public static ItemStack heldModeAxe() {
        return hudItem(0);
    }

    public static String hudText() {
        if (!active) return null;
        String action = switch (mode) {
            case Wire.MOVE -> "Move";
            case Wire.COPY -> "Copy";
            default -> "Stack";
        };
        return "F: Mode  Q/E: Cycle  Scroll: Adjust  Right-click: " + action + "/Toggle  Left-click: Exit"
                + (mode == Wire.STACK ? "" : "  Ctrl+R: Rotate  Ctrl+F: Flip");
    }

    public static Component selectedHudText() {
        if (!active) return Component.empty();
        String selected = switch (activeSlot) {
            case 1 -> "Copy Air: " + (copyAir ? "ON" : "OFF");
            case 2 -> "Keep Existing: " + (keepExisting ? "ON" : "OFF");
            default -> mode == Wire.MOVE ? "MOVE" : mode == Wire.COPY ? "COPY" : "STACK";
        };
        int[] values = mode == Wire.MOVE ? move : mode == Wire.COPY ? copy : stack;
        return Component.literal(selected + "  |  ")
                .append(Component.literal("X: " + values[0]).withStyle(ChatFormatting.RED))
                .append("  ")
                .append(Component.literal("Y: " + values[1]).withStyle(ChatFormatting.GREEN))
                .append("  ")
                .append(Component.literal("Z: " + values[2]).withStyle(ChatFormatting.BLUE));
    }

    public static boolean onControlChord(int key, int action, int modifiers) {
        if (!active || Minecraft.getInstance().gui.screen() != null
                || (modifiers & com.mojang.blaze3d.platform.InputConstants.MOD_CONTROL) == 0) return false;
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_R) {
            if (action == com.mojang.blaze3d.platform.InputConstants.PRESS) onDrop(false);
            return true;
        }
        if (key == com.mojang.blaze3d.platform.InputConstants.KEY_F) {
            if (action == com.mojang.blaze3d.platform.InputConstants.PRESS) onDrop(true);
            return true;
        }
        return false;
    }

    public static boolean onCycleKey(int key, int action) {
        if (!active || Minecraft.getInstance().gui.screen() != null
                || (key != com.mojang.blaze3d.platform.InputConstants.KEY_Q
                && key != com.mojang.blaze3d.platform.InputConstants.KEY_E)) return false;
        if (action == com.mojang.blaze3d.platform.InputConstants.PRESS) cycleSlot(key == com.mojang.blaze3d.platform.InputConstants.KEY_Q ? -1 : 1);
        return true;
    }

    public static boolean onModeKey(int key, int action) {
        if (!active || Minecraft.getInstance().gui.screen() != null
                || key != com.mojang.blaze3d.platform.InputConstants.KEY_F) return false;
        if (action == com.mojang.blaze3d.platform.InputConstants.PRESS) cycleMode();
        return true;
    }

    private static void cycleMode() {
        setMode(mode == Wire.STACK ? Wire.MOVE : mode + 1);
        rebuildPreview();
    }

    private static void initializeHud() {
        activeSlot = 0;
        copyAir = false;
        keepExisting = false;
    }

    public static void receive(byte[] bytes) {
        try {
            DataInputStream input = Wire.reader(bytes);
            int type = input.readUnsignedByte();
            boolean previewChanged = true;
            switch (type) {
                case Wire.SESSION_STARTED -> {
                    int incomingMode = input.readUnsignedByte();
                    if (incomingMode == 255) reset();
                    else {
                        starting = false;
                        setMode(incomingMode);
                        initializeHud();
                        active = true;
                        requestSelection();
                    }
                }
                case Wire.MODE_CHANGED -> setMode(input.readUnsignedByte());
                case Wire.SELECTION_HEADER -> readHeader(input);
                case Wire.SELECTION_EXPANDED -> {
                    move = new int[3]; copy = new int[3]; stack = new int[3];
                    transforms.clear();
                    previewTooLarge = false;
                }
                case Wire.BLOCKS -> readBlocks(input);
                case Wire.EDIT_RESULT -> {
                    previewChanged = false;
                    boolean success = input.readBoolean();
                    String message = input.readUTF();
                    if (starting && !success) {
                        starting = false;
                    }
                    showMessage(success, message);
                }
                case Wire.MASK_CHANGED -> {
                    maskExpression = input.readUTF();
                    previewChanged = false;
                }
                case Wire.REQUEST_COMMIT -> {
                    sendCommit();
                    previewChanged = false;
                }
                case Wire.CLIPBOARD_HEADER -> {
                    previewChanged = false;
                    readClipboardHeader(input);
                }
                case Wire.CLIPBOARD_BLOCKS -> {
                    previewChanged = false;
                    readClipboardBlocks(input);
                }
                default -> previewChanged = false;
            }
            if (previewChanged) rebuildPreview();
        } catch (IOException | RuntimeException exception) {
            Minecraft.getInstance().execute(() -> showMessage(false, "Fawexiom packet error: " + exception.getMessage()));
        }
    }

    private static void readHeader(DataInputStream input) throws IOException {
        transferId = input.readLong();
        String world = input.readUTF();
        int selectionKind = input.readUnsignedByte();
        Position minimum = readPosition(input), maximum = readPosition(input);
        int pointCount = input.readInt();
        if (pointCount < 0 || pointCount > 100_000) throw new IOException("Invalid polygon point count");
        List<Point2> points = new ArrayList<>(pointCount);
        for (int i = 0; i < pointCount; i++) points.add(new Point2(input.readInt(), input.readInt()));
        int total = input.readInt();
        if (total < 0 || total > Wire.MAX_SELECTION_BLOCKS) throw new IOException("Invalid selection size");
        input.readUnsignedByte(); // The preview header carries the initial server mode; later mode changes are client-local.
        header = new Header(transferId, world, selectionKind, minimum, maximum, points, total);
        blocks.clear();
        receivedBlocks = 0;
    }

    private static void readBlocks(DataInputStream input) throws IOException {
        long id = input.readLong();
        int count = input.readUnsignedShort();
        if (count > Wire.BLOCKS_PER_PACKET) throw new IOException("Block packet too large");
        for (int i = 0; i < count; i++) {
            Position position = readPosition(input);
            String stateString = input.readUTF();
            boolean included = input.readBoolean();
            if (id == transferId) {
                BlockState state;
                try {
                    state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, stateString, false).blockState();
                } catch (CommandSyntaxException exception) {
                    throw new IOException("Invalid block state in preview: " + stateString, exception);
                }
                blocks.put(position, new BlockEntry(position, state, included));
                receivedBlocks++;
            }
        }
    }

    private static void readClipboardHeader(DataInputStream input) throws IOException {
        long id = input.readLong();
        int total = input.readInt();
        if (!clipboardEnabled) return;
        clipboardTransferId = id;
        clipboardPendingPositions = new ArrayList<>();
        clipboardPendingStates = new ArrayList<>();
        if (total < 0) {
            clipboardExpected = 0;
            Minecraft.getInstance().execute(() -> showMessage(false, "Clipboard is too large to preview."));
            finishClipboard();
        } else if (total > Wire.MAX_SELECTION_BLOCKS) {
            throw new IOException("Invalid clipboard size");
        } else {
            clipboardExpected = total;
            if (total == 0) finishClipboard();
        }
    }

    private static void readClipboardBlocks(DataInputStream input) throws IOException {
        long id = input.readLong();
        int count = input.readUnsignedShort();
        if (count > Wire.BLOCKS_PER_PACKET) throw new IOException("Block packet too large");
        boolean current = clipboardEnabled && id == clipboardTransferId;
        for (int i = 0; i < count; i++) {
            Position position = readPosition(input);
            String stateString = input.readUTF();
            if (!current) continue;
            try {
                BlockState state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, stateString, false).blockState();
                clipboardPendingPositions.add(position);
                clipboardPendingStates.add(state);
            } catch (CommandSyntaxException exception) {
                throw new IOException("Invalid block state in clipboard: " + stateString, exception);
            }
        }
        if (current && clipboardPendingPositions.size() >= clipboardExpected) finishClipboard();
    }

    private static void finishClipboard() {
        clipboardPositions = clipboardPendingPositions;
        clipboardStates = clipboardPendingStates;
        clipboardDirty = true;
    }

    private static void toggleClipboardPreview() {
        if (clipboardEnabled) {
            clipboardEnabled = false;
            clearClipboard();
            send(Wire.CLIPBOARD_PREVIEW, output -> output.writeBoolean(false));
            showMessage(true, "Clipboard preview: OFF");
        } else if (ClientPlayNetworking.canSend(WirePayload.TYPE)) {
            clipboardEnabled = true;
            send(Wire.CLIPBOARD_PREVIEW, output -> output.writeBoolean(true));
            showMessage(true, "Clipboard preview: ON");
        } else {
            showMessage(false, "Fawexiom is not available on this server.");
        }
    }

    private static void clearClipboard() {
        clipboardTransferId = -1;
        clipboardExpected = 0;
        clipboardPendingPositions = new ArrayList<>();
        clipboardPendingStates = new ArrayList<>();
        clipboardPositions = List.of();
        clipboardStates = List.of();
        clipboardBase = null;
        clipboardDirty = false;
        clipboardCache = List.of();
    }

    private static void updateClipboardPreview(Minecraft client) {
        if (clipboardKey != null) {
            while (clipboardKey.consumeClick()) {
                if (client.gui.screen() == null) toggleClipboardPreview();
            }
        }
        if (!clipboardEnabled) return;
        BlockPos base = client.player.blockPosition();
        if (!clipboardDirty && base.equals(clipboardBase)) return;
        clipboardBase = base;
        clipboardDirty = false;
        List<PreviewRenderer.PreviewBlock> result = new ArrayList<>(clipboardPositions.size());
        for (int i = 0; i < clipboardPositions.size(); i++) {
            Position relative = clipboardPositions.get(i);
            result.add(new PreviewRenderer.PreviewBlock(base.getX() + relative.x, base.getY() + relative.y,
                    base.getZ() + relative.z, clipboardStates.get(i)));
        }
        clipboardCache = result;
    }

    public static boolean hasPreview() {
        return active || !clipboardCache.isEmpty();
    }

    private static Position readPosition(DataInputStream input) throws IOException {
        return new Position(input.readInt(), input.readInt(), input.readInt());
    }

    private static void setMode(int newMode) {
        if (newMode < Wire.MOVE || newMode > Wire.STACK) return;
        if (mode != newMode) {
            move = new int[3]; copy = new int[3]; stack = new int[3];
            transforms.clear();
            previewTooLarge = false;
        }
        mode = newMode;
        active = true;
    }

    public static boolean onMouseWheel(double vertical) {
        if (!active || vertical == 0) return false;
        Minecraft client = Minecraft.getInstance();
        if (client.gui.screen() != null || client.player == null) return false;
        scrollRemainder += vertical;
        int steps = (int) scrollRemainder;
        if (steps == 0) return true;
        scrollRemainder -= steps;

        int delta = -Integer.signum(steps); // Keep the existing inverted hotbar-scroll behavior.
        var look = client.player.getLookAngle();
        double x = Math.abs(look.x), y = Math.abs(look.y), z = Math.abs(look.z);
        int axis = x >= y && x >= z ? 0 : y >= z ? 1 : 2;
        double component = axis == 0 ? look.x : axis == 1 ? look.y : look.z;
        int movementDirection = -(component >= 0 ? 1 : -1) * Integer.signum(delta);
        int amount = Math.abs(steps);
        int[] values = mode == Wire.MOVE ? move : mode == Wire.COPY ? copy : stack;
        int limit = mode == Wire.STACK ? 64 : 256;
        values[axis] = Math.clamp(values[axis] + movementDirection * amount, -limit, limit);
        rebuildPreview();
        return true;
    }

    public static void onDrop(boolean sneaking) {
        if (!active || (mode != Wire.MOVE && mode != Wire.COPY)) return;
        if (!sneaking) {
            transforms.add(new TransformOp(true, -1));
        } else {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player == null) return;
            var look = player.getLookAngle();
            double x = Math.abs(look.x), y = Math.abs(look.y), z = Math.abs(look.z);
            int axis = x >= y && x >= z ? 0 : y >= z ? 1 : 2;
            transforms.add(new TransformOp(false, axis));
        }
        rebuildPreview();
    }

    public static void tick(Minecraft client) {
        if (client.player == null) return;
        updateClipboardPreview(client);
        if (!active) {
            if (ClientPlayNetworking.canSend(WirePayload.TYPE)
                    && consumeStartEditClick(client.options.keySwapOffhand, client.player.getMainHandItem().getItem(),
                            client.gui.screen() != null, starting, AxiomCompat.isToolSlotActive())) {
                starting = true;
                send(Wire.START_EDIT, output -> { });
            }
            return;
        }
        while (client.options.keySwapOffhand.consumeClick()) { /* Suppress vanilla offhand swapping. */ }
        while (client.options.keyDrop.consumeClick()) { /* Suppress dropping the local mode axe. */ }
        for (var key : client.options.keyHotbarSlots) while (key.consumeClick()) { }
        while (client.options.keyAttack.consumeClick()) {
            if (client.gui.screen() == null) cancel();
        }
        while (client.options.keyUse.consumeClick()) {
            if (client.gui.screen() == null) onRightClick();
        }
    }

    static boolean consumeStartEditClick(KeyMapping key, Item held, boolean screenOpen, boolean starting,
                                         boolean axiomToolSlot) {
        return !starting && !screenOpen && !axiomToolSlot && held == Items.WOODEN_AXE && key.consumeClick();
    }

    private static void cycleSlot(int direction) {
        activeSlot = Math.floorMod(activeSlot + direction, 3);
    }

    private static void onRightClick() {
        if (activeSlot == 1) {
            copyAir = !copyAir;
        } else if (activeSlot == 2) {
            keepExisting = !keepExisting;
        } else {
            sendCommit();
        }
    }

    public static boolean onMouseButton(int button) {
        Minecraft client = Minecraft.getInstance();
        if (button == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_MIDDLE) {
            if (client.player == null || client.gui.screen() != null
                    || !shouldExpandSelection(active, client.player.getMainHandItem().getItem(),
                            AxiomCompat.isToolSlotActive())) return false;
            BlockPos pos = client.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                    && hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK ? hit.getBlockPos() : null;
            send(Wire.EXPAND_SELECTION_CLICK, output -> {
                output.writeBoolean(pos != null);
                if (pos != null) {
                    output.writeInt(pos.getX());
                    output.writeInt(pos.getY());
                    output.writeInt(pos.getZ());
                }
            });
            return true;
        }
        if (!active || client.gui.screen() != null) return false;
        if (button == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT) cancel();
        else if (button == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_RIGHT) onRightClick();
        else return false;
        return true;
    }

    static boolean shouldExpandSelection(boolean active, Item held, boolean axiomToolSlot) {
        return !axiomToolSlot && (active || held == Items.WOODEN_AXE);
    }

    private static ItemStack namedItem(net.minecraft.world.item.Item item, String name, ChatFormatting color) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle(color));
        return stack;
    }

    public static void cancel() {
        if (!active) return;
        send(Wire.CANCEL, output -> { });
        reset();
    }

    public static void disconnected() {
        reset();
        clipboardEnabled = false;
        clearClipboard();
    }

    public static List<PreviewRenderer.PreviewBlock> previewBlocks() {
        return active ? previewCache : clipboardCache;
    }

    public static List<PreviewRenderer.OutlineSegment> previewPolygonOutline() {
        if (!active || header == null || header.kind != 1 || header.points.size() < 3
                || previewCache.isEmpty() || previewTooLarge) return List.of();
        int[] offset = mode == Wire.MOVE ? move : mode == Wire.COPY ? copy : new int[3];
        if (mode == Wire.COPY && allZero(offset) && transforms.isEmpty()) return List.of();
        List<Integer> xs = mode == Wire.STACK ? offsets(stack[0], header.maximum.x - header.minimum.x + 1) : List.of(0);
        List<Integer> ys = mode == Wire.STACK ? offsets(stack[1], header.maximum.y - header.minimum.y + 1) : List.of(0);
        List<Integer> zs = mode == Wire.STACK ? offsets(stack[2], header.maximum.z - header.minimum.z + 1) : List.of(0);
        List<PreviewRenderer.OutlineSegment> result = new ArrayList<>();
        for (int dx : xs) for (int dy : ys) for (int dz : zs) {
            if (dx == 0 && dy == 0 && dz == 0 && allZero(offset)) continue;
            int y0 = header.minimum.y, y1 = header.maximum.y;
            List<Position> bottom = new ArrayList<>(header.points.size());
            List<Position> top = new ArrayList<>(header.points.size());
            for (Point2 point : header.points) {
                Position low = new Position(point.x, y0, point.z);
                Position high = new Position(point.x, y1, point.z);
                if (mode != Wire.STACK) {
                    low = transform(low, header, transforms);
                    high = transform(high, header, transforms);
                }
                bottom.add(new Position(low.x + offset[0] + dx, Math.min(low.y, high.y) + offset[1] + dy, low.z + offset[2] + dz));
                top.add(new Position(high.x + offset[0] + dx, Math.max(low.y, high.y) + offset[1] + dy, high.z + offset[2] + dz));
            }
            for (int i = 0; i < bottom.size(); i++) {
                int next = (i + 1) % bottom.size();
                Position a = bottom.get(i), b = bottom.get(next), c = top.get(i);
                result.add(new PreviewRenderer.OutlineSegment(a.x, a.y - 0.5, a.z, b.x, b.y - 0.5, b.z));
                result.add(new PreviewRenderer.OutlineSegment(a.x, a.y + 0.5, a.z, b.x, b.y + 0.5, b.z));
                result.add(new PreviewRenderer.OutlineSegment(a.x, a.y - 0.5, a.z, c.x, c.y + 0.5, c.z));
            }
        }
        return result;
    }

    private static List<PreviewRenderer.PreviewBlock> calculatePreviewBlocks() {
        if (!active || header == null || previewTooLarge || receivedBlocks < header.totalBlocks) return List.of();
        List<PreviewRenderer.PreviewBlock> result = new ArrayList<>();
        int[] offset = mode == Wire.MOVE ? move : mode == Wire.COPY ? copy : new int[3];
        if (mode == Wire.COPY && allZero(offset) && transforms.isEmpty()) return result;

        List<Integer> xs = mode == Wire.STACK ? offsets(stack[0], header.maximum.x - header.minimum.x + 1) : List.of(0);
        List<Integer> ys = mode == Wire.STACK ? offsets(stack[1], header.maximum.y - header.minimum.y + 1) : List.of(0);
        List<Integer> zs = mode == Wire.STACK ? offsets(stack[2], header.maximum.z - header.minimum.z + 1) : List.of(0);
        long estimate = (long) header.totalBlocks * xs.size() * ys.size() * zs.size();
        if (estimate > Wire.MAX_SELECTION_BLOCKS) {
            previewTooLarge = true;
            return List.of();
        }

        for (int dx : xs) for (int dy : ys) for (int dz : zs) {
            if (dx == 0 && dy == 0 && dz == 0 && allZero(offset)) continue;
            for (BlockEntry block : blocks.values()) {
                if (!block.included) continue;
                Position transformed = mode == Wire.MOVE || mode == Wire.COPY
                        ? transform(block.position, header, transforms) : block.position;
                BlockState transformedState = block.state;
                if (mode == Wire.MOVE || mode == Wire.COPY) {
                    for (TransformOp operation : transforms) {
                        if (operation.rotation) transformedState = transformedState.rotate(Rotation.CLOCKWISE_90);
                        else if (operation.axis == 0) transformedState = transformedState.mirror(Mirror.FRONT_BACK);
                        else if (operation.axis == 2) transformedState = transformedState.mirror(Mirror.LEFT_RIGHT);
                        else if (operation.axis == 1) {
                            if (transformedState.hasProperty(BlockStateProperties.HALF)) {
                                Half half = transformedState.getValue(BlockStateProperties.HALF);
                                if (half == Half.TOP || half == Half.BOTTOM) {
                                    transformedState = transformedState.setValue(BlockStateProperties.HALF,
                                            half == Half.TOP ? Half.BOTTOM : Half.TOP);
                                }
                            }
                            if (transformedState.hasProperty(BlockStateProperties.FACING)) {
                                Direction facing = transformedState.getValue(BlockStateProperties.FACING);
                                if (facing.getAxis() == Direction.Axis.Y) {
                                    transformedState = transformedState.setValue(BlockStateProperties.FACING, facing.getOpposite());
                                }
                            }
                        }
                    }
                }
                result.add(new PreviewRenderer.PreviewBlock(transformed.x + offset[0] + dx,
                        transformed.y + offset[1] + dy, transformed.z + offset[2] + dz, transformedState));
            }
        }
        previewTooLarge = false;
        return result;
    }

    private static void rebuildPreview() {
        if (header != null && receivedBlocks < header.totalBlocks) {
            previewCache = List.of();
            return;
        }
        previewTooLarge = false;
        previewCache = calculatePreviewBlocks();
    }

    private static Position transform(Position source, Header header, List<TransformOp> operations) {
        int x = source.x, y = source.y, z = source.z;
        int sx = header.minimum.x + header.maximum.x;
        int sy = header.minimum.y + header.maximum.y;
        int sz = header.minimum.z + header.maximum.z;
        for (TransformOp operation : operations) {
            if (operation.rotation) {
                int nextX = Math.floorDiv(sx + sz - 2 * z, 2);
                z = Math.floorDiv(sz + 2 * x - sx, 2);
                x = nextX;
            } else switch (operation.axis) {
                case 0 -> x = sx - x;
                case 1 -> y = sy - y;
                case 2 -> z = sz - z;
                default -> { }
            }
        }
        return new Position(x, y, z);
    }

    private static List<Integer> offsets(int count, int dimension) {
        List<Integer> values = new ArrayList<>();
        int sign = Integer.signum(count);
        for (int i = 0; i <= Math.abs(count); i++) values.add(i * dimension * sign);
        return values;
    }

    private static boolean allZero(int[] values) { return values[0] == 0 && values[1] == 0 && values[2] == 0; }

    private static void sendCommit() {
        if (!active) return;
        send(Wire.COMMIT, output -> {
            output.writeByte(mode);
            writeTriple(output, move); writeTriple(output, copy); writeTriple(output, stack);
            output.writeByte(Math.min(64, transforms.size()));
            for (TransformOp operation : transforms.subList(0, Math.min(64, transforms.size()))) {
                output.writeByte(operation.rotation ? Wire.ROTATE_CLOCKWISE : Wire.FLIP_AXIS);
                output.writeByte(operation.axis);
            }
            output.writeBoolean(copyAir);
            output.writeBoolean(keepExisting);
        });
    }

    private static void writeTriple(java.io.DataOutputStream output, int[] values) throws IOException {
        output.writeInt(values[0]); output.writeInt(values[1]); output.writeInt(values[2]);
    }

    private static void requestSelection() { send(Wire.REQUEST_SELECTION, output -> { }); }

    private static void send(int type, Wire.PacketWriter writer) {
        if (ClientPlayNetworking.canSend(WirePayload.TYPE)) {
            ClientPlayNetworking.send(new WirePayload(Wire.packet(type, writer)));
        }
    }

    private static void showMessage(boolean success, String message) {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null) client.player.sendOverlayMessage(Component.literal(message));
    }

    private static void reset() {
        active = false;
        starting = false;
        activeSlot = 0;
        copyAir = false;
        keepExisting = false;
        header = null;
        blocks.clear();
        transforms.clear();
        move = new int[3]; copy = new int[3]; stack = new int[3];
        transferId = -1;
        receivedBlocks = 0;
        previewTooLarge = false;
        previewCache = List.of();
    }

    private record Position(int x, int y, int z) { }
    private record Point2(int x, int z) { }
    private record BlockEntry(Position position, BlockState state, boolean included) { }
    private record Header(long id, String world, int kind, Position minimum, Position maximum,
                         List<Point2> points, int totalBlocks) { }
    private record TransformOp(boolean rotation, int axis) { }
}
