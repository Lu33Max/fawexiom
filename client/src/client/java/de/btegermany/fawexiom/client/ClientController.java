package de.btegermany.fawexiom.client;

import de.btegermany.fawexiom.client.network.WirePayload;
import de.btegermany.fawexiom.protocol.Wire;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.player.LocalPlayer;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Local dial state and protocol bridge. No per-scroll movement is sent to the server. */
public final class ClientController {
    private static boolean active;
    private static int mode = Wire.MOVE;
    private static int[] move = new int[3], copy = new int[3], stack = new int[3];
    private static final List<TransformOp> transforms = new ArrayList<>();
    private static final Map<Position, BlockEntry> blocks = new HashMap<>();
    private static Header header;
    private static long transferId = -1;
    private static int receivedBlocks;
    private static String maskExpression = "";
    private static double scrollRemainder;
    private static boolean previewTooLarge;
    private static List<PreviewRenderer.GhostBlock> previewCache = List.of();

    private ClientController() { }

    public static boolean isActive() { return active; }
    public static int mode() { return mode; }
    public static boolean previewTooLarge() { return previewTooLarge; }

    public static void receive(byte[] bytes) {
        try {
            DataInputStream input = Wire.reader(bytes);
            int type = input.readUnsignedByte();
            switch (type) {
                case Wire.SESSION_STARTED -> {
                    int incomingMode = input.readUnsignedByte();
                    if (incomingMode == 255) reset();
                    else {
                        active = true;
                        setMode(incomingMode);
                        requestSelection();
                    }
                }
                case Wire.MODE_CHANGED -> setMode(input.readUnsignedByte());
                case Wire.SELECTION_HEADER -> readHeader(input);
                case Wire.BLOCKS -> readBlocks(input);
                case Wire.EDIT_RESULT -> showMessage(input.readBoolean(), input.readUTF());
                case Wire.MASK_CHANGED -> maskExpression = input.readUTF();
                case Wire.REQUEST_COMMIT -> sendCommit();
                default -> { }
            }
            rebuildPreview();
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
        mode = input.readUnsignedByte();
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
            String state = input.readUTF();
            boolean included = input.readBoolean();
            if (id == transferId) {
                blocks.put(position, new BlockEntry(position, state, included));
                receivedBlocks++;
            }
        }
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
        if (!active || client.player == null) return;
        while (client.options.keyDrop.consumeClick()) onDrop(client.options.keyShift.isDown());
    }

    public static void cancel() {
        if (!active) return;
        send(Wire.CANCEL, output -> { });
        reset();
    }

    public static List<PreviewRenderer.GhostBlock> previewBlocks() {
        return previewCache;
    }

    private static List<PreviewRenderer.GhostBlock> calculatePreviewBlocks() {
        if (!active || header == null || previewTooLarge || receivedBlocks < header.totalBlocks) return List.of();
        List<PreviewRenderer.GhostBlock> result = new ArrayList<>();
        int[] offset = mode == Wire.MOVE ? move : mode == Wire.COPY ? copy : new int[3];
        if (mode == Wire.COPY && allZero(offset)) return result;

        List<Integer> xs = mode == Wire.STACK ? offsets(stack[0], header.maximum.x - header.minimum.x + 1) : List.of(0);
        List<Integer> ys = mode == Wire.STACK ? offsets(stack[1], header.maximum.y - header.minimum.y + 1) : List.of(0);
        List<Integer> zs = mode == Wire.STACK ? offsets(stack[2], header.maximum.z - header.minimum.z + 1) : List.of(0);
        long estimate = (long) blocks.values().stream().filter(BlockEntry::included).count() * xs.size() * ys.size() * zs.size();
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
                result.add(new PreviewRenderer.GhostBlock(transformed.x + offset[0] + dx,
                        transformed.y + offset[1] + dy, transformed.z + offset[2] + dz));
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
    private record BlockEntry(Position position, String state, boolean included) { }
    private record Header(long id, String world, int kind, Position minimum, Position maximum,
                         List<Point2> points, int totalBlocks) { }
    private record TransformOp(boolean rotation, int axis) { }
}
