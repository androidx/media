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
package androidx.media3.extractor.mp3;

import static androidx.media3.common.Flags.FLAG_DETECT_HEADERLESS_VBR_MP3;
import static androidx.media3.common.Flags.FLAG_USE_MP3_ID3_TLEN_DURATION;
import static androidx.media3.common.Flags.isEnabled;
import static androidx.media3.extractor.mp3.Mp3Util.computeAverageBitrate;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.annotation.ElementType.TYPE_USE;
import static java.lang.annotation.RetentionPolicy.SOURCE;

import androidx.annotation.IntDef;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.extractor.DiscardingTrackOutput;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.GaplessInfoHolder;
import androidx.media3.extractor.Id3Peeker;
import androidx.media3.extractor.MpegAudioUtil;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.metadata.id3.Id3Decoder;
import androidx.media3.extractor.metadata.id3.Id3Decoder.FramePredicate;
import androidx.media3.extractor.metadata.id3.MlltFrame;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import androidx.media3.extractor.mp3.Seeker.UnseekableSeeker;
import com.google.common.math.LongMath;
import com.google.common.primitives.Ints;
import com.google.common.primitives.Longs;
import java.io.EOFException;
import java.io.IOException;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;
import java.math.RoundingMode;
import org.checkerframework.checker.nullness.qual.EnsuresNonNull;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;
import org.jspecify.annotations.Nullable;

/** Extracts data from the MP3 container format. */
@UnstableApi
public final class Mp3Extractor implements Extractor {

  /** Factory for {@link Mp3Extractor} instances. */
  public static final ExtractorsFactory FACTORY = () -> new Extractor[] {new Mp3Extractor()};

  /**
   * Flags controlling the behavior of the extractor. Possible flag values are {@link
   * #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING}, {@link #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS},
   * {@link #FLAG_ENABLE_INDEX_SEEKING}, {@link #FLAG_DISABLE_ID3_METADATA}, {@link
   * #FLAG_DISABLE_ARTWORK_METADATA}, {@link #FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION}, and {@link
   * #FLAG_READ_TRAILING_METADATA}.
   */
  @Documented
  @Retention(SOURCE)
  @Target(TYPE_USE)
  @IntDef(
      flag = true,
      value = {
        FLAG_ENABLE_CONSTANT_BITRATE_SEEKING,
        FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS,
        FLAG_ENABLE_INDEX_SEEKING,
        FLAG_DISABLE_ID3_METADATA,
        FLAG_DISABLE_ARTWORK_METADATA,
        FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION,
        FLAG_READ_TRAILING_METADATA
      })
  public @interface Flags {}

  /**
   * Flag to force enable seeking using a constant bitrate assumption in cases where seeking would
   * otherwise not be possible.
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
   * #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING} is implicitly enabled.
   */
  public static final int FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS = 1 << 1;

  /**
   * Flag to enable index seeking, in which a time-to-byte mapping is built as the file is read.
   *
   * <p>This is used as a fallback in the following cases:
   *
   * <ul>
   *   <li>The file is detected as VBR (either via metadata such as Xing, VBRI, or MLLT frames, or
   *       by inspecting initial frame headers), but doesn't contain enough metadata to support
   *       VBR-aware seeking (e.g. table of contents).
   *   <li>The file has no explicit seeking or constant-bitrate metadata and {@link
   *       #FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION} is set.
   *   <li>The file is CBR (either indicated by explicit metadata, or assumed in the absence of VBR
   *       metadata or detected bitrate variation), the length of the file (in bytes) is not known,
   *       and {@link #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS} is not set.
   * </ul>
   *
   * <p>This seeker may require to scan a significant portion of the file to compute a seek point.
   * Therefore, it should only be used if one of the following is true:
   *
   * <ul>
   *   <li>The file is small.
   *   <li>The bitrate is variable (or it's unknown whether it's variable).
   * </ul>
   */
  public static final int FLAG_ENABLE_INDEX_SEEKING = 1 << 2;

  /**
   * Flag to disable parsing of ID3 metadata. Can be set to save memory if ID3 metadata is not
   * required.
   */
  public static final int FLAG_DISABLE_ID3_METADATA = 1 << 3;

  /** Flag to disable parsing of artwork metadata. */
  public static final int FLAG_DISABLE_ARTWORK_METADATA = 1 << 4;

  /**
   * Flag to disable assuming a constant bitrate for streams without explicit seeking or
   * constant-bitrate metadata (such as Xing, Info, VBRI, or MLLT frames).
   *
   * <p>By default, streams that are not identified as variable bitrate (for example, streams
   * without VBR metadata whose initial frames have a consistent bitrate) may be assumed to have a
   * constant bitrate, allowing immediate seeking and duration estimation when the stream length is
   * known. This assumption can produce inaccurate durations and seek positions for variable-bitrate
   * streams that cannot be reliably identified as such.
   *
   * <p>When this flag is set, streams are not assumed to be constant bitrate unless explicit
   * constant-bitrate metadata (such as a usable Info frame) is present. Seeking for streams without
   * explicit seeking or constant-bitrate metadata then depends on the other flags:
   *
   * <ul>
   *   <li>If {@link #FLAG_ENABLE_INDEX_SEEKING} is set, frame-index seeking is used.
   *   <li>Otherwise, if {@link #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING} or {@link
   *       #FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS} is set, constant-bitrate seeking may be
   *       forced as a fallback.
   *   <li>Otherwise, seeking is disabled.
   * </ul>
   *
   * <p>Streams with explicit seeking or constant-bitrate metadata (e.g. Xing with a table of
   * contents, VBRI, MLLT, or usable Info frames) are unaffected by this flag.
   */
  public static final int FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION = 1 << 5;

  /**
   * Excludes trailing ID3v1 and APEv2 tags from the initial duration estimate for files assumed to
   * have a constant bitrate.
   *
   * <p>This requires seeking to the end of the input and back before reading samples. It has no
   * effect when the input length is unknown or the file provides seeking information. The tags are
   * not exposed as track metadata.
   */
  public static final int FLAG_READ_TRAILING_METADATA = 1 << 6;

  private static final int ID3V1_TAG_SIZE = 128;
  private static final int APE_FOOTER_SIZE = 32;
  private static final int APE_FLAG_HAS_HEADER = 1 << 31;
  private static final int APE_FLAG_NO_FOOTER = 1 << 30;
  private static final int APE_FLAG_IS_HEADER = 1 << 29;
  private static final String TAG = "Mp3Extractor";

  /** Predicate that matches ID3 frames containing only required gapless/seeking metadata. */
  private static final FramePredicate REQUIRED_ID3_FRAME_PREDICATE =
      (majorVersion, id0, id1, id2, id3) ->
          ((id0 == 'C' && id1 == 'O' && id2 == 'M' && (id3 == 'M' || majorVersion == 2))
              || (id0 == 'M' && id1 == 'L' && id2 == 'L' && (id3 == 'T' || majorVersion == 2))
              || (id0 == 'T'
                  && id1 == 'L'
                  && id2 == 'E'
                  && (id3 == 'N' || majorVersion == 2)
                  && isEnabled(FLAG_USE_MP3_ID3_TLEN_DURATION)));

  /**
   * The maximum number of bytes to peek when synchronizing or sniffing (excluding the ID3 header)
   * before giving up.
   */
  private static final int MAX_SEARCH_BYTES = 128 * 1024;

  /** Maximum length of data read into {@link #scratch}. */
  private static final int SCRATCH_LENGTH = 10;

  /**
   * The maximum number of bytes to peek when detecting whether a stream without explicit seeking
   * metadata has a variable bitrate.
   *
   * <p>This bounds startup peeking overhead while covering ~2 seconds of 32 kbps leading silence
   * (85 frames at 48 kHz). Streams whose bitrate only varies beyond this window still fall back to
   * the constant-bitrate assumption unless {@link #FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION} is
   * set.
   */
  private static final int MAX_VBR_DETECTION_PEEK_BYTES = 8 * 1024;

  /** Mask that includes the audio header values that must match between frames. */
  private static final int MPEG_AUDIO_HEADER_MASK = 0xFFFE0C00;

  private static final int MPEG_AUDIO_PADDING_BIT = 1 << 9;

  @Documented
  @Target(TYPE_USE)
  @Retention(SOURCE)
  @IntDef(value = {SEEK_HEADER_XING, SEEK_HEADER_INFO, SEEK_HEADER_VBRI, SEEK_HEADER_UNSET})
  private @interface SeekHeader {}

  private static final int SEEK_HEADER_XING = 0x58696e67;
  private static final int SEEK_HEADER_INFO = 0x496e666f;
  private static final int SEEK_HEADER_VBRI = 0x56425249;
  private static final int SEEK_HEADER_UNSET = 0;

  private final @Flags int flags;
  private final long forcedFirstSampleTimestampUs;
  private final ParsableByteArray scratch;
  private final MpegAudioUtil.Header synchronizedHeader;
  private final GaplessInfoHolder gaplessInfoHolder;
  private final Id3Peeker id3Peeker;
  private final TrackOutput skippingTrackOutput;

  private @MonotonicNonNull ExtractorOutput extractorOutput;
  private @MonotonicNonNull TrackOutput realTrackOutput;
  private TrackOutput currentTrackOutput; // skippingTrackOutput or realTrackOutput.

  private int synchronizedHeaderData;

  private @Nullable Metadata id3Metadata;
  private @Nullable Metadata xingMetadata;
  private long basisTimeUs;
  private long samplesRead;
  private long firstSamplePosition;
  private boolean readingTrailingMetadata;
  private long trailingMetadataPosition;
  private long endPositionOfLastSampleRead;
  private int sampleBytesRemaining;

  private @MonotonicNonNull Seeker seeker;
  private boolean disableSeeking;
  private boolean isSeekInProgress;
  private long seekTimeUs;

  public Mp3Extractor() {
    this(0);
  }

  /**
   * @param flags Flags that control the extractor's behavior.
   */
  public Mp3Extractor(@Flags int flags) {
    this(flags, C.TIME_UNSET);
  }

  /**
   * @param flags Flags that control the extractor's behavior.
   * @param forcedFirstSampleTimestampUs A timestamp to force for the first sample, or {@link
   *     C#TIME_UNSET} if forcing is not required.
   */
  public Mp3Extractor(@Flags int flags, long forcedFirstSampleTimestampUs) {
    if ((flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) != 0) {
      flags |= FLAG_ENABLE_CONSTANT_BITRATE_SEEKING;
    }
    this.flags = flags;
    this.forcedFirstSampleTimestampUs = forcedFirstSampleTimestampUs;
    scratch = new ParsableByteArray(SCRATCH_LENGTH);
    synchronizedHeader = new MpegAudioUtil.Header();
    gaplessInfoHolder = new GaplessInfoHolder();
    basisTimeUs = C.TIME_UNSET;
    id3Peeker = new Id3Peeker();
    skippingTrackOutput = new DiscardingTrackOutput();
    currentTrackOutput = skippingTrackOutput;
    endPositionOfLastSampleRead = C.INDEX_UNSET;
  }

  // Extractor implementation.

  @Override
  public boolean sniff(ExtractorInput input) throws IOException {
    return synchronize(input, true);
  }

  @Override
  public void init(ExtractorOutput output) {
    extractorOutput = output;
    realTrackOutput = extractorOutput.track(0, C.TRACK_TYPE_AUDIO);
    currentTrackOutput = realTrackOutput;
    extractorOutput.endTracks();
  }

  @Override
  public void seek(long position, long timeUs) {
    readingTrailingMetadata = false;
    synchronizedHeaderData = 0;
    basisTimeUs = C.TIME_UNSET;
    samplesRead = 0;
    sampleBytesRemaining = 0;
    endPositionOfLastSampleRead = C.INDEX_UNSET;
    seekTimeUs = timeUs;
    if (seeker instanceof IndexSeeker && !((IndexSeeker) seeker).isTimeUsInIndex(timeUs)) {
      isSeekInProgress = true;
      currentTrackOutput = skippingTrackOutput;
    }
  }

  @Override
  public void release() {
    // Do nothing
  }

  @Override
  public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
    assertInitialized();
    int readResult = readInternal(input, seekPosition);
    if (readResult == RESULT_END_OF_INPUT && seeker instanceof IndexSeeker) {
      // Duration is exact when index seeker is used.
      long finalSampleIndex = samplesRead - 1;
      long durationUs =
          finalSampleIndex >= 0
              ? computeFinalIndexSeekerDurationUs(finalSampleIndex)
              : C.TIME_UNSET;
      if (seeker.getDurationUs() != durationUs) {
        ((IndexSeeker) seeker).setDurationUs(durationUs);
        extractorOutput.seekMap(seeker);
        realTrackOutput.durationUs(seeker.getDurationUs());
      }
    }
    return readResult;
  }

  /**
   * Disables the extractor from being able to seek through the media.
   *
   * <p>Please note that this needs to be called before {@link #read}.
   */
  public void disableSeeking() {
    disableSeeking = true;
  }

  // Internal methods.

  @RequiresNonNull({"extractorOutput", "realTrackOutput"})
  private int readInternal(ExtractorInput input, PositionHolder seekPosition) throws IOException {
    if (synchronizedHeaderData == 0) {
      try {
        synchronize(input, false);
      } catch (EOFException e) {
        return RESULT_END_OF_INPUT;
      }
    }
    if (seeker == null) {
      @Nullable Seeker initialSeeker = computeSeeker(input, seekPosition);
      if (initialSeeker == null) {
        return RESULT_SEEK;
      }
      seeker = initialSeeker;
      realTrackOutput.durationUs(seeker.getDurationUs());
      extractorOutput.seekMap(seeker);
      Metadata metadata;
      if (id3Metadata != null && (flags & FLAG_DISABLE_ID3_METADATA) == 0) {
        metadata =
            xingMetadata != null
                ? id3Metadata.copyWithAppendedEntriesFrom(xingMetadata)
                : id3Metadata;
      } else {
        metadata = xingMetadata;
      }
      Format.Builder format =
          new Format.Builder()
              .setContainerMimeType(MimeTypes.AUDIO_MPEG)
              .setSampleMimeType(synchronizedHeader.mimeType)
              .setMaxInputSize(MpegAudioUtil.MAX_FRAME_SIZE_BYTES)
              .setChannelCount(synchronizedHeader.channels)
              .setSampleRate(synchronizedHeader.sampleRate)
              .setEncoderDelay(gaplessInfoHolder.encoderDelay)
              .setEncoderPadding(gaplessInfoHolder.encoderPadding)
              .setMetadata(metadata);
      if (seeker.getAverageBitrate() != C.RATE_UNSET_INT) {
        format.setAverageBitrate(seeker.getAverageBitrate());
      }
      currentTrackOutput.format(format.build());
      if (readingTrailingMetadata) {
        readingTrailingMetadata = false;
        seekPosition.position = firstSamplePosition;
        return RESULT_SEEK;
      }
      firstSamplePosition = input.getPosition();
    } else if (firstSamplePosition != 0) {
      long inputPosition = input.getPosition();
      if (inputPosition < firstSamplePosition) {
        // Skip past the seek frame.
        input.skipFully((int) (firstSamplePosition - inputPosition));
      }
    }
    return readSample(input);
  }

  @RequiresNonNull({"realTrackOutput", "seeker"})
  private int readSample(ExtractorInput extractorInput) throws IOException {
    if (sampleBytesRemaining == 0) {
      extractorInput.resetPeekPosition();
      if (peekEndOfStreamOrHeader(extractorInput)) {
        return RESULT_END_OF_INPUT;
      }
      scratch.setPosition(0);
      int sampleHeaderData = scratch.readInt();
      if (!headersMatch(sampleHeaderData, synchronizedHeaderData)
          || MpegAudioUtil.getFrameSize(sampleHeaderData) == C.LENGTH_UNSET) {
        // We have lost synchronization, so attempt to resynchronize starting at the next byte.
        extractorInput.skipFully(1);
        synchronizedHeaderData = 0;
        return RESULT_CONTINUE;
      }
      synchronizedHeader.setForHeaderData(sampleHeaderData);
      if (basisTimeUs == C.TIME_UNSET) {
        basisTimeUs = seeker.getTimeUs(extractorInput.getPosition());
        if (forcedFirstSampleTimestampUs != C.TIME_UNSET) {
          long embeddedFirstSampleTimestampUs = seeker.getTimeUs(0);
          basisTimeUs += forcedFirstSampleTimestampUs - embeddedFirstSampleTimestampUs;
        }
      }
      sampleBytesRemaining = synchronizedHeader.frameSize;
      endPositionOfLastSampleRead = extractorInput.getPosition() + synchronizedHeader.frameSize;
      if (seeker instanceof IndexSeeker) {
        IndexSeeker indexSeeker = (IndexSeeker) seeker;
        // Add seek point corresponding to the next frame instead of the current one to be able to
        // start writing to the realTrackOutput on time when a seek is in progress.
        indexSeeker.maybeAddSeekPoint(
            computeTimeUs(samplesRead + synchronizedHeader.samplesPerFrame),
            endPositionOfLastSampleRead);
        if (isSeekInProgress && indexSeeker.isTimeUsInIndex(seekTimeUs)) {
          isSeekInProgress = false;
          currentTrackOutput = realTrackOutput;
        }
      }
    }
    int bytesAppended = currentTrackOutput.sampleData(extractorInput, sampleBytesRemaining, true);
    if (bytesAppended == C.RESULT_END_OF_INPUT) {
      return RESULT_END_OF_INPUT;
    }
    sampleBytesRemaining -= bytesAppended;
    if (sampleBytesRemaining > 0) {
      return RESULT_CONTINUE;
    }
    currentTrackOutput.sampleMetadata(
        computeTimeUs(samplesRead), C.BUFFER_FLAG_KEY_FRAME, synchronizedHeader.frameSize, 0, null);
    samplesRead += synchronizedHeader.samplesPerFrame;
    sampleBytesRemaining = 0;
    return RESULT_CONTINUE;
  }

  private long computeTimeUs(long samplesRead) {
    return basisTimeUs + samplesRead * C.MICROS_PER_SECOND / synchronizedHeader.sampleRate;
  }

  /**
   * Returns the final duration to expose for an {@link IndexSeeker}.
   *
   * <p>Index seeking finalizes duration from the encoded samples read at EOF. When gapless metadata
   * is present, this trims the encoder delay and padding so EOF finalization does not replace an
   * initially gapless Xing/Info duration with the longer encoded duration.
   */
  private long computeFinalIndexSeekerDurationUs(long finalSampleIndex) {
    long finalGaplessSampleIndex =
        gaplessInfoHolder.hasGaplessInfo()
            ? finalSampleIndex - gaplessInfoHolder.encoderDelay - gaplessInfoHolder.encoderPadding
            : finalSampleIndex;
    return finalGaplessSampleIndex >= 0 ? computeTimeUs(finalGaplessSampleIndex) : C.TIME_UNSET;
  }

  private boolean synchronize(ExtractorInput input, boolean sniffing) throws IOException {
    int validFrameCount = 0;
    int candidateSynchronizedHeaderData = 0;
    int peekedId3Bytes = 0;
    int searchedBytes = 0;
    input.resetPeekPosition();
    if (input.getPosition() == 0) {
      // We need to parse enough ID3 metadata to retrieve any gapless/seeking playback information
      // even if ID3 metadata parsing is disabled.
      boolean parseAllId3Frames = (flags & FLAG_DISABLE_ID3_METADATA) == 0;
      boolean ignoreArtwork = (flags & FLAG_DISABLE_ARTWORK_METADATA) != 0;
      Id3Decoder.FramePredicate id3FramePredicate =
          !parseAllId3Frames
              ? REQUIRED_ID3_FRAME_PREDICATE
              : (ignoreArtwork ? Id3Decoder.NO_ARTWORK_PREDICATE : null);
      id3Metadata = id3Peeker.peekId3Data(input, id3FramePredicate, MAX_SEARCH_BYTES);
      if (id3Metadata != null) {
        gaplessInfoHolder.setFromMetadata(id3Metadata);
      }
      peekedId3Bytes = (int) input.getPeekPosition();
      if (!sniffing) {
        input.skipFully(peekedId3Bytes);
      }
    }
    while (true) {
      if (peekEndOfStreamOrHeader(input)) {
        if (validFrameCount > 0) {
          // We reached the end of the stream but found at least one valid frame.
          break;
        }
        maybeUpdateCbrDurationToLastSample();
        throw new EOFException();
      }
      scratch.setPosition(0);
      int headerData = scratch.readInt();
      int frameSize;
      if ((candidateSynchronizedHeaderData != 0
              && !headersMatch(headerData, candidateSynchronizedHeaderData))
          || (frameSize = MpegAudioUtil.getFrameSize(headerData)) == C.LENGTH_UNSET) {
        // The header doesn't match the candidate header or is invalid. Try the next byte offset.
        if (searchedBytes++ == MAX_SEARCH_BYTES) {
          if (!sniffing) {
            maybeUpdateCbrDurationToLastSample();
            throw new EOFException();
          }
          return false;
        }
        validFrameCount = 0;
        candidateSynchronizedHeaderData = 0;
        if (sniffing) {
          input.resetPeekPosition();
          input.advancePeekPosition(peekedId3Bytes + searchedBytes);
        } else {
          input.skipFully(1);
        }
      } else {
        // The header matches the candidate header and/or is valid.
        validFrameCount++;
        if (validFrameCount == 1) {
          synchronizedHeader.setForHeaderData(headerData);
          candidateSynchronizedHeaderData = headerData;
        } else if (validFrameCount == 4) {
          break;
        }
        input.advancePeekPosition(frameSize - 4);
      }
    }
    // Prepare to read the synchronized frame.
    if (sniffing) {
      input.skipFully(peekedId3Bytes + searchedBytes);
    } else {
      input.resetPeekPosition();
    }
    synchronizedHeaderData = candidateSynchronizedHeaderData;
    return true;
  }

  /**
   * Returns whether the extractor input is peeking the end of the stream. If {@code false},
   * populates the scratch buffer with the next four bytes.
   */
  private boolean peekEndOfStreamOrHeader(ExtractorInput extractorInput) throws IOException {
    if (seeker != null) {
      long dataEndPosition = seeker.getDataEndPosition();
      if (dataEndPosition != C.INDEX_UNSET
          && extractorInput.getPeekPosition() > dataEndPosition - 4) {
        return true;
      }
    }
    try {
      return !extractorInput.peekFully(
          scratch.getData(), /* offset= */ 0, /* length= */ 4, /* allowEndOfInput= */ true);
    } catch (EOFException e) {
      return true;
    }
  }

  /** Returns the initial seeker, or null if another read at {@code seekPosition} is needed. */
  private @Nullable Seeker computeSeeker(ExtractorInput input, PositionHolder seekPosition)
      throws IOException {
    if (readingTrailingMetadata) {
      if (trailingMetadataPosition == C.INDEX_UNSET) {
        trailingMetadataPosition = peekTrailingMetadataPosition(input);
        if (trailingMetadataPosition != input.getLength()) {
          // CBR frames can differ by one padding slot. Start at the earlier possible header.
          int paddedFrameSize =
              MpegAudioUtil.getFrameSize(synchronizedHeaderData | MPEG_AUDIO_PADDING_BIT);
          seekPosition.position =
              Math.max(firstSamplePosition, trailingMetadataPosition - paddedFrameSize);
          return null;
        }
      } else if (!isFrameBoundary(input, trailingMetadataPosition)) {
        trailingMetadataPosition = input.getLength();
      }
      return new ConstantBitrateSeeker(
          trailingMetadataPosition,
          firstSamplePosition,
          synchronizedHeader,
          /* allowSeeksIfLengthUnknown= */ false,
          /* durationUs= */ C.TIME_UNSET);
    }
    // Read past any seek frame and set the seeker based on metadata or a seek frame. Metadata
    // takes priority as it can provide greater precision.
    long initialPosition = input.getPosition();
    Seeker seekFrameSeeker = maybeReadSeekFrame(input);
    Seeker metadataSeeker = maybeHandleSeekMetadata(id3Metadata, input.getPosition());

    if (disableSeeking) {
      return new UnseekableSeeker(
          /* durationUs= */ C.TIME_UNSET,
          /* dataStartPosition= */ 0,
          /* dataEndPosition= */ C.INDEX_UNSET);
    }

    Seeker resultSeeker;
    if (metadataSeeker != null) {
      resultSeeker = metadataSeeker;
    } else if (seekFrameSeeker != null) {
      resultSeeker = seekFrameSeeker;
    } else if (shouldAssumeConstantBitrate(input)) {
      boolean checkTrailingMetadata =
          (flags & FLAG_READ_TRAILING_METADATA) != 0 && input.getLength() != C.LENGTH_UNSET;
      if (checkTrailingMetadata && input.getPosition() != initialPosition) {
        // A skipped seek frame can have a different bitrate from the audio that follows it.
        int header = peekAudioHeader(input);
        if (headersMatch(header, synchronizedHeaderData)
            && synchronizedHeader.setForHeaderData(header)) {
          synchronizedHeaderData = header;
        }
      }
      if (checkTrailingMetadata
          && input.getLength() - input.getPosition()
              >= synchronizedHeader.frameSize + APE_FOOTER_SIZE) {
        readingTrailingMetadata = true;
        trailingMetadataPosition = C.INDEX_UNSET;
        firstSamplePosition = input.getPosition();
        seekPosition.position =
            Math.max(firstSamplePosition, input.getLength() - ID3V1_TAG_SIZE - APE_FOOTER_SIZE);
        return null;
      }
      long durationUs =
          input.getLength() == C.LENGTH_UNSET && isEnabled(FLAG_USE_MP3_ID3_TLEN_DURATION)
              ? getId3TlenUs(id3Metadata)
              : C.TIME_UNSET;
      resultSeeker = getConstantBitrateSeeker(input, durationUs);
    } else {
      long dataEndPosition =
          input.getLength() != C.LENGTH_UNSET ? input.getLength() : C.INDEX_UNSET;
      long durationUs =
          isEnabled(FLAG_USE_MP3_ID3_TLEN_DURATION) ? getId3TlenUs(id3Metadata) : C.TIME_UNSET;
      resultSeeker =
          new UnseekableSeeker(
              durationUs, /* dataStartPosition= */ input.getPosition(), dataEndPosition);
    }

    // Note: Changes to this fallback chain may also affect shouldAssumeConstantBitrate().
    if ((flags & FLAG_ENABLE_INDEX_SEEKING) != 0 && !resultSeeker.isSeekable()) {
      return new IndexSeeker(
          resultSeeker.getDurationUs(),
          /* dataStartPosition= */ input.getPosition(),
          resultSeeker.getDataEndPosition());
    }

    if (resultSeeker instanceof ConstantBitrateSeeker) {
      return resultSeeker;
    }

    if (!shouldFallbackToConstantBitrateSeeking(resultSeeker)) {
      return resultSeeker;
    }

    long durationUs = resultSeeker.getDurationUs();
    long inputLength =
        resultSeeker.getDataEndPosition() != C.INDEX_UNSET
            ? resultSeeker.getDataEndPosition()
            : input.getLength();
    if (inputLength == C.LENGTH_UNSET
        && (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) == 0) {
      // Constant bitrate seeking is not allowed when the input length is unknown unless
      // FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS is set, so keep resultSeeker as-is.
      return resultSeeker;
    }
    if (durationUs == C.TIME_UNSET || inputLength == C.LENGTH_UNSET) {
      // resultSeeker doesn't provide enough info to do 'enhanced' CBR seeking, so we just do
      // normal CBR seeking using the first frame's bitrate while preserving any known duration.
      return getConstantBitrateSeeker(input, durationUs);
    }
    long dataStart =
        resultSeeker.getDataStartPosition() != C.INDEX_UNSET
            ? resultSeeker.getDataStartPosition()
            : 0;
    int averageBitrate = computeAverageBitrate(inputLength - dataStart, durationUs);
    if (averageBitrate == C.RATE_UNSET_INT) {
      // Bitrate couldn't be determined (dataStart >= inputLength?) so we just do normal CBR seeking
      return getConstantBitrateSeeker(input, /* durationUs= */ C.TIME_UNSET);
    }

    // resultSeeker provides a duration and we know the input length, and CBR seeking has been
    // requested, so we can do 'enhanced' CBR seeking using this info. inputLength will never be
    // LENGTH_UNSET because of the if-condition above, so we can
    // pass (vacuously) false here for allowSeeksIfLengthUnknown.
    return new ConstantBitrateSeeker(
        inputLength,
        dataStart,
        averageBitrate,
        /* frameSize= */ C.LENGTH_UNSET,
        /* allowSeeksIfLengthUnknown= */ false,
        durationUs);
  }

  /** Returns the start of a trailing APEv2 tag, ID3v1 tag or both, or the input length. */
  private long peekTrailingMetadataPosition(ExtractorInput input) throws IOException {
    long remaining = input.getLength() - input.getPosition();
    if (remaining < APE_FOOTER_SIZE || remaining > ID3V1_TAG_SIZE + APE_FOOTER_SIZE) {
      // The length changed while seeking.
      return input.getLength();
    }
    int length = (int) remaining;
    ParsableByteArray tail = new ParsableByteArray(length);
    input.peekFully(tail.getData(), 0, length);
    // An APEv2 item can contain "TAG" exactly 128 bytes from the end of the file.
    long tagSize = getApeTagSize(tail, length);
    if (tagSize == 0 && length >= ID3V1_TAG_SIZE) {
      tail.setPosition(length - ID3V1_TAG_SIZE);
      if (tail.readString(3).equals("TAG")) {
        tagSize = ID3V1_TAG_SIZE + getApeTagSize(tail, length - ID3V1_TAG_SIZE);
      }
    }
    long end = input.getLength() - tagSize;
    return end >= firstSamplePosition + synchronizedHeader.frameSize ? end : input.getLength();
  }

  private static long getApeTagSize(ParsableByteArray tail, int end) {
    if (end < APE_FOOTER_SIZE) {
      return 0;
    }
    tail.setPosition(end - APE_FOOTER_SIZE);
    if (!tail.readString(8).equals("APETAGEX") || tail.readLittleEndianInt() != 2000) {
      return 0;
    }
    long size = tail.readLittleEndianUnsignedInt();
    long itemCount = tail.readLittleEndianUnsignedInt();
    int tagFlags = tail.readLittleEndianInt();
    // Each item needs a 4-byte size, 4-byte flags and a terminated key of at least 2 bytes.
    if (size < APE_FOOTER_SIZE
        || itemCount > (size - APE_FOOTER_SIZE) / 11
        || (tagFlags & (APE_FLAG_IS_HEADER | APE_FLAG_NO_FOOTER)) != 0
        || tail.readLong() != 0) {
      return 0;
    }
    // The stored size includes the footer, but not the optional 32-byte header.
    return size + ((tagFlags & APE_FLAG_HAS_HEADER) != 0 ? APE_FOOTER_SIZE : 0);
  }

  /** Checks that a tag signature isn't part of the last audio frame. */
  private boolean isFrameBoundary(ExtractorInput input, long endPosition) throws IOException {
    int unpaddedFrameSize =
        MpegAudioUtil.getFrameSize(synchronizedHeaderData & ~MPEG_AUDIO_PADDING_BIT);
    long frameBytes = endPosition - input.getPosition();
    // Peek only the possible headers. The padding slot is four bytes in Layer I and one otherwise.
    long headerOffset = frameBytes - unpaddedFrameSize;
    if (headerOffset < 0 || headerOffset > 4) {
      return false;
    }
    input.peekFully(scratch.getData(), 0, (int) headerOffset + 4);
    for (int i = 0; i <= headerOffset; i++) {
      scratch.setPosition(i);
      int header = scratch.readInt();
      if (headersMatch(header, synchronizedHeaderData)
          && MpegAudioUtil.getFrameSize(header) == frameBytes - i) {
        return true;
      }
    }
    return false;
  }

  private boolean shouldFallbackToConstantBitrateSeeking(Seeker seeker) {
    return !seeker.isSeekable() && (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) != 0;
  }

  /**
   * Returns whether a stream without explicit seeking or bitrate metadata should be assumed to have
   * a constant bitrate for seeking and duration estimation.
   */
  private boolean shouldAssumeConstantBitrate(ExtractorInput input) throws IOException {
    if ((flags & FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION) != 0) {
      return false;
    }
    if (!isEnabled(FLAG_DETECT_HEADERLESS_VBR_MP3)) {
      return true;
    }
    boolean indexSeeking = (flags & FLAG_ENABLE_INDEX_SEEKING) != 0;
    boolean cbrSeeking = (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING) != 0;
    boolean cbrSeekingAlways = (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) != 0;
    if (input.getLength() == C.LENGTH_UNSET) {
      // With unknown length, ConstantBitrateSeeker exposes ID3 TLEN duration (or C.TIME_UNSET) and
      // is already unseekable unless FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS is set. Only peek
      // when choosing between IndexSeeker and ConstantBitrateSeeker.
      return !(indexSeeking && cbrSeekingAlways) || !peekIsVariableBitrate(input);
    }
    boolean hasTlenDuration =
        isEnabled(FLAG_USE_MP3_ID3_TLEN_DURATION) && getId3TlenUs(id3Metadata) != C.TIME_UNSET;
    if (!indexSeeking && cbrSeeking && !hasTlenDuration) {
      // With known length, FLAG_ENABLE_CONSTANT_BITRATE_SEEKING without FLAG_ENABLE_INDEX_SEEKING
      // or a valid ID3 TLEN duration always falls back to
      // getConstantBitrateSeeker(input, C.TIME_UNSET).
      return true;
    }
    return !peekIsVariableBitrate(input);
  }

  /**
   * Peeks consecutive audio frames within {@link #MAX_VBR_DETECTION_PEEK_BYTES} bytes starting at
   * the current input position and returns whether their header bitrate indices differ.
   */
  private boolean peekIsVariableBitrate(ExtractorInput input) throws IOException {
    input.resetPeekPosition();
    int firstBitrateIndex = C.INDEX_UNSET;
    int peekedBytes = 0;
    int previousFrameSize = 0;
    try {
      while (peekedBytes + 4 <= MAX_VBR_DETECTION_PEEK_BYTES) {
        if (previousFrameSize > 0
            && !input.advancePeekPosition(previousFrameSize - 4, /* allowEndOfInput= */ true)) {
          break;
        }
        if (peekEndOfStreamOrHeader(input)) {
          break;
        }
        scratch.setPosition(0);
        int headerData = scratch.readInt();
        int frameSize;
        if (!headersMatch(headerData, synchronizedHeaderData)
            || (frameSize = MpegAudioUtil.getFrameSize(headerData)) == C.LENGTH_UNSET) {
          break;
        }
        int bitrateIndex = (headerData >>> 12) & 0xF;
        if (firstBitrateIndex == C.INDEX_UNSET) {
          firstBitrateIndex = bitrateIndex;
        } else if (bitrateIndex != firstBitrateIndex) {
          return true;
        }
        previousFrameSize = frameSize;
        peekedBytes += frameSize;
      }
    } catch (EOFException e) {
      // Reached end of stream before peeking all frames.
    } finally {
      input.resetPeekPosition();
    }
    return false;
  }

  /**
   * Consumes the next frame from the {@code input} if it contains VBRI or Xing seeking metadata,
   * returning a {@link Seeker} if the metadata was present and valid, or {@code null} otherwise.
   * After this method returns, the input position is the start of the first frame of audio.
   *
   * @param input The {@link ExtractorInput} from which to read.
   * @return A {@link Seeker} if seeking metadata was present and valid, or {@code null} otherwise.
   * @throws IOException Thrown if there was an error reading from the stream. Not expected if the
   *     next two frames were already peeked during synchronization.
   */
  private @Nullable Seeker maybeReadSeekFrame(ExtractorInput input) throws IOException {
    ParsableByteArray frame = new ParsableByteArray(synchronizedHeader.frameSize);
    input.peekFully(frame.getData(), 0, synchronizedHeader.frameSize);
    int xingBase =
        (synchronizedHeader.version & 1) != 0
            ? (synchronizedHeader.channels != 1 ? 36 : 21) // MPEG 1
            : (synchronizedHeader.channels != 1 ? 21 : 13); // MPEG 2 or 2.5
    @SeekHeader int seekHeader = getSeekFrameHeader(frame, xingBase);
    @Nullable Seeker seeker;
    switch (seekHeader) {
      case SEEK_HEADER_XING:
      case SEEK_HEADER_INFO:
        XingFrame xingFrame = XingFrame.parse(synchronizedHeader, frame);
        if (!gaplessInfoHolder.hasGaplessInfo()
            && xingFrame.encoderDelay != C.LENGTH_UNSET
            && xingFrame.encoderPadding != C.LENGTH_UNSET) {
          gaplessInfoHolder.encoderDelay = xingFrame.encoderDelay;
          gaplessInfoHolder.encoderPadding = xingFrame.encoderPadding;
        }
        xingMetadata = xingFrame.getMetadata();
        long startPosition = input.getPosition();
        input.skipFully(synchronizedHeader.frameSize);
        // An Xing frame indicates the file is VBR (so we have to use the seek header for seeking)
        // while an Info header indicates the file is CBR, in which case ConstantBitrateSeeker will
        // give more accurate seeking than the low-resolution seek table in the Info header. We can
        // still use the length from the Info frame if we don't know the stream length directly.
        if (seekHeader == SEEK_HEADER_XING) {
          seeker = XingSeeker.create(xingFrame, startPosition, input.getLength());
        } else { // seekHeader == SEEK_HEADER_INFO
          seeker = getConstantBitrateSeeker(startPosition, xingFrame, input);
        }
        break;
      case SEEK_HEADER_VBRI:
        seeker =
            VbriSeeker.create(input.getLength(), input.getPosition(), synchronizedHeader, frame);
        input.skipFully(synchronizedHeader.frameSize);
        break;
      case SEEK_HEADER_UNSET:
      default:
        // This frame doesn't contain seeking information, so reset the peek position.
        seeker = null;
        input.resetPeekPosition();
    }
    return seeker;
  }

  private int peekAudioHeader(ExtractorInput input) throws IOException {
    input.peekFully(scratch.getData(), 0, 4);
    input.resetPeekPosition();
    scratch.setPosition(0);
    return scratch.readInt();
  }

  /**
   * Peeks the next frame and returns a {@link ConstantBitrateSeeker} based on its bitrate.
   *
   * @param input The {@link ExtractorInput}, positioned at the start of the first audio frame.
   * @param durationUs The duration in microseconds, or {@link C#TIME_UNSET} to compute it from
   *     {@code input.getLength()} and the frame bitrate.
   */
  private Seeker getConstantBitrateSeeker(ExtractorInput input, long durationUs)
      throws IOException {
    synchronizedHeader.setForHeaderData(peekAudioHeader(input));
    return new ConstantBitrateSeeker(
        input.getLength(),
        input.getPosition(),
        synchronizedHeader,
        /* allowSeeksIfLengthUnknown= */ (flags & FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS) != 0,
        durationUs);
  }

  /**
   * Returns a {@link ConstantBitrateSeeker} based on the provided {@link XingFrame Info frame}.
   *
   * @param infoFramePosition The position of the Info frame (from the beginning of the stream).
   * @param infoFrame The parsed Info frame.
   * @param input The {@link ExtractorInput}, positioned at the start of the first audio frame
   *     following the Info frame.
   * @return A {@link Seeker} if the {@link XingFrame} contains valid duration (and bitrate, when
   *     length is known) info, or {@code null} otherwise.
   */
  private @Nullable Seeker getConstantBitrateSeeker(
      long infoFramePosition, XingFrame infoFrame, ExtractorInput input) throws IOException {
    long durationUs = infoFrame.computeDurationUs();
    if (durationUs == C.TIME_UNSET) {
      return null;
    }
    long streamLength;
    long audioLength;
    // Prefer the stream length from the Info frame, because it may deliberately
    // exclude some unplayable/non-MP3 trailer data (e.g. album artwork), see
    // https://github.com/androidx/media/issues/1376#issuecomment-2117211184.
    if (infoFrame.dataSize != C.LENGTH_UNSET) {
      streamLength = infoFramePosition + infoFrame.dataSize;
      audioLength = infoFrame.dataSize - infoFrame.header.frameSize;
    } else if (input.getLength() != C.LENGTH_UNSET) {
      streamLength = input.getLength();
      audioLength = streamLength - infoFramePosition - infoFrame.header.frameSize;
    } else {
      return getConstantBitrateSeeker(input, durationUs);
    }

    // Derive the bitrate and frame size by averaging over the length of playable audio, to allow
    // for 'mostly' CBR streams that might have a small number of frames with a different bitrate.
    // See also https://github.com/androidx/media/issues/1376.
    int averageBitrate = computeAverageBitrate(audioLength, durationUs);
    if (averageBitrate == C.RATE_UNSET_INT) {
      // Invalid Info sizes or durations should fall back to the next frame header bitrate rather
      // than constructing a ConstantBitrateSeeker with an unset bitrate.
      return null;
    }
    int frameSize =
        Ints.checkedCast(LongMath.divide(audioLength, infoFrame.frameCount, RoundingMode.HALF_UP));
    // Set the seeker frame size to the average frame size (even though some constant bitrate
    // streams have variable frame sizes due to padding), to avoid the need to re-synchronize for
    // constant frame size streams.
    return new ConstantBitrateSeeker(
        streamLength,
        /* firstFramePosition= */ infoFramePosition + infoFrame.header.frameSize,
        averageBitrate,
        frameSize,
        /* allowSeeksIfLengthUnknown= */ false,
        durationUs);
  }

  /**
   * If {@link #seeker} is a seekable {@link ConstantBitrateSeeker}, this updates it to end at the
   * last sample we read (because we've failed to find a subsequent synchronization word so we
   * assume the MP3 data has ended).
   */
  private void maybeUpdateCbrDurationToLastSample() {
    if (seeker instanceof ConstantBitrateSeeker
        && seeker.isSeekable()
        && endPositionOfLastSampleRead != C.INDEX_UNSET
        && endPositionOfLastSampleRead != seeker.getDataEndPosition()) {
      seeker =
          ((ConstantBitrateSeeker) seeker).copyWithNewDataEndPosition(endPositionOfLastSampleRead);
      checkNotNull(extractorOutput).seekMap(seeker);
      checkNotNull(realTrackOutput).durationUs(seeker.getDurationUs());
    }
  }

  @EnsuresNonNull({"extractorOutput", "realTrackOutput"})
  private void assertInitialized() {
    checkNotNull(realTrackOutput);
    Util.castNonNull(extractorOutput);
  }

  /** Returns whether the headers match in those bits masked by {@link #MPEG_AUDIO_HEADER_MASK}. */
  private static boolean headersMatch(int headerA, long headerB) {
    return (headerA & MPEG_AUDIO_HEADER_MASK) == (headerB & MPEG_AUDIO_HEADER_MASK);
  }

  /**
   * Returns {@link #SEEK_HEADER_XING}, {@link #SEEK_HEADER_INFO} or {@link #SEEK_HEADER_VBRI} if
   * the provided {@code frame} may have seeking metadata, or {@link #SEEK_HEADER_UNSET} otherwise.
   * If seeking metadata is present, {@code frame}'s position is advanced past the header.
   */
  private static @SeekHeader int getSeekFrameHeader(ParsableByteArray frame, int xingBase) {
    if (frame.limit() >= xingBase + 4) {
      frame.setPosition(xingBase);
      int headerData = frame.readInt();
      if (headerData == SEEK_HEADER_XING || headerData == SEEK_HEADER_INFO) {
        return headerData;
      }
    }
    if (frame.limit() >= 40) {
      frame.setPosition(36); // MPEG audio header (4 bytes) + 32 bytes.
      if (frame.readInt() == SEEK_HEADER_VBRI) {
        return SEEK_HEADER_VBRI;
      }
    }
    return SEEK_HEADER_UNSET;
  }

  private static @Nullable MlltSeeker maybeHandleSeekMetadata(
      @Nullable Metadata metadata, long firstFramePosition) {
    if (metadata == null) {
      return null;
    }
    MlltFrame mlltFrame = metadata.getFirstEntryOfType(MlltFrame.class);
    if (mlltFrame == null) {
      return null;
    }
    return MlltSeeker.create(firstFramePosition, mlltFrame, getId3TlenUs(metadata));
  }

  private static long getId3TlenUs(@Nullable Metadata metadata) {
    if (metadata == null) {
      return C.TIME_UNSET;
    }
    TextInformationFrame tlenFrame =
        metadata.getFirstMatchingEntry(
            TextInformationFrame.class, tif -> tif.id.equals("TLEN") || tif.id.equals("TLE"));
    if (tlenFrame == null) {
      return C.TIME_UNSET;
    }
    @Nullable Long tlenMs = Longs.tryParse(tlenFrame.values.get(0));
    return tlenMs != null && tlenMs > 0 ? Util.msToUs(tlenMs) : C.TIME_UNSET;
  }
}
