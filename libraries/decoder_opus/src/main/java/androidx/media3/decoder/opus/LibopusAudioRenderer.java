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

import android.os.Handler;
import androidx.annotation.CallSuper;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.TraceUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.AudioSink.SinkFormatSupport;
import androidx.media3.exoplayer.audio.DecoderAudioRenderer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.extractor.VorbisUtil;
import com.google.common.primitives.ImmutableIntArray;
import org.jspecify.annotations.Nullable;

/** Decodes and renders audio using the native Opus decoder. */
@UnstableApi
public class LibopusAudioRenderer extends DecoderAudioRenderer<OpusDecoder> {

  private static final String TAG = "LibopusAudioRenderer";

  /** The number of input and output buffers. */
  private static final int NUM_BUFFERS = 16;

  /** The default input buffer size. */
  private static final int DEFAULT_INPUT_BUFFER_SIZE = 960 * 6;

  /**
   * Whether the current stream is read from its start, rather than from a later start or reset
   * position.
   */
  private boolean isAtStreamStart;

  public LibopusAudioRenderer() {
    this(/* eventHandler= */ null, /* eventListener= */ null);
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioProcessors Optional {@link AudioProcessor}s that will process audio before output.
   */
  public LibopusAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioProcessor... audioProcessors) {
    super(eventHandler, eventListener, audioProcessors);
  }

  /**
   * Creates a new instance.
   *
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public LibopusAudioRenderer(
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    super(eventHandler, eventListener, audioSink);
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  protected @C.FormatSupport int supportsFormatInternal(Format format) {
    boolean drmIsSupported = OpusLibrary.supportsCryptoType(format.cryptoType);
    if (!OpusLibrary.isAvailable()
        || !MimeTypes.AUDIO_OPUS.equalsIgnoreCase(format.sampleMimeType)) {
      return C.FORMAT_UNSUPPORTED_TYPE;
    } else if (!sinkSupportsFormat(
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, format.channelCount, format.sampleRate))) {
      return C.FORMAT_UNSUPPORTED_SUBTYPE;
    } else if (!drmIsSupported) {
      return C.FORMAT_UNSUPPORTED_DRM;
    } else {
      return C.FORMAT_HANDLED;
    }
  }

  @Override
  protected final OpusDecoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig)
      throws OpusDecoderException {
    TraceUtil.beginSection("createOpusDecoder");
    @SinkFormatSupport
    int formatSupport =
        getSinkFormatSupport(
            Util.getPcmFormat(C.ENCODING_PCM_FLOAT, format.channelCount, format.sampleRate));
    boolean outputFloat = formatSupport == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY;

    int initialInputBufferSize =
        format.maxInputSize != Format.NO_VALUE ? format.maxInputSize : DEFAULT_INPUT_BUFFER_SIZE;
    boolean perStreamPreSkip = Flags.isEnabled(Flags.FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP);
    OpusDecoder decoder =
        new OpusDecoder(
            NUM_BUFFERS,
            NUM_BUFFERS,
            initialInputBufferSize,
            format.initializationData,
            cryptoConfig,
            outputFloat,
            /* useFirstSampleFlagForPreSkip= */ perStreamPreSkip,
            perStreamPreSkip);
    if (perStreamPreSkip) {
      boolean isAtStreamStart = this.isAtStreamStart && !hasQueuedBufferSinceStreamChangeOrReset();
      decoder.setOutputStreamOffsetUs(getStreamOffsetUs(), isAtStreamStart);
    }

    TraceUtil.endSection();
    return decoder;
  }

  @CallSuper
  @Override
  protected void onStreamChanged(
      Format[] formats,
      long startPositionUs,
      long offsetUs,
      MediaSource.MediaPeriodId mediaPeriodId)
      throws ExoPlaybackException {
    boolean decoderReceivedBuffers = hasDecoderReceivedBuffers();
    boolean previousStreamHadSamples = hasQueuedBufferSinceStreamChangeOrReset();
    super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId);
    // A stream that starts at the start of its period (rather than at a later position, for
    // example on a mid-stream start) has its first sample at the start of the stream, even if the
    // sample's timestamp is positive.
    isAtStreamStart =
        offsetUs != C.TIME_UNSET && startPositionUs != C.TIME_UNSET && startPositionUs <= offsetUs;
    @Nullable OpusDecoder decoder = getDecoder();
    if (decoder != null && decoder.usesPerStreamPreSkip()) {
      if (!decoderReceivedBuffers) {
        decoder.setOutputStreamOffsetUs(offsetUs, isAtStreamStart);
      } else if (previousStreamHadSamples) {
        decoder.queueOutputStreamOffsetUs(offsetUs, isAtStreamStart);
      } else {
        decoder.replaceLastQueuedOutputStreamOffsetUs(offsetUs, isAtStreamStart);
      }
    }
  }

  @CallSuper
  @Override
  protected void onPositionReset(
      long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
      throws ExoPlaybackException {
    // Set before super.onPositionReset(), which may recreate the decoder.
    long streamOffsetUs = getStreamOffsetUs();
    isAtStreamStart =
        streamOffsetUs != C.TIME_UNSET
            && positionUs != C.TIME_UNSET
            && positionUs <= streamOffsetUs;
    @Nullable OpusDecoder decoderBeforeReset = getDecoder();
    super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
    @Nullable OpusDecoder decoder = getDecoder();
    if (decoder != null && decoder == decoderBeforeReset && decoder.usesPerStreamPreSkip()) {
      // The decoder was flushed rather than recreated.
      decoder.resetOutputStreamOffsetUs(streamOffsetUs, isAtStreamStart);
    }
  }

  @Override
  protected final Format getOutputFormat(OpusDecoder decoder) {
    @C.PcmEncoding
    int pcmEncoding = decoder.outputFloat ? C.ENCODING_PCM_FLOAT : C.ENCODING_PCM_16BIT;
    return Util.getPcmFormat(pcmEncoding, decoder.channelCount, OpusDecoder.SAMPLE_RATE);
  }

  @Override
  protected @Nullable ImmutableIntArray getChannelMapping(OpusDecoder decoder) {
    return VorbisUtil.getVorbisToAndroidChannelLayoutMapping(decoder.channelCount);
  }
}
