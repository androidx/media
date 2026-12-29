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
package androidx.media3.decoder.opus;

import static androidx.annotation.VisibleForTesting.PACKAGE_PRIVATE;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.max;

import androidx.annotation.GuardedBy;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.CryptoException;
import androidx.media3.decoder.CryptoInfo;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoder;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import com.google.common.primitives.Ints;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Opus decoder. */
@VisibleForTesting(otherwise = PACKAGE_PRIVATE)
@UnstableApi
public final class OpusDecoder
    extends SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, OpusDecoderException> {

  /** Opus streams are always 48000 Hz. */
  /* package */ static final int SAMPLE_RATE = 48_000;

  private static final int DEFAULT_SEEK_PRE_ROLL_SAMPLES = 3840;
  private static final int FULL_CODEC_INITIALIZATION_DATA_BUFFER_COUNT = 3;

  private static final int NO_ERROR = 0;
  private static final int DECODE_ERROR = -1;
  private static final int DRM_ERROR = -2;

  /** Whether the decoder outputs float PCM samples. */
  public final boolean outputFloat;

  /** The number of output audio channels. */
  public final int channelCount;

  private final @Nullable CryptoConfig cryptoConfig;
  private final int preSkipSamples;
  private final int seekPreRollSamples;
  private final boolean useFirstSampleFlagForPreSkip;
  private final boolean perStreamPreSkip;
  private final long nativeDecoderContext;

  private volatile long outputStreamOffsetUs = C.TIME_UNSET;

  // Only set if perStreamPreSkip is true.
  private final @Nullable OutputStreams outputStreams;

  private boolean isFirstDecode = true;
  private boolean skipSamplesIsPreSkip = true;
  private int skipSamples;
  // Only used when perStreamPreSkip is true. Propagates BUFFER_FLAG_FIRST_SAMPLE across skipped
  // output buffers (e.g. multi-packet pre-skip or seek pre-roll) to the first emitted output
  // buffer of a stream.
  private boolean pendingFirstSampleFlag;

  /**
   * Creates an Opus decoder.
   *
   * @param numInputBuffers The number of input buffers.
   * @param numOutputBuffers The number of output buffers.
   * @param initialInputBufferSize The initial size of each input buffer.
   * @param initializationData Codec-specific initialization data. The first element must contain an
   *     opus header. Optionally, the list may contain two additional buffers, which must contain
   *     the encoder delay and seek pre-roll values in nanoseconds, encoded as longs.
   * @param cryptoConfig The {@link CryptoConfig} object required for decoding encrypted content.
   *     May be null and can be ignored if decoder does not handle encrypted content.
   * @param outputFloat Forces the decoder to output float PCM samples when set.
   * @throws OpusDecoderException Thrown if an exception occurs when initializing the decoder.
   */
  public OpusDecoder(
      int numInputBuffers,
      int numOutputBuffers,
      int initialInputBufferSize,
      List<byte[]> initializationData,
      @Nullable CryptoConfig cryptoConfig,
      boolean outputFloat)
      throws OpusDecoderException {
    this(
        numInputBuffers,
        numOutputBuffers,
        initialInputBufferSize,
        initializationData,
        cryptoConfig,
        outputFloat,
        /* useFirstSampleFlagForPreSkip= */ false);
  }

  /* package */ OpusDecoder(
      int numInputBuffers,
      int numOutputBuffers,
      int initialInputBufferSize,
      List<byte[]> initializationData,
      @Nullable CryptoConfig cryptoConfig,
      boolean outputFloat,
      boolean useFirstSampleFlagForPreSkip)
      throws OpusDecoderException {
    this(
        numInputBuffers,
        numOutputBuffers,
        initialInputBufferSize,
        initializationData,
        cryptoConfig,
        outputFloat,
        useFirstSampleFlagForPreSkip,
        /* perStreamPreSkip= */ false);
  }

  /**
   * Creates an Opus decoder.
   *
   * @param useFirstSampleFlagForPreSkip Whether {@link C#BUFFER_FLAG_FIRST_SAMPLE} selects the
   *     pre-skip rather than the seek pre-roll. The flag is expected only at the start of a stream.
   * @param perStreamPreSkip Whether to trim the pre-skip at the start of every stream decoded by
   *     this decoder, as used by {@code LibopusAudioRenderer}. {@link C#BUFFER_FLAG_FIRST_SAMPLE}
   *     then marks the first sample of every stream, including streams read from a mid-stream
   *     position, and the decoder tells stream starts from mid-stream starts using the output
   *     streams set with {@link #setOutputStreamOffsetUs(long, boolean)}, {@link
   *     #queueOutputStreamOffsetUs}, {@link #replaceLastQueuedOutputStreamOffsetUs} and {@link
   *     #resetOutputStreamOffsetUs}. Requires {@code useFirstSampleFlagForPreSkip}.
   */
  /* package */ OpusDecoder(
      int numInputBuffers,
      int numOutputBuffers,
      int initialInputBufferSize,
      List<byte[]> initializationData,
      @Nullable CryptoConfig cryptoConfig,
      boolean outputFloat,
      boolean useFirstSampleFlagForPreSkip,
      boolean perStreamPreSkip)
      throws OpusDecoderException {
    super(new DecoderInputBuffer[numInputBuffers], new SimpleDecoderOutputBuffer[numOutputBuffers]);
    this.useFirstSampleFlagForPreSkip = useFirstSampleFlagForPreSkip;
    this.perStreamPreSkip = perStreamPreSkip;
    outputStreams = perStreamPreSkip ? new OutputStreams() : null;
    long context = 0;
    try {
      checkArgument(!perStreamPreSkip || useFirstSampleFlagForPreSkip);
      if (!OpusLibrary.isAvailable()) {
        throw new OpusDecoderException("Failed to load decoder native libraries");
      }
      this.cryptoConfig = cryptoConfig;
      if (cryptoConfig != null && !OpusLibrary.opusIsSecureDecodeSupported()) {
        throw new OpusDecoderException("Opus decoder does not support secure decode");
      }
      int initializationDataSize = initializationData.size();
      if (initializationDataSize != 1 && initializationDataSize != 3) {
        throw new OpusDecoderException("Invalid initialization data size");
      }
      if (initializationDataSize == 3
          && (initializationData.get(1).length != 8 || initializationData.get(2).length != 8)) {
        throw new OpusDecoderException("Invalid pre-skip or seek pre-roll");
      }
      byte[] headerBytes = initializationData.get(0);
      if (headerBytes.length < 19) {
        throw new OpusDecoderException("Invalid header length");
      }
      preSkipSamples = getPreSkipSamples(initializationData);
      seekPreRollSamples = getSeekPreRollSamples(initializationData);
      skipSamples = preSkipSamples;

      channelCount = getChannelCount(headerBytes);
      int gain = readSignedLittleEndian16(headerBytes, 16);

      byte[] streamMap = new byte[max(channelCount, 8)];
      int numStreams;
      int numCoupled;
      if (headerBytes[18] == 0) { // Channel mapping
        // If there is no channel mapping, use the defaults.
        if (channelCount > 2) { // Maximum channel count with default layout.
          throw new OpusDecoderException("Invalid header, missing stream map");
        }
        numStreams = 1;
        numCoupled = (channelCount == 2) ? 1 : 0;
        streamMap[0] = 0;
        streamMap[1] = 1;
      } else {
        if (headerBytes.length < 21 + channelCount) {
          throw new OpusDecoderException("Invalid header length");
        }
        // Read the channel mapping.
        numStreams = headerBytes[19] & 0xFF;
        numCoupled = headerBytes[20] & 0xFF;
        System.arraycopy(headerBytes, 21, streamMap, 0, channelCount);
      }
      context = opusInit(SAMPLE_RATE, channelCount, numStreams, numCoupled, gain, streamMap);
      if (context == 0) {
        throw new OpusDecoderException("Failed to initialize decoder");
      }
      nativeDecoderContext = context;
      setInitialInputBufferSize(initialInputBufferSize);

      this.outputFloat = outputFloat;
      if (outputFloat) {
        opusSetFloatOutput(nativeDecoderContext);
      }
    } catch (OpusDecoderException | RuntimeException | Error e) {
      try {
        super.release();
      } finally {
        if (context != 0) {
          opusClose(context);
        }
      }
      throw e;
    }
  }

  @Override
  public String getName() {
    return "libopus" + OpusLibrary.getVersion();
  }

  /**
   * Sets the output stream offset, in microseconds, for the current stream.
   *
   * <p>Must be called when no input buffers from a previous stream are pending decode, and before
   * queuing input buffers for the new stream.
   *
   * @param outputStreamOffsetUs The output stream offset, in microseconds, or {@link C#TIME_UNSET}
   *     if unset.
   */
  /* package */ void setOutputStreamOffsetUs(long outputStreamOffsetUs) {
    checkState(!perStreamPreSkip);
    this.outputStreamOffsetUs = outputStreamOffsetUs;
  }

  /**
   * Sets the output stream offset, in microseconds, for the next input buffers and clears any
   * queued offsets. Requires {@code perStreamPreSkip}.
   *
   * <p>Must be called before queuing input buffers for the new stream, and while no input buffers
   * of a previous stream are queued (for example, when the decoder is created, or when it hasn't
   * received input buffers since it was last {@linkplain #flush() flushed}). After a flush, call
   * {@link #resetOutputStreamOffsetUs} first.
   *
   * @param outputStreamOffsetUs The output stream offset, in microseconds, or {@link C#TIME_UNSET}
   *     if unset.
   * @param isAtStreamStart Whether the next input buffers start at the start of the stream, in
   *     which case the first one marked with {@link C#BUFFER_FLAG_FIRST_SAMPLE} has the pre-skip
   *     trimmed even if its timestamp is after {@code outputStreamOffsetUs}.
   */
  /* package */ void setOutputStreamOffsetUs(long outputStreamOffsetUs, boolean isAtStreamStart) {
    getOutputStreams()
        .set(
            new OutputStreamInfo(outputStreamOffsetUs, isAtStreamStart),
            /* markAwaitingReset= */ false);
  }

  /** Returns whether the decoder was created with {@code perStreamPreSkip}. */
  /* package */ boolean usesPerStreamPreSkip() {
    return perStreamPreSkip;
  }

  private OutputStreams getOutputStreams() {
    checkState(perStreamPreSkip, "Requires perStreamPreSkip");
    return checkNotNull(outputStreams);
  }

  /**
   * Sets the output stream offset, in microseconds, after the decoder was {@linkplain #flush()
   * flushed} for a position reset, and clears any queued offsets. Requires {@code
   * perStreamPreSkip}.
   *
   * <p>Must be called after {@link #flush()} and before queuing input buffers at the new position.
   * An input buffer dequeued before the flush may still be decoding. Until the first input buffer
   * after the flush is decoded, such buffers don't consume queued offsets.
   *
   * @param outputStreamOffsetUs The output stream offset, in microseconds, or {@link C#TIME_UNSET}
   *     if unset.
   * @param isAtStreamStart Whether the position was reset to the start of the stream, in which case
   *     the first input buffer after the flush has the pre-skip trimmed rather than the seek
   *     pre-roll.
   */
  /* package */ void resetOutputStreamOffsetUs(long outputStreamOffsetUs, boolean isAtStreamStart) {
    getOutputStreams()
        .set(
            new OutputStreamInfo(outputStreamOffsetUs, isAtStreamStart),
            /* markAwaitingReset= */ true);
  }

  /**
   * Queues the output stream offset, in microseconds, for a subsequent stream whose first input
   * buffer will be marked with {@link C#BUFFER_FLAG_FIRST_SAMPLE}. Requires {@code
   * perStreamPreSkip}.
   *
   * @param outputStreamOffsetUs The output stream offset, in microseconds, or {@link C#TIME_UNSET}
   *     if unset.
   * @param isAtStreamStart Whether the subsequent stream is read from its start, rather than from a
   *     later position.
   */
  /* package */ void queueOutputStreamOffsetUs(long outputStreamOffsetUs, boolean isAtStreamStart) {
    getOutputStreams().queue(new OutputStreamInfo(outputStreamOffsetUs, isAtStreamStart));
  }

  /**
   * Replaces the most recently queued output stream offset (or queues one if none is pending), in
   * microseconds, when an intermediate stream produced no input buffers. Requires {@code
   * perStreamPreSkip}.
   *
   * @param outputStreamOffsetUs The output stream offset, in microseconds, or {@link C#TIME_UNSET}
   *     if unset.
   * @param isAtStreamStart Whether the subsequent stream is read from its start, rather than from a
   *     later position.
   */
  /* package */ void replaceLastQueuedOutputStreamOffsetUs(
      long outputStreamOffsetUs, boolean isAtStreamStart) {
    getOutputStreams().replaceLast(new OutputStreamInfo(outputStreamOffsetUs, isAtStreamStart));
  }

  @Override
  protected DecoderInputBuffer createInputBuffer() {
    return new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT);
  }

  @Override
  protected SimpleDecoderOutputBuffer createOutputBuffer() {
    return new SimpleDecoderOutputBuffer(this::releaseOutputBuffer);
  }

  @Override
  protected OpusDecoderException createUnexpectedDecodeException(Throwable error) {
    return new OpusDecoderException("Unexpected decode error", error);
  }

  @Override
  protected @Nullable OpusDecoderException decode(
      DecoderInputBuffer inputBuffer, SimpleDecoderOutputBuffer outputBuffer, boolean reset) {
    long streamOffsetUs;
    if (perStreamPreSkip) {
      streamOffsetUs = maybeResetSkipSamplesForCurrentStream(inputBuffer, reset);
    } else {
      streamOffsetUs = this.outputStreamOffsetUs;
      maybeResetSkipSamples(inputBuffer, reset, streamOffsetUs);
    }
    ByteBuffer inputData = Util.castNonNull(inputBuffer.data);
    if (inputData.position() > 0) {
      inputData = inputData.slice();
    }
    int inputSize = inputData.remaining();
    CryptoInfo cryptoInfo = inputBuffer.cryptoInfo;
    int result =
        inputBuffer.isEncrypted()
            ? opusSecureDecode(
                nativeDecoderContext,
                inputBuffer.timeUs,
                inputData,
                inputSize,
                outputBuffer,
                SAMPLE_RATE,
                cryptoConfig,
                cryptoInfo.mode,
                checkNotNull(cryptoInfo.key),
                checkNotNull(cryptoInfo.iv),
                cryptoInfo.numSubSamples,
                cryptoInfo.numBytesOfClearData,
                cryptoInfo.numBytesOfEncryptedData)
            : opusDecode(
                nativeDecoderContext, inputBuffer.timeUs, inputData, inputSize, outputBuffer);
    if (result < 0) {
      if (result == DRM_ERROR) {
        String message = "Drm error: " + opusGetErrorMessage(nativeDecoderContext);
        CryptoException cause =
            new CryptoException(opusGetErrorCode(nativeDecoderContext), message);
        return new OpusDecoderException(message, cause);
      } else {
        return new OpusDecoderException(
            "Decode error: " + opusGetErrorMessage(nativeDecoderContext));
      }
    }

    ByteBuffer outputData = Util.castNonNull(outputBuffer.data);
    outputData.position(0);
    outputData.limit(result);
    if (skipSamples > 0) {
      int bytesPerSample = (int) samplesToBytes(1, channelCount, outputFloat);
      long skipBytes = samplesToBytes(skipSamples, channelCount, outputFloat);
      if (result <= skipBytes) {
        skipSamples -= result / bytesPerSample;
        outputBuffer.shouldBeSkipped = true;
        outputData.position(result);
      } else {
        int skippedSamples = skipSamples;
        skipSamples = 0;
        outputData.position((int) skipBytes);
        if (useFirstSampleFlagForPreSkip) {
          boolean isBeforeStreamOffset =
              streamOffsetUs != C.TIME_UNSET
                  ? outputBuffer.timeUs < streamOffsetUs
                  : outputBuffer.timeUs < 0;
          if (!skipSamplesIsPreSkip || isBeforeStreamOffset) {
            outputBuffer.timeUs += Util.sampleCountToDurationUs(skippedSamples, SAMPLE_RATE);
            outputBuffer.shouldBeSkipped = !isAtLeastOutputStartTimeUs(outputBuffer.timeUs);
          }
        }
      }
    }
    if (inputBuffer.hasSupplementalData()) {
      int discardPaddingSamples = getDiscardPaddingSamples(inputBuffer.supplementalData);
      if (discardPaddingSamples > 0) {
        long discardBytes = samplesToBytes(discardPaddingSamples, channelCount, outputFloat);
        // Skip the buffer if the remaining output (after any pre-skip) is completely covered by
        // discard padding.
        if (outputData.remaining() <= discardBytes) {
          outputBuffer.shouldBeSkipped = true;
          outputData.limit(outputData.position());
        } else {
          outputData.limit(result - (int) discardBytes);
        }
      }
    }
    if (perStreamPreSkip) {
      boolean willBeSkipped =
          outputBuffer.shouldBeSkipped || !isAtLeastOutputStartTimeUs(outputBuffer.timeUs);
      if (willBeSkipped) {
        if (inputBuffer.isFirstSample()) {
          pendingFirstSampleFlag = true;
        }
      } else if (pendingFirstSampleFlag) {
        outputBuffer.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
        pendingFirstSampleFlag = false;
      }
    }
    return null;
  }

  @Override
  public void release() {
    super.release();
    opusClose(nativeDecoderContext);
  }

  private void maybeResetSkipSamples(
      DecoderInputBuffer inputBuffer, boolean reset, long streamOffsetUs) {
    boolean isFirstDecode = this.isFirstDecode;
    this.isFirstDecode = false;
    boolean isStreamStart;
    if (reset) {
      isStreamStart =
          useFirstSampleFlagForPreSkip
              ? inputBuffer.isFirstSample()
                  || (streamOffsetUs == C.TIME_UNSET && inputBuffer.timeUs <= 0)
              : inputBuffer.timeUs == 0;
    } else if (!useFirstSampleFlagForPreSkip) {
      return;
    } else if (inputBuffer.isFirstSample()) {
      isStreamStart = true;
    } else if (!isFirstDecode) {
      return;
    } else if (!isAtLeastOutputStartTimeUs(inputBuffer.timeUs)) {
      isStreamStart = streamOffsetUs == C.TIME_UNSET && inputBuffer.timeUs <= 0;
    } else if (streamOffsetUs != C.TIME_UNSET && inputBuffer.timeUs > streamOffsetUs) {
      isStreamStart = false;
    } else {
      return;
    }
    skipSamplesIsPreSkip = isStreamStart;
    skipSamples = isStreamStart ? preSkipSamples : seekPreRollSamples;
    if (reset || !isFirstDecode) {
      opusReset(nativeDecoderContext);
    }
  }

  /**
   * Switches to the next queued output stream if needed, resets the samples to skip like {@link
   * #maybeResetSkipSamples} for {@code perStreamPreSkip}, and returns the output stream offset to
   * use for {@code inputBuffer}.
   */
  private long maybeResetSkipSamplesForCurrentStream(
      DecoderInputBuffer inputBuffer, boolean reset) {
    if (reset) {
      pendingFirstSampleFlag = false;
    }
    OutputStreamInfo outputStream =
        checkNotNull(outputStreams)
            .maybeAdvance(
                inputBuffer.isFirstSample(), reset, /* isFirstDecode= */ this.isFirstDecode);
    long streamOffsetUs = outputStream.offsetUs;
    boolean isAtStreamStart = outputStream.isAtStreamStart;
    boolean isFirstDecode = this.isFirstDecode;
    this.isFirstDecode = false;
    boolean isStreamStart;
    if (reset) {
      isStreamStart =
          isAtStreamStart
              || (streamOffsetUs != C.TIME_UNSET
                  ? inputBuffer.timeUs <= streamOffsetUs
                  : (inputBuffer.isFirstSample() || inputBuffer.timeUs <= 0));
    } else if (inputBuffer.isFirstSample()) {
      isStreamStart =
          isAtStreamStart || streamOffsetUs == C.TIME_UNSET || inputBuffer.timeUs <= streamOffsetUs;
    } else if (!isFirstDecode || isAtStreamStart) {
      // Mid-stream buffers keep the current skip samples, and a new decoder already trims the
      // pre-skip.
      return streamOffsetUs;
    } else if (!isAtLeastOutputStartTimeUs(inputBuffer.timeUs)) {
      isStreamStart =
          streamOffsetUs != C.TIME_UNSET
              ? inputBuffer.timeUs <= streamOffsetUs
              : inputBuffer.timeUs <= 0;
    } else if (streamOffsetUs != C.TIME_UNSET && inputBuffer.timeUs > streamOffsetUs) {
      isStreamStart = false;
    } else {
      return streamOffsetUs;
    }
    skipSamplesIsPreSkip = isStreamStart;
    skipSamples = isStreamStart ? preSkipSamples : seekPreRollSamples;
    if (reset || !isFirstDecode) {
      opusReset(nativeDecoderContext);
    }
    return streamOffsetUs;
  }

  /**
   * Parses the channel count from an Opus Identification Header.
   *
   * @param header An Opus Identification Header, as defined by RFC 7845.
   * @return The parsed channel count.
   */
  /* package */ static int getChannelCount(byte[] header) {
    return header[9] & 0xFF;
  }

  /**
   * Returns the number of pre-skip samples specified by the given Opus codec initialization data.
   *
   * @param initializationData The codec initialization data.
   * @return The number of pre-skip samples.
   * @throws OpusDecoderException If the initialization data contains a negative or overflowing
   *     pre-skip duration.
   */
  @VisibleForTesting
  /* package */ static int getPreSkipSamples(List<byte[]> initializationData)
      throws OpusDecoderException {
    if (initializationData.size() == FULL_CODEC_INITIALIZATION_DATA_BUFFER_COUNT) {
      long codecDelayNs =
          ByteBuffer.wrap(initializationData.get(1)).order(ByteOrder.nativeOrder()).getLong();
      return nanosecondsToSamples(codecDelayNs);
    }
    // Fall back to parsing directly from the Opus Identification header.
    byte[] headerData = initializationData.get(0);
    return ((headerData[11] & 0xFF) << 8) | (headerData[10] & 0xFF);
  }

  /**
   * Returns the number of seek pre-roll samples specified by the given Opus codec initialization
   * data.
   *
   * @param initializationData The codec initialization data.
   * @return The number of seek pre-roll samples.
   * @throws OpusDecoderException If the initialization data contains a negative or overflowing seek
   *     pre-roll duration.
   */
  @VisibleForTesting
  /* package */ static int getSeekPreRollSamples(List<byte[]> initializationData)
      throws OpusDecoderException {
    if (initializationData.size() == FULL_CODEC_INITIALIZATION_DATA_BUFFER_COUNT) {
      long seekPreRollNs =
          ByteBuffer.wrap(initializationData.get(2)).order(ByteOrder.nativeOrder()).getLong();
      return nanosecondsToSamples(seekPreRollNs);
    }
    // Fall back to returning the default seek pre-roll.
    return DEFAULT_SEEK_PRE_ROLL_SAMPLES;
  }

  /**
   * Returns the number of discard padding samples specified by the supplemental data attached to an
   * input buffer.
   *
   * @param supplementalData Supplemental data related to the an input buffer.
   * @return The number of discard padding samples to remove from the decoder output.
   */
  @VisibleForTesting
  /* package */ static int getDiscardPaddingSamples(@Nullable ByteBuffer supplementalData) {
    if (supplementalData == null || supplementalData.remaining() != 8) {
      return 0;
    }
    long discardPaddingNs = supplementalData.order(ByteOrder.LITTLE_ENDIAN).getLong();
    if (discardPaddingNs < 0) {
      return 0;
    }
    return Ints.saturatedCast(
        Util.scaleLargeValue(
            discardPaddingNs, SAMPLE_RATE, C.NANOS_PER_SECOND, RoundingMode.HALF_UP));
  }

  private static int nanosecondsToSamples(long nanoseconds) throws OpusDecoderException {
    if (nanoseconds < 0) {
      throw new OpusDecoderException("Invalid negative duration: " + nanoseconds);
    }
    long samples =
        Util.scaleLargeValue(nanoseconds, SAMPLE_RATE, C.NANOS_PER_SECOND, RoundingMode.HALF_UP);
    if (samples > Integer.MAX_VALUE) {
      throw new OpusDecoderException("Duration overflows sample count: " + nanoseconds);
    }
    return (int) samples;
  }

  /** Returns number of bytes to represent {@code samples}. */
  private static long samplesToBytes(int samples, int channelCount, boolean outputFloat) {
    int bytesPerChannel = outputFloat ? 4 : 2;
    return (long) samples * channelCount * bytesPerChannel;
  }

  private static int readSignedLittleEndian16(byte[] input, int offset) {
    int value = input[offset] & 0xFF;
    value |= (input[offset + 1] & 0xFF) << 8;
    return (short) value;
  }

  private native long opusInit(
      int sampleRate, int channelCount, int numStreams, int numCoupled, int gain, byte[] streamMap);

  private native int opusDecode(
      long decoder,
      long timeUs,
      ByteBuffer inputBuffer,
      int inputSize,
      SimpleDecoderOutputBuffer outputBuffer);

  private native int opusSecureDecode(
      long decoder,
      long timeUs,
      ByteBuffer inputBuffer,
      int inputSize,
      SimpleDecoderOutputBuffer outputBuffer,
      int sampleRate,
      @Nullable CryptoConfig mediaCrypto,
      int inputMode,
      byte[] key,
      byte[] iv,
      int numSubSamples,
      int @Nullable [] numBytesOfClearData,
      int @Nullable [] numBytesOfEncryptedData);

  private native void opusClose(long decoder);

  private native void opusReset(long decoder);

  private native int opusGetErrorCode(long decoder);

  private native String opusGetErrorMessage(long decoder);

  private native void opusSetFloatOutput(long decoder);

  private static final class OutputStreamInfo {

    final long offsetUs;
    final boolean isAtStreamStart;

    OutputStreamInfo(long offsetUs, boolean isAtStreamStart) {
      this.offsetUs = offsetUs;
      this.isAtStreamStart = isAtStreamStart;
    }
  }

  /** The current and queued output streams of a decoder with {@code perStreamPreSkip}. */
  private static final class OutputStreams {

    @GuardedBy("this")
    private OutputStreamInfo current;

    @GuardedBy("this")
    private final ArrayDeque<OutputStreamInfo> pending;

    @GuardedBy("this")
    private boolean awaitingReset;

    OutputStreams() {
      current = new OutputStreamInfo(C.TIME_UNSET, /* isAtStreamStart= */ false);
      pending = new ArrayDeque<>();
    }

    /**
     * Sets the current output stream and clears any queued ones. If {@code markAwaitingReset},
     * queued output streams aren't applied until the next decode with a reset; otherwise any
     * existing awaiting-reset state is preserved.
     */
    synchronized void set(OutputStreamInfo outputStream, boolean markAwaitingReset) {
      current = outputStream;
      pending.clear();
      if (markAwaitingReset) {
        this.awaitingReset = true;
      }
    }

    synchronized void queue(OutputStreamInfo outputStream) {
      pending.addLast(outputStream);
    }

    synchronized void replaceLast(OutputStreamInfo outputStream) {
      if (!pending.isEmpty()) {
        pending.removeLast();
      }
      pending.addLast(outputStream);
    }

    /**
     * Switches to the next queued output stream on the first input buffer of a subsequent stream,
     * and returns the current output stream.
     *
     * <p>Queued output streams aren't applied on the first decode (they belong to streams after the
     * one the decoder was created for), on the first decode after a flush (the queue was reset with
     * the new position), or for input buffers dequeued before a flush that are still decoding.
     */
    synchronized OutputStreamInfo maybeAdvance(
        boolean isFirstSample, boolean reset, boolean isFirstDecode) {
      if (reset) {
        awaitingReset = false;
      } else if (isFirstSample && !isFirstDecode && !awaitingReset && !pending.isEmpty()) {
        current = pending.removeFirst();
      }
      return current;
    }
  }
}
