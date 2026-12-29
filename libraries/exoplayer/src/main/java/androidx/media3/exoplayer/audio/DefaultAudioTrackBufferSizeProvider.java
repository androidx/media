/*
 * Copyright (C) 2021 The Android Open Source Project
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

import static androidx.media3.common.util.Util.constrainValue;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.OUTPUT_MODE_ENCODED_OFFLOAD;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.OUTPUT_MODE_PASSTHROUGH;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.OUTPUT_MODE_PCM;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.OUTPUT_MODE_PCM_OFFLOAD;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.math.IntMath.divide;
import static com.google.common.primitives.Ints.checkedCast;
import static java.lang.Math.max;

import android.media.AudioTrack;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.DefaultAudioSink.OutputMode;
import androidx.media3.extractor.ExtractorUtil;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.math.RoundingMode;

/** Provide the buffer size to use when creating an {@link AudioTrack}. */
@UnstableApi
public class DefaultAudioTrackBufferSizeProvider
    implements DefaultAudioSink.AudioTrackBufferSizeProvider {

  /**
   * Default minimum length for the {@link AudioTrack} buffer, in microseconds. Only applies if the
   * multiplication factor is set to a value other than {@link C#LENGTH_UNSET} via {@link
   * Builder#setPcmBufferMultiplicationFactor(int)}.
   */
  private static final int MIN_PCM_BUFFER_DURATION_US = 250_000;

  /** Default length for the {@link AudioTrack} buffer, in microseconds. */
  private static final int DEFAULT_PCM_BUFFER_DURATION_US = 500_000;

  /**
   * Default maximum length for the {@link AudioTrack} buffer, in microseconds. Only applies if the
   * multiplication factor is set to a value other than {@link C#LENGTH_UNSET} via {@link
   * Builder#setPcmBufferMultiplicationFactor(int)}.
   */
  private static final int MAX_PCM_BUFFER_DURATION_US = 750_000;

  /**
   * Default multiplication factor to apply to the minimum buffer size requested. It is unset by
   * default.
   */
  private static final int PCM_BUFFER_MULTIPLICATION_FACTOR = C.LENGTH_UNSET;

  /** Default length for passthrough {@link AudioTrack} buffers, in microseconds. */
  private static final int PASSTHROUGH_BUFFER_DURATION_US = 250_000;

  /** Default length for offload {@link AudioTrack} buffers, in microseconds. */
  private static final int OFFLOAD_BUFFER_DURATION_US = 50_000_000;

  /**
   * Default multiplication factor to apply to AC3 passthrough buffer to avoid underruns on some
   * devices (e.g., Broadcom 7271).
   */
  private static final int AC3_BUFFER_MULTIPLICATION_FACTOR = 2;

  /**
   * Default multiplication factor to apply to DTS Express passthrough buffer to avoid underruns.
   */
  private static final int DTSHD_BUFFER_MULTIPLICATION_FACTOR = 4;

  /** A builder to create {@link DefaultAudioTrackBufferSizeProvider} instances. */
  public static class Builder {

    private int minPcmBufferDurationUs;
    private int maxPcmBufferDurationUs;
    private int pcmBufferMultiplicationFactor;
    private int passthroughBufferDurationUs;
    private int offloadBufferDurationUs;
    private int ac3BufferMultiplicationFactor;
    private int dtshdBufferMultiplicationFactor;
    private int targetPcmBufferDurationUs;

    /** Creates a new builder. */
    public Builder() {
      minPcmBufferDurationUs = MIN_PCM_BUFFER_DURATION_US;
      maxPcmBufferDurationUs = MAX_PCM_BUFFER_DURATION_US;
      pcmBufferMultiplicationFactor = PCM_BUFFER_MULTIPLICATION_FACTOR;
      passthroughBufferDurationUs = PASSTHROUGH_BUFFER_DURATION_US;
      offloadBufferDurationUs = OFFLOAD_BUFFER_DURATION_US;
      ac3BufferMultiplicationFactor = AC3_BUFFER_MULTIPLICATION_FACTOR;
      dtshdBufferMultiplicationFactor = DTSHD_BUFFER_MULTIPLICATION_FACTOR;
      targetPcmBufferDurationUs = DEFAULT_PCM_BUFFER_DURATION_US;
    }

    /**
     * Sets the minimum length for PCM {@link AudioTrack} buffers, in microseconds. Default is
     * {@link #MIN_PCM_BUFFER_DURATION_US}.
     *
     * @deprecated This constraint does not apply to the new default fixed buffer size logic. Use
     *     {@link #setTargetPcmBufferDurationUs(int)} to configure a fixed buffer size instead. This
     *     is only used if {@link #setPcmBufferMultiplicationFactor(int)} is explicitly set to
     *     enable deprecated dynamic logic.
     */
    @CanIgnoreReturnValue
    @Deprecated
    public Builder setMinPcmBufferDurationUs(int minPcmBufferDurationUs) {
      this.minPcmBufferDurationUs = minPcmBufferDurationUs;
      return this;
    }

    /**
     * Sets the maximum length for PCM {@link AudioTrack} buffers, in microseconds. Default is
     * {@link #MAX_PCM_BUFFER_DURATION_US}.
     *
     * @deprecated This constraint does not apply to the new default fixed buffer size logic. Use
     *     {@link #setTargetPcmBufferDurationUs(int)} to configure a fixed buffer size instead. This
     *     is only used if {@link #setPcmBufferMultiplicationFactor(int)} is explicitly set to
     *     enable deprecated dynamic logic.
     */
    @CanIgnoreReturnValue
    @Deprecated
    public Builder setMaxPcmBufferDurationUs(int maxPcmBufferDurationUs) {
      this.maxPcmBufferDurationUs = maxPcmBufferDurationUs;
      return this;
    }

    /**
     * Sets the multiplication factor to apply to the minimum buffer size requested. Default is
     * {@link #PCM_BUFFER_MULTIPLICATION_FACTOR}.
     *
     * <p>Calling this method with a value other than {@link C#LENGTH_UNSET} enables the deprecated
     * dynamic buffer size logic.
     *
     * @deprecated Use the default fixed buffer size logic instead, or configure a fixed target
     *     using {@link #setTargetPcmBufferDurationUs(int)}. Pass {@link C#LENGTH_UNSET} to not use
     *     this factor.
     */
    @CanIgnoreReturnValue
    @Deprecated
    public Builder setPcmBufferMultiplicationFactor(int pcmBufferMultiplicationFactor) {
      this.pcmBufferMultiplicationFactor = pcmBufferMultiplicationFactor;
      return this;
    }

    /** Sets the target length for PCM {@link AudioTrack} buffers, in microseconds. */
    @CanIgnoreReturnValue
    public Builder setTargetPcmBufferDurationUs(int targetPcmBufferDurationUs) {
      this.targetPcmBufferDurationUs = targetPcmBufferDurationUs;
      return this;
    }

    /**
     * Sets the length for passthrough {@link AudioTrack} buffers, in microseconds. Default is
     * {@link #PASSTHROUGH_BUFFER_DURATION_US}.
     */
    @CanIgnoreReturnValue
    public Builder setPassthroughBufferDurationUs(int passthroughBufferDurationUs) {
      this.passthroughBufferDurationUs = passthroughBufferDurationUs;
      return this;
    }

    /**
     * Sets the length for encoded offload {@link AudioTrack} buffers, in microseconds. Default is
     * {@link #OFFLOAD_BUFFER_DURATION_US}.
     */
    @CanIgnoreReturnValue
    public Builder setOffloadBufferDurationUs(int offloadBufferDurationUs) {
      this.offloadBufferDurationUs = offloadBufferDurationUs;
      return this;
    }

    /**
     * Sets the multiplication factor to apply to the passthrough buffer for AC3 to avoid underruns
     * on some devices (e.g., Broadcom 7271). Default is {@link #AC3_BUFFER_MULTIPLICATION_FACTOR}.
     */
    @CanIgnoreReturnValue
    public Builder setAc3BufferMultiplicationFactor(int ac3BufferMultiplicationFactor) {
      this.ac3BufferMultiplicationFactor = ac3BufferMultiplicationFactor;
      return this;
    }

    /**
     * Sets the multiplication factor to apply to the passthrough buffer for DTS-HD (DTS Express) to
     * avoid underruns. Default is {@link #DTSHD_BUFFER_MULTIPLICATION_FACTOR}.
     */
    @CanIgnoreReturnValue
    public Builder setDtshdBufferMultiplicationFactor(int dtshdBufferMultiplicationFactor) {
      this.dtshdBufferMultiplicationFactor = dtshdBufferMultiplicationFactor;
      return this;
    }

    /** Build the {@link DefaultAudioTrackBufferSizeProvider}. */
    public DefaultAudioTrackBufferSizeProvider build() {
      return new DefaultAudioTrackBufferSizeProvider(this);
    }
  }

  /**
   * The minimum length for PCM {@link AudioTrack} buffers, in microseconds.
   *
   * @deprecated This constraint does not apply to the new default fixed buffer size logic. Use
   *     {@link #targetPcmBufferDurationUs} to configure a fixed buffer size instead. This is only
   *     used if {@link #pcmBufferMultiplicationFactor} is set to enable deprecated dynamic logic.
   */
  @Deprecated protected final int minPcmBufferDurationUs;

  /**
   * The maximum length for PCM {@link AudioTrack} buffers, in microseconds.
   *
   * @deprecated This constraint does not apply to the new default fixed buffer size logic. Use
   *     {@link #targetPcmBufferDurationUs} to configure a fixed buffer size instead. This is only
   *     used if {@link #pcmBufferMultiplicationFactor} is set to enable deprecated dynamic logic.
   */
  @Deprecated protected final int maxPcmBufferDurationUs;

  /**
   * The multiplication factor to apply to the minimum buffer size requested.
   *
   * @deprecated Use the default fixed buffer size logic instead, or {@link C#LENGTH_UNSET} to not
   *     use this factor.
   */
  @Deprecated protected final int pcmBufferMultiplicationFactor;

  /** The length for passthrough {@link AudioTrack} buffers, in microseconds. */
  protected final int passthroughBufferDurationUs;

  /** The length for encoded offload {@link AudioTrack} buffers, in microseconds. */
  protected final int offloadBufferDurationUs;

  /**
   * The multiplication factor to apply to AC3 passthrough buffer to avoid underruns on some devices
   * (e.g., Broadcom 7271).
   */
  public final int ac3BufferMultiplicationFactor;

  /**
   * The multiplication factor to apply to DTS-HD (DTS Express) passthrough buffer to avoid
   * underruns.
   */
  public final int dtshdBufferMultiplicationFactor;

  /** The target length for PCM {@link AudioTrack} buffers, in microseconds. */
  protected final int targetPcmBufferDurationUs;

  protected DefaultAudioTrackBufferSizeProvider(Builder builder) {
    minPcmBufferDurationUs = builder.minPcmBufferDurationUs;
    maxPcmBufferDurationUs = builder.maxPcmBufferDurationUs;
    pcmBufferMultiplicationFactor = builder.pcmBufferMultiplicationFactor;
    passthroughBufferDurationUs = builder.passthroughBufferDurationUs;
    offloadBufferDurationUs = builder.offloadBufferDurationUs;
    ac3BufferMultiplicationFactor = builder.ac3BufferMultiplicationFactor;
    dtshdBufferMultiplicationFactor = builder.dtshdBufferMultiplicationFactor;
    targetPcmBufferDurationUs = builder.targetPcmBufferDurationUs;
  }

  /**
   * {@inheritDoc}
   *
   * <p>For PCM offload, {@code maxAudioTrackPlaybackSpeed} is ignored because playback speed
   * changes are handled in software rather than on the {@link AudioTrack}.
   */
  @Override
  public int getBufferSizeInBytes(
      int minBufferSizeInBytes,
      @C.Encoding int encoding,
      @OutputMode int outputMode,
      int pcmFrameSize,
      int sampleRate,
      int bitrate,
      double maxAudioTrackPlaybackSpeed) {
    int bufferSize =
        get1xBufferSizeInBytes(
            minBufferSizeInBytes, encoding, outputMode, pcmFrameSize, sampleRate, bitrate);
    // Maintain the buffer duration by scaling the size accordingly, except for PCM offload where
    // playback speed changes are handled in software rather than on the AudioTrack.
    if (outputMode != OUTPUT_MODE_PCM_OFFLOAD) {
      bufferSize = (int) (bufferSize * maxAudioTrackPlaybackSpeed);
    }
    // Buffer size must not be lower than the AudioTrack min buffer size for this format.
    bufferSize = max(minBufferSizeInBytes, bufferSize);
    // Increase if needed to make sure the buffers contains an integer number of frames.
    return (bufferSize + pcmFrameSize - 1) / pcmFrameSize * pcmFrameSize;
  }

  /** Returns the buffer size for playback at 1x speed. */
  protected int get1xBufferSizeInBytes(
      int minBufferSizeInBytes,
      int encoding,
      int outputMode,
      int pcmFrameSize,
      int sampleRate,
      int bitrate) {
    switch (outputMode) {
      case OUTPUT_MODE_PCM:
        return getPcmBufferSizeInBytes(minBufferSizeInBytes, sampleRate, pcmFrameSize);
      case OUTPUT_MODE_PASSTHROUGH:
        return getPassthroughBufferSizeInBytes(encoding, bitrate);
      case OUTPUT_MODE_ENCODED_OFFLOAD:
        return getOffloadBufferSizeInBytes(encoding);
      case OUTPUT_MODE_PCM_OFFLOAD:
        // TODO(b/595635370): Make this configurable once buffer management for PCM offload is
        // finalized. Until then, use the default offload buffer duration rather than the value
        // set with Builder#setOffloadBufferDurationUs(int).
        return durationUsToBytes(OFFLOAD_BUFFER_DURATION_US, sampleRate, pcmFrameSize);
      default:
        throw new IllegalArgumentException();
    }
  }

  /** Returns the buffer size for PCM playback. */
  protected int getPcmBufferSizeInBytes(int minBufferSizeInBytes, int samplingRate, int frameSize) {
    if (pcmBufferMultiplicationFactor != C.LENGTH_UNSET) {
      int targetBufferSize = minBufferSizeInBytes * pcmBufferMultiplicationFactor;
      int minAppBufferSize = durationUsToBytes(minPcmBufferDurationUs, samplingRate, frameSize);
      int maxAppBufferSize = durationUsToBytes(maxPcmBufferDurationUs, samplingRate, frameSize);
      return constrainValue(targetBufferSize, minAppBufferSize, maxAppBufferSize);
    } else {
      return durationUsToBytes(targetPcmBufferDurationUs, samplingRate, frameSize);
    }
  }

  /** Returns the buffer size for passthrough playback. */
  protected int getPassthroughBufferSizeInBytes(@C.Encoding int encoding, int bitrate) {
    int bufferSizeUs = passthroughBufferDurationUs;
    if (encoding == C.ENCODING_AC3) {
      bufferSizeUs *= ac3BufferMultiplicationFactor;
    } else if (encoding == C.ENCODING_DTS_HD) {
      // DTS-HD (DTS Express) for streaming uses a frame size (number of audio samples per channel
      // per frame) of 4096. This requires a higher multiple for the buffersize computation.
      // Otherwise, there will be buffer underflow during DASH playback.
      bufferSizeUs *= dtshdBufferMultiplicationFactor;
    }

    int byteRate =
        bitrate != Format.NO_VALUE
            ? divide(bitrate, 8, RoundingMode.CEILING)
            : getNonPcmMaximumEncodedRateBytesPerSecond(encoding);
    return checkedCast((long) bufferSizeUs * byteRate / C.MICROS_PER_SECOND);
  }

  /** Returns the buffer size for encoded offload playback. */
  protected int getOffloadBufferSizeInBytes(@C.Encoding int encoding) {
    int maxByteRate = getNonPcmMaximumEncodedRateBytesPerSecond(encoding);
    return checkedCast((long) offloadBufferDurationUs * maxByteRate / C.MICROS_PER_SECOND);
  }

  protected static int durationUsToBytes(int durationUs, int samplingRate, int frameSize) {
    return checkedCast((long) durationUs * samplingRate * frameSize / C.MICROS_PER_SECOND);
  }

  private static int getNonPcmMaximumEncodedRateBytesPerSecond(@C.Encoding int encoding) {
    int rate = ExtractorUtil.getMaximumEncodedRateBytesPerSecond(encoding);
    checkState(rate != C.RATE_UNSET_INT);
    return rate;
  }
}
