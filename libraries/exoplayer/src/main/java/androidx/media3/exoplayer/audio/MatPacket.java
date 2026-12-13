package androidx.media3.exoplayer.audio;

import android.os.Build;
import androidx.media3.common.C;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/**
 * Used to construct a Dolby MAT packet
 */
public class MatPacket {
    // Does NOT include the IEC header bytes
    public static final int MAT_PACKET_SIZE = 61_424;
    private static final byte[] MAT_START_CODE = {
            0x07, (byte)0x9E, 0x00, 0x03, (byte)0x84, 0x01, 0x01, 0x01, (byte)0x80, 0x00, 0x56,
            (byte)0xA5, 0x3B, (byte)0xF4, (byte)0x81, (byte)0x83, 0x49, (byte)0x80, 0x77, (byte)0xE0};
    private static final byte[] MAT_MIDDLE_CODE = {
            (byte)0xC3, (byte)0xC1, 0x42, 0x49, 0x3B, (byte)0xFA, (byte)0x82, (byte)0x83, 0x49,
            (byte)0x80, 0x77, (byte)0xE0};
    private static final byte[] MAT_END_CODE = {
            (byte)0xC3, (byte)0xC2, (byte)0xC0, (byte)0xC4, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, (byte)0x97, 0x11};

    private static final int PAYLOAD_LEN = 30688;
    private static final int PAYLOAD_SHORTS = PAYLOAD_LEN / Short.BYTES;

    private static final ShortBuffer ZERO_BUFFER = ByteBuffer.allocateDirect(PAYLOAD_LEN).
            order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();

    private long ptsUs = C.TIME_UNSET;

    private final ByteBuffer roPacket;

    // MAT_START_CODE and header bytes;
    private final int headerSize;
    // MAT_END_CODE and footer bytes;
    private final int footerSize;

    // First MAT payload buffer (LE)
    private final ShortBuffer firstPayload;

    // Second MAT payload buffer (LE)
    private final ShortBuffer secondPayload;

    public static ShortBuffer slice(ShortBuffer shortBuffer, int start, int len) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return shortBuffer.slice(start, len);
        } else {
            int inLimit = shortBuffer.limit();
            try {
                shortBuffer.limit(shortBuffer.position() + len);
                return shortBuffer.slice();
            } finally {
                shortBuffer.limit(inLimit);
            }
        }
    }

    public MatPacket(byte[] header, byte[] footer) {
        headerSize = header.length + MAT_START_CODE.length;
        footerSize = footer.length + MAT_END_CODE.length;
        ByteBuffer packet = ByteBuffer.allocateDirect(MAT_PACKET_SIZE + header.length + footer.length);
        packet.order(ByteOrder.LITTLE_ENDIAN);
        ShortBuffer shortPacket = packet.asShortBuffer();

        roPacket = packet.asReadOnlyBuffer();
        roPacket.order(ByteOrder.nativeOrder());

        shortPacket.put(ByteBuffer.wrap(header).asShortBuffer());
        shortPacket.put(ByteBuffer.wrap(MAT_START_CODE).asShortBuffer());
        firstPayload = slice(shortPacket, shortPacket.position(), PAYLOAD_SHORTS);
        shortPacket.position(shortPacket.position() + PAYLOAD_SHORTS);
        shortPacket.put(ByteBuffer.wrap(MAT_MIDDLE_CODE).asShortBuffer());
        secondPayload = slice(shortPacket, shortPacket.position(), PAYLOAD_SHORTS);
        shortPacket.position(shortPacket.position() + PAYLOAD_SHORTS);
        shortPacket.put(ByteBuffer.wrap(MAT_END_CODE).asShortBuffer());
        shortPacket.put(ByteBuffer.wrap(footer).asShortBuffer());
    }

    public boolean hasRemaining() {
        return secondPayload.hasRemaining() || firstPayload.hasRemaining();
    }

    public int remaining() {
        return firstPayload.remaining() * 2 + secondPayload.remaining() * 2;
    }

    public boolean isEmpty() {
        return firstPayload.position() == 0;
    }

    public void mark() {
        firstPayload.mark();
        secondPayload.mark();
    }

    public void reset() {
        firstPayload.reset();
        secondPayload.reset();
    }

    public long getPtsUs() {
        return ptsUs;
    }

    public void setPtsUs(long ptsUs) {
        this.ptsUs = ptsUs;
    }

    public ByteBuffer getByteBuffer() {
        if (hasRemaining()) {
            // Annoying code, but this should really never be called.
            int limit = roPacket.capacity() - MAT_END_CODE.length - secondPayload.remaining() * 2;
            if (firstPayload.hasRemaining()) {
                limit -= MAT_MIDDLE_CODE.length + firstPayload.remaining() * 2;
            }
            roPacket.limit(limit);
        } else {
            roPacket.limit(roPacket.capacity());
        }
        return roPacket;
    }

    /**
     * Appended the {@code buffer} to MAT Packet.  {@code buffer}.{@link ByteBuffer#position()} will be advanced.
     * @param buffer Source ByteBuffer
     * @return number of bytes actually copied.
     * @see #append(ShortBuffer)
     */
    public int append(ByteBuffer buffer) {
        ShortBuffer shortBuffer = buffer.order() == ByteOrder.BIG_ENDIAN ? buffer.asShortBuffer() :
                buffer.duplicate().order(ByteOrder.BIG_ENDIAN).asShortBuffer();
        int bytes = append(shortBuffer);
        buffer.position(buffer.position() + shortBuffer.position() * 2);
        return bytes;
    }

    /**
     * Appends the {@code ShortBuffer} to the MAT Packet.
     * @return the actual number of bytes used in the MAT Packet.  Maybe be greater than the packet bytes due to
     *  internal structures.
     */
    public int append(ShortBuffer shortBuffer) {
        if (!shortBuffer.hasRemaining()) {
            // prevents byte count edge cases when first or second payload buffer are empty.
            return 0;
        }
        int bytes = 0;
        if (firstPayload.hasRemaining()) {
            if (firstPayload.position() == 0) {
                bytes = headerSize;
            }
            bytes += append(shortBuffer, firstPayload);
            if (firstPayload.hasRemaining()) {
                return bytes;
            } else {
                bytes += MAT_MIDDLE_CODE.length;
            }
        }
        if (shortBuffer.hasRemaining() && secondPayload.hasRemaining()) {
            bytes += append(shortBuffer, secondPayload);
            if (!secondPayload.hasRemaining()) {
                bytes += footerSize;
            }
        }
        return bytes;
    }

    /**
     * Attempts to pad the MAT packet with {@code padding} bytes
     * @return number of bytes added to the MAT packet
     * @see #append(ShortBuffer)
     */
    public int pad(int padding) {
        if (padding > PAYLOAD_LEN) {
            padding = PAYLOAD_LEN;
        }
        ZERO_BUFFER.position(PAYLOAD_SHORTS - (padding/2));
        return append(ZERO_BUFFER);
    }

    public void clear() {
        firstPayload.clear();
        secondPayload.clear();
        roPacket.clear();
        ptsUs = C.TIME_UNSET;
    }

    public int size() {
        return roPacket.capacity();
    }

    /**
     * Highly optimized append for ShortBuffers.  Java handles the Endian conversion, so we don't have to.
     * @param source limit() must be capacity()
     * @return bytes (not shorts) copied
     */
    private static int append(ShortBuffer source, ShortBuffer target) {
        int sourceRemaining = source.remaining();
        int transferShorts = Math.min(sourceRemaining, target.remaining());
        if (sourceRemaining > transferShorts) {
            source.limit(source.position() + transferShorts);
            target.put(source);
            source.limit(source.capacity());
        } else {
            target.put(source);
        }
        return transferShorts * 2;
    }
}
