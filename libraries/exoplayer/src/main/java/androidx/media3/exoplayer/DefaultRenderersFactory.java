/*
 * Copyright (C) 2017 The Android Open Source Project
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
package androidx.media3.exoplayer;

import static androidx.media3.exoplayer.video.MediaCodecVideoRenderer.DEFAULT_EARLY_SCHEDULING_THRESHOLD_US;
import static androidx.media3.exoplayer.video.MediaCodecVideoRenderer.DEFAULT_LATE_THRESHOLD_TO_DROP_DECODER_INPUT_US;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.annotation.ElementType.TYPE_USE;

import android.content.Context;
import android.media.MediaCodec;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.IntDef;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.audio.AudioOutput;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer;
import androidx.media3.exoplayer.image.BitmapFactoryImageDecoder;
import androidx.media3.exoplayer.image.ImageDecoder;
import androidx.media3.exoplayer.image.ImageRenderer;
import androidx.media3.exoplayer.mediacodec.DefaultMediaCodecAdapterFactory;
import androidx.media3.exoplayer.mediacodec.ForwardingMediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.metadata.MetadataOutput;
import androidx.media3.exoplayer.metadata.MetadataRenderer;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.text.TextRenderer;
import androidx.media3.exoplayer.trackselection.TrackSelector;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.exoplayer.video.spherical.CameraMotionRenderer;
import com.google.common.collect.ImmutableList;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import com.google.errorprone.annotations.ForOverride;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Default {@link RenderersFactory} implementation. */
@UnstableApi
public class DefaultRenderersFactory implements RenderersFactory {

  /**
   * The default maximum duration for which a video renderer can attempt to seamlessly join an
   * ongoing playback.
   */
  public static final long DEFAULT_ALLOWED_VIDEO_JOINING_TIME_MS = 5000;

  /**
   * Modes for using extension renderers and extension decoders. One of {@link
   * #EXTENSION_RENDERER_MODE_OFF}, {@link #EXTENSION_RENDERER_MODE_ON} or {@link
   * #EXTENSION_RENDERER_MODE_PREFER}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef({EXTENSION_RENDERER_MODE_OFF, EXTENSION_RENDERER_MODE_ON, EXTENSION_RENDERER_MODE_PREFER})
  public @interface ExtensionRendererMode {}

  /** Do not allow use of extension renderers or extension decoders. */
  public static final int EXTENSION_RENDERER_MODE_OFF = 0;

  /**
   * Allow use of extension renderers and extension decoders. Extension renderers are indexed after
   * core renderers of the same type. A {@link TrackSelector} that prefers the first suitable
   * renderer will therefore prefer to use a core renderer to an extension renderer in the case that
   * both are able to play a given track. For extensions integrated into core renderers when {@link
   * Flags#FLAG_UNIFIED_DECODER_RENDERER} is enabled, extension decoders are ordered after platform
   * decoders in the core renderer's {@link MediaCodecSelector} (unless promoted ahead of a platform
   * decoder whose capabilities are exceeded).
   */
  public static final int EXTENSION_RENDERER_MODE_ON = 1;

  /**
   * Allow use of extension renderers and extension decoders. Extension renderers are indexed before
   * core renderers of the same type. A {@link TrackSelector} that prefers the first suitable
   * renderer will therefore prefer to use an extension renderer to a core renderer in the case that
   * both are able to play a given track. For extensions integrated into core renderers when {@link
   * Flags#FLAG_UNIFIED_DECODER_RENDERER} is enabled, extension decoders are ordered before platform
   * decoders in the core renderer's {@link MediaCodecSelector}.
   */
  public static final int EXTENSION_RENDERER_MODE_PREFER = 2;

  /**
   * The maximum number of frames that can be dropped between invocations of {@link
   * VideoRendererEventListener#onDroppedFrames(int, long)}.
   */
  public static final int MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY = 50;

  /**
   * Number of metadata renderers created by default. Chosen to cover at least one metadata track
   * per video, audio and text track and an additional side-loaded metadata track.
   */
  private static final int METADATA_RENDERER_COUNT = 4;

  private static final String TAG = "DefaultRenderersFactory";

  private final Context context;
  private final DefaultMediaCodecAdapterFactory codecAdapterFactory;
  private @ExtensionRendererMode int extensionRendererMode;
  private long allowedVideoJoiningTimeMs;
  private boolean enableDecoderFallback;
  private MediaCodecSelector mediaCodecSelector;
  private boolean enableFloatOutput;
  private boolean enableAudioOutputPlaybackParameters;
  private boolean enableMediaCodecVideoRendererPrewarming;
  private long lateThresholdToDropDecoderInputUs;
  private long videoRendererEarlySchedulingThresholdUs;

  /**
   * @param context A {@link Context}.
   */
  public DefaultRenderersFactory(Context context) {
    this.context = context;
    codecAdapterFactory = new DefaultMediaCodecAdapterFactory(context);
    extensionRendererMode = EXTENSION_RENDERER_MODE_OFF;
    allowedVideoJoiningTimeMs = DEFAULT_ALLOWED_VIDEO_JOINING_TIME_MS;
    mediaCodecSelector = MediaCodecSelector.DEFAULT;
    lateThresholdToDropDecoderInputUs = DEFAULT_LATE_THRESHOLD_TO_DROP_DECODER_INPUT_US;
    videoRendererEarlySchedulingThresholdUs = DEFAULT_EARLY_SCHEDULING_THRESHOLD_US;
  }

  /**
   * Sets the extension renderer mode, which determines if and how available extension renderers and
   * extension decoders are used. Note that extensions must be included in the application build for
   * them to be considered available.
   *
   * <p>The default value is {@link #EXTENSION_RENDERER_MODE_OFF}.
   *
   * @param extensionRendererMode The extension renderer mode.
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setExtensionRendererMode(
      @ExtensionRendererMode int extensionRendererMode) {
    this.extensionRendererMode = extensionRendererMode;
    return this;
  }

  /**
   * Enables {@link androidx.media3.exoplayer.mediacodec.MediaCodecRenderer} instances to operate
   * their {@link MediaCodec} in asynchronous mode and perform asynchronous queueing.
   *
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory forceEnableMediaCodecAsynchronousQueueing() {
    codecAdapterFactory.forceEnableAsynchronous();
    return this;
  }

  /**
   * Disables {@link androidx.media3.exoplayer.mediacodec.MediaCodecRenderer} instances from
   * operating their {@link MediaCodec} in asynchronous mode and perform asynchronous queueing.
   * {@link MediaCodec} instances will be operated synchronous mode.
   *
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory forceDisableMediaCodecAsynchronousQueueing() {
    codecAdapterFactory.forceDisableAsynchronous();
    return this;
  }

  /**
   * Sets whether to enable {@link MediaCodec#CONFIGURE_FLAG_USE_CRYPTO_ASYNC} on API 36 and above
   * when operating the codec in asynchronous mode.
   *
   * <p>This method is experimental. Its default value may change, or it may be renamed or removed
   * in a future release.
   */
  @CanIgnoreReturnValue
  @ExperimentalApi // TODO: b/470368123 - Remove method once flag usage once safe.
  public final DefaultRenderersFactory experimentalSetMediaCodecAsyncCryptoFlagEnabled(
      boolean enableAsyncCryptoFlag) {
    codecAdapterFactory.setAsyncCryptoFlagEnabled(enableAsyncCryptoFlag);
    return this;
  }

  /**
   * Sets the {@link MediaCodecAdapter.Factory} to use for a specific extension decoder when {@link
   * Flags#FLAG_UNIFIED_DECODER_RENDERER} is enabled.
   *
   * <p>The provided {@code factory} must return an extension codec adapter (for example from a
   * configured {@code Dav1dCodecAdapter.Factory}), optionally decorated with {@link
   * ForwardingMediaCodecAdapter}. Note that decorators around extension codec adapters do not
   * intercept {@link MediaCodecAdapter#getInputBuffer}, {@link MediaCodecAdapter#setOutputSurface},
   * or {@link MediaCodecAdapter#detachOutputSurface}.
   *
   * <p>This configures the default {@link DefaultMediaCodecAdapterFactory} returned by {@link
   * #getCodecAdapterFactory()}. Subclasses that override {@link #getCodecAdapterFactory()} without
   * delegating to {@code super.getCodecAdapterFactory()} must configure extension adapter factories
   * on their custom factory directly.
   *
   * <p>This method is experimental and may be renamed or removed in a future release.
   *
   * @param codecName The non-empty name of the extension decoder (e.g. {@code
   *     "c2.media3.av1.dav1d.decoder"}).
   * @param factory The {@link MediaCodecAdapter.Factory} to use for creating the adapter.
   * @return This factory, for convenience.
   * @throws IllegalArgumentException If {@code codecName} is empty.
   */
  @ExperimentalApi // TODO(b/594633404): Remove or make non-experimental.
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setExtensionAdapterFactory(
      String codecName, MediaCodecAdapter.Factory factory) {
    codecAdapterFactory.setExtensionAdapterFactory(codecName, factory);
    return this;
  }

  /**
   * Sets whether to enable fallback to lower-priority decoders if decoder initialization fails, or
   * if a decoder that already initialized successfully fails while decoding and another decoder is
   * available for the format. This may result in using a decoder that is less efficient or slower
   * than the primary decoder.
   *
   * @param enableDecoderFallback Whether to enable fallback to lower-priority decoders if decoder
   *     initialization fails, or if a decoder fails while decoding and another is available.
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setEnableDecoderFallback(boolean enableDecoderFallback) {
    this.enableDecoderFallback = enableDecoderFallback;
    return this;
  }

  /**
   * Sets a {@link MediaCodecSelector} for use by {@link MediaCodec} based renderers.
   *
   * <p>When {@link Flags#FLAG_UNIFIED_DECODER_RENDERER} is enabled and the {@link
   * #setExtensionRendererMode(int) extension renderer mode} is {@link #EXTENSION_RENDERER_MODE_ON}
   * or {@link #EXTENSION_RENDERER_MODE_PREFER}, available extension decoders from {@link
   * MediaCodecUtil#getExtensionDecoderInfos} that are not already present in the list returned by
   * {@code mediaCodecSelector} are automatically added (appended for {@link
   * #EXTENSION_RENDERER_MODE_ON}, or prepended for {@link #EXTENSION_RENDERER_MODE_PREFER}).
   *
   * <p>The default value is {@link MediaCodecSelector#DEFAULT}.
   *
   * @param mediaCodecSelector The {@link MediaCodecSelector}.
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setMediaCodecSelector(
      MediaCodecSelector mediaCodecSelector) {
    this.mediaCodecSelector = mediaCodecSelector;
    return this;
  }

  /**
   * Sets whether floating point audio should be output when possible.
   *
   * <p>Enabling floating point output disables audio processing, but may allow for higher quality
   * audio output.
   *
   * <p>The default value is {@code false}.
   *
   * @param enableFloatOutput Whether to enable use of floating point audio output, if available.
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setEnableAudioFloatOutput(boolean enableFloatOutput) {
    this.enableFloatOutput = enableFloatOutput;
    return this;
  }

  /**
   * @deprecated Use {@link #setEnableAudioOutputPlaybackParameters(boolean)} instead.
   */
  @Deprecated
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setEnableAudioTrackPlaybackParams(
      boolean enableAudioTrackPlaybackParams) {
    return setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams);
  }

  /**
   * Sets whether to enable setting playback speed via {@link AudioOutput}, using {@link
   * android.media.AudioTrack#setPlaybackParams(PlaybackParams)} by default, rather than using
   * application-level audio speed adjustment.
   *
   * <p>If enabled and supported, new playback speed settings will take effect more quickly because
   * they are applied at the audio mixer, rather than at the point of writing data to the output.
   * However, the setting is more device-dependent, less reliable and may offer fewer available
   * speeds.
   *
   * <p>If the requested speed is not supported the player's event listener will be notified twice
   * on setting playback speed, once with the requested speed, then again with the old playback
   * speed reflecting the fact that the requested speed was not supported.
   *
   * @param enableAudioOutputPlaybackParameters Whether to enable setting playback speed via {@link
   *     AudioOutput}.
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setEnableAudioOutputPlaybackParameters(
      boolean enableAudioOutputPlaybackParameters) {
    this.enableAudioOutputPlaybackParameters = enableAudioOutputPlaybackParameters;
    return this;
  }

  /**
   * Sets whether a secondary {@link MediaCodecVideoRenderer} will be created through {@link
   * #buildSecondaryVideoRenderer} for use by {@link ExoPlayer} for pre-warming.
   *
   * <p>If enabled, {@link ExoPlayer} will pre-process the video of consecutive media items during
   * playback to reduce media item transition latency.
   *
   * <p>If {@link #buildVideoRenderers} is overridden to provide custom video renderers then to
   * still enable pre-warming,{@link #buildSecondaryVideoRenderer} must also be overridden to
   * provide matching secondary custom video renderers.
   *
   * <p>This method is experimental. Its default value may change, or it may be renamed or removed
   * in a future release.
   *
   * @param enableMediaCodecVideoRendererPrewarming Whether to enable {@link
   *     #buildSecondaryVideoRenderer} to provide a secondary {@link MediaCodecVideoRenderer} for
   *     pre-warming.
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  @ExperimentalApi // TODO: b/470365582 - Enable as a permanent, non-experimental option.
  public final DefaultRenderersFactory experimentalSetEnableMediaCodecVideoRendererPrewarming(
      boolean enableMediaCodecVideoRendererPrewarming) {
    this.enableMediaCodecVideoRendererPrewarming = enableMediaCodecVideoRendererPrewarming;
    return this;
  }

  /**
   * Sets the maximum duration for which video renderers can attempt to seamlessly join an ongoing
   * playback.
   *
   * <p>The default value is {@link #DEFAULT_ALLOWED_VIDEO_JOINING_TIME_MS}.
   *
   * @param allowedVideoJoiningTimeMs The maximum duration for which video renderers can attempt to
   *     seamlessly join an ongoing playback, in milliseconds.
   * @return This factory, for convenience.
   */
  @CanIgnoreReturnValue
  public final DefaultRenderersFactory setAllowedVideoJoiningTimeMs(
      long allowedVideoJoiningTimeMs) {
    this.allowedVideoJoiningTimeMs = allowedVideoJoiningTimeMs;
    return this;
  }

  /**
   * Sets the late threshold for rendered output buffers, in microseconds, after which decoder input
   * buffers may be dropped.
   *
   * <p>The default value is {@link
   * MediaCodecVideoRenderer#DEFAULT_LATE_THRESHOLD_TO_DROP_DECODER_INPUT_US} and therefore input
   * buffers that are predicted to be rendered late will be dropped.
   *
   * <p>If {@link C#TIME_UNSET} is passed, decoder input buffers will not be dropped.
   *
   * <p>This method is experimental and will be renamed or removed in a future release.
   *
   * @param lateThresholdToDropDecoderInputUs The threshold in microseconds to drop decoder input
   *     buffers, or {@link C#TIME_UNSET} to disable dropping decoder input buffers.
   */
  @CanIgnoreReturnValue
  @ExperimentalApi // TODO: b/470367421 - Remove or make non-experimental.
  public final DefaultRenderersFactory experimentalSetLateThresholdToDropDecoderInputUs(
      long lateThresholdToDropDecoderInputUs) {
    this.lateThresholdToDropDecoderInputUs = lateThresholdToDropDecoderInputUs;
    return this;
  }

  /**
   * Sets the threshold for how early {@link MediaCodecVideoRenderer} will schedule a frame for
   * release on the surface.
   *
   * <p>This value is in microseconds. The default value is {@link
   * MediaCodecVideoRenderer#DEFAULT_EARLY_SCHEDULING_THRESHOLD_US}.
   *
   * <p>This method is experimental and will be renamed or removed in a future release.
   *
   * @param videoRendererEarlySchedulingThresholdUs The maximum early time threshold in
   *     microseconds.
   */
  @CanIgnoreReturnValue
  @ExperimentalApi // TODO: b/505688667 - Remove or make non-experimental.
  public final DefaultRenderersFactory setVideoRendererEarlySchedulingThresholdUs(
      long videoRendererEarlySchedulingThresholdUs) {
    this.videoRendererEarlySchedulingThresholdUs = videoRendererEarlySchedulingThresholdUs;
    return this;
  }

  @Override
  public Renderer[] createRenderers(
      Handler eventHandler,
      VideoRendererEventListener videoRendererEventListener,
      AudioRendererEventListener audioRendererEventListener,
      TextOutput textRendererOutput,
      MetadataOutput metadataRendererOutput) {
    ArrayList<Renderer> renderersList = new ArrayList<>();
    buildVideoRenderers(
        context,
        extensionRendererMode,
        mediaCodecSelector,
        enableDecoderFallback,
        eventHandler,
        videoRendererEventListener,
        allowedVideoJoiningTimeMs,
        renderersList);
    @Nullable AudioSink audioSink =
        buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParameters);
    if (audioSink != null) {
      buildAudioRenderers(
          context,
          extensionRendererMode,
          mediaCodecSelector,
          enableDecoderFallback,
          audioSink,
          eventHandler,
          audioRendererEventListener,
          renderersList);
    }
    buildTextRenderers(
        context,
        textRendererOutput,
        eventHandler.getLooper(),
        extensionRendererMode,
        renderersList);
    buildMetadataRenderers(
        context,
        metadataRendererOutput,
        eventHandler.getLooper(),
        extensionRendererMode,
        renderersList);
    buildCameraMotionRenderers(context, extensionRendererMode, renderersList);
    buildImageRenderers(context, renderersList);
    buildMiscellaneousRenderers(context, eventHandler, extensionRendererMode, renderersList);
    return renderersList.toArray(new Renderer[0]);
  }

  /**
   * Builds video renderers for use by the player.
   *
   * @param context The {@link Context} associated with the player.
   * @param extensionRendererMode The extension renderer mode.
   * @param mediaCodecSelector A decoder selector. When {@link Flags#FLAG_UNIFIED_DECODER_RENDERER}
   *     is enabled, available extension decoders from {@link
   *     MediaCodecUtil#getExtensionDecoderInfos} are combined with this selector only when
   *     instantiating the default renderer.
   * @param enableDecoderFallback Whether to enable fallback to lower-priority decoders if decoder
   *     initialization fails. This may result in using a decoder that is slower/less efficient than
   *     the primary decoder.
   * @param eventHandler A handler associated with the main thread's looper.
   * @param eventListener An event listener.
   * @param allowedVideoJoiningTimeMs The maximum duration for which video renderers can attempt to
   *     seamlessly join an ongoing playback, in milliseconds.
   * @param out An array to which the built renderers should be appended.
   */
  protected void buildVideoRenderers(
      Context context,
      @ExtensionRendererMode int extensionRendererMode,
      MediaCodecSelector mediaCodecSelector,
      boolean enableDecoderFallback,
      Handler eventHandler,
      VideoRendererEventListener eventListener,
      long allowedVideoJoiningTimeMs,
      ArrayList<Renderer> out) {
    out.add(
        createMediaCodecVideoRenderer(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs));

    if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) {
      return;
    }
    int extensionRendererIndex = out.size();
    if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) {
      extensionRendererIndex--;
    }

    try {
      // LINT.IfChange
      Class<?> clazz = Class.forName("androidx.media3.decoder.vp9.LibvpxVideoRenderer");
      // Full class names used for media3 constructor args so the LINT rule triggers if any of them
      // move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Constructor<?> constructor =
          clazz.getConstructor(
              long.class,
              Handler.class,
              androidx.media3.exoplayer.video.VideoRendererEventListener.class,
              int.class);
      // LINT.ThenChange(../../../../../../proguard-rules.txt)
      Renderer renderer =
          (Renderer)
              constructor.newInstance(
                  allowedVideoJoiningTimeMs,
                  eventHandler,
                  eventListener,
                  MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY);
      out.add(extensionRendererIndex++, renderer);
      Log.i(TAG, "Loaded LibvpxVideoRenderer.");
    } catch (ClassNotFoundException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating VP9 extension", e);
    }

    if (!Flags.isEnabled(Flags.FLAG_UNIFIED_DECODER_RENDERER)) {
      try {
        // LINT.IfChange
        Class<?> clazz = Class.forName("androidx.media3.decoder.av1.Libdav1dVideoRenderer");
        // Full class names used for media3 constructor args so the LINT rule triggers if any of
        // them move.
        @SuppressWarnings("UnnecessarilyFullyQualified")
        Constructor<?> constructor =
            clazz.getConstructor(
                long.class,
                Handler.class,
                androidx.media3.exoplayer.video.VideoRendererEventListener.class,
                int.class);
        // LINT.ThenChange(../../../../../../proguard-rules.txt)
        Renderer renderer =
            (Renderer)
                constructor.newInstance(
                    allowedVideoJoiningTimeMs,
                    eventHandler,
                    eventListener,
                    MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY);
        out.add(extensionRendererIndex++, renderer);
        Log.i(TAG, "Loaded Libdav1dVideoRenderer.");
      } catch (ClassNotFoundException e) {
        // Expected if the app was built without the extension.
      } catch (Exception e) {
        // The extension is present, but instantiation failed.
        throw new IllegalStateException("Error instantiating AV1 extension", e);
      }
    }

    try {
      // LINT.IfChange
      Class<?> clazz =
          Class.forName("androidx.media3.decoder.ffmpeg.ExperimentalFfmpegVideoRenderer");
      // Full class names used for media3 constructor args so the LINT rule triggers if any of them
      // move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Constructor<?> constructor =
          clazz.getConstructor(
              long.class,
              Handler.class,
              androidx.media3.exoplayer.video.VideoRendererEventListener.class,
              int.class);
      // LINT.ThenChange(../../../../../../proguard-rules.txt)
      Renderer renderer =
          (Renderer)
              constructor.newInstance(
                  allowedVideoJoiningTimeMs,
                  eventHandler,
                  eventListener,
                  MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY);
      out.add(extensionRendererIndex++, renderer);
      Log.i(TAG, "Loaded FfmpegVideoRenderer.");
    } catch (ClassNotFoundException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating FFmpeg extension", e);
    }
  }

  /**
   * Builds audio renderers for use by the player.
   *
   * @param context The {@link Context} associated with the player.
   * @param extensionRendererMode The extension renderer mode.
   * @param mediaCodecSelector A decoder selector. When {@link Flags#FLAG_UNIFIED_DECODER_RENDERER}
   *     is enabled, available extension decoders from {@link
   *     MediaCodecUtil#getExtensionDecoderInfos} are combined with this selector only when
   *     instantiating the default renderer.
   * @param enableDecoderFallback Whether to enable fallback to lower-priority decoders if decoder
   *     initialization fails. This may result in using a decoder that is slower/less efficient than
   *     the primary decoder.
   * @param audioSink A sink to which the renderers will output.
   * @param eventHandler A handler to use when invoking event listeners and outputs.
   * @param eventListener An event listener.
   * @param out An array to which the built renderers should be appended.
   */
  protected void buildAudioRenderers(
      Context context,
      @ExtensionRendererMode int extensionRendererMode,
      MediaCodecSelector mediaCodecSelector,
      boolean enableDecoderFallback,
      AudioSink audioSink,
      Handler eventHandler,
      AudioRendererEventListener eventListener,
      ArrayList<Renderer> out) {
    MediaCodecAudioRenderer audioRenderer =
        new MediaCodecAudioRenderer(
            context,
            getCodecAdapterFactory(),
            resolveMediaCodecSelector(mediaCodecSelector, extensionRendererMode),
            enableDecoderFallback,
            eventHandler,
            eventListener,
            audioSink);
    out.add(audioRenderer);

    if (extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) {
      return;
    }
    int extensionRendererIndex = out.size();
    if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) {
      extensionRendererIndex--;
    }

    try {
      // LINT.IfChange
      Class<?> clazz = Class.forName("androidx.media3.decoder.midi.MidiRenderer");
      // Full class names used for media3 constructor args so the LINT rule triggers if any of them
      // move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Constructor<?> constructor =
          clazz.getConstructor(
              Context.class,
              Handler.class,
              androidx.media3.exoplayer.audio.AudioRendererEventListener.class,
              androidx.media3.exoplayer.audio.AudioSink.class);
      // LINT.ThenChange(../../../../../../proguard-rules.txt)
      Renderer renderer =
          (Renderer) constructor.newInstance(context, eventHandler, eventListener, audioSink);
      out.add(extensionRendererIndex++, renderer);
      Log.i(TAG, "Loaded MidiRenderer.");
    } catch (ClassNotFoundException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating MIDI extension", e);
    }

    try {
      boolean unifiedDecoderRenderer = Flags.isEnabled(Flags.FLAG_UNIFIED_DECODER_RENDERER);
      boolean shouldInstantiateOpusRenderer = !unifiedDecoderRenderer;
      if (unifiedDecoderRenderer) {
        // LINT.IfChange(libopus_audio_renderer)
        Class<?> opusLibraryClass = Class.forName("androidx.media3.decoder.opus.OpusLibrary");
        Method supportsCustomCryptoTypeMethod =
            opusLibraryClass.getMethod("supportsCustomCryptoType");
        // LINT.ThenChange(
        // ../../../../../../proguard-rules.txt,
        // ../../../../../../../decoder_opus/src/main/java/androidx/media3/decoder/opus/OpusLibrary.java:supports_custom_crypto_type)
        // supportsCustomCryptoType() is a static method, so passing a null receiver is safe.
        @SuppressWarnings("nullness:argument")
        boolean supportsCustomCryptoType =
            Objects.equals(supportsCustomCryptoTypeMethod.invoke(/* obj= */ null), true);
        shouldInstantiateOpusRenderer = supportsCustomCryptoType;
      }
      if (shouldInstantiateOpusRenderer) {
        // LINT.IfChange
        Class<?> clazz = Class.forName("androidx.media3.decoder.opus.LibopusAudioRenderer");
        // Full class names used for media3 constructor args so the LINT rule triggers if any of
        // them move.
        @SuppressWarnings("UnnecessarilyFullyQualified")
        Constructor<?> constructor =
            clazz.getConstructor(
                Handler.class,
                androidx.media3.exoplayer.audio.AudioRendererEventListener.class,
                androidx.media3.exoplayer.audio.AudioSink.class);
        // LINT.ThenChange(../../../../../../proguard-rules.txt)
        Renderer renderer =
            (Renderer) constructor.newInstance(eventHandler, eventListener, audioSink);
        if (unifiedDecoderRenderer && extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) {
          // Append after MediaCodecAudioRenderer so clear Opus still uses the unified pipeline
          // first, and LibopusAudioRenderer only handles custom CryptoType fallback.
          out.add(renderer);
        } else {
          out.add(extensionRendererIndex++, renderer);
        }
        Log.i(TAG, "Loaded LibopusAudioRenderer.");
      }
    } catch (ClassNotFoundException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating Opus extension", e);
    }

    try {
      // LINT.IfChange
      Class<?> clazz = Class.forName("androidx.media3.decoder.flac.LibflacAudioRenderer");
      // Full class names used for media3 constructor args so the LINT rule triggers if any of them
      // move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Constructor<?> constructor =
          clazz.getConstructor(
              Handler.class,
              androidx.media3.exoplayer.audio.AudioRendererEventListener.class,
              androidx.media3.exoplayer.audio.AudioSink.class);
      // LINT.ThenChange(../../../../../../proguard-rules.txt)
      Renderer renderer =
          (Renderer) constructor.newInstance(eventHandler, eventListener, audioSink);
      out.add(extensionRendererIndex++, renderer);
      Log.i(TAG, "Loaded LibflacAudioRenderer.");
    } catch (ClassNotFoundException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating FLAC extension", e);
    }

    try {
      // LINT.IfChange
      Class<?> clazz = Class.forName("androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer");
      // Full class names used for media3 constructor args so the LINT rule triggers if any of them
      // move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Constructor<?> constructor =
          clazz.getConstructor(
              Handler.class,
              androidx.media3.exoplayer.audio.AudioRendererEventListener.class,
              androidx.media3.exoplayer.audio.AudioSink.class);
      // LINT.ThenChange(../../../../../../proguard-rules.txt)
      Renderer renderer =
          (Renderer) constructor.newInstance(eventHandler, eventListener, audioSink);
      out.add(extensionRendererIndex++, renderer);
      Log.i(TAG, "Loaded FfmpegAudioRenderer.");
    } catch (ClassNotFoundException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating FFmpeg extension", e);
    }

    try {
      // LINT.IfChange
      Class<?> builderClass =
          Class.forName("androidx.media3.decoder.iamf.IamfAudioRenderer$Builder");
      // Full class names used for media3 constructor args so the LINT rule triggers if any move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Constructor<?> builderConstructor =
          builderClass.getConstructor(androidx.media3.exoplayer.audio.AudioSink.class);
      Object builder = builderConstructor.newInstance(audioSink);
      // Full class names used for media3 constructor args so the LINT rule triggers if any move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Class<?> audioRenderEventListenerClass =
          androidx.media3.exoplayer.audio.AudioRendererEventListener.class;
      builderClass
          .getMethod("setEventHandlerAndListener", Handler.class, audioRenderEventListenerClass)
          .invoke(builder, eventHandler, eventListener);
      Renderer renderer = (Renderer) builderClass.getMethod("build").invoke(builder);
      // LINT.ThenChange(../../../../../../proguard-rules.txt)
      checkNotNull(renderer);
      out.add(extensionRendererIndex++, renderer);
      Log.i(TAG, "Loaded IamfAudioRenderer.");
    } catch (ReflectiveOperationException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating IAMF extension", e);
    }

    try {
      // LINT.IfChange
      Class<?> clazz = Class.forName("androidx.media3.decoder.mpegh.MpeghAudioRenderer");
      // Full class names used for media3 constructor args so the LINT rule triggers if any of them
      // move.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      Constructor<?> constructor =
          clazz.getConstructor(
              Handler.class,
              androidx.media3.exoplayer.audio.AudioRendererEventListener.class,
              androidx.media3.exoplayer.audio.AudioSink.class);
      // LINT.ThenChange(../../../../../../proguard-rules.txt)
      Renderer renderer =
          (Renderer) constructor.newInstance(eventHandler, eventListener, audioSink);
      out.add(extensionRendererIndex++, renderer);
      Log.i(TAG, "Loaded MpeghAudioRenderer.");
    } catch (ClassNotFoundException e) {
      // Expected if the app was built without the extension.
    } catch (Exception e) {
      // The extension is present, but instantiation failed.
      throw new IllegalStateException("Error instantiating MPEG-H extension", e);
    }
  }

  /**
   * Builds text renderers for use by the player.
   *
   * @param context The {@link Context} associated with the player.
   * @param output An output for the renderers.
   * @param outputLooper The looper associated with the thread on which the output should be called.
   * @param extensionRendererMode The extension renderer mode.
   * @param out An array to which the built renderers should be appended.
   */
  protected void buildTextRenderers(
      Context context,
      TextOutput output,
      Looper outputLooper,
      @ExtensionRendererMode int extensionRendererMode,
      ArrayList<Renderer> out) {
    out.add(new TextRenderer(output, outputLooper));
  }

  /**
   * Builds metadata renderers for use by the player.
   *
   * @param context The {@link Context} associated with the player.
   * @param output An output for the renderers.
   * @param outputLooper The looper associated with the thread on which the output should be called.
   * @param extensionRendererMode The extension renderer mode.
   * @param out An array to which the built renderers should be appended.
   */
  protected void buildMetadataRenderers(
      Context context,
      MetadataOutput output,
      Looper outputLooper,
      @ExtensionRendererMode int extensionRendererMode,
      ArrayList<Renderer> out) {
    for (int i = 0; i < METADATA_RENDERER_COUNT; i++) {
      out.add(new MetadataRenderer(output, outputLooper));
    }
  }

  /**
   * Builds camera motion renderers for use by the player.
   *
   * @param context The {@link Context} associated with the player.
   * @param extensionRendererMode The extension renderer mode.
   * @param out An array to which the built renderers should be appended.
   */
  protected void buildCameraMotionRenderers(
      Context context, @ExtensionRendererMode int extensionRendererMode, ArrayList<Renderer> out) {
    out.add(new CameraMotionRenderer());
  }

  /**
   * @deprecated Override {@link #buildImageRenderers(Context, ArrayList)} instead.
   */
  @Deprecated
  protected void buildImageRenderers(ArrayList<Renderer> out) {
    out.add(new ImageRenderer(getImageDecoderFactory(context), /* imageOutput= */ null));
  }

  /**
   * Builds image renderers for use by the player.
   *
   * <p>The {@link ImageRenderer} is built with {@code ImageOutput} set to null and {@link
   * ImageDecoder.Factory} set to {@code ImageDecoder.Factory.DEFAULT} by default.
   *
   * @param context The {@link Context} associated with the player.
   * @param out An array to which the built renderers should be appended.
   */
  protected void buildImageRenderers(Context context, ArrayList<Renderer> out) {
    buildImageRenderers(out);
  }

  /**
   * Builds any miscellaneous renderers used by the player.
   *
   * @param context The {@link Context} associated with the player.
   * @param eventHandler A handler to use when invoking event listeners and outputs.
   * @param extensionRendererMode The extension renderer mode.
   * @param out An array to which the built renderers should be appended.
   */
  protected void buildMiscellaneousRenderers(
      Context context,
      Handler eventHandler,
      @ExtensionRendererMode int extensionRendererMode,
      ArrayList<Renderer> out) {
    // Do nothing.
  }

  /**
   * Builds an {@link AudioSink} to which the audio renderers will output.
   *
   * @param context The {@link Context} associated with the player.
   * @param enableFloatOutput Whether to enable use of floating point audio output, if available.
   * @param enableAudioOutputPlaybackParams Whether to enable setting playback speed via the {@link
   *     AudioOutput}, using {@link android.media.AudioTrack#setPlaybackParams(PlaybackParams)} by
   *     default, if supported. The {@link AudioOutput} speed adjustment is lower latency, but
   *     device-dependent, less reliable or may offer fewer available speeds.
   * @return The {@link AudioSink} to which the audio renderers will output. May be {@code null} if
   *     no audio renderers are required. If {@code null} is returned then {@link
   *     #buildAudioRenderers} will not be called.
   */
  protected @Nullable AudioSink buildAudioSink(
      Context context, boolean enableFloatOutput, boolean enableAudioOutputPlaybackParams) {
    return new DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
        .build();
  }

  @Override
  public @Nullable Renderer createSecondaryRenderer(
      Renderer renderer,
      Handler eventHandler,
      VideoRendererEventListener videoRendererEventListener,
      AudioRendererEventListener audioRendererEventListener,
      TextOutput textRendererOutput,
      MetadataOutput metadataRendererOutput) {
    if (renderer.getTrackType() == C.TRACK_TYPE_VIDEO) {
      return buildSecondaryVideoRenderer(
          renderer,
          context,
          extensionRendererMode,
          mediaCodecSelector,
          enableDecoderFallback,
          eventHandler,
          videoRendererEventListener,
          allowedVideoJoiningTimeMs);
    }
    return null;
  }

  /**
   * Builds a secondary video renderer for an {@link ExoPlayer} instance to use for pre-warming.
   *
   * <p>The created secondary video {@code Renderer} should match its primary {@link Renderer} in
   * reported track type support and {@link RendererCapabilities}.
   *
   * <p>If {@link #buildVideoRenderers} is overridden to provide custom video renderers, then this
   * method must also be overridden to supply corresponding custom secondary video renderers.
   *
   * @param renderer The primary {@link Renderer} for which to create the secondary.
   * @param context The {@link Context} associated with the player.
   * @param extensionRendererMode The extension renderer mode.
   * @param mediaCodecSelector A decoder selector. When {@link Flags#FLAG_UNIFIED_DECODER_RENDERER}
   *     is enabled, available extension decoders from {@link
   *     MediaCodecUtil#getExtensionDecoderInfos} are combined with this selector only when
   *     instantiating the default renderer.
   * @param enableDecoderFallback Whether to enable fallback to lower-priority decoders if decoder
   *     initialization fails. This may result in using a decoder that is slower/less efficient than
   *     the primary decoder.
   * @param eventHandler A handler associated with the main thread's looper.
   * @param eventListener An event listener.
   * @param allowedVideoJoiningTimeMs The maximum duration for which video renderers can attempt to
   *     seamlessly join an ongoing playback, in milliseconds.
   * @return The created secondary {@link Renderer renderer instance}.
   */
  protected @Nullable Renderer buildSecondaryVideoRenderer(
      Renderer renderer,
      Context context,
      @ExtensionRendererMode int extensionRendererMode,
      MediaCodecSelector mediaCodecSelector,
      boolean enableDecoderFallback,
      Handler eventHandler,
      VideoRendererEventListener eventListener,
      long allowedVideoJoiningTimeMs) {
    if (enableMediaCodecVideoRendererPrewarming
        && renderer.getClass() == MediaCodecVideoRenderer.class) {
      return createMediaCodecVideoRenderer(
          context,
          extensionRendererMode,
          mediaCodecSelector,
          enableDecoderFallback,
          eventHandler,
          eventListener,
          allowedVideoJoiningTimeMs);
    }
    return null;
  }

  /**
   * Returns the {@link MediaCodecAdapter.Factory} that will be used when creating {@link
   * androidx.media3.exoplayer.mediacodec.MediaCodecRenderer} instances.
   *
   * <p>Note: {@link #forceEnableMediaCodecAsynchronousQueueing()}, {@link
   * #forceDisableMediaCodecAsynchronousQueueing()}, {@link
   * #experimentalSetMediaCodecAsyncCryptoFlagEnabled(boolean)}, and {@link
   * #setExtensionAdapterFactory(String, MediaCodecAdapter.Factory)} mutate the default factory
   * returned by this method; subclasses overriding this method without delegating to {@code
   * super.getCodecAdapterFactory()} will bypass those settings, and custom factories that do not
   * delegate to {@link DefaultMediaCodecAdapterFactory} must handle extension decoders themselves
   * when {@link Flags#FLAG_UNIFIED_DECODER_RENDERER} is enabled. Custom decorators wrapping the
   * returned adapters should extend {@link ForwardingMediaCodecAdapter}; note that decorators
   * around extension codec adapters do not intercept {@link MediaCodecAdapter#getInputBuffer},
   * {@link MediaCodecAdapter#setOutputSurface}, or {@link MediaCodecAdapter#detachOutputSurface}.
   */
  protected MediaCodecAdapter.Factory getCodecAdapterFactory() {
    return codecAdapterFactory;
  }

  /** Returns the {@link ImageDecoder.Factory} used to build the image renderer. */
  @ForOverride
  protected ImageDecoder.Factory getImageDecoderFactory(Context context) {
    return new BitmapFactoryImageDecoder.Factory(context);
  }

  private MediaCodecVideoRenderer createMediaCodecVideoRenderer(
      Context context,
      @ExtensionRendererMode int extensionRendererMode,
      MediaCodecSelector mediaCodecSelector,
      boolean enableDecoderFallback,
      Handler eventHandler,
      VideoRendererEventListener eventListener,
      long allowedVideoJoiningTimeMs) {
    MediaCodecVideoRenderer.Builder builder =
        new MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(getCodecAdapterFactory())
            .setMediaCodecSelector(
                resolveMediaCodecSelector(mediaCodecSelector, extensionRendererMode))
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
            .experimentalSetLateThresholdToDropDecoderInputUs(lateThresholdToDropDecoderInputUs)
            .setEarlySchedulingThresholdUs(videoRendererEarlySchedulingThresholdUs);
    return builder.build();
  }

  private static MediaCodecSelector resolveMediaCodecSelector(
      MediaCodecSelector mediaCodecSelector, @ExtensionRendererMode int extensionRendererMode) {
    if (!Flags.isEnabled(Flags.FLAG_UNIFIED_DECODER_RENDERER)
        || extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) {
      return mediaCodecSelector;
    }
    boolean preferExtensionDecoders = extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER;
    return (mimeType, requiresSecureDecoder, requiresTunnelingDecoder) -> {
      List<MediaCodecInfo> baseDecoders =
          mediaCodecSelector.getDecoderInfos(
              mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
      List<MediaCodecInfo> extensionDecoders =
          MediaCodecUtil.getExtensionDecoderInfos(
              mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
      if (extensionDecoders.isEmpty()) {
        return baseDecoders;
      }
      // TODO: b/562381449 - Consider sorting software extension decoders ahead of hardware decoders
      // when MediaCodecSelector.PREFER_SOFTWARE is used.
      ImmutableList.Builder<MediaCodecInfo> combined =
          ImmutableList.builderWithExpectedSize(baseDecoders.size() + extensionDecoders.size());
      if (!preferExtensionDecoders) {
        combined.addAll(baseDecoders);
      }
      for (int i = 0; i < extensionDecoders.size(); i++) {
        MediaCodecInfo extensionDecoder = extensionDecoders.get(i);
        if (!containsCodecWithName(baseDecoders, extensionDecoder.name)) {
          combined.add(extensionDecoder);
        }
      }
      if (preferExtensionDecoders) {
        combined.addAll(baseDecoders);
      }
      return combined.build();
    };
  }

  private static boolean containsCodecWithName(List<MediaCodecInfo> decoders, String codecName) {
    for (int i = 0; i < decoders.size(); i++) {
      if (decoders.get(i).name.equals(codecName)) {
        return true;
      }
    }
    return false;
  }
}
