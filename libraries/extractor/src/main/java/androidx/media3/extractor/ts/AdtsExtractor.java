/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.extractor.ts;

import static androidx.media3.extractor.metadata.id3.Id3Decoder.ID3_HEADER_LENGTH;
import static androidx.media3.extractor.metadata.id3.Id3Decoder.ID3_TAG;
import static androidx.media3.extractor.ts.TsPayloadReader.FLAG_DATA_ALIGNMENT_INDICATOR;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.annotation.ElementType.TYPE_USE;

import androidx.annotation.IntDef;
import androidx.media3.common.C;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.ParsableBitArray;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.extractor.ConstantBitrateSeekMap;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.Id3Peeker;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.metadata.id3.Id3Decoder;
import androidx.media3.extractor.ts.TsPayloadReader.TrackIdGenerator;
import com.google.common.primitives.Ints;
import java.io.EOFException;
import java.io.IOException;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;

/** Extracts data from AAC bit streams with ADTS framing. */
@UnstableApi
public final class AdtsExtractor implements Extractor {

  /** Factory for {@link AdtsExtractor} instances. */
  public static final ExtractorsFactory FACTORY = () -> new Extractor[] {new AdtsExtractor()};

  /**
   * Flags controlling the behavior of the extractor. Possible flag values are {@link
   * #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING}, {@link #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS}
   * and {@link #FLAG_DISABLE_ID3_METADATA}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef(
      flag = true,
      value = {
        FLAG_ENABLE_CONSTANT_BITRATE_SEEKING,
        FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS,
        FLAG_DISABLE_ID3_METADATA
      })
  public @interface Flags {}

  /**
   * Flag to force enable seeking using a constant bitrate assumption in cases where seeking would
   * otherwise not be possible.
   *
   * <p>Note that this approach may result in approximated stream duration and seek position that
   * are not precise, especially when the stream bitrate varies a lot.
   */
  public static final int FLAG_ENABLE_CONSTANT_BITRATE_SEEKING = 1;

  /**
   * Like {@link #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING}, except that seeking is also enabled in
   * cases where the content length (and hence the duration of the media) is unknown. Application
   * code should ensure that requested seek positions are valid when using this flag, or be ready to
   * handle playback failures reported through {@link Player.Listener#onPlayerError} with {@link
   * PlaybackException#errorCode} set to {@link
   * PlaybackException#ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE}.
   *
   * <p>If this flag is set, then the behavior enabled by {@link
   * #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING} is implicitly enabled as well.
   */
  public static final int FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS = 1 << 1;

  /**
   * Flag to disable outputting ID3 metadata found in the stream as an {@link
   * MimeTypes#APPLICATION_ID3} track. Can be set to save memory if ID3 metadata is not required.
   */
  public static final int FLAG_DISABLE_ID3_METADATA = 1 << 2;

  private static final int MAX_PACKET_SIZE = 2 * 1024;

  /**
   * The maximum number of bytes to search when sniffing or synchronizing, excluding the header,
   * before giving up. Frame sizes are represented by 13-bit fields, so expect a valid frame in the
   * first 8192 bytes.
   */
  private static final int MAX_SNIFF_BYTES = 8 * 1024;

  /**
   * Mask applied to the first four bytes of an ADTS header to extract the fields that must be the
   * same for all frames of a stream: syncword, ID, layer, profile, sampling_frequency_index and
   * channel_configuration.
   */
  private static final int FIXED_HEADER_MASK = 0xFFFEFDC0;

  /**
   * The minimum number of consecutive valid frames required to synchronize or retain an average
   * frame size.
   */
  private static final int MIN_CONSECUTIVE_FRAMES_FOR_SYNC = 4;

  /**
   * The maximum number of frames to use when calculating the average frame size for constant
   * bitrate seeking.
   */
  private static final int NUM_FRAMES_FOR_AVERAGE_FRAME_SIZE = 1000;

  /** Maximum ID3 bytes to peek past when checking for interleaved ID3 tags. */
  private static final int MAX_ID3_PEEK_BYTES = 64 * 1024;

  private final @Flags int flags;

  private final AdtsReader reader;
  private final ParsableByteArray packetBuffer;
  private final ParsableByteArray scratch;
  private final ParsableBitArray scratchBits;
  private final Id3Peeker id3Peeker;

  private @MonotonicNonNull ExtractorOutput extractorOutput;

  private long firstSampleTimestampUs;
  private long firstFramePosition;
  private long seekMapDataEndPosition;
  private long endPositionOfLastSampleRead;
  private int averageFrameSize;
  private boolean hasCalculatedAverageFrameSize;
  private boolean startedPacket;
  private boolean hasOutputSeekMap;
  private boolean hasRefinedSeekMap;

  /** Creates a new extractor for ADTS bitstreams. */
  public AdtsExtractor() {
    this(/* flags= */ 0);
  }

  /**
   * Creates a new extractor for ADTS bitstreams.
   *
   * @param flags Flags that control the extractor's behavior.
   */
  public AdtsExtractor(@Flags int flags) {
    if ((flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) != 0) {
      flags |= FLAG_ENABLE_CONSTANT_BITRATE_SEEKING;
    }
    this.flags = flags;
    reader =
        new AdtsReader(
            /* exposeId3= */ (flags & FLAG_DISABLE_ID3_METADATA) == 0, MimeTypes.AUDIO_AAC);
    packetBuffer = new ParsableByteArray();
    averageFrameSize = C.LENGTH_UNSET;
    firstFramePosition = C.INDEX_UNSET;
    seekMapDataEndPosition = C.INDEX_UNSET;
    endPositionOfLastSampleRead = C.INDEX_UNSET;
    // Allocate scratch space for an ID3 header. The same buffer is also used to read 4 byte values.
    scratch = new ParsableByteArray(ID3_HEADER_LENGTH);
    scratchBits = new ParsableBitArray(scratch.getData());
    id3Peeker = new Id3Peeker();
  }

  // Extractor implementation.

  @Override
  public boolean sniff(ExtractorInput input) throws IOException {
    // Skip any ID3 headers.
    int startPosition = peekId3Header(input);
    int syncOffset = findSyncOffset(input, startPosition);
    if (syncOffset != C.INDEX_UNSET) {
      firstFramePosition = syncOffset;
    }
    return syncOffset != C.INDEX_UNSET;
  }

  /**
   * Returns the offset from the read position of the first frame found, or {@link C#INDEX_UNSET} if
   * none is found within {@link #MAX_SNIFF_BYTES} of {@code startPosition}.
   *
   * @throws EOFException If the end of the input is reached first.
   */
  private int findSyncOffset(ExtractorInput input, int startPosition) throws IOException {
    input.resetPeekPosition();
    input.advancePeekPosition(startPosition);

    // Try to find four or more consecutive AAC audio frames with consistent headers, exceeding the
    // MPEG TS packet size.
    int headerPosition = startPosition;
    int totalValidFramesSize = 0;
    int validFramesCount = 0;
    int fixedHeader = 0;
    while (true) {
      input.peekFully(scratch.getData(), 0, 2);
      scratch.setPosition(0);
      int syncBytes = scratch.readUnsignedShort();
      int frameSize = 0;
      int currentFixedHeader = 0;
      if (AdtsReader.isAdtsSyncWord(syncBytes)) {
        input.peekFully(scratch.getData(), 0, 4);
        scratchBits.setPosition(14);
        frameSize = scratchBits.readBits(13);
        scratch.setPosition(0);
        currentFixedHeader = ((syncBytes << 16) | scratch.readUnsignedShort()) & FIXED_HEADER_MASK;
      }
      int minFrameSize = (syncBytes & 0x1) == 0 ? 9 : 7;
      if (frameSize < minFrameSize || (validFramesCount > 0 && currentFixedHeader != fixedHeader)) {
        // We didn't find an ADTS sync word, the size is too small or the header doesn't match the
        // previous frames, so we're probably not reading an ADTS frame. Start searching again from
        // one byte further into the start of the stream.
        validFramesCount = 0;
        totalValidFramesSize = 0;
        headerPosition++;
        input.resetPeekPosition();
        input.advancePeekPosition(headerPosition);
      } else {
        fixedHeader = currentFixedHeader;
        if (++validFramesCount >= MIN_CONSECUTIVE_FRAMES_FOR_SYNC
            && totalValidFramesSize > TsExtractor.TS_PACKET_SIZE) {
          return headerPosition;
        }

        // Skip the frame.
        input.advancePeekPosition(frameSize - 6);
        totalValidFramesSize += frameSize;
      }
      if (headerPosition - startPosition >= MAX_SNIFF_BYTES) {
        return C.INDEX_UNSET;
      }
    }
  }

  @Override
  public void init(ExtractorOutput output) {
    this.extractorOutput = output;
    packetBuffer.reset(MAX_PACKET_SIZE);
    reader.createTracks(output, new TrackIdGenerator(0, 1));
    output.endTracks();
  }

  @Override
  public void seek(long position, long timeUs) {
    startedPacket = false;
    reader.seek();
    firstSampleTimestampUs = timeUs;
    endPositionOfLastSampleRead = C.INDEX_UNSET;
  }

  @Override
  public void release() {
    packetBuffer.reset(Util.EMPTY_BYTE_ARRAY);
  }

  @Override
  public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
    // Asserts that init has been called.
    checkNotNull(extractorOutput);

    // Synchronize on the first read and after each seek.
    if (!startedPacket) {
      synchronize(input);
    }

    long inputLength = input.getLength();
    boolean canUseConstantBitrateSeeking =
        (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) != 0
            || ((flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) != 0
                && inputLength != C.LENGTH_UNSET);
    if (canUseConstantBitrateSeeking) {
      calculateAverageFrameSize(input);
    }

    long bufferStartPosition = input.getPosition();
    int bytesRead = input.read(packetBuffer.getData(), 0, MAX_PACKET_SIZE);
    boolean readEndOfStream = bytesRead == RESULT_END_OF_INPUT;
    maybeOutputSeekMap(inputLength, readEndOfStream, input.getPosition());
    if (readEndOfStream) {
      return RESULT_END_OF_INPUT;
    }

    // Feed whatever data we have to the reader, regardless of whether the read finished or not.
    packetBuffer.setPosition(0);
    packetBuffer.setLimit(bytesRead);

    if (!startedPacket) {
      // Pass data to the reader as though it's contained within a single infinitely long packet.
      reader.packetStarted(firstSampleTimestampUs, FLAG_DATA_ALIGNMENT_INDICATOR);
      startedPacket = true;
    }
    int knownAudioEndOffset = C.INDEX_UNSET;
    if (hasRefinedSeekMap
        && seekMapDataEndPosition > bufferStartPosition
        && seekMapDataEndPosition - bufferStartPosition <= bytesRead) {
      knownAudioEndOffset = (int) (seekMapDataEndPosition - bufferStartPosition);
    }
    // TODO: Make it possible for reader to consume the dataSource directly, so that it becomes
    // unnecessary to copy the data through packetBuffer.
    reader.consume(packetBuffer, knownAudioEndOffset);
    int lastAudioSampleEndOffset = reader.getLastAudioSampleEndOffset();
    if (lastAudioSampleEndOffset != C.INDEX_UNSET) {
      endPositionOfLastSampleRead = bufferStartPosition + lastAudioSampleEndOffset;
    }
    return RESULT_CONTINUE;
  }

  private int peekId3Header(ExtractorInput input) throws IOException {
    Metadata unused =
        id3Peeker.peekId3Data(input, Id3Decoder.NO_FRAMES_PREDICATE, /* maxTagPeekBytes= */ 0);
    int firstFramePosition = Ints.checkedCast(input.getPeekPosition() - input.getPosition());
    if (this.firstFramePosition == C.INDEX_UNSET) {
      this.firstFramePosition = firstFramePosition;
    }
    return firstFramePosition;
  }

  /**
   * Skips any data preceding the first frame that is followed by consistent frames, so that the
   * reader doesn't lock on to a false sync word in the payload of a partial first frame, for
   * example when joining a live stream part way through a frame.
   */
  private void synchronize(ExtractorInput input) throws IOException {
    int syncOffset = C.INDEX_UNSET;
    try {
      // Leave inputs that start with ID3 headers to the reader, so that it outputs them. Note that
      // this applies at any position, as the input may be a byte range of a larger resource.
      input.resetPeekPosition();
      input.peekFully(scratch.getData(), /* offset= */ 0, /* length= */ 3);
      scratch.setPosition(0);
      if (scratch.readUnsignedInt24() != ID3_TAG) {
        syncOffset = findSyncOffset(input, /* startPosition= */ 0);
      }
    } catch (EOFException e) {
      // The input is too short to synchronize.
    }
    input.resetPeekPosition();
    if (syncOffset > 0) {
      if (input.getPosition() == 0) {
        firstFramePosition = syncOffset;
      }
      input.skipFully(syncOffset);
    }
  }

  @RequiresNonNull("extractorOutput")
  private void maybeOutputSeekMap(long inputLength, boolean readEndOfStream, long inputPosition) {
    if (hasOutputSeekMap) {
      if (canRefineSeekMapDataEndPosition(
          inputLength, readEndOfStream, inputPosition, seekMapDataEndPosition)) {
        seekMapDataEndPosition = endPositionOfLastSampleRead;
        hasRefinedSeekMap = true;
        extractorOutput.seekMap(
            getConstantBitrateSeekMap(
                seekMapDataEndPosition,
                (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) != 0,
                /* isEstimated= */ false));
      }
      return;
    }

    boolean useConstantBitrateSeeking =
        (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) != 0 && averageFrameSize > 0;
    if (useConstantBitrateSeeking
        && reader.getSampleDurationUs() == C.TIME_UNSET
        && !readEndOfStream) {
      // Wait for the sampleDurationUs to be available, or for the end of the stream to be reached,
      // before creating seek map.
      return;
    }

    if (useConstantBitrateSeeking && reader.getSampleDurationUs() != C.TIME_UNSET) {
      boolean refineEndPosition =
          canRefineSeekMapDataEndPosition(
              inputLength,
              readEndOfStream,
              inputPosition,
              /* currentDataEndPosition= */ inputLength);
      seekMapDataEndPosition = refineEndPosition ? endPositionOfLastSampleRead : inputLength;
      hasRefinedSeekMap = refineEndPosition;
      extractorOutput.seekMap(
          getConstantBitrateSeekMap(
              seekMapDataEndPosition,
              (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) != 0,
              /* isEstimated= */ !refineEndPosition));
    } else {
      extractorOutput.seekMap(new SeekMap.Unseekable(C.TIME_UNSET));
    }
    hasOutputSeekMap = true;
  }

  private boolean canRefineSeekMapDataEndPosition(
      long inputLength, boolean readEndOfStream, long inputPosition, long currentDataEndPosition) {
    return !hasRefinedSeekMap
        && readEndOfStream
        && inputPosition == inputLength
        && firstFramePosition != C.INDEX_UNSET
        && currentDataEndPosition != C.INDEX_UNSET
        && endPositionOfLastSampleRead != C.INDEX_UNSET
        && endPositionOfLastSampleRead > firstFramePosition
        && endPositionOfLastSampleRead < currentDataEndPosition;
  }

  private void calculateAverageFrameSize(ExtractorInput input) throws IOException {
    if (hasCalculatedAverageFrameSize) {
      return;
    }
    averageFrameSize = C.LENGTH_UNSET;
    input.resetPeekPosition();
    if (input.getPosition() == 0) {
      // Skip any ID3 headers.
      peekId3Header(input);
    }

    int numValidFrames = 0;
    long totalValidFramesSize = 0;
    try {
      while (input.peekFully(
          scratch.getData(), /* offset= */ 0, /* length= */ 2, /* allowEndOfInput= */ true)) {
        scratch.setPosition(0);
        int syncBytes = scratch.readUnsignedShort();
        if (!AdtsReader.isAdtsSyncWord(syncBytes)) {
          // Keep the average frame size after enough valid frames unless an interleaved ID3 tag is
          // followed by more audio.
          if (numValidFrames < MIN_CONSECUTIVE_FRAMES_FOR_SYNC
              || isInterleavedId3Tag(input, syncBytes)) {
            numValidFrames = 0;
          }
          break;
        } else {
          // Read the frame size.
          if (!input.peekFully(
              scratch.getData(), /* offset= */ 0, /* length= */ 4, /* allowEndOfInput= */ true)) {
            break;
          }
          scratchBits.setPosition(14);
          int currentFrameSize = scratchBits.readBits(13);
          int minFrameSize = (syncBytes & 0x1) == 0 ? 9 : 7;
          // Either the stream is malformed OR we're not parsing an ADTS stream.
          if (currentFrameSize < minFrameSize) {
            if (numValidFrames >= MIN_CONSECUTIVE_FRAMES_FOR_SYNC) {
              break;
            }
            hasCalculatedAverageFrameSize = true;
            throw ParserException.createForMalformedContainer(
                "Malformed ADTS stream", /* cause= */ null);
          }
          if (!input.advancePeekPosition(currentFrameSize - 6, /* allowEndOfInput= */ true)) {
            break;
          }
          totalValidFramesSize += currentFrameSize;
          if (++numValidFrames == NUM_FRAMES_FOR_AVERAGE_FRAME_SIZE) {
            break;
          }
        }
      }
    } catch (EOFException e) {
      // We reached the end of the input during a peekFully() or advancePeekPosition() operation.
      // This is OK, it just means the input has an incomplete ADTS frame at the end. Ideally
      // ExtractorInput would allow these operations to encounter end-of-input without throwing an
      // exception [internal: b/145586657].
    }
    input.resetPeekPosition();
    if (numValidFrames > 0) {
      averageFrameSize = (int) (totalValidFramesSize / numValidFrames);
    } else {
      averageFrameSize = C.LENGTH_UNSET;
    }
    hasCalculatedAverageFrameSize = true;
  }

  /**
   * Returns whether {@code syncBytes} starts an ID3v2 tag followed by audio (or too large to peek
   * past safely).
   */
  private boolean isInterleavedId3Tag(ExtractorInput input, int syncBytes) throws IOException {
    if (syncBytes != (('I' << 8) | 'D')) {
      return false;
    }
    int totalId3BytesPeeked = 0;
    while (syncBytes == (('I' << 8) | 'D')) {
      if (!input.peekFully(
          scratch.getData(),
          /* offset= */ 2,
          /* length= */ ID3_HEADER_LENGTH - 2,
          /* allowEndOfInput= */ true)) {
        return false;
      }
      scratch.setPosition(0);
      if (scratch.readUnsignedInt24() != ID3_TAG) {
        return false;
      }
      int majorVersion = scratch.readUnsignedByte();
      int minorVersion = scratch.readUnsignedByte();
      scratch.skipBytes(1);
      if (!Id3Decoder.isSupportedMajorVersion(majorVersion)
          || minorVersion >= 0xFF
          || (scratch.peekInt() & 0x80808080) != 0) {
        return false;
      }
      int framesLength = scratch.readSynchSafeInt();
      long inputLength = input.getLength();
      if (inputLength != C.LENGTH_UNSET && framesLength >= inputLength - input.getPeekPosition()) {
        return false;
      }
      if (totalId3BytesPeeked > MAX_ID3_PEEK_BYTES - ID3_HEADER_LENGTH
          || framesLength > MAX_ID3_PEEK_BYTES - ID3_HEADER_LENGTH - totalId3BytesPeeked) {
        return true;
      }
      totalId3BytesPeeked += ID3_HEADER_LENGTH + framesLength;
      if (!input.advancePeekPosition(framesLength, /* allowEndOfInput= */ true)) {
        return false;
      }
      if (!input.peekFully(
          scratch.getData(), /* offset= */ 0, /* length= */ 2, /* allowEndOfInput= */ true)) {
        return false;
      }
      scratch.setPosition(0);
      syncBytes = scratch.readUnsignedShort();
    }
    return AdtsReader.isAdtsSyncWord(syncBytes);
  }

  private SeekMap getConstantBitrateSeekMap(
      long inputLength, boolean allowSeeksIfLengthUnknown, boolean isEstimated) {
    int bitrate = getBitrateFromFrameSize(averageFrameSize, reader.getSampleDurationUs());
    return new ConstantBitrateSeekMap(
        inputLength,
        firstFramePosition,
        bitrate,
        averageFrameSize,
        allowSeeksIfLengthUnknown,
        isEstimated);
  }

  /**
   * Returns the stream bitrate, given a frame size and the duration of that frame in microseconds.
   *
   * @param frameSize The size of each frame in the stream.
   * @param durationUsPerFrame The duration of the given frame in microseconds.
   * @return The stream bitrate.
   */
  private static int getBitrateFromFrameSize(int frameSize, long durationUsPerFrame) {
    return (int)
        ((frameSize * ((long) C.BITS_PER_BYTE) * C.MICROS_PER_SECOND) / durationUsPerFrame);
  }
}
