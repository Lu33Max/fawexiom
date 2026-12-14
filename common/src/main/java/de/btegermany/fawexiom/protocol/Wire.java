package de.btegermany.fawexiom.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Shared byte-level protocol. The outer Minecraft payload id is fawexiom:main. */
public final class Wire {
    public static final String CHANNEL = "fawexiom:main";
    public static final int PROTOCOL_VERSION = 1;

    public static final int REQUEST_SELECTION = 1;
    public static final int COMMIT = 2;
    public static final int CANCEL = 3;
    public static final int START_EDIT = 4;
    /** Followed by a boolean: whether the clipboard preview is enabled. */
    public static final int CLIPBOARD_PREVIEW = 5;
    /** Followed by int x, y, z of the middle-clicked block while holding the wand. */
    public static final int EXPAND_SELECTION = 6;
    /** Boolean block hit, followed by int x, y, z if present. Farwand targeting is resolved by the server. */
    public static final int EXPAND_SELECTION_CLICK = 7;

    public static final int SESSION_STARTED = 16;
    public static final int MODE_CHANGED = 17;
    public static final int SELECTION_HEADER = 18;
    public static final int BLOCKS = 19;
    public static final int EDIT_RESULT = 20;
    public static final int MASK_CHANGED = 21;
    public static final int REQUEST_COMMIT = 22;
    /** long id, int total (-1 = too large), blocks follow in CLIPBOARD_BLOCKS packets. */
    public static final int CLIPBOARD_HEADER = 23;
    /** long id, short count, then count x (int x, int y, int z relative to the paste position, UTF block state). */
    public static final int CLIPBOARD_BLOCKS = 24;
    /** The selection was changed by a middle click in edit mode. */
    public static final int SELECTION_EXPANDED = 25;

    public static final int MOVE = 0;
    public static final int COPY = 1;
    public static final int STACK = 2;

    public static final int ROTATE_CLOCKWISE = 0;
    public static final int FLIP_AXIS = 1;
    public static final int MAX_SELECTION_BLOCKS = 100_000;
    // Keep Bukkit plugin messages comfortably below the 32 KiB transport limit.
    public static final int BLOCKS_PER_PACKET = 200;

    private Wire() { }

    @FunctionalInterface
    public interface PacketWriter {
        void write(DataOutputStream output) throws IOException;
    }

    public static byte[] packet(int type, PacketWriter writer) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream output = new DataOutputStream(bytes);
            output.writeByte(PROTOCOL_VERSION);
            output.writeByte(type);
            writer.write(output);
            output.flush();
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode Fawexiom packet", exception);
        }
    }

    public static DataInputStream reader(byte[] bytes) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes));
        int version = input.readUnsignedByte();
        if (version != PROTOCOL_VERSION) throw new IOException("Unsupported Fawexiom protocol version: " + version);
        return input;
    }
}
