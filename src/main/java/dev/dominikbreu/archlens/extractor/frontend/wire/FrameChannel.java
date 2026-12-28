package dev.dominikbreu.archlens.extractor.frontend.wire;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Sends and receives {@link Frame}s. One thread may read while others write. */
public final class FrameChannel {
    /** Largest accepted body. Facts come in much smaller parts; a job has room for thousands of modules. */
    public static final int MAX_BODY = 64 * 1024 * 1024;

    private static final Frame.Type[] TYPES = Frame.Type.values();

    private final DataInputStream input;
    private final DataOutputStream output;

    /**
     * Creates a channel.
     *
     * @param input frames of the peer
     * @param output frames for the peer
     */
    public FrameChannel(InputStream input, OutputStream output) {
        this.input = new DataInputStream(new BufferedInputStream(input));
        this.output = new DataOutputStream(new BufferedOutputStream(output));
    }

    /**
     * Sends a frame.
     *
     * @param frame the frame
     * @throws ProtocolException if the body is too large; nothing was sent then
     * @throws IOException if the peer is gone
     */
    public synchronized void write(Frame frame) throws IOException {
        if (frame.body().length > MAX_BODY) {
            throw new ProtocolException(
                    "A " + frame.type() + " frame of " + frame.body().length + " bytes is too large");
        }
        output.writeByte(frame.type().ordinal());
        output.writeLong(frame.job());
        output.writeInt(frame.body().length);
        output.write(frame.body());
        output.flush();
    }

    /**
     * Waits for the next frame.
     *
     * @return the frame, or {@code null} if the peer closed the channel between frames
     * @throws ProtocolException if the data is not a frame
     * @throws EOFException if the channel ended within a frame
     * @throws IOException if reading fails
     */
    public Frame read() throws IOException {
        int type = input.read();
        if (type < 0) return null;
        if (type >= TYPES.length) throw new ProtocolException("Unknown frame type " + type);
        long job = input.readLong();
        int length = input.readInt();
        if (length < 0 || length > MAX_BODY) throw new ProtocolException("Invalid frame length " + length);
        byte[] body = input.readNBytes(length);
        if (body.length < length) throw new EOFException("The channel ended within a frame");
        return new Frame(TYPES[type], job, body);
    }
}
