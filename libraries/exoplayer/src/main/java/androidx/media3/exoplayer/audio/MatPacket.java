/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.exoplayer.audio;

import androidx.media3.common.C;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.InvalidMarkException;
import java.nio.ShortBuffer;

/**
 * Assembles and reuses a Dolby MAT (Metadata-enhanced Audio Transmission) packet wrapped with
 * caller-supplied header and footer bytes (for example, an IEC 61937 preamble and trailer).
 *
 * <p>Each packet has a fixed layout consisting of:
 *
 * <ul>
 *   <li>Caller-supplied header bytes
 *   <li>20-byte MAT start code
 *   <li>30,688-byte first payload section
 *   <li>12-byte MAT middle code
 *   <li>30,688-byte second payload section
 *   <li>16-byte MAT end code
 *   <li>Caller-supplied footer bytes
 * </ul>
 *
 * <p>The structural codes and both payload sections total {@link #MAT_PACKET_SIZE} (61,424) bytes.
 * Big-endian 16-bit input words appended via {@link #append(ByteBuffer)}, {@link
 * #append(ShortBuffer)}, or {@link #pad(int)} are stored in little-endian 16-bit order inside a
 * direct {@link ByteBuffer} exposed as a read-only view via {@link #getByteBuffer()}.
 *
 * <p>Instances also track an associated presentation timestamp ({@link #getPtsUs()}), support
 * rolling back partial writes with {@link #mark()} and {@link #reset()}, and can be reused via
 * {@link #clear()}. This class is not thread-safe.
 */
public class MatPacket {
    /**
     * Size of the Dolby MAT structure in bytes ({@code 61,424}), including the MAT start, middle,
     * and end codes, but excluding caller-supplied header and footer bytes.
     */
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

    /**
     * Returns a slice of {@code shortBuffer} starting at its current position with length {@code
     * len} shorts, preserving {@code shortBuffer}'s original limit.
     *
     * @param shortBuffer The source {@link ShortBuffer} to slice.
     * @param len The length of the slice, in shorts.
     * @return A new {@link ShortBuffer} viewing the requested range.
     */
    public static ShortBuffer slice(ShortBuffer shortBuffer, int len) {
        int inLimit = shortBuffer.limit();
        try {
            shortBuffer.limit(shortBuffer.position() + len);
            return shortBuffer.slice();
        } finally {
            shortBuffer.limit(inLimit);
        }
    }

    /**
     * Creates a reusable MAT packet buffer pre-populated with the MAT start, middle, and end codes
     * along with the given {@code header} and {@code footer}.
     *
     * <p>Both {@code header} and {@code footer} must have even byte lengths and are interpreted as
     * big-endian 16-bit words converted into the packet's little-endian 16-bit layout.
     *
     * @param header Header bytes written before the MAT start code (for example, an 8-byte IEC
     *     61937 preamble).
     * @param footer Footer bytes written after the MAT end code (for example, an 8-byte IEC 61937
     *     trailer).
     */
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
        firstPayload = slice(shortPacket, PAYLOAD_SHORTS);
        shortPacket.position(shortPacket.position() + PAYLOAD_SHORTS);
        shortPacket.put(ByteBuffer.wrap(MAT_MIDDLE_CODE).asShortBuffer());
        secondPayload = slice(shortPacket, PAYLOAD_SHORTS);
        shortPacket.position(shortPacket.position() + PAYLOAD_SHORTS);
        shortPacket.put(ByteBuffer.wrap(MAT_END_CODE).asShortBuffer());
        shortPacket.put(ByteBuffer.wrap(footer).asShortBuffer());
    }

    /**
     * Returns whether there is remaining writable payload capacity in this MAT packet.
     *
     * @return {@code true} if additional payload bytes can be appended; {@code false} if the packet
     *     is full.
     */
    public boolean hasRemaining() {
        return secondPayload.hasRemaining() || firstPayload.hasRemaining();
    }

    /**
     * Returns the number of remaining writable payload bytes across both payload sections.
     *
     * <p>This excludes header, MAT structural codes, and footer bytes.
     *
     * @return Remaining payload capacity in bytes.
     */
    public int remaining() {
        return firstPayload.remaining() * 2 + secondPayload.remaining() * 2;
    }

    /**
     * Returns whether no payload bytes are currently written in this MAT packet.
     *
     * @return {@code true} if the first payload section is at position 0.
     */
    public boolean isEmpty() {
        return firstPayload.position() == 0;
    }

    /**
     * Marks the current write positions of both payload sections so subsequent writes can be rolled
     * back with {@link #reset()}.
     */
    public void mark() {
        firstPayload.mark();
        secondPayload.mark();
    }

    /**
     * Resets both payload sections to their previously marked positions, or does nothing if {@link
     * #mark()} has not been called since creation or the last {@link #clear()}.
     */
    public void reset() {
        try {
            firstPayload.reset();
            secondPayload.reset();
        } catch (InvalidMarkException e) {
            // Intentionally blank
        }
    }

    /**
     * Returns the presentation timestamp associated with this MAT packet, in microseconds, or
     * {@link C#TIME_UNSET} if unset.
     */
    public long getPtsUs() {
        return ptsUs;
    }

    /**
     * Sets the presentation timestamp associated with this MAT packet.
     *
     * @param ptsUs The presentation timestamp in microseconds, or {@link C#TIME_UNSET}.
     */
    public void setPtsUs(long ptsUs) {
        this.ptsUs = ptsUs;
    }

    /**
     * Returns a read-only direct {@link ByteBuffer} view of this MAT packet in native byte order.
     *
     * <p>When the packet is full, the returned buffer's limit is its full capacity; otherwise the
     * limit is adjusted to exclude unwritten payload and trailing structural bytes. The buffer's
     * position is preserved across calls until {@link #clear()} is invoked.
     *
     * @return A read-only {@link ByteBuffer} containing the assembled MAT packet bytes.
     */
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
     * Appends big-endian 16-bit words from {@code buffer} into this MAT packet and advances {@code
     * buffer.position()} by the number of payload bytes consumed.
     *
     * <p>The returned byte count reflects the total space occupied in the MAT packet, which may be
     * greater than the number of bytes read from {@code buffer} when header, MAT structural codes,
     * or footer boundaries are crossed.
     *
     * @param buffer The source {@link ByteBuffer} containing an even number of bytes to append.
     * @return The total number of bytes occupied in the MAT packet (including header, MAT codes,
     *     and footer bytes crossed during this append).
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
     * Appends 16-bit words from {@code shortBuffer} into this MAT packet, advancing {@code
     * shortBuffer.position()} by the number of shorts consumed.
     *
     * <p>When appending crosses the start of the first payload, the boundary between the first and
     * second payloads, or the end of the second payload, the corresponding header/start code,
     * middle code, or end code/footer byte lengths are included in the returned byte count.
     *
     * @param shortBuffer The source {@link ShortBuffer}; {@code shortBuffer.limit()} must equal
     *     {@code shortBuffer.capacity()}.
     * @return The total number of bytes occupied in the MAT packet (including header, MAT codes,
     *     and footer bytes crossed during this append), or {@code 0} if {@code shortBuffer} has no
     *     remaining elements.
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
     * Appends up to {@code padding} bytes of zero-padding (rounded down to an even byte count and
     * capped at one payload section, {@code 30,688} bytes, per call) to this MAT packet.
     *
     * @param padding The requested number of zero-padding bytes.
     * @return The total number of bytes occupied in the MAT packet (including any header, MAT
     *     codes, or footer bytes crossed during this append).
     * @see #append(ShortBuffer)
     */
    public int pad(int padding) {
        if (padding > PAYLOAD_LEN) {
            padding = PAYLOAD_LEN;
        }
        ZERO_BUFFER.position(PAYLOAD_SHORTS - (padding/2));
        return append(ZERO_BUFFER);
    }

    /**
     * Resets this MAT packet for reuse by clearing both payload sections and the read-only output
     * view, discarding any marks, and resetting the presentation timestamp to {@link C#TIME_UNSET}.
     */
    public void clear() {
        firstPayload.clear();
        secondPayload.clear();
        roPacket.clear();
        ptsUs = C.TIME_UNSET;
    }

    /**
     * Returns the total size of the assembled MAT packet in bytes, including caller-supplied header
     * and footer bytes.
     */
    public int size() {
        return roPacket.capacity();
    }

    /**
     * Copies as many 16-bit shorts as will fit from {@code source} into {@code target}, relying on
     * {@link ShortBuffer#put(ShortBuffer)} to handle byte-order conversion.
     *
     * @param source The source buffer; {@code source.limit()} must equal {@code source.capacity()}.
     * @param target The destination buffer.
     * @return The number of payload bytes (twice the number of shorts) copied.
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
