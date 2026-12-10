/*
 * Copyright 2026 The Android Open Source Project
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

import static com.google.common.base.Preconditions.checkArgument;
import static java.lang.Math.max;

import android.media.AudioFormat;
import android.media.MediaFormat;
import androidx.annotation.IntRange;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.DecoderOutputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.IOException;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** A {@link MediaCodecAdapter} that wraps an {@link OpusDecoder}. */
@UnstableApi
public final class LibopusCodecAdapter extends ExtensionCodecAdapter {

  /** A factory for {@link LibopusCodecAdapter} instances. */
  public static final class Factory implements MediaCodecAdapter.Factory {

    private int numInputBuffers;
    private int numOutputBuffers;
    private int initialInputBufferSize;
    private @Nullable Boolean outputFloat;

    // LINT.IfChange(factory_constructor)
    /** Creates a factory for {@link LibopusCodecAdapter} instances with default settings. */
    public Factory() {
      numInputBuffers = DEFAULT_NUM_BUFFERS;
      numOutputBuffers = DEFAULT_NUM_BUFFERS;
      initialInputBufferSize = DEFAULT_INPUT_BUFFER_SIZE;
    }

    // LINT.ThenChange(
    //     ../../../../../../../../exoplayer/proguard-rules.txt,
    //
    // ../../../../../../../../exoplayer/src/main/java/androidx/media3/exoplayer/mediacodec/DefaultMediaCodecAdapterFactory.java:libopus_adapter_factory)

    /**
     * Sets the number of input buffers. The default value is {@link #DEFAULT_NUM_BUFFERS}.
     *
     * @param numInputBuffers The number of input buffers. Must be greater than zero.
     * @return This factory, for convenience.
     * @throws IllegalArgumentException If {@code numInputBuffers} is not positive.
     */
    @CanIgnoreReturnValue
    public Factory setNumInputBuffers(@IntRange(from = 1) int numInputBuffers) {
      checkArgument(numInputBuffers > 0);
      this.numInputBuffers = numInputBuffers;
      return this;
    }

    /**
     * Sets the number of output buffers. The default value is {@link #DEFAULT_NUM_BUFFERS}.
     *
     * @param numOutputBuffers The number of output buffers. Must be greater than zero.
     * @return This factory, for convenience.
     * @throws IllegalArgumentException If {@code numOutputBuffers} is not positive.
     */
    @CanIgnoreReturnValue
    public Factory setNumOutputBuffers(@IntRange(from = 1) int numOutputBuffers) {
      checkArgument(numOutputBuffers > 0);
      this.numOutputBuffers = numOutputBuffers;
      return this;
    }

    /**
     * Sets the minimum initial size of each input buffer in bytes. The default value is {@link
     * #DEFAULT_INPUT_BUFFER_SIZE}. If the configured {@link MediaFormat} or input {@link Format}
     * specifies a larger maximum input size, that larger size will be used instead.
     *
     * @param initialInputBufferSize The minimum initial input buffer size in bytes. Must be greater
     *     than zero.
     * @return This factory, for convenience.
     * @throws IllegalArgumentException If {@code initialInputBufferSize} is not positive.
     */
    @CanIgnoreReturnValue
    public Factory setInitialInputBufferSize(@IntRange(from = 1) int initialInputBufferSize) {
      checkArgument(initialInputBufferSize > 0);
      this.initialInputBufferSize = initialInputBufferSize;
      return this;
    }

    /**
     * Sets whether the decoder should output float PCM samples. By default, this is determined from
     * {@link MediaFormat#KEY_PCM_ENCODING} in the {@link MediaCodecAdapter.Configuration}.
     *
     * @param outputFloat Whether to output float PCM samples.
     * @return This factory, for convenience.
     */
    @CanIgnoreReturnValue
    public Factory setOutputFloat(boolean outputFloat) {
      this.outputFloat = outputFloat;
      return this;
    }

    @Override
    public MediaCodecAdapter createAdapter(MediaCodecAdapter.Configuration configuration)
        throws IOException {
      Format format = configuration.format;
      @Nullable OpusDecoder decoder = null;
      boolean initialized = false;
      try {
        if (!(configuration.codecInfo instanceof LibopusCodecInfo)) {
          throw new OpusDecoderException(
              "LibopusCodecAdapter requires LibopusCodecInfo, got: "
                  + configuration.codecInfo.name);
        }
        LibopusCodecInfo libopusCodecInfo = (LibopusCodecInfo) configuration.codecInfo;
        if (!Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_OPUS)) {
          throw new OpusDecoderException("Unsupported sample MIME type: " + format.sampleMimeType);
        }
        if (configuration.crypto != null
            || format.cryptoType != C.CRYPTO_TYPE_NONE
            || format.drmInitData != null) {
          throw new OpusDecoderException("Opus decoder does not support secure decode");
        }
        if (!libopusCodecInfo.isFormatSupported(format)) {
          throw new OpusDecoderException("Unsupported Opus format: " + Format.toLogString(format));
        }
        int inputBufferSize = getInputBufferSize(configuration);
        boolean useFloatOutput = shouldUseFloatOutput(configuration);
        decoder =
            new OpusDecoder(
                numInputBuffers,
                numOutputBuffers,
                inputBufferSize,
                format.initializationData,
                /* cryptoConfig= */ null,
                useFloatOutput,
                /* useFirstSampleFlagForPreSkip= */ true);
        LibopusCodecAdapter adapter = new LibopusCodecAdapter(format, decoder);
        initialized = true;
        return adapter;
      } catch (OpusDecoderException | OutOfMemoryError e) {
        throw new IOException("Failed to initialize OpusDecoder", e);
      } finally {
        if (!initialized && decoder != null) {
          decoder.release();
        }
      }
    }

    @VisibleForTesting
    /* package */ int getInputBufferSize(MediaCodecAdapter.Configuration configuration) {
      if (configuration.mediaFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
        int mediaFormatMaxInputSize =
            configuration.mediaFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE);
        if (mediaFormatMaxInputSize > 0) {
          return max(initialInputBufferSize, mediaFormatMaxInputSize);
        }
      }
      if (configuration.format.maxInputSize != Format.NO_VALUE) {
        return max(initialInputBufferSize, configuration.format.maxInputSize);
      }
      return initialInputBufferSize;
    }

    @VisibleForTesting
    /* package */ boolean shouldUseFloatOutput(MediaCodecAdapter.Configuration configuration) {
      if (outputFloat != null) {
        return outputFloat;
      }
      return configuration.mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
          && configuration.mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
              == AudioFormat.ENCODING_PCM_FLOAT;
    }
  }

  /** Default number of input and output buffers. */
  public static final int DEFAULT_NUM_BUFFERS = 16;

  /** Default input buffer size in bytes (960 * 6). */
  public static final int DEFAULT_INPUT_BUFFER_SIZE = 960 * 6;

  private final int channelCount;
  private final boolean outputFloat;

  /* package */ LibopusCodecAdapter(Format format, OpusDecoder decoder) {
    this(format, decoder, decoder.channelCount, decoder.outputFloat);
  }

  @VisibleForTesting
  /* package */ LibopusCodecAdapter(
      Format format,
      Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, OpusDecoderException> decoder,
      int channelCount,
      boolean outputFloat) {
    super(format, decoder);
    this.channelCount = channelCount;
    this.outputFloat = outputFloat;
  }

  @Override
  public MediaFormat getOutputFormat() {
    MediaFormat mediaFormat = new MediaFormat();
    mediaFormat.setString(MediaFormat.KEY_MIME, MimeTypes.AUDIO_RAW);
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_COUNT, channelCount);
    mediaFormat.setInteger(MediaFormat.KEY_SAMPLE_RATE, OpusDecoder.SAMPLE_RATE);
    mediaFormat.setInteger(
        MediaFormat.KEY_PCM_ENCODING,
        outputFloat ? AudioFormat.ENCODING_PCM_FLOAT : AudioFormat.ENCODING_PCM_16BIT);
    return mediaFormat;
  }

  @Override
  protected boolean maybeUpdateOutputFormat(DecoderOutputBuffer outputBuffer) {
    // Drain ExtensionCodecAdapter's formatQueue, but keep the fixed Opus output MediaFormat.
    boolean unused = super.maybeUpdateOutputFormat(outputBuffer);
    return false;
  }

  @Override
  protected void onOutputStreamOffsetUsChanged(long outputStreamOffsetUs) {
    @Nullable Decoder<?, ?, ?> decoder = getDecoder();
    if (decoder instanceof OpusDecoder) {
      ((OpusDecoder) decoder).setOutputStreamOffsetUs(outputStreamOffsetUs);
    }
  }
}
