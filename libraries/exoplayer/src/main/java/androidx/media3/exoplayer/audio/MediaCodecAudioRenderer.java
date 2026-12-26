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
package androidx.media3.exoplayer.audio;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.DISCARD_REASON_AUDIO_ENCODING_CHANGED;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.DISCARD_REASON_MAX_INPUT_SIZE_EXCEEDED;
import static androidx.media3.exoplayer.DecoderReuseEvaluation.REUSE_RESULT_NO;
import static com.google.common.base.MoreObjects.firstNonNull;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.Math.max;
import static java.lang.Math.min;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.Handler;
import android.util.Pair;
import androidx.annotation.CallSuper;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.AuxEffectInfo;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.MediaFormatUtil;
import androidx.media3.common.util.ThrowingRunnable;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.container.OpusUtil;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.CodecParameters;
import androidx.media3.exoplayer.DecoderReuseEvaluation;
import androidx.media3.exoplayer.DecoderReuseEvaluation.DecoderDiscardReasons;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.MediaClock;
import androidx.media3.exoplayer.PlayerMessage.Target;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.audio.AudioRendererEventListener.EventDispatcher;
import androidx.media3.exoplayer.audio.AudioSink.InitializationException;
import androidx.media3.exoplayer.audio.AudioSink.WriteException;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecAdapter;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecInfo;
import androidx.media3.exoplayer.mediacodec.LoudnessCodecController;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil.DecoderQueryException;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.extractor.VorbisUtil;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.ImmutableIntArray;
import com.google.common.primitives.Ints;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * Decodes and renders audio using {@link MediaCodec} and an {@link AudioSink}.
 *
 * <p>This renderer accepts the following messages sent via {@link ExoPlayer#createMessage(Target)}
 * on the playback thread:
 *
 * <ul>
 *   <li>Message with type {@link #MSG_SET_VOLUME} to set the volume. The message payload should be
 *       a {@link Float} with 0 being silence and 1 being unity gain.
 *   <li>Message with type {@link #MSG_SET_AUDIO_ATTRIBUTES} to set the audio attributes. The
 *       message payload should be an {@link AudioAttributes} instance that will configure the
 *       underlying audio track.
 *   <li>Message with type {@link #MSG_SET_AUX_EFFECT_INFO} to set the auxiliary effect. The message
 *       payload should be an {@link AuxEffectInfo} instance that will configure the underlying
 *       audio track.
 *   <li>Message with type {@link #MSG_SET_PREFERRED_AUDIO_DEVICE} to set the preferred audio output
 *       device. The message payload should be an {@link AudioDeviceInfo} instance.
 *   <li>Message with type {@link #MSG_SET_VIRTUAL_DEVICE_ID} to set the virtual device id. The
 *       message payload should be an {@link Integer} for the virtual device id or {@link
 *       C#INDEX_UNSET} if unspecified.
 *   <li>Message with type {@link #MSG_SET_SKIP_SILENCE_ENABLED} to enable or disable skipping
 *       silences. The message payload should be a {@link Boolean}.
 *   <li>Message with type {@link #MSG_SET_AUDIO_SESSION_ID} to set the audio session ID. The
 *       message payload should be a session ID {@link Integer} that will be attached to the
 *       underlying audio track.
 *   <li>Message with type {@link #MSG_SET_PRIORITY} to set the priority of the renderer. The
 *       message payload should be an {@link Integer}.
 *   <li>Message with type {@link #MSG_SET_AUDIO_OUTPUT_PROVIDER} to set the audio output provider.
 *       The message payload must be an {@link AudioOutputProvider} instance.
 *   <li>Message with type {@link #MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT} to query whether this
 *       renderer outputs audible local audio. The message payload must be a {@code
 *       Consumer<Boolean>}.
 *   <li>Message with type {@link #MSG_SET_CODEC_PARAMETERS} to set a collection of codec
 *       parameters. The message payload should be a {@link CodecParameters} instance. This is only
 *       supported on API level 29 and above.
 *   <li>Message with type {@link #MSG_SET_SUBSCRIBED_CODEC_PARAMETER_KEYS} to set the parameter
 *       keys that the renderer should monitor for changes. The message payload should be an {@code
 *       ImmutableSet<String>}. This is only supported on API level 29 and above.
 * </ul>
 */
@UnstableApi
public class MediaCodecAudioRenderer extends MediaCodecRenderer implements MediaClock {

  private static final String TAG = "MediaCodecAudioRenderer";

  /**
   * Custom key used to indicate bits per sample by some decoders on Vivo devices. For example
   * OMX.vivo.alac.decoder on the Vivo Z1 Pro.
   */
  private static final String VIVO_BITS_PER_SAMPLE_KEY = "v-bits-per-sample";

  private static final long READY_GRACE_PERIOD_MS = 100;
  private static final int OPUS_ID_HEADER_MIN_SIZE_BYTES = 19;

  private final Context context;
  private final EventDispatcher eventDispatcher;
  private final AudioSink audioSink;
  private final @Nullable LoudnessCodecController loudnessCodecController;
  private final AtomicBoolean processOutputBufferResultHolder;

  // Values (Integer) are only retrieved by key and never compared by reference identity.
  @SuppressWarnings("ValueClassIdentity")
  private final IdentityHashMap<Format, Integer> pendingEncoderPaddingByFormat =
      new IdentityHashMap<>();

  private int codecMaxInputSize;
  private boolean codecNeedsVorbisToAndroidChannelMappingWorkaround;
  private boolean codecRequestedFloatOutput;
  private @Nullable Format inputFormat;

  /** Codec used for DRM decryption only in passthrough and offload. */
  private @Nullable Format decryptOnlyCodecFormat;

  private long currentPositionUs;
  private boolean allowPositionDiscontinuity;
  private boolean audioSinkNeedsReset;
  // TODO(b/470373575): Remove when FLAG_PROCESSED_STREAM_CHANGED_AT_START is removed.
  private boolean pendingInitialStreamDiscontinuityForExtensionCodec;
  private boolean hasPendingReportedSkippedSilence;
  private boolean hasReportedAudioPositionAdvancing;
  private int rendererPriority;
  private boolean isStarted;
  private long nextBufferToWritePresentationTimeUs;
  private long firstNotReadyTimeMs;
  private boolean hasBeenReady;
  private @Nullable Format currentOutputFormat;
  private int currentOutputEncoderPadding;

  /**
   * @param context A context.
   * @param mediaCodecSelector A decoder selector.
   */
  public MediaCodecAudioRenderer(Context context, MediaCodecSelector mediaCodecSelector) {
    this(context, mediaCodecSelector, /* eventHandler= */ null, /* eventListener= */ null);
  }

  /**
   * @param context A context.
   * @param mediaCodecSelector A decoder selector.
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   */
  public MediaCodecAudioRenderer(
      Context context,
      MediaCodecSelector mediaCodecSelector,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener) {
    this(
        context,
        mediaCodecSelector,
        eventHandler,
        eventListener,
        new DefaultAudioSink.Builder(context).build());
  }

  /**
   * @deprecated Use a constructor without {@link AudioCapabilities}. These are obtained
   *     automatically from the {@link Context}.
   */
  @SuppressWarnings("deprecation") // Calling deprecated method for compatibility
  @Deprecated
  public MediaCodecAudioRenderer(
      Context context,
      MediaCodecSelector mediaCodecSelector,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioCapabilities audioCapabilities,
      AudioProcessor... audioProcessors) {
    this(
        context,
        mediaCodecSelector,
        eventHandler,
        eventListener,
        new DefaultAudioSink.Builder()
            .setAudioCapabilities( // For backward compatibility, null == default.
                firstNonNull(audioCapabilities, AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES))
            .setAudioProcessors(audioProcessors)
            .build());
  }

  /**
   * @param context A context.
   * @param mediaCodecSelector A decoder selector.
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public MediaCodecAudioRenderer(
      Context context,
      MediaCodecSelector mediaCodecSelector,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    this(
        context,
        MediaCodecAdapter.Factory.getDefault(context),
        mediaCodecSelector,
        /* enableDecoderFallback= */ false,
        eventHandler,
        eventListener,
        audioSink);
  }

  /**
   * @param context A context.
   * @param mediaCodecSelector A decoder selector.
   * @param enableDecoderFallback Whether to enable fallback to lower-priority decoders if decoder
   *     initialization fails. This may result in using a decoder that is slower/less efficient than
   *     the primary decoder.
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public MediaCodecAudioRenderer(
      Context context,
      MediaCodecSelector mediaCodecSelector,
      boolean enableDecoderFallback,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    this(
        context,
        MediaCodecAdapter.Factory.getDefault(context),
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        audioSink);
  }

  /**
   * Creates a new instance.
   *
   * @param context A context.
   * @param codecAdapterFactory The {@link MediaCodecAdapter.Factory} used to create {@link
   *     MediaCodecAdapter} instances.
   * @param mediaCodecSelector A decoder selector.
   * @param enableDecoderFallback Whether to enable fallback to lower-priority decoders if decoder
   *     initialization fails. This may result in using a decoder that is slower/less efficient than
   *     the primary decoder.
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   */
  public MediaCodecAudioRenderer(
      Context context,
      MediaCodecAdapter.Factory codecAdapterFactory,
      MediaCodecSelector mediaCodecSelector,
      boolean enableDecoderFallback,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink) {
    this(
        context,
        codecAdapterFactory,
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        audioSink,
        SDK_INT >= 35 ? new LoudnessCodecController() : null);
  }

  /**
   * Creates a new instance.
   *
   * @param context A context.
   * @param codecAdapterFactory The {@link MediaCodecAdapter.Factory} used to create {@link
   *     MediaCodecAdapter} instances.
   * @param mediaCodecSelector A decoder selector.
   * @param enableDecoderFallback Whether to enable fallback to lower-priority decoders if decoder
   *     initialization fails. This may result in using a decoder that is slower/less efficient than
   *     the primary decoder.
   * @param eventHandler A handler to use when delivering events to {@code eventListener}. May be
   *     null if delivery of events is not required.
   * @param eventListener A listener of events. May be null if delivery of events is not required.
   * @param audioSink The sink to which audio will be output.
   * @param loudnessCodecController The {@link LoudnessCodecController}, or null to not control
   *     loudness.
   */
  public MediaCodecAudioRenderer(
      Context context,
      MediaCodecAdapter.Factory codecAdapterFactory,
      MediaCodecSelector mediaCodecSelector,
      boolean enableDecoderFallback,
      @Nullable Handler eventHandler,
      @Nullable AudioRendererEventListener eventListener,
      AudioSink audioSink,
      @Nullable LoudnessCodecController loudnessCodecController) {
    super(
        context.getApplicationContext(),
        C.TRACK_TYPE_AUDIO,
        codecAdapterFactory,
        mediaCodecSelector,
        enableDecoderFallback,
        /* assumedMinimumCodecOperatingRate= */ 0);
    context = context.getApplicationContext();
    this.context = context;
    this.audioSink = audioSink;
    this.loudnessCodecController = loudnessCodecController;
    rendererPriority = C.PRIORITY_PLAYBACK;
    eventDispatcher = new EventDispatcher(eventHandler, eventListener);
    processOutputBufferResultHolder = new AtomicBoolean();
    currentOutputEncoderPadding = Format.NO_VALUE;
    nextBufferToWritePresentationTimeUs = C.TIME_UNSET;
    firstNotReadyTimeMs = C.TIME_UNSET;
    hasBeenReady = false;
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  protected @Capabilities int supportsFormat(MediaCodecSelector mediaCodecSelector, Format format)
      throws DecoderQueryException {
    if (!MimeTypes.isAudio(format.sampleMimeType)) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
    }
    boolean formatHasDrm = format.cryptoType != C.CRYPTO_TYPE_NONE;
    boolean supportsFormatDrm = supportsFormatDrm(format);

    @AudioOffloadSupport int audioOffloadSupport = AUDIO_OFFLOAD_NOT_SUPPORTED;
    // In direct mode, if the format has DRM then we need to use a decoder that only decrypts.
    // Else we don't need a decoder at all.
    if (supportsFormatDrm
        && (!formatHasDrm || MediaCodecUtil.getDecryptOnlyDecoderInfo() != null)) {
      audioOffloadSupport = getAudioOffloadSupport(format);
      if (audioSink.supportsFormat(format)) {
        return RendererCapabilities.create(
            C.FORMAT_HANDLED, ADAPTIVE_NOT_SEAMLESS, TUNNELING_SUPPORTED, audioOffloadSupport);
      }
    }
    // If the input is PCM then it will be passed directly to the sink. Hence the sink must support
    // the input format directly.
    if (isPcm(format) && !audioSink.supportsFormat(format)) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
    }
    // For all other input formats, we expect the decoder to output 16-bit PCM.
    Format resolvedFormat = maybeResolveOpusFormat(format);
    Format decoderOutputPcmFormat = getDecoderOutputPcmFormat(resolvedFormat, C.ENCODING_PCM_16BIT);
    if (!audioSink.supportsFormat(decoderOutputPcmFormat)) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
    }
    // Check decrypt-only support against the unresolved input format to match shouldUseBypass().
    List<MediaCodecInfo> decoderInfos =
        getDecoderInfos(
            mediaCodecSelector,
            resolvedFormat,
            /* requiresSecureDecoder= */ false,
            /* allowDecryptOnlyDecoder= */ audioSink.supportsFormat(format));
    if (decoderInfos.isEmpty()) {
      if (Flags.isEnabled(Flags.FLAG_UNIFIED_DECODER_RENDERER)
          && (formatHasDrm || resolvedFormat.drmInitData != null)) {
        Format unencryptedFormat =
            resolvedFormat
                .buildUpon()
                .setCryptoType(C.CRYPTO_TYPE_NONE)
                .setDrmInitData(null)
                .build();
        List<MediaCodecInfo> unencryptedDecoderInfos =
            getDecoderInfos(
                mediaCodecSelector,
                unencryptedFormat,
                /* requiresSecureDecoder= */ false,
                /* allowDecryptOnlyDecoder= */ false);
        if (!unencryptedDecoderInfos.isEmpty()) {
          for (int i = 0; i < unencryptedDecoderInfos.size(); i++) {
            if (unencryptedDecoderInfos.get(i).isFormatSupported(context, unencryptedFormat)) {
              return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM);
            }
          }
          return RendererCapabilities.create(C.FORMAT_EXCEEDS_CAPABILITIES);
        }
      }
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE);
    }
    if (!supportsFormatDrm) {
      return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM);
    }
    // Check whether the first decoder supports the format. This is the preferred decoder for the
    // format's MIME type, according to the MediaCodecSelector.
    MediaCodecInfo decoderInfo = decoderInfos.get(0);
    boolean isFormatSupported = decoderInfo.isFormatSupported(context, resolvedFormat);
    boolean isPreferredDecoder = true;
    if (!isFormatSupported) {
      // Check whether any of the other decoders support the format.
      for (int i = 1; i < decoderInfos.size(); i++) {
        MediaCodecInfo otherDecoderInfo = decoderInfos.get(i);
        if (otherDecoderInfo.isFormatSupported(context, resolvedFormat)) {
          decoderInfo = otherDecoderInfo;
          isFormatSupported = true;
          isPreferredDecoder = false;
          break;
        }
      }
    }
    @C.FormatSupport
    int formatSupport = isFormatSupported ? C.FORMAT_HANDLED : C.FORMAT_EXCEEDS_CAPABILITIES;
    @AdaptiveSupport
    int adaptiveSupport =
        isFormatSupported && decoderInfo.isSeamlessAdaptationSupported(resolvedFormat)
            ? ADAPTIVE_SEAMLESS
            : ADAPTIVE_NOT_SEAMLESS;
    @HardwareAccelerationSupport
    int hardwareAccelerationSupport =
        decoderInfo.hardwareAccelerated
            ? HARDWARE_ACCELERATION_SUPPORTED
            : HARDWARE_ACCELERATION_NOT_SUPPORTED;
    @DecoderSupport
    int decoderSupport = isPreferredDecoder ? DECODER_SUPPORT_PRIMARY : DECODER_SUPPORT_FALLBACK;
    if (Flags.isEnabled(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)) {
      audioOffloadSupport |= getAudioOffloadSupport(decoderOutputPcmFormat);
    }
    return RendererCapabilities.create(
        formatSupport,
        adaptiveSupport,
        TUNNELING_SUPPORTED,
        hardwareAccelerationSupport,
        decoderSupport,
        audioOffloadSupport);
  }

  private @AudioOffloadSupport int getAudioOffloadSupport(Format format) {
    if (isPcm(format) && !Flags.isEnabled(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)) {
      return AUDIO_OFFLOAD_NOT_SUPPORTED;
    }
    androidx.media3.exoplayer.audio.AudioOffloadSupport audioSinkOffloadSupport =
        audioSink.getFormatOffloadSupport(format);
    if (!audioSinkOffloadSupport.isFormatSupported) {
      return AUDIO_OFFLOAD_NOT_SUPPORTED;
    }
    if (isPcm(format)) {
      return AUDIO_OFFLOAD_PCM_SUPPORTED;
    }
    @AudioOffloadSupport int audioOffloadSupport = AUDIO_OFFLOAD_ENCODED_SUPPORTED;
    if (audioSinkOffloadSupport.isGaplessSupported) {
      audioOffloadSupport |= AUDIO_OFFLOAD_ENCODED_GAPLESS_SUPPORTED;
    }
    if (audioSinkOffloadSupport.isSpeedChangeSupported) {
      audioOffloadSupport |= AUDIO_OFFLOAD_ENCODED_SPEED_CHANGE_SUPPORTED;
    }
    return audioOffloadSupport;
  }

  private static boolean isPcm(Format format) {
    return Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_RAW);
  }

  @Override
  protected List<MediaCodecInfo> getDecoderInfos(
      MediaCodecSelector mediaCodecSelector, Format format, boolean requiresSecureDecoder)
      throws DecoderQueryException {
    Format resolvedFormat = maybeResolveOpusFormat(format);
    return MediaCodecUtil.getDecoderInfosSortedByFormatSupport(
        context,
        getDecoderInfos(
            mediaCodecSelector,
            resolvedFormat,
            requiresSecureDecoder,
            /* allowDecryptOnlyDecoder= */ format.sampleMimeType != null
                && audioSink.supportsFormat(format)),
        resolvedFormat);
  }

  /**
   * Returns a list of decoders that can decode media in the specified format, in the priority order
   * specified by the {@link MediaCodecSelector}. Note that since the {@link MediaCodecSelector}
   * only has access to {@link Format#sampleMimeType}, the list is not ordered to account for
   * whether each decoder supports the details of the format (e.g., taking into account the format's
   * profile, level, channel count and so on). {@link
   * MediaCodecUtil#getDecoderInfosSortedByFormatSupport} can be used to further sort the list into
   * an order where decoders that fully support the format come first.
   *
   * @param mediaCodecSelector The decoder selector.
   * @param format The {@link Format} for which a decoder is required.
   * @param requiresSecureDecoder Whether a secure decoder is required.
   * @param allowDecryptOnlyDecoder Whether a decrypt-only decoder may be returned, because the sink
   *     supports the input format directly.
   * @return A list of {@link MediaCodecInfo}s corresponding to decoders. May be empty.
   * @throws DecoderQueryException Thrown if there was an error querying decoders.
   */
  private static List<MediaCodecInfo> getDecoderInfos(
      MediaCodecSelector mediaCodecSelector,
      Format format,
      boolean requiresSecureDecoder,
      boolean allowDecryptOnlyDecoder)
      throws DecoderQueryException {
    if (format.sampleMimeType == null) {
      return ImmutableList.of();
    }
    if (allowDecryptOnlyDecoder) {
      // The format is supported directly, so a codec is only needed for decryption.
      @Nullable MediaCodecInfo codecInfo = MediaCodecUtil.getDecryptOnlyDecoderInfo();
      if (codecInfo != null) {
        return ImmutableList.of(codecInfo);
      }
    }
    return MediaCodecUtil.getDecoderInfosSoftMatch(
        mediaCodecSelector, format, requiresSecureDecoder, /* requiresTunnelingDecoder= */ false);
  }

  @Override
  protected boolean shouldUseBypass(Format format) {
    @AudioSink.OffloadMode int offloadModePreferred = getConfiguration().offloadModePreferred;
    if (!isPcm(format) && isEncodedOffloadMode(offloadModePreferred)) {
      @AudioOffloadSupport int audioOffloadSupport = getAudioOffloadSupport(format);
      if ((audioOffloadSupport & RendererCapabilities.AUDIO_OFFLOAD_ENCODED_SUPPORTED) != 0
          && (offloadModePreferred
                  == AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED
              || (audioOffloadSupport
                      & RendererCapabilities.AUDIO_OFFLOAD_ENCODED_GAPLESS_SUPPORTED)
                  != 0
              || (format.encoderDelay == 0 && format.encoderPadding == 0))) {
        return true;
      }
    }
    return audioSink.supportsFormat(format);
  }

  @Override
  protected MediaCodecAdapter.Configuration getMediaCodecConfiguration(
      MediaCodecInfo codecInfo,
      Format format,
      @Nullable MediaCrypto crypto,
      float codecOperatingRate) {
    codecMaxInputSize = getCodecMaxInputSize(codecInfo, format, getStreamFormats());
    codecNeedsVorbisToAndroidChannelMappingWorkaround =
        codecInfo instanceof ExtensionCodecInfo
            ? ((ExtensionCodecInfo) codecInfo).needsVorbisToAndroidChannelMappingWorkaround()
            : codecNeedsVorbisToAndroidChannelMappingWorkaround(codecInfo.name);
    MediaFormat mediaFormat =
        getMediaFormat(format, codecInfo.codecMimeType, codecMaxInputSize, codecOperatingRate);
    codecRequestedFloatOutput =
        mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
            && mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                == AudioFormat.ENCODING_PCM_FLOAT;
    // Store the input MIME type if we're only using the codec for decryption.
    boolean decryptOnlyCodecEnabled =
        MimeTypes.AUDIO_RAW.equals(codecInfo.mimeType)
            && !MimeTypes.AUDIO_RAW.equals(format.sampleMimeType);
    decryptOnlyCodecFormat = decryptOnlyCodecEnabled ? format : null;
    return MediaCodecAdapter.Configuration.createForAudioDecoding(
        codecInfo, mediaFormat, format, crypto, loudnessCodecController);
  }

  @Override
  protected DecoderReuseEvaluation canReuseCodec(
      MediaCodecInfo codecInfo,
      Format oldFormat,
      Format newFormat,
      boolean isAdaptiveFormatChange) {
    DecoderReuseEvaluation evaluation = codecInfo.canReuseCodec(oldFormat, newFormat);

    @DecoderDiscardReasons int discardReasons = evaluation.discardReasons;
    if (isBypassPossible(newFormat)) {
      // We prefer direct audio playback so that for multi-channel tracks the audio is not downmixed
      // to stereo.
      discardReasons |= DecoderReuseEvaluation.DISCARD_REASON_AUDIO_BYPASS_POSSIBLE;
    }
    if (!(codecInfo instanceof ExtensionCodecInfo) && newFormat.maxInputSize > codecMaxInputSize) {
      discardReasons |= DISCARD_REASON_MAX_INPUT_SIZE_EXCEEDED;
    }
    if (Flags.isEnabled(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)
        && decryptOnlyCodecFormat == null
        && codecRequestedFloatOutput
            != shouldRequestFloatOutput(maybeResolveOpusFormat(newFormat))) {
      discardReasons |= DISCARD_REASON_AUDIO_ENCODING_CHANGED;
    }

    return new DecoderReuseEvaluation(
        codecInfo.name,
        oldFormat,
        newFormat,
        discardReasons != 0 ? REUSE_RESULT_NO : evaluation.result,
        discardReasons);
  }

  @Override
  public @Nullable MediaClock getMediaClock() {
    return this;
  }

  @Override
  protected long getDurationToProgressUs(
      long positionUs, long elapsedRealtimeUs, boolean isOnBufferAvailableListenerRegistered) {
    boolean audioSinkBufferFull =
        audioSink.hasPendingData() && nextBufferToWritePresentationTimeUs != C.TIME_UNSET;
    if (!isStarted) {
      // When not started we can only make further progress if the audio track buffer isn't filled
      // yet and there is more data to fill it.
      return audioSinkBufferFull || super.isEnded()
          ? DEFAULT_IDLE_DURATION_TO_PROGRESS_US
          : DEFAULT_DURATION_TO_PROGRESS_US;
    }
    long audioTrackBufferDurationUs = audioSink.getAudioTrackBufferSizeUs();
    if (!hasReportedAudioPositionAdvancing
        || !audioSinkBufferFull
        || audioTrackBufferDurationUs == C.TIME_UNSET) {
      // If audio has not yet advanced, the AudioSink buffer is not yet full, or getting the audio
      // track buffer size is unsupported, continue calling with default duration to progress.
      return DEFAULT_DURATION_TO_PROGRESS_US;
    }
    // Compare written, yet-to-play content duration against the audio track buffer size.
    long writtenDurationUs = (nextBufferToWritePresentationTimeUs - positionUs);
    long bufferedDurationUs = min(audioTrackBufferDurationUs, writtenDurationUs);
    bufferedDurationUs =
        (long)
            (bufferedDurationUs
                / (getPlaybackParameters() != null ? getPlaybackParameters().speed : 1.0f)
                / 2);
    return max(DEFAULT_DURATION_TO_PROGRESS_US, bufferedDurationUs);
  }

  @Override
  protected float getCodecOperatingRateV23(
      float targetPlaybackSpeed, Format format, Format[] streamFormats) {
    // Use the highest known stream sample-rate up front, to avoid having to reconfigure the codec
    // should an adaptive switch to that stream occur.
    int maxSampleRate = -1;
    for (Format streamFormat : streamFormats) {
      int streamSampleRate = streamFormat.sampleRate;
      if (streamSampleRate != Format.NO_VALUE) {
        maxSampleRate = max(maxSampleRate, streamSampleRate);
      }
    }

    int sampleRate = maxSampleRate;
    if (sampleRate == -1) {
      MediaFormat codecOutputMediaFormat = getCodecOutputMediaFormat();
      if (codecOutputMediaFormat != null
          && codecOutputMediaFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
        sampleRate = codecOutputMediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
      }
    }

    return sampleRate == -1 ? CODEC_OPERATING_RATE_UNSET : (sampleRate * targetPlaybackSpeed);
  }

  @Override
  protected void onCodecInitialized(
      String name,
      MediaCodecAdapter.Configuration configuration,
      long initializedTimestampMs,
      long initializationDurationMs) {
    eventDispatcher.decoderInitialized(name, initializedTimestampMs, initializationDurationMs);
  }

  @Override
  protected void onCodecReleased(String name) {
    eventDispatcher.decoderReleased(name);
  }

  @Override
  protected void onCodecError(Exception codecError) {
    Log.e(TAG, "Audio codec error", codecError);
    eventDispatcher.audioCodecError(codecError);
  }

  @Override
  protected @Nullable DecoderReuseEvaluation onInputFormatChanged(FormatHolder formatHolder)
      throws ExoPlaybackException {
    // Create a fresh Format instance and write it back to formatHolder so that super queues it in
    // formatQueue and attaches it to DecoderInputBuffer.format. This ensures
    // pendingEncoderPaddingByFormat and currentOutputFormat can distinguish format changes by
    // reference identity even if upstream re-emits the same Format instance.
    Format inputFormat = checkNotNull(formatHolder.format).buildUpon().build();
    formatHolder.format = inputFormat;
    this.inputFormat = inputFormat;
    @Nullable DecoderReuseEvaluation evaluation = super.onInputFormatChanged(formatHolder);
    eventDispatcher.inputFormatChanged(inputFormat, evaluation);
    return evaluation;
  }

  @Override
  @SuppressWarnings("ReferenceEquality")
  protected void onOutputFormatChanged(Format format, @Nullable MediaFormat mediaFormat)
      throws ExoPlaybackException {
    Format audioSinkInputFormat;
    @Nullable ImmutableIntArray channelMap = null;
    if (decryptOnlyCodecFormat != null) { // Direct playback with a codec for decryption.
      audioSinkInputFormat = decryptOnlyCodecFormat;
    } else if (getCodec() == null) { // Direct playback with codec bypass.
      audioSinkInputFormat = format;
    } else {
      checkNotNull(mediaFormat);
      @C.PcmEncoding int pcmEncoding;
      if (MimeTypes.AUDIO_RAW.equals(format.sampleMimeType)) {
        // For PCM streams, the encoder passes through int samples despite set to float mode.
        pcmEncoding = format.pcmEncoding;
      } else if (mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
        pcmEncoding = mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING);
      } else if (mediaFormat.containsKey(VIVO_BITS_PER_SAMPLE_KEY)) {
        pcmEncoding = Util.getPcmEncoding(mediaFormat.getInteger(VIVO_BITS_PER_SAMPLE_KEY));
      } else {
        // If the format is anything other than PCM then we assume that the audio decoder will
        // output 16-bit PCM.
        pcmEncoding = C.ENCODING_PCM_16BIT;
      }
      int channelCount = mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
      int channelMask = Format.NO_VALUE;
      if (format.channelMask != Format.NO_VALUE && format.channelCount == channelCount) {
        channelMask = format.channelMask;
      }

      if (mediaFormat.containsKey(MediaFormat.KEY_CHANNEL_MASK)) {
        int mediaFormatChannelMask = mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_MASK);
        if (mediaFormatChannelMask != AudioFormat.CHANNEL_INVALID
            && Integer.bitCount(mediaFormatChannelMask) == channelCount) {
          channelMask = mediaFormatChannelMask;
        }
      }
      audioSinkInputFormat =
          new Format.Builder()
              .setSampleMimeType(MimeTypes.AUDIO_RAW)
              .setPcmEncoding(pcmEncoding)
              .setEncoderDelay(format.encoderDelay)
              .setEncoderPadding(format.encoderPadding)
              .setMetadata(format.metadata)
              .setCustomData(format.customData)
              .setId(format.id)
              .setLabel(format.label)
              .setLabels(format.labels)
              .setLanguage(format.language)
              .setSelectionFlags(format.selectionFlags)
              .setRoleFlags(format.roleFlags)
              .setChannelCount(channelCount)
              .setChannelMask(channelMask)
              .setSampleRate(mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE))
              .build();
      if (codecNeedsVorbisToAndroidChannelMappingWorkaround) {
        channelMap =
            VorbisUtil.getVorbisToAndroidChannelLayoutMapping(audioSinkInputFormat.channelCount);
      }
    }
    try {
      if (SDK_INT >= 29) {
        @AudioSink.OffloadMode int offloadModePreferred = getConfiguration().offloadModePreferred;
        if (isBypassEnabled() && isEncodedOffloadMode(offloadModePreferred)) {
          // TODO(b/280050553): Investigate potential issue where bypass is enabled for passthrough
          //  but offload is not supported
          audioSink.setOffloadMode(offloadModePreferred);
        } else if (Flags.isEnabled(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)
            && isPcm(audioSinkInputFormat)
            && offloadModePreferred == AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED) {
          // Check the sink input format rather than whether bypass is enabled: raw PCM input is
          // played with bypass enabled, and a decrypt-only codec passes encoded audio to the sink
          // with bypass disabled.
          audioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED);
        } else {
          audioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
        }
      }
      @Nullable String originalMimeType =
          !Objects.equals(format.sampleMimeType, audioSinkInputFormat.sampleMimeType)
              ? format.sampleMimeType
              : null;
      if (pendingInitialStreamDiscontinuityForExtensionCodec) {
        pendingInitialStreamDiscontinuityForExtensionCodec = false;
        if (ExtensionCodecAdapter.maybeUnwrap(getCodec()) != null) {
          audioSink.handleDiscontinuity();
        }
      }
      @Nullable MediaPeriodId outputPeriodId = getOutputStreamMediaPeriodId();
      if (outputPeriodId != null
          && !getTimeline().isEmpty()
          && getTimeline().getIndexOfPeriod(outputPeriodId.periodUid) == C.INDEX_UNSET) {
        // A playlist update removed the outgoing period while the codec was draining it.
        outputPeriodId = getMediaPeriodId();
      }
      audioSink.configure(
          new AudioSink.AudioSinkConfig.Builder(audioSinkInputFormat)
              .setOriginalMimeType(originalMimeType)
              .setOutputChannelMapping(channelMap)
              .setTimeline(getTimeline())
              .setMediaPeriodId(outputPeriodId)
              .build());
      if (getCodec() != null && decryptOnlyCodecFormat == null) {
        if (format != currentOutputFormat) {
          currentOutputFormat = format;
          @Nullable Integer pendingEncoderPadding = pendingEncoderPaddingByFormat.remove(format);
          currentOutputEncoderPadding =
              pendingEncoderPadding != null ? pendingEncoderPadding : Format.NO_VALUE;
        }
        if (currentOutputEncoderPadding != Format.NO_VALUE) {
          audioSink.setEncoderPadding(currentOutputEncoderPadding);
        }
      }
    } catch (AudioSink.ConfigurationException e) {
      throw createRendererException(
          e, e.format, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED);
    }
    updateCodecOperatingRate();
  }

  /** See {@link AudioSink.Listener#onPositionDiscontinuity()}. */
  @CallSuper
  protected void onPositionDiscontinuity() {
    // We are out of sync so allow currentPositionUs to jump backwards.
    allowPositionDiscontinuity = true;
  }

  @Override
  protected void onEnabled(boolean joining, boolean mayRenderStartOfStream)
      throws ExoPlaybackException {
    super.onEnabled(joining, mayRenderStartOfStream);
    pendingInitialStreamDiscontinuityForExtensionCodec =
        !Flags.isEnabled(Flags.FLAG_PROCESSED_STREAM_CHANGED_AT_START);
    eventDispatcher.enabled(decoderCounters);
    if (getConfiguration().tunneling) {
      audioSink.enableTunnelingV21();
    } else {
      audioSink.disableTunneling();
    }
    audioSink.setPlayerId(getPlayerId());
    audioSink.setClock(getClock());
    audioSink.setListener(new AudioSinkListener());
  }

  @Override
  protected void onPositionReset(
      long positionUs, boolean joining, boolean sampleStreamIsResetToKeyFrame)
      throws ExoPlaybackException {
    boolean wasPendingInitialStreamDiscontinuity =
        pendingInitialStreamDiscontinuityForExtensionCodec;
    super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame);
    clearPendingEncoderPadding();
    audioSink.flush();
    pendingInitialStreamDiscontinuityForExtensionCodec = wasPendingInitialStreamDiscontinuity;

    currentPositionUs = positionUs;
    nextBufferToWritePresentationTimeUs = C.TIME_UNSET;
    firstNotReadyTimeMs = C.TIME_UNSET;
    hasBeenReady = false;
    hasPendingReportedSkippedSilence = false;
    hasReportedAudioPositionAdvancing = false;
    allowPositionDiscontinuity = true;
  }

  @Override
  protected void onStarted() {
    super.onStarted();
    audioSink.play();
    isStarted = true;
  }

  @Override
  protected void onStopped() {
    updateCurrentPosition();
    isStarted = false;
    audioSink.pause();
    super.onStopped();
    hasReportedAudioPositionAdvancing = false;
    firstNotReadyTimeMs = C.TIME_UNSET;
    hasBeenReady = false;
  }

  @Override
  protected void onDisabled() {
    audioSinkNeedsReset = true;
    pendingInitialStreamDiscontinuityForExtensionCodec = false;
    inputFormat = null;
    currentOutputFormat = null;
    clearPendingEncoderPadding();
    nextBufferToWritePresentationTimeUs = C.TIME_UNSET;
    hasReportedAudioPositionAdvancing = false;
    if (SDK_INT >= 29) {
      // Clear offload mode so another renderer reusing this sink does not inherit it.
      audioSink.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED);
    }
    try {
      audioSink.flush();
    } finally {
      try {
        super.onDisabled();
      } finally {
        eventDispatcher.disabled(decoderCounters);
      }
    }
  }

  @Override
  protected void onReset() {
    hasPendingReportedSkippedSilence = false;
    hasReportedAudioPositionAdvancing = false;
    nextBufferToWritePresentationTimeUs = C.TIME_UNSET;
    inputFormat = null;
    try {
      super.onReset();
    } finally {
      if (audioSinkNeedsReset) {
        audioSinkNeedsReset = false;
        audioSink.reset();
      }
    }
  }

  @Override
  protected void resetCodecStateForFlush() {
    super.resetCodecStateForFlush();
    clearPendingEncoderPadding();
  }

  @Override
  protected void resetCodecStateForRelease() {
    super.resetCodecStateForRelease();
    codecRequestedFloatOutput = false;
    currentOutputFormat = null;
    clearPendingEncoderPadding();
  }

  @Override
  protected void onRelease() {
    audioSink.release();
    if (SDK_INT >= 35 && loudnessCodecController != null) {
      loudnessCodecController.release();
    }
  }

  @Override
  public boolean isEnded() {
    return super.isEnded() && audioSink.isEnded();
  }

  @Override
  public boolean isReady() {
    boolean isReady = audioSink.hasPendingData();
    if (isReady) {
      firstNotReadyTimeMs = C.TIME_UNSET;
      hasBeenReady = true;
      return true;
    }
    if (hasBeenReady && isStarted && isSourceReady() && !hasReadStreamToEnd()) {
      // Engage a grace period for downstream underruns, but exclude genuine upstream starvation
      // (isSourceReady() is false) and natural stream transitions (hasReadStreamToEnd() is true).
      long elapsedRealtimeMs = getClock().elapsedRealtime();
      if (firstNotReadyTimeMs == C.TIME_UNSET) {
        firstNotReadyTimeMs = elapsedRealtimeMs;
        return true;
      }
      if (elapsedRealtimeMs - firstNotReadyTimeMs < READY_GRACE_PERIOD_MS) {
        return true;
      }
    }
    return false;
  }

  @Override
  public long getPositionUs() {
    if (getState() == STATE_STARTED) {
      updateCurrentPosition();
    }
    return currentPositionUs;
  }

  @Override
  public boolean hasSkippedSilenceSinceLastCall() {
    boolean hasPendingReportedSkippedSilence = this.hasPendingReportedSkippedSilence;
    this.hasPendingReportedSkippedSilence = false;
    return hasPendingReportedSkippedSilence;
  }

  @Override
  public void setPlaybackParameters(PlaybackParameters playbackParameters) {
    audioSink.setPlaybackParameters(playbackParameters);
  }

  @Override
  public PlaybackParameters getPlaybackParameters() {
    return audioSink.getPlaybackParameters();
  }

  @Override
  protected void onProcessedStreamChange() {
    super.onProcessedStreamChange();
    pendingInitialStreamDiscontinuityForExtensionCodec = false;
    currentOutputFormat = null;
    currentOutputEncoderPadding = Format.NO_VALUE;
    audioSink.handleDiscontinuity();
  }

  @CallSuper
  @Override
  protected void onSkippedOutputBuffers(int skippedBufferCount) {
    super.onSkippedOutputBuffers(skippedBufferCount);
    if (getState() != STATE_DISABLED) {
      pendingInitialStreamDiscontinuityForExtensionCodec = false;
      audioSink.handleDiscontinuity();
    }
  }

  @Override
  protected boolean processOutputBuffer(
      long positionUs,
      long elapsedRealtimeUs,
      @Nullable MediaCodecAdapter codec,
      @Nullable ByteBuffer buffer,
      int bufferIndex,
      int bufferFlags,
      int sampleCount,
      long bufferPresentationTimeUs,
      boolean isDecodeOnlyBuffer,
      boolean isLastBuffer,
      Format format)
      throws ExoPlaybackException {
    checkNotNull(buffer);
    // Reset nextBufferToWritePresentationTimeUs to default value C.TIME_UNSET for if
    // buffer is skipped, dropped, or written.
    nextBufferToWritePresentationTimeUs = C.TIME_UNSET;

    if (decryptOnlyCodecFormat != null
        && (bufferFlags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
      // Discard output buffers from the passthrough (raw) decoder containing codec specific data.
      checkNotNull(codec).releaseOutputBuffer(bufferIndex, false);
      return true;
    }

    if (isDecodeOnlyBuffer) {
      if (codec != null) {
        if (DEBUG_LOG_ENABLED) {
          Log.d(
              DEBUG_LOG_TAG,
              "audio, release output, pts="
                  + bufferPresentationTimeUs
                  + ", pos="
                  + positionUs
                  + ", decode-only");
        }
        codec.releaseOutputBuffer(bufferIndex, false);
      }
      decoderCounters.skippedOutputBufferCount += sampleCount;
      pendingInitialStreamDiscontinuityForExtensionCodec = false;
      audioSink.handleDiscontinuity();
      return true;
    }

    try {
      ThrowingRunnable<Exception> handleBufferOperation =
          () ->
              processOutputBufferResultHolder.set(
                  audioSink.handleBuffer(buffer, bufferPresentationTimeUs, sampleCount));
      if (codec != null) {
        codec.useBuffer(handleBufferOperation);
      } else {
        handleBufferOperation.run();
      }
    } catch (InitializationException e) {
      throw createRendererException(
          e,
          inputFormat,
          e.isRecoverable,
          e.isOffload
              ? PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED
              : PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED);
    } catch (WriteException e) {
      throw createRendererException(
          e,
          format,
          e.isRecoverable,
          e.isOffload
              ? PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED
              : PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED);
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }

    boolean fullyConsumed = processOutputBufferResultHolder.get();

    if (fullyConsumed) {
      if (codec != null) {
        if (DEBUG_LOG_ENABLED) {
          Log.d(
              DEBUG_LOG_TAG,
              "audio, release output, pts="
                  + bufferPresentationTimeUs
                  + ", pos="
                  + positionUs
                  + (isLastBuffer ? ", last-buffer" : ""));
        }
        codec.releaseOutputBuffer(bufferIndex, false);
      }
      decoderCounters.renderedOutputBufferCount += sampleCount;
      return true;
    } else {
      // Downstream buffers are full, set nextBufferToWritePresentationTimeUs to the presentation
      // time of the current 'to be written' sample.
      nextBufferToWritePresentationTimeUs = bufferPresentationTimeUs;
    }

    return false;
  }

  @Override
  protected void onCodecParametersChanged(CodecParameters codecParameters) {
    eventDispatcher.audioCodecParametersChanged(codecParameters);
  }

  @Override
  protected void renderToEndOfStream() throws ExoPlaybackException {
    try {
      audioSink.playToEndOfStream();
      if (getLastBufferInStreamPresentationTimeUs() != C.TIME_UNSET) {
        nextBufferToWritePresentationTimeUs = getLastBufferInStreamPresentationTimeUs();
      }
    } catch (AudioSink.WriteException e) {
      throw createRendererException(
          e,
          e.format,
          e.isRecoverable,
          e.isOffload
              ? PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED
              : PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED);
    }
  }

  @Override
  protected void onOutputStreamOffsetUsChanged(long outputStreamOffsetUs) {
    audioSink.setOutputStreamOffsetUs(outputStreamOffsetUs);
  }

  @Override
  public void handleMessage(@MessageType int messageType, @Nullable Object message)
      throws ExoPlaybackException {
    switch (messageType) {
      case MSG_SET_VOLUME:
        audioSink.setVolume((Float) checkNotNull(message));
        break;
      case MSG_SET_AUDIO_ATTRIBUTES:
        AudioAttributes audioAttributes = (AudioAttributes) message;
        audioSink.setAudioAttributes(checkNotNull(audioAttributes));
        break;
      case MSG_SET_AUX_EFFECT_INFO:
        AuxEffectInfo auxEffectInfo = (AuxEffectInfo) message;
        audioSink.setAuxEffectInfo(checkNotNull(auxEffectInfo));
        break;
      case MSG_SET_PREFERRED_AUDIO_DEVICE:
        audioSink.setPreferredDevice((AudioDeviceInfo) message);
        break;
      case MSG_SET_VIRTUAL_DEVICE_ID:
        audioSink.setVirtualDeviceId((Integer) checkNotNull(message));
        break;
      case MSG_SET_SKIP_SILENCE_ENABLED:
        audioSink.setSkipSilenceEnabled((Boolean) checkNotNull(message));
        break;
      case MSG_SET_AUDIO_SESSION_ID:
        setAudioSessionId((int) checkNotNull(message));
        break;
      case MSG_SET_PRIORITY:
        rendererPriority = (int) checkNotNull(message);
        updateCodecImportance();
        break;
      case MSG_SET_AUDIO_OUTPUT_PROVIDER:
        audioSink.setAudioOutputProvider((AudioOutputProvider) checkNotNull(message));
        break;
      case MSG_QUERY_HAS_AUDIBLE_AUDIO_OUTPUT:
        @SuppressWarnings("unchecked") // Payload is always a Consumer<Boolean>.
        Consumer<Boolean> hasAudibleOutputConsumer = (Consumer<Boolean>) checkNotNull(message);
        hasAudibleOutputConsumer.accept(audioSink.hasAudibleOutput());
        break;
      default:
        super.handleMessage(messageType, message);
        break;
    }
  }

  @Override
  @SuppressWarnings("ReferenceEquality")
  protected void handleInputBufferSupplementalData(DecoderInputBuffer buffer) {
    if (ExtensionCodecAdapter.maybeUnwrap(getCodec()) != null) {
      // Extension decoders (such as OpusDecoder) handle inputBuffer.supplementalData directly.
      return;
    }
    @Nullable Format format = buffer.format;
    if (format != null && Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_OPUS)) {
      ByteBuffer data = checkNotNull(buffer.supplementalData);
      if (data.remaining() == 8) {
        long discardPaddingNs = data.order(ByteOrder.LITTLE_ENDIAN).getLong(data.position());
        if (discardPaddingNs > 0) {
          int discardSamples =
              Ints.saturatedCast(
                  Util.scaleLargeValue(
                      discardPaddingNs,
                      OpusUtil.SAMPLE_RATE,
                      C.NANOS_PER_SECOND,
                      RoundingMode.HALF_UP));
          if (discardSamples > 0) {
            if (isBypassEnabled()) {
              if (SDK_INT >= 29) {
                int preSkip = format.encoderDelay;
                audioSink.setOffloadDelayPadding(preSkip, discardSamples);
              }
            } else if (format == currentOutputFormat) {
              currentOutputEncoderPadding = discardSamples;
              audioSink.setEncoderPadding(discardSamples);
            } else if (decryptOnlyCodecFormat == null) {
              pendingEncoderPaddingByFormat.put(format, discardSamples);
            }
          }
        }
      }
    }
  }

  private void clearPendingEncoderPadding() {
    currentOutputEncoderPadding = Format.NO_VALUE;
    pendingEncoderPaddingByFormat.clear();
  }

  /**
   * Returns a maximum input size suitable for configuring a codec for {@code format} in a way that
   * will allow possible adaptation to other compatible formats in {@code streamFormats}.
   *
   * @param codecInfo A {@link MediaCodecInfo} describing the decoder.
   * @param format The {@link Format} for which the codec is being configured.
   * @param streamFormats The possible stream formats.
   * @return A suitable maximum input size.
   */
  protected int getCodecMaxInputSize(
      MediaCodecInfo codecInfo, Format format, Format[] streamFormats) {
    int maxInputSize = format.maxInputSize;
    if (streamFormats.length == 1) {
      // The single entry in streamFormats must correspond to the format for which the codec is
      // being configured.
      return maxInputSize;
    }
    for (Format streamFormat : streamFormats) {
      if (codecInfo.canReuseCodec(format, streamFormat).result != REUSE_RESULT_NO) {
        maxInputSize = max(maxInputSize, streamFormat.maxInputSize);
      }
    }
    return maxInputSize;
  }

  /**
   * Returns the framework {@link MediaFormat} that can be used to configure a {@link MediaCodec}
   * for decoding the given {@link Format} for playback.
   *
   * @param format The {@link Format} of the media.
   * @param codecMimeType The MIME type handled by the codec.
   * @param codecMaxInputSize The maximum input size supported by the codec.
   * @param codecOperatingRate The codec operating rate, or {@link #CODEC_OPERATING_RATE_UNSET} if
   *     no codec operating rate should be set.
   * @return The framework {@link MediaFormat}.
   */
  @SuppressLint("InlinedApi")
  protected MediaFormat getMediaFormat(
      Format format, String codecMimeType, int codecMaxInputSize, float codecOperatingRate) {
    Format resolvedFormat = maybeResolveOpusFormat(format);
    MediaFormat mediaFormat = new MediaFormat();
    // Set format parameters that should always be set.
    mediaFormat.setString(MediaFormat.KEY_MIME, codecMimeType);
    mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_COUNT, resolvedFormat.channelCount);
    // Preserve the container sample rate in the codec's MediaFormat for platform/vendor decoders;
    // Opus decoders output 48 kHz PCM regardless, which is negotiated with the sink in
    // getDecoderOutputPcmFormat().
    mediaFormat.setInteger(MediaFormat.KEY_SAMPLE_RATE, resolvedFormat.sampleRate);
    MediaFormatUtil.setCsdBuffers(mediaFormat, resolvedFormat.initializationData);
    // Set codec max values.
    MediaFormatUtil.maybeSetInteger(mediaFormat, MediaFormat.KEY_MAX_INPUT_SIZE, codecMaxInputSize);
    // Set codec configuration values.
    mediaFormat.setInteger(MediaFormat.KEY_PRIORITY, C.MEDIA_CODEC_PRIORITY_REALTIME);
    if (codecOperatingRate != CODEC_OPERATING_RATE_UNSET) {
      mediaFormat.setFloat(MediaFormat.KEY_OPERATING_RATE, codecOperatingRate);
    }
    if (Objects.equals(resolvedFormat.sampleMimeType, MimeTypes.AUDIO_AC4)) {
      Pair<Integer, Integer> profileLevel =
          CodecSpecificDataUtil.getCodecProfileAndLevel(resolvedFormat);
      if (profileLevel != null) {
        MediaFormatUtil.maybeSetInteger(mediaFormat, MediaFormat.KEY_PROFILE, profileLevel.first);
        MediaFormatUtil.maybeSetInteger(mediaFormat, MediaFormat.KEY_LEVEL, profileLevel.second);
      }
      if (SDK_INT <= 28) {
        // On some older builds, the AC-4 decoder expects to receive samples formatted as raw frames
        // not sync frames. Set a format key to override this.
        mediaFormat.setInteger("ac4-is-sync", 1);
      }
    }
    if (shouldRequestFloatOutput(resolvedFormat)) {
      mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT);
    }
    if (SDK_INT >= 32) {
      mediaFormat.setInteger(MediaFormat.KEY_MAX_OUTPUT_CHANNEL_COUNT, 99);
    }
    if (SDK_INT >= 35) {
      mediaFormat.setInteger(MediaFormat.KEY_IMPORTANCE, max(0, -rendererPriority));
    }

    if (Objects.equals(resolvedFormat.sampleMimeType, MimeTypes.AUDIO_IAMF)) {
      // IAMF can support many different output Layouts, which are communicated to the Media Codec
      // (IAMF Codec2 software decoder) as a channel mask.  We want to choose one appropriate
      // for the current audio output configuration.
      AudioCapabilities audioCapabilities = audioSink.getAudioCapabilities();
      if (audioCapabilities == null) {
        Log.w(
            TAG,
            "AudioCapabilities from the AudioSink are null, using default stereo output layout.");
        mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_MASK, AudioFormat.CHANNEL_OUT_STEREO);
        mediaFormat.setInteger(MediaFormat.KEY_MAX_OUTPUT_CHANNEL_COUNT, 2);
      } else {
        int channelMask = IamfUtil.getOutputChannelMaskForCurrentConfiguration(audioCapabilities);
        int channelCount = Integer.bitCount(channelMask);
        mediaFormat.setInteger(MediaFormat.KEY_CHANNEL_MASK, channelMask);
        mediaFormat.setInteger(MediaFormat.KEY_MAX_OUTPUT_CHANNEL_COUNT, channelCount);
      }
    }

    applyCodecParametersToMediaFormat(mediaFormat);
    return mediaFormat;
  }

  private void setAudioSessionId(int audioSessionId) {
    audioSink.setAudioSessionId(audioSessionId);
    if (SDK_INT >= 35 && loudnessCodecController != null) {
      loudnessCodecController.setAudioSessionId(audioSessionId);
    }
  }

  private void updateCodecImportance() {
    @Nullable MediaCodecAdapter codec = getCodec();
    if (codec == null) {
      // If codec is null, then the importance will be set when initializing the codec.
      return;
    }
    if (SDK_INT >= 35) {
      Bundle codecParameters = new Bundle();
      codecParameters.putInt(MediaFormat.KEY_IMPORTANCE, max(0, -rendererPriority));
      codec.setParameters(codecParameters);
    }
  }

  private void updateCurrentPosition() {
    long newCurrentPositionUs = audioSink.getCurrentPositionUs(isEnded());
    if (newCurrentPositionUs != AudioSink.CURRENT_POSITION_NOT_SET) {
      currentPositionUs =
          allowPositionDiscontinuity
              ? newCurrentPositionUs
              : max(currentPositionUs, newCurrentPositionUs);
      allowPositionDiscontinuity = false;
    }
  }

  private static Format maybeResolveOpusFormat(Format format) {
    if (!Flags.isEnabled(Flags.FLAG_UNIFIED_DECODER_RENDERER)
        || !Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_OPUS)) {
      return format;
    }
    int channelCount = format.channelCount;
    // MP4 OpusSampleEntry can report channelCount = 2 even when the OpusHead/dOps header carries
    // multichannel audio, so prefer the channel count from the ID header when present.
    if (!format.initializationData.isEmpty()) {
      byte[] csd0 = format.initializationData.get(0);
      int opusHeadOffset = getOpusHeadOffset(csd0);
      if (opusHeadOffset != C.INDEX_UNSET
          && csd0.length - opusHeadOffset >= OPUS_ID_HEADER_MIN_SIZE_BYTES) {
        int headerChannelCount = csd0[opusHeadOffset + 9] & 0xFF;
        if (headerChannelCount > 0) {
          channelCount = headerChannelCount;
        }
      }
    }
    int sampleRate =
        format.sampleRate == Format.NO_VALUE ? OpusUtil.SAMPLE_RATE : format.sampleRate;
    if (channelCount == format.channelCount && sampleRate == format.sampleRate) {
      return format;
    }
    return format.buildUpon().setChannelCount(channelCount).setSampleRate(sampleRate).build();
  }

  private static int getOpusHeadOffset(byte[] csd0) {
    if (hasAsciiPrefix(csd0, /* offset= */ 0, "OpusHead")) {
      return 0;
    }
    // Android MediaExtractor/MediaFormat can wrap OpusHead in an AOPUSHDR header (8-byte marker +
    // 8-byte little-endian length).
    if (hasAsciiPrefix(csd0, /* offset= */ 0, "AOPUSHDR")
        && hasAsciiPrefix(csd0, /* offset= */ 16, "OpusHead")) {
      return 16;
    }
    return C.INDEX_UNSET;
  }

  private static boolean hasAsciiPrefix(byte[] bytes, int offset, String prefix) {
    if (bytes.length - offset < prefix.length()) {
      return false;
    }
    for (int i = 0; i < prefix.length(); i++) {
      if (bytes[offset + i] != (byte) prefix.charAt(i)) {
        return false;
      }
    }
    return true;
  }

  private boolean shouldRequestFloatOutput(Format resolvedFormat) {
    // Only request float PCM when it can still be offloaded, so playback stays on 16-bit PCM
    // offload rather than falling back to a non-offloaded AudioTrack.
    Format pcmFloatFormat = getDecoderOutputPcmFormat(resolvedFormat, C.ENCODING_PCM_FLOAT);
    return audioSink.getFormatSupport(pcmFloatFormat) == AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        && (!Flags.isEnabled(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)
            || getConfiguration().offloadModePreferred != AudioSink.OFFLOAD_MODE_PCM_OFFLOAD_ENABLED
            || (getAudioOffloadSupport(pcmFloatFormat) & AUDIO_OFFLOAD_PCM_SUPPORTED) != 0);
  }

  private static Format getDecoderOutputPcmFormat(
      Format resolvedFormat, @C.PcmEncoding int pcmEncoding) {
    int pcmSampleRate =
        Flags.isEnabled(Flags.FLAG_UNIFIED_DECODER_RENDERER)
                && Objects.equals(resolvedFormat.sampleMimeType, MimeTypes.AUDIO_OPUS)
            ? OpusUtil.SAMPLE_RATE
            : resolvedFormat.sampleRate;
    return Util.getPcmFormat(pcmEncoding, resolvedFormat.channelCount, pcmSampleRate);
  }

  /**
   * Returns whether the decoder is known to output PCM samples in VORBIS order, which does not
   * match the channel layout required by AudioTrack.
   *
   * <p>See https://github.com/google/ExoPlayer/issues/8396#issuecomment-1833867901.
   */
  private static boolean codecNeedsVorbisToAndroidChannelMappingWorkaround(String codecName) {
    return codecName.equals("OMX.google.opus.decoder")
        || codecName.equals("c2.android.opus.decoder")
        || codecName.equals("OMX.google.vorbis.decoder")
        || codecName.equals("c2.android.vorbis.decoder");
  }

  private static boolean isEncodedOffloadMode(@AudioSink.OffloadMode int offloadMode) {
    return offloadMode == AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_NOT_REQUIRED
        || offloadMode == AudioSink.OFFLOAD_MODE_ENCODED_OFFLOAD_ENABLED_GAPLESS_REQUIRED;
  }

  private final class AudioSinkListener implements AudioSink.Listener {

    @Override
    public void onPositionDiscontinuity() {
      MediaCodecAudioRenderer.this.onPositionDiscontinuity();
    }

    @Override
    public void onSilenceSkipped() {
      hasPendingReportedSkippedSilence = true;
    }

    @Override
    public void onPositionAdvancing(long playoutStartSystemTimeMs) {
      hasReportedAudioPositionAdvancing = true;
      eventDispatcher.positionAdvancing(playoutStartSystemTimeMs);
    }

    @Override
    public void onUnderrun(int bufferSize, long bufferSizeMs, long elapsedSinceLastFeedMs) {
      eventDispatcher.underrun(bufferSize, bufferSizeMs, elapsedSinceLastFeedMs);
    }

    @Override
    public void onSkipSilenceEnabledChanged(boolean skipSilenceEnabled) {
      eventDispatcher.skipSilenceEnabledChanged(skipSilenceEnabled);
    }

    @Override
    public void onOffloadBufferEmptying() {
      WakeupListener wakeupListener = getWakeupListener();
      if (wakeupListener != null) {
        wakeupListener.onWakeup();
      }
    }

    @Override
    public void onOffloadBufferFull() {
      WakeupListener wakeupListener = getWakeupListener();
      if (wakeupListener != null) {
        wakeupListener.onSleep();
      }
    }

    @Override
    public void onAudioSinkError(Exception audioSinkError) {
      Log.e(TAG, "Audio sink error", audioSinkError);
      eventDispatcher.audioSinkError(audioSinkError);
    }

    @Override
    public void onAudioCapabilitiesChanged() {
      MediaCodecAudioRenderer.this.onRendererCapabilitiesChanged();
    }

    @Override
    public void onAudioTrackInitialized(AudioSink.AudioTrackConfig audioTrackConfig) {
      eventDispatcher.audioTrackInitialized(audioTrackConfig);
    }

    @Override
    public void onAudioTrackReleased(AudioSink.AudioTrackConfig audioTrackConfig) {
      eventDispatcher.audioTrackReleased(audioTrackConfig);
    }

    @Override
    public void onAudioSessionIdChanged(int audioSessionId) {
      if (SDK_INT >= 35 && loudnessCodecController != null) {
        loudnessCodecController.setAudioSessionId(audioSessionId);
      }
      eventDispatcher.audioSessionIdChanged(audioSessionId);
    }
  }
}
