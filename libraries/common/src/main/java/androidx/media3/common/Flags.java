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
package androidx.media3.common;

import static com.google.common.base.Preconditions.checkArgument;
import static java.lang.annotation.ElementType.TYPE_USE;

import android.util.SparseBooleanArray;
import android.view.SurfaceControl;
import android.view.SurfaceView;
import androidx.annotation.IntDef;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Arrays;
import org.checkerframework.dataflow.qual.Pure;

/**
 * Central registry for Media3 experimental feature flags.
 *
 * <p>This class provides a mechanism to control experimental features in Media3 via global canary
 * mode and individual flag overrides, enabling safe, gradual rollout of new library behaviors.
 *
 * <p><b>Canary mode</b>
 *
 * <p>Canary mode is enabled by default. Only flags that are considered safe for production usage
 * are included in canary mode. When canary mode is disabled, these flags are inactive.
 *
 * <p><b>Individual overrides</b>
 *
 * <p>Individual flags can be explicitly {@linkplain #enableFlag enabled} or {@linkplain
 * #disableFlag disabled}, regardless of the canary mode state. An explicit override always takes
 * precedence over the canary mode default.
 *
 * <p><b>Threading</b>
 *
 * <p>Flag configuration must be done on the application thread before creating any Media3
 * components (e.g., {@code ExoPlayer}, {@code Transformer}). Flag queries from other threads (e.g.,
 * the playback thread) rely on happens-before relationships established by {@link Thread#start()}
 * and {@link android.os.Handler} message posting during component setup.
 *
 * <p><b>Testing</b>
 *
 * <p>In unit tests, {@code androidx.media3.test.utils.Media3FlagsRule} is the preferred way to
 * manage flag states and automatically reset all flag overrides and canary mode after each test.
 */
@UnstableApi
public final class Flags {

  // ---------------------------------------------------------------------------------------------
  // Adding a new flag:
  // 1. Allocate the next flag ID from NEXT_FLAG_ID and increment NEXT_FLAG_ID by 1.
  // 2. Declare the public static final int constant, annotate with @ExperimentalApi, and add a
  //    TODO with a tracking issue to remove it (including earliest cleanup date if in canary mode).
  // 3. Add the flag to the @Flag @IntDef list and update its javadoc.
  // 4. Decide on the initial lifecycle stage (see Flag Lifecycle and Evolution below).
  //
  // Flag Lifecycle and Evolution:
  //
  // Feature flags in Media3 follow a defined progression through their development lifecycle:
  //
  // 1. Initial Development or Experiments (Statically Disabled):
  //    - When a new flag is introduced for an in-development feature or for experimental
  //      validation, register it in STATIC_FLAG_STATES with `false`.
  //    - This ensures the feature is inactive by default in production and excluded from canary
  //      mode rollout until implementation and validation are complete.
  //    - The feature can be tested via explicit `Flags.enableFlag(...)` in targeted unit tests or
  //      experiments.
  //    - This step is optional and can be skipped for flags that are ready for general rollout
  //      immediately.
  //
  // 2. Canary Rollout (Dynamic Flag):
  //    - When ready for general rollout, remove the flag from STATIC_FLAG_STATES so it is enabled
  //      by default in canary mode and disabled when canary mode is turned off.
  //    - Keep in canary mode for at least 2 months and at least 2 weeks after the next stable
  //      Media3 release that includes the flag in canary mode (the next release whose beta01
  //      branch has not yet been cut, unless cherry-picked). Note the earliest cleanup date in
  //      the TODO (e.g. `(earliest cleanup: 2026-11-24)`).
  //
  // 3. Fallback Mechanism (Statically Enabled, Optional):
  //    - If an opt-out mechanism is temporarily desired after graduating from canary mode,
  //      register the flag in STATIC_FLAG_STATES with `true`.
  //    - The feature remains active even if canary mode is turned off, while still allowing an
  //      opt-out fallback via `Flags.disableFlag(...)` if needed.
  //    - This step is optional and many simple changes can skip it entirely.
  //
  // 4. Permanent Cleanup:
  //    - Once the feature is permanently enabled and the fallback is no longer needed, remove the
  //      flag constant, its @IntDef entry, its STATIC_FLAG_STATES entry, and all conditional code
  //      branches guarding the feature.
  //    - Features requiring permanent configuration should add a dedicated API rather than using
  //      Flags in the long term.
  // ---------------------------------------------------------------------------------------------

  /**
   * Flags for experimental features in Media3.
   *
   * <p>Possible flag values are:
   *
   * <ul>
   *   <li>{@link #FLAG_PER_STREAM_MEDIA_PROGRESSION}
   *   <li>{@link #FLAG_PROCESSED_STREAM_CHANGED_AT_START}
   *   <li>{@link #FLAG_DYNAMIC_SCHEDULING}
   *   <li>{@link #FLAG_ENABLE_STUCK_PLAYING_DETECTION}
   *   <li>{@link #FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD}
   *   <li>{@link #FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY}
   *   <li>{@link #FLAG_VIDEO_RENDERER_DURATION_TO_PROGRESS}
   *   <li>{@link #FLAG_ENFORCE_PARSABLE_BYTE_ARRAY_LIMIT}
   *   <li>{@link #FLAG_PARSE_DASH_ALTERNATIVE_MPD_EVENTS}
   *   <li>{@link #FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE}
   *   <li>{@link #FLAG_PLAY_PAUSE_AUDIO_TRACK_ON_INIT}
   *   <li>{@link #FLAG_IMAGE_READER_PLACEHOLDER_SURFACE}
   *   <li>{@link #FLAG_ENABLE_OGG_OPUS_IN_PLACE_PACKETIZATION}
   *   <li>{@link #FLAG_PAUSE_PROGRESSIVE_LOADER_ON_PREPARATION_READY}
   *   <li>{@link #FLAG_TEXT_RENDERER_DURATION_TO_PROGRESS}
   *   <li>{@link #FLAG_APPLY_USER_CAPTION_STYLE_IF_CAPTIONS_DISABLED}
   *   <li>{@link #FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS}
   *   <li>{@link #FLAG_IGNORE_SHORT_MP4_MDHD_DURATION}
   *   <li>{@link #FLAG_WAKE_UP_RENDERER_ON_MEDIACODEC_ERROR}
   *   <li>{@link #FLAG_ENABLE_PCM_AUDIO_OFFLOAD}
   *   <li>{@link #FLAG_UNIFIED_DECODER_RENDERER}
   *   <li>{@link #FLAG_USE_MP3_ID3_TLEN_DURATION}
   *   <li>{@link #FLAG_AVOID_OVERLAPPING_SUBTITLE_CUES}
   *   <li>{@link #FLAG_DETECT_HEADERLESS_VBR_MP3}
   *   <li>{@link #FLAG_PREFER_DOLBY_VISION_BASE_LAYER_DECODER_IN_TRANSFORMER}
   *   <li>{@link #FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE}
   *   <li>{@link #FLAG_UPDATE_CONCATENATED_INITIAL_PERIOD_OFFSET}
   *   <li>{@link #FLAG_RELEASE_ANALYTICS_COLLECTOR_EVENT_TIMES}
   *   <li>{@link #FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION}
   *   <li>{@link #FLAG_MATCH_DASH_PERIODS_BY_ID}
   *   <li>{@link #FLAG_STOP_PREEMPTED_PRELOADING}
   *   <li>{@link #FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING}
   *   <li>{@link #FLAG_CLEAR_PRELOAD_PERIOD_ON_DOWNGRADE}
   *   <li>{@link #FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING}
   *   <li>{@link #FLAG_LAZY_ACCUMULATED_SAMPLE_SIZES}
   *   <li>{@link #FLAG_LIMIT_PLAYLIST_PRELOAD_BUFFER_BYTES}
   *   <li>{@link #FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP}
   *   <li>{@link #FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER}
   *   <li>{@link #FLAG_REUSE_PERMANENT_REDIRECTED_URI}
   *   <li>{@link #FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS}
   *   <li>{@link #FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE}
   * </ul>
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef(
      open = true,
      value = {
        FLAG_PER_STREAM_MEDIA_PROGRESSION,
        FLAG_PROCESSED_STREAM_CHANGED_AT_START,
        FLAG_DYNAMIC_SCHEDULING,
        FLAG_ENABLE_STUCK_PLAYING_DETECTION,
        FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD,
        FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY,
        FLAG_VIDEO_RENDERER_DURATION_TO_PROGRESS,
        FLAG_ENFORCE_PARSABLE_BYTE_ARRAY_LIMIT,
        FLAG_PARSE_DASH_ALTERNATIVE_MPD_EVENTS,
        FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE,
        FLAG_PLAY_PAUSE_AUDIO_TRACK_ON_INIT,
        FLAG_IMAGE_READER_PLACEHOLDER_SURFACE,
        FLAG_ENABLE_OGG_OPUS_IN_PLACE_PACKETIZATION,
        FLAG_PAUSE_PROGRESSIVE_LOADER_ON_PREPARATION_READY,
        FLAG_TEXT_RENDERER_DURATION_TO_PROGRESS,
        FLAG_APPLY_USER_CAPTION_STYLE_IF_CAPTIONS_DISABLED,
        FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS,
        FLAG_IGNORE_SHORT_MP4_MDHD_DURATION,
        FLAG_WAKE_UP_RENDERER_ON_MEDIACODEC_ERROR,
        FLAG_ENABLE_PCM_AUDIO_OFFLOAD,
        FLAG_UNIFIED_DECODER_RENDERER,
        FLAG_USE_MP3_ID3_TLEN_DURATION,
        FLAG_AVOID_OVERLAPPING_SUBTITLE_CUES,
        FLAG_DETECT_HEADERLESS_VBR_MP3,
        FLAG_PREFER_DOLBY_VISION_BASE_LAYER_DECODER_IN_TRANSFORMER,
        FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE,
        FLAG_UPDATE_CONCATENATED_INITIAL_PERIOD_OFFSET,
        FLAG_RELEASE_ANALYTICS_COLLECTOR_EVENT_TIMES,
        FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION,
        FLAG_MATCH_DASH_PERIODS_BY_ID,
        FLAG_STOP_PREEMPTED_PRELOADING,
        FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING,
        FLAG_CLEAR_PRELOAD_PERIOD_ON_DOWNGRADE,
        FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING,
        FLAG_LAZY_ACCUMULATED_SAMPLE_SIZES,
        FLAG_LIMIT_PLAYLIST_PRELOAD_BUFFER_BYTES,
        FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP,
        FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER,
        FLAG_REUSE_PERMANENT_REDIRECTED_URI,
        FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS,
        FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE,
      })
  public @interface Flag {}

  /**
   * Flag to enable per-stream media progression in ExoPlayer.
   *
   * <p>When enabled, ExoPlayer may advance processing on a per-stream basis, potentially starting
   * to process the next item in the playlist before finishing the current one. This can reduce
   * startup latency between media items.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO: b/510217604 - Remove this flag.
  public static final int FLAG_PER_STREAM_MEDIA_PROGRESSION = 1;

  /**
   * Flag to enable invoking {@code MediaCodecRenderer.onProcessedStreamChange()} on the first
   * stream.
   *
   * <p>When enabled, {@code onProcessedStreamChange()} is invoked starting from the first stream.
   * When disabled (the default), it is invoked from the second stream onwards.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO: b/470373575 - Remove this flag.
  public static final int FLAG_PROCESSED_STREAM_CHANGED_AT_START = 2;

  /**
   * Flag to enable dynamic scheduling in ExoPlayer.
   *
   * <p>When enabled, ExoPlayer uses dynamic scheduling for its playback loop.
   *
   * <p>This flag is statically enabled and defaults to {@code true}.
   */
  @ExperimentalApi // TODO: b/500985770 - Remove this flag.
  public static final int FLAG_DYNAMIC_SCHEDULING = 3;

  /**
   * Flag to enable stuck playing detection in ExoPlayer.
   *
   * <p>When enabled, ExoPlayer detects when playback is stuck without making progress or without
   * ending, and triggers a playback error.
   */
  @ExperimentalApi // TODO: b/443074686 - Remove this flag.
  public static final int FLAG_ENABLE_STUCK_PLAYING_DETECTION = 4;

  /**
   * Flag to enable delegating end-position clipping to {@code MediaPeriod} instances in ExoPlayer.
   *
   * <p>When enabled, clipping of the end position is delegated to the wrapped {@code MediaPeriod}
   * rather than being handled at the media source level.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO: b/474538573 - Remove this flag.
  public static final int FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD = 5;

  /**
   * Flag to enable passing {@link android.media.MediaCodec#BUFFER_FLAG_DECODE_ONLY} to {@link
   * android.media.MediaCodec} on API 34+.
   *
   * <p>When enabled on API 34+, buffers before the start time in non-tunneling mode are queued with
   * {@code BUFFER_FLAG_DECODE_ONLY} rather than being dropped after decoding.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO: b/470367414 - Remove this flag.
  public static final int FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY = 6;

  /**
   * Flag to enable calculating duration-to-progress based on next output buffer presentation time
   * in {@code MediaCodecVideoRenderer}.
   *
   * <p>When enabled along with {@link #FLAG_DYNAMIC_SCHEDULING}, {@code MediaCodecVideoRenderer}
   * returns duration-to-progress aligned with when its next output buffer can be rendered when in
   * asynchronous mode.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO: b/369523131 - Remove this flag.
  public static final int FLAG_VIDEO_RENDERER_DURATION_TO_PROGRESS = 7;

  /**
   * Flag to enable enforcing that read and peek methods in {@link ParsableByteArray} do not read
   * beyond {@link ParsableByteArray#limit()}.
   *
   * <p>When enabled, reading or peeking beyond the limit throws an {@link
   * IndexOutOfBoundsException} (or {@link java.nio.BufferOverflowException}) even if the read is
   * within the bounds of the underlying byte array.
   */
  @ExperimentalApi // TODO(b/147657250): Remove this flag (earliest cleanup: 2026-12-23).
  public static final int FLAG_ENFORCE_PARSABLE_BYTE_ARRAY_LIMIT = 8;

  /**
   * Flag to skip calling {@link android.media.AudioTrack#flush()} before {@link
   * android.media.AudioTrack#release()} on API 29+.
   *
   * <p>When enabled on API 29+, {@code AudioTrackAudioOutput} releases the underlying {@link
   * android.media.AudioTrack} without calling {@code flush()} first.
   */
  @ExperimentalApi // TODO(b/567523724): Remove this flag (earliest cleanup: 2026-12-23).
  public static final int FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE = 9;

  /**
   * Flag to enable calling {@link android.media.AudioTrack#play()} and {@link
   * android.media.AudioTrack#pause()} immediately after creating an {@link
   * android.media.AudioTrack}.
   *
   * <p>When enabled, calling {@code play()} and {@code pause()} at initialization time triggers
   * internal {@link android.media.AudioTrack} initialization to reduce startup latency on the first
   * actual playback.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO: b/245057757 - Remove this flag.
  public static final int FLAG_PLAY_PAUSE_AUDIO_TRACK_ON_INIT = 10;

  /**
   * Flag to enable parsing DASH Alternative MPD events into {@code Period.alternativeMpdEvents} in
   * {@code DashManifestParser}.
   *
   * <p>When enabled, {@code DashManifestParser} parses Alternative MPD {@code EventStream}s into
   * both {@code Period.eventStreams} and {@code Period.alternativeMpdEvents}. When disabled, only
   * {@code Period.eventStreams} is populated using standard {@code EventStream} parsing.
   */
  @ExperimentalApi // TODO(b/564892081): Remove this flag (earliest cleanup: 2026-12-23).
  public static final int FLAG_PARSE_DASH_ALTERNATIVE_MPD_EVENTS = 11;

  /**
   * Flag to back {@code PlaceholderSurfaceInterface} with an {@link android.media.ImageReader}
   * instead of an EGL context and a {@link android.graphics.SurfaceTexture} on API 29+.
   *
   * <p>When enabled, creating a placeholder surface does not create an EGL display, context, GL
   * texture or dedicated thread, which reduces the memory footprint of a video renderer without an
   * output surface (for example, during background or audio-only playback).
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO(b/573961294): Remove this flag.
  public static final int FLAG_IMAGE_READER_PLACEHOLDER_SURFACE = 12;

  /**
   * Flag to enable in-place buffer manipulation in {@code OggOpusAudioPacketizer}.
   *
   * <p>When enabled, {@code OggOpusAudioPacketizer} writes Ogg page headers directly into the input
   * buffer instead of allocating an intermediate output buffer.
   */
  @ExperimentalApi // TODO(b/577053786): Remove this flag (earliest cleanup: 2027-01-02).
  public static final int FLAG_ENABLE_OGG_OPUS_IN_PLACE_PACKETIZATION = 13;

  /**
   * Flag to pause {@code ProgressiveMediaPeriod} loading on the loader thread as soon as tracks,
   * seek map, and upstream track formats required for preparation are ready.
   */
  @ExperimentalApi // TODO(b/577057587): Remove this flag (earliest cleanup: 2027-01-10).
  public static final int FLAG_PAUSE_PROGRESSIVE_LOADER_ON_PREPARATION_READY = 14;

  /**
   * Flag to enable calculating duration-to-progress in {@code TextRenderer}.
   *
   * <p>When enabled along with {@link #FLAG_DYNAMIC_SCHEDULING}, {@code TextRenderer} returns
   * duration-to-progress aligned with upcoming cue changes or when its next {@code CuesWithTiming}
   * sample can be read.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO(b/582719426): Remove this flag.
  public static final int FLAG_TEXT_RENDERER_DURATION_TO_PROGRESS = 15;

  /**
   * Flag to apply the user's {@link android.view.accessibility.CaptioningManager} caption style and
   * font scale in {@code SubtitleView} even if {@link
   * android.view.accessibility.CaptioningManager#isEnabled()} is false.
   *
   * <p>When this flag is enabled, {@code SubtitleView.setUserDefaultStyle()} and {@code
   * SubtitleView.setUserDefaultTextSize()} apply the user's caption preferences whenever {@code
   * CaptioningManager} is available. When this flag is disabled, they only apply them if the system
   * "Show captions" setting is on, and use the default style and font scale otherwise.
   */
  @ExperimentalApi // TODO(b/580239399): Remove this flag (earliest cleanup: 2027-01-11).
  public static final int FLAG_APPLY_USER_CAPTION_STYLE_IF_CAPTIONS_DISABLED = 16;

  /**
   * Flag to enable calculating duration-to-progress in {@code MetadataRenderer}.
   *
   * <p>When enabled along with {@link #FLAG_DYNAMIC_SCHEDULING}, {@code MetadataRenderer} returns
   * duration-to-progress aligned with when its next metadata sample can be read or output.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO(b/584185894): Remove this flag.
  public static final int FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS = 17;

  /**
   * Flag to ignore an MP4 {@code mdhd} duration that is shorter than the {@code tkhd} duration by
   * more than one movie-timescale tick.
   *
   * <p>When enabled, {@code Mp4Extractor} and {@code FragmentedMp4Extractor} fall back to the
   * {@code tkhd} track duration when an unedited track's {@code mdhd} duration is shorter than
   * {@code tkhd} by more than one {@code mvhd} timescale tick.
   */
  @ExperimentalApi // TODO(b/582815028): Remove this flag (earliest cleanup: 2027-01-12).
  public static final int FLAG_IGNORE_SHORT_MP4_MDHD_DURATION = 18;

  /**
   * Flag to immediately wake up {@code MediaCodecRenderer} when the underlying {@link
   * android.media.MediaCodec} reports an asynchronous error.
   *
   * <p>When enabled, asynchronous {@link android.media.MediaCodec.Callback#onError} and {@link
   * android.media.MediaCodec.Callback#onCryptoError} callbacks and asynchronous input buffer
   * queueing errors wake up the playback loop and surface pending codec errors on the next {@code
   * render()} call even if an output buffer is already held while paused.
   */
  @ExperimentalApi // TODO(b/573657512): Remove this flag (earliest cleanup: 2027-01-16).
  public static final int FLAG_WAKE_UP_RENDERER_ON_MEDIACODEC_ERROR = 19;

  /**
   * Flag to enable PCM audio offload in ExoPlayer.
   *
   * <p>When enabled, ExoPlayer detects and advertises PCM audio offload support via {@code
   * RendererCapabilities.AUDIO_OFFLOAD_PCM_SUPPORTED} and plays supported PCM audio through an
   * offloaded {@link android.media.AudioTrack} when track selection prefers PCM offload via {@link
   * TrackSelectionParameters.AudioOffloadPreferences}.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO(b/567859445): Remove this flag.
  public static final int FLAG_ENABLE_PCM_AUDIO_OFFLOAD = 20;

  /**
   * Flag to enable the unified decoder renderer architecture in ExoPlayer.
   *
   * <p>When enabled, extension decoders (such as Dav1d, VP9, FFmpeg) are unified under {@code
   * MediaCodecVideoRenderer} and {@code MediaCodecAudioRenderer} via {@code ExtensionCodecAdapter}
   * rather than instantiated as separate {@code Renderer} instances.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO(b/594633404): Remove this flag.
  public static final int FLAG_UNIFIED_DECODER_RENDERER = 21;

  /**
   * Flag to use ID3 {@code TLEN} (or ID3v2.2 {@code TLE}) duration metadata in {@code Mp3Extractor}
   * when no seek-frame duration is available.
   *
   * <p>When enabled, {@code Mp3Extractor} parses {@code TLEN}/{@code TLE} frames even when {@code
   * FLAG_DISABLE_ID3_METADATA} is set, and uses valid positive values as the initial duration when
   * constant-bitrate assumptions are not used (including when falling back to index seeking or
   * constant-bitrate seeking) or when the stream length is unknown. When disabled, {@code
   * TLEN}/{@code TLE} is only used for {@code MLLT} seek metadata.
   */
  @ExperimentalApi // TODO(b/590116371): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_USE_MP3_ID3_TLEN_DURATION = 22;

  /**
   * Flag to avoid overlapping text cues in {@code SubtitleView} canvas output.
   *
   * <p>When enabled, {@code CanvasSubtitleOutput} resolves vertical bounding-box overlaps for text
   * cues positioned with {@link androidx.media3.common.text.Cue#DIMEN_UNSET} or {@link
   * androidx.media3.common.text.Cue#LINE_TYPE_NUMBER}, stacking simultaneous cues in document
   * order (first cue on top), and WebVTT cues with the same start time and no explicit line are
   * also stacked in document order. When disabled, each cue is drawn independently at its original
   * position.
   */
  @ExperimentalApi // TODO(b/590831385): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_AVOID_OVERLAPPING_SUBTITLE_CUES = 23;

  /**
   * Flag to detect variable-bitrate MP3 streams without VBR headers in {@code Mp3Extractor} by
   * inspecting initial audio frame headers.
   *
   * <p>When enabled, {@code Mp3Extractor} peeks initial audio frames (up to a bounded byte limit)
   * and treats streams with differing frame bitrates as variable bitrate instead of assuming a
   * constant bitrate. When disabled, headerless streams are assumed to have a constant bitrate
   * unless {@code Mp3Extractor.FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION} is set.
   */
  @ExperimentalApi // TODO(b/592106140): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_DETECT_HEADERLESS_VBR_MP3 = 24;

  /**
   * Flag to prefer hardware base-layer decoders (such as HEVC Main10 for Profile 8 or AVC High for
   * Profile 9) over {@code video/dolby-vision} decoders in {@code Transformer}.
   *
   * <p>When enabled, {@code DefaultDecoderFactory} prefers hardware-accelerated base-layer decoders
   * for unconditionally single-layer, backward-compatible Dolby Vision profiles (Profile 8 and
   * Profile 9), while retaining {@code video/dolby-vision} decoders for fallback and other
   * profiles.
   */
  @ExperimentalApi // TODO(b/592165693): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_PREFER_DOLBY_VISION_BASE_LAYER_DECODER_IN_TRANSFORMER = 25;

  /**
   * Flag to keep video joining catch-up active in {@code VideoFrameReleaseControl} after {@code
   * allowedJoiningTimeMs} expires.
   *
   * <p>When enabled, if no caught-up video frame is released before the joining deadline elapses,
   * {@code VideoFrameReleaseControl} stays in buffering and discards late frames until an on-time
   * frame arrives instead of immediately force-releasing a stale first frame.
   */
  @ExperimentalApi // TODO(b/588395813): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE = 26;

  /**
   * Flag to update the initial first-period offset in {@code ConcatenatingMediaSource2} when an
   * unprepared non-first child source delivers its first timeline.
   *
   * <p>When enabled, {@code ConcatenatingMediaSource2} synchronously updates the recorded offset
   * and any active deferred {@code TimeOffsetMediaPeriod} instances on the first child timeline
   * refresh, avoiding an {@link IllegalArgumentException} when a delayed non-first source has a
   * non-zero first-period offset (for example, a clipped {@code MediaSource}).
   */
  @ExperimentalApi // TODO(b/590911970): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_UPDATE_CONCATENATED_INITIAL_PERIOD_OFFSET = 27;

  /**
   * Flag to release {@code DefaultAnalyticsCollector} event times once all listeners have been
   * notified with {@code AnalyticsListener#onEvents}.
   *
   * <p>When enabled, {@code DefaultAnalyticsCollector} clears retained {@code EventTime} entries
   * when no listener events are pending (and on release) and skips storing flagless events.
   */
  @ExperimentalApi // TODO(b/594693717): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_RELEASE_ANALYTICS_COLLECTOR_EVENT_TIMES = 28;

  /**
   * Flag to skip zlib decompression in {@code PgsParser} and {@code VobsubParser}.
   *
   * <p>When enabled, {@code PgsParser} and {@code VobsubParser} expect uncompressed elementary
   * subtitle payloads (as emitted by {@code MatroskaExtractor}, {@code Mp4Extractor}, and {@code
   * FragmentedMp4Extractor}) and do not attempt zlib inflation via {@link Util#maybeInflate}. When
   * disabled, zlib-compressed inputs are still inflated before parsing.
   */
  @ExperimentalApi // TODO(b/595571484): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION = 29;

  /**
   * Flag to match periods across DASH manifest updates by unique period ID in {@code
   * DashMediaSource}.
   *
   * <p>When enabled, {@code DashMediaSource} matches periods across manifest refreshes using unique
   * non-empty period IDs (falling back to period start times when IDs are absent, duplicated, or
   * inconsistent across overlapping periods) and treats dynamic manifests that prepend previously
   * evicted periods as stale. When disabled, periods are matched strictly by period start time.
   */
  @ExperimentalApi // TODO(b/592638435): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_MATCH_DASH_PERIODS_BY_ID = 30;

  /**
   * Flag to stop active preloading or pre-caching on a preempted media source during {@code
   * BasePreloadManager.invalidate()}.
   *
   * <p>When enabled, {@code DefaultPreloadManager} stops the previously active {@code
   * PreloadMediaSource} and {@code PreCacheHelper} when {@code invalidate()} preempts it with a
   * higher-priority item, while preserving any already-preloaded data. When disabled, preempted
   * sources are not explicitly stopped during {@code invalidate()}.
   */
  @ExperimentalApi // TODO(b/582297652): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_STOP_PREEMPTED_PRELOADING = 31;

  /**
   * Flag to limit audio becoming noisy handling in {@link
   * androidx.media3.common.audio.AudioBecomingNoisyManager} to active audible playback.
   *
   * <p>When enabled, {@link androidx.media3.common.audio.AudioBecomingNoisyManager} (when
   * constructed with a {@link Player}) only registers for and handles {@link
   * android.media.AudioManager#ACTION_AUDIO_BECOMING_NOISY} while {@code playWhenReady} is {@code
   * true}, the playback state is {@link Player#STATE_READY} or {@link Player#STATE_BUFFERING}, the
   * player volume is greater than {@code 0}, audio is not disabled in {@link
   * TrackSelectionParameters#disabledTrackTypes}, and an audio track is selected (assuming audio is
   * present initially before tracks load, and carrying over the previous audio track state across
   * {@link Tracks#EMPTY} transitions). When disabled, handling stays active whenever enabled via
   * {@link androidx.media3.common.audio.AudioBecomingNoisyManager#setEnabled(boolean)}.
   */
  @ExperimentalApi // TODO(b/449706805): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING = 32;

  /**
   * Flag to clear a loaded {@code PreloadMediaPeriod} in {@code DefaultPreloadManager} when its
   * target preload status downgrades to {@code PreloadStatus.STAGE_TRACKS_SELECTED}.
   *
   * <p>When enabled, {@code DefaultPreloadManager} clears the {@code PreloadMediaPeriod} before
   * re-preloading to {@code STAGE_TRACKS_SELECTED} if it has already continued loading samples
   * after track selection, releasing buffered sample allocations. When disabled, the existing
   * {@code PreloadMediaPeriod} and its buffered samples are retained.
   */
  @ExperimentalApi // TODO(b/597699114): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_CLEAR_PRELOAD_PERIOD_ON_DOWNGRADE = 33;

  /**
   * Flag to keep tracks disabled by {@code ScrubbingModeParameters.disabledTrackTypes} logically
   * selected in {@link Player#getCurrentTracks()} during scrubbing mode.
   *
   * <p>When enabled, scrubbing mode disables streams and renderers for {@code
   * ScrubbingModeParameters.disabledTrackTypes} internally without modifying {@code TrackSelector}
   * parameters, so {@link Player#getCurrentTracks()} continues to reflect the logical track
   * selection and redundant {@link Player.Listener#onTracksChanged(Tracks)} callbacks are omitted
   * when {@link Tracks} is unchanged within the same period (including on scrubbing mode
   * transitions). When disabled, scrubbing mode modifies {@code TrackSelector} parameters directly
   * and exposes the deselected tracks via {@link Player#getCurrentTracks()} and {@link
   * Player.Listener#onTracksChanged(Tracks)}.
   */
  @ExperimentalApi // TODO(b/596948039): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING = 34;

  /**
   * Flag to lazily calculate {@code accumulatedSampleSizes} in {@code Mp4Extractor}.
   *
   * <p>When enabled, {@code Mp4Extractor} defers allocating {@code accumulatedSampleSizes} until a
   * non-preferred track requires a reload and may lag behind the preferred track by at least the 10
   * MB read-ahead limit. When disabled, {@code accumulatedSampleSizes} is calculated eagerly when
   * parsing the {@code moov} box.
   */
  @ExperimentalApi // TODO(b/577056041): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_LAZY_ACCUMULATED_SAMPLE_SIZES = 35;

  /**
   * Flag to limit playlist preloading buffer memory in {@code DefaultLoadControl} and release
   * preloaded periods in {@code ExoPlayer} if active loading is blocked on memory with an empty
   * buffer.
   *
   * <p>When enabled, {@code DefaultLoadControl.shouldContinuePreloading()} stops playlist
   * preloading once allocated buffer bytes for the player reach {@code targetBufferBytes} plus a
   * bounded preload allowance or when available JVM heap headroom drops below 10%, and {@code
   * ExoPlayer} releases the preload pool if active loading is blocked with a nearly empty buffer.
   * When disabled, {@code DefaultLoadControl.shouldContinuePreloading()} only checks whether any
   * player is actively loading.
   */
  @ExperimentalApi // TODO(b/577054368): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_LIMIT_PLAYLIST_PRELOAD_BUFFER_BYTES = 36;

  /**
   * Flag to make {@code LibopusAudioRenderer} apply the Opus pre-skip on stream transitions using
   * {@link C#BUFFER_FLAG_FIRST_SAMPLE} and the stream offset.
   *
   * <p>When enabled, a reused {@code OpusDecoder} resets its native state and trims the pre-skip at
   * the start of each new stream (for example, on consecutive repetitions of the same media) rather
   * than only on the first stream, while still trimming the seek pre-roll when a stream starts
   * mid-stream. A stream is read from its start if it starts (or its position is reset) at the
   * start of its period, or if its first decoded sample isn't after the stream offset.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO(b/594759084): Remove this flag.
  public static final int FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP = 37;

  /**
   * Flag to present video frames using {@link SurfaceControl} transactions in {@code
   * CompositionPlayer} on API 35 and above.
   *
   * <p>When enabled on API 35 and above with a {@code FrameProcessor} configured, {@code
   * CompositionPlayer} requires a {@link SurfaceView} video output set via {@link
   * Player#setVideoSurfaceView}.
   *
   * <p>This flag is not yet covered by canary mode and defaults to {@code false}.
   */
  @ExperimentalApi // TODO(b/595124549): Remove this flag.
  public static final int FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER = 38;

  /**
   * Flag to enable reusing cacheable permanent ({@code 301} and {@code 308}) HTTP redirects by
   * default across {@code HttpDataSource} implementations.
   *
   * <p>When enabled, consecutive {@code GET} or {@code HEAD} requests on the same {@code
   * HttpDataSource} instance reuse the longest contiguous prefix of cacheable permanent redirects
   * for the same original {@code Uri} unless explicitly opted into full redirect reuse. When
   * disabled, redirects are only reused when explicitly enabled on the factory.
   */
  @ExperimentalApi // TODO(b/595956834): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_REUSE_PERMANENT_REDIRECTED_URI = 39;

  /**
   * Flag to remove legacy {@code MediaBrowserCompat} controllers from {@code
   * MediaSessionServiceLegacyStub} when all accepted connections for a client process disconnect or
   * fail to get a library root.
   *
   * <p>When enabled, {@code MediaSessionServiceLegacyStub} removes the shared legacy browser
   * controller and calls {@code MediaSession.Callback.onDisconnected()} once the last accepted
   * {@code MediaBrowserCompat} connection for a {@code RemoteUserInfo} disconnects, its binder
   * dies, or its {@code onGetLibraryRoot()} fails. When disabled, legacy browser controllers are
   * kept until the session is released.
   */
  @ExperimentalApi // TODO(b/597717570): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS = 40;

  /**
   * Flag to throw an {@code HttpDataSourceException} in {@code HttpDataSource} implementations when
   * a response ends cleanly before reading all bytes declared by its {@code Content-Length} header.
   *
   * <p>When enabled, {@code HttpEngineDataSource}, {@code CronetDataSource}, {@code
   * OkHttpDataSource}, and {@code KtorDataSource} throw an {@code HttpDataSourceException} with
   * {@link PlaybackException#ERROR_CODE_IO_NETWORK_CONNECTION_FAILED} wrapping a {@link
   * java.net.ProtocolException} instead of returning {@link C#RESULT_END_OF_INPUT} on truncated
   * reads (for example, HTTP/2 responses that terminate with {@code END_STREAM} before delivering
   * all {@code Content-Length} bytes, or HTTP/1 streaming engines such as Ktor CIO that ignore
   * premature EOF). On premature end-of-input while skipping to a requested position within {@code
   * Content-Length} during {@code open()}, they likewise throw an {@code HttpDataSourceException}
   * with {@link PlaybackException#ERROR_CODE_IO_NETWORK_CONNECTION_FAILED} wrapping a {@link
   * java.net.ProtocolException} instead of {@link
   * PlaybackException#ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE}. When disabled, truncated reads log
   * a warning and return {@link C#RESULT_END_OF_INPUT}, and truncated skips throw {@link
   * PlaybackException#ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE}.
   */
  @ExperimentalApi // TODO(b/599666226): Remove this flag (earliest cleanup: 2027-04-07).
  public static final int FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE = 41;

  @VisibleForTesting /* package */ static final int NEXT_FLAG_ID = 42;

  private static final SparseBooleanArray STATIC_FLAG_STATES = new SparseBooleanArray();

  static {
    // Statically disabled flags (not ready for general rollout).
    STATIC_FLAG_STATES.put(FLAG_PER_STREAM_MEDIA_PROGRESSION, false);
    STATIC_FLAG_STATES.put(FLAG_PROCESSED_STREAM_CHANGED_AT_START, false);
    STATIC_FLAG_STATES.put(FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD, false);
    STATIC_FLAG_STATES.put(FLAG_ENABLE_MEDIACODEC_BUFFER_DECODE_ONLY, false);
    STATIC_FLAG_STATES.put(FLAG_VIDEO_RENDERER_DURATION_TO_PROGRESS, false);
    STATIC_FLAG_STATES.put(FLAG_PLAY_PAUSE_AUDIO_TRACK_ON_INIT, false);
    STATIC_FLAG_STATES.put(FLAG_IMAGE_READER_PLACEHOLDER_SURFACE, false);
    STATIC_FLAG_STATES.put(FLAG_TEXT_RENDERER_DURATION_TO_PROGRESS, false);
    STATIC_FLAG_STATES.put(FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS, false);
    STATIC_FLAG_STATES.put(FLAG_ENABLE_PCM_AUDIO_OFFLOAD, false);
    STATIC_FLAG_STATES.put(FLAG_UNIFIED_DECODER_RENDERER, false);
    STATIC_FLAG_STATES.put(FLAG_USE_FIRST_SAMPLE_FLAG_FOR_OPUS_PRE_SKIP, false);
    STATIC_FLAG_STATES.put(FLAG_USE_SURFACE_CONTROL_IN_COMPOSITION_PLAYER, false);

    // Statically enabled flags (kept as fallback for opt-out).
    STATIC_FLAG_STATES.put(FLAG_DYNAMIC_SCHEDULING, true);
    STATIC_FLAG_STATES.put(FLAG_ENABLE_STUCK_PLAYING_DETECTION, true);
  }

  private static final FlagState DEFAULT_STATE =
      new FlagState(/* canaryModeEnabled= */ true, new SparseBooleanArray());

  @SuppressWarnings("NonFinalStaticField") // Intentional statically shared mutable state.
  private static FlagState state = DEFAULT_STATE;

  /**
   * Sets whether canary mode is enabled globally.
   *
   * <p>Canary mode is enabled by default.
   *
   * <p>When enabled, all flags that are not statically excluded are active by default. Individual
   * overrides set via {@link #enableFlag} or {@link #disableFlag} take precedence.
   *
   * <p>This must be called before creating any Media3 components.
   *
   * @param enabled Whether to enable canary mode.
   */
  public static synchronized void setCanaryModeEnabled(boolean enabled) {
    if (state.canaryModeEnabled == enabled) {
      return;
    }
    state = new FlagState(enabled, state.overrides);
  }

  /** Returns whether canary mode is currently enabled. */
  @Pure
  public static boolean isCanaryModeEnabled() {
    return state.canaryModeEnabled;
  }

  /**
   * Explicitly enables a flag, overriding the canary mode default.
   *
   * <p>This must be called before creating any Media3 components.
   *
   * @param flag The {@linkplain Flag flag identifier}.
   */
  public static synchronized void enableFlag(@Flag int flag) {
    checkArgument(flag > 0);
    if (Util.contains(STATIC_FLAG_STATES, flag) && STATIC_FLAG_STATES.get(flag)) {
      if (Util.contains(state.overrides, flag)) {
        SparseBooleanArray newOverrides = state.overrides.clone();
        newOverrides.delete(flag);
        state = new FlagState(state.canaryModeEnabled, newOverrides);
      }
      return;
    }
    if (state.overrides.get(flag, /* valueIfKeyNotFound= */ false)) {
      return;
    }
    SparseBooleanArray newOverrides = state.overrides.clone();
    newOverrides.put(flag, true);
    state = new FlagState(state.canaryModeEnabled, newOverrides);
  }

  /**
   * Explicitly disables a flag, overriding the canary mode default.
   *
   * <p>This must be called before creating any Media3 components.
   *
   * @param flag The {@linkplain Flag flag identifier}.
   */
  public static synchronized void disableFlag(@Flag int flag) {
    checkArgument(flag > 0);
    if (Util.contains(STATIC_FLAG_STATES, flag) && !STATIC_FLAG_STATES.get(flag)) {
      if (Util.contains(state.overrides, flag)) {
        SparseBooleanArray newOverrides = state.overrides.clone();
        newOverrides.delete(flag);
        state = new FlagState(state.canaryModeEnabled, newOverrides);
      }
      return;
    }
    if (!state.overrides.get(flag, /* valueIfKeyNotFound= */ true)) {
      return;
    }
    SparseBooleanArray newOverrides = state.overrides.clone();
    newOverrides.put(flag, false);
    state = new FlagState(state.canaryModeEnabled, newOverrides);
  }

  /**
   * Checks if a specific flag is enabled.
   *
   * <p>The resolution order is:
   *
   * <ol>
   *   <li>If the flag has an explicit override (via {@link #enableFlag} or {@link #disableFlag}),
   *       the override value is returned.
   *   <li>If the flag has a static value not part of canary mode, that static value is returned.
   *   <li>Otherwise, the flag is enabled if canary mode is enabled.
   * </ol>
   *
   * @param flag The {@linkplain Flag flag identifier}.
   * @return Whether the flag is enabled.
   */
  @Pure
  public static boolean isEnabled(@Flag int flag) {
    checkArgument(flag > 0);
    FlagState currentState = state;
    int[] nonDefault = currentState.nonDefaultFlagIds;
    if (nonDefault.length > 0 && Arrays.binarySearch(nonDefault, flag) >= 0) {
      return !currentState.canaryModeEnabled;
    }
    return currentState.canaryModeEnabled;
  }

  /**
   * Returns the flag identifiers that are explicitly enabled via {@link #enableFlag}, overriding
   * the canary mode default.
   */
  public static @Flag int[] getEnabledOverrides() {
    return getOverrides(state.overrides, /* enabled= */ true);
  }

  /**
   * Returns the flag identifiers that are explicitly disabled via {@link #disableFlag}, overriding
   * the canary mode default.
   */
  public static @Flag int[] getDisabledOverrides() {
    return getOverrides(state.overrides, /* enabled= */ false);
  }

  /**
   * Returns a log string describing the current canary mode and flag override state.
   *
   * <p>The format is {@code [Canary:<state>, Overrides: enabled=[<ids>], disabled=[<ids>]]}, or
   * {@code [Canary:<state>]} if there are no overrides. Only deviations from the default state are
   * listed.
   */
  public static String getLogString() {
    FlagState currentState = state;
    StringBuilder sb = new StringBuilder();
    sb.append("[Canary:").append(currentState.canaryModeEnabled ? "ON" : "OFF");

    @Flag int[] enabledOverrides = getOverrides(currentState.overrides, /* enabled= */ true);
    @Flag int[] disabledOverrides = getOverrides(currentState.overrides, /* enabled= */ false);
    if (enabledOverrides.length > 0 || disabledOverrides.length > 0) {
      sb.append(", Overrides:");
      if (enabledOverrides.length > 0) {
        sb.append(" enabled=");
        appendIds(sb, enabledOverrides);
      }
      if (enabledOverrides.length > 0 && disabledOverrides.length > 0) {
        sb.append(",");
      }
      if (disabledOverrides.length > 0) {
        sb.append(" disabled=");
        appendIds(sb, disabledOverrides);
      }
    }
    sb.append("]");
    return sb.toString();
  }

  private static @Flag int[] getOverrides(SparseBooleanArray overrides, boolean enabled) {
    int count = 0;
    for (int i = 0; i < overrides.size(); i++) {
      if (overrides.valueAt(i) == enabled) {
        count++;
      }
    }
    @Flag int[] result = new int[count];
    int index = 0;
    for (int i = 0; i < overrides.size(); i++) {
      if (overrides.valueAt(i) == enabled) {
        result[index++] = overrides.keyAt(i);
      }
    }
    return result;
  }

  private static void appendIds(StringBuilder sb, @Flag int[] ids) {
    sb.append("[");
    for (int i = 0; i < ids.length; i++) {
      if (i > 0) {
        sb.append(",");
      }
      sb.append(ids[i]);
    }
    sb.append("]");
  }

  /**
   * Resets the flag registry to its default configuration (all overrides cleared, canary mode
   * enabled).
   *
   * <p>This is intended for use in tests only to avoid test pollution. In unit tests, {@code
   * androidx.media3.test.utils.Media3FlagsRule} is the preferred alternative to calling this method
   * directly.
   */
  @VisibleForTesting
  public static synchronized void resetForTesting() {
    state = DEFAULT_STATE;
  }

  private Flags() {} // Prevents instantiation.

  /**
   * Immutable snapshot of flag state.
   *
   * <p>Publishing new instances via final fields guarantees safe publication of {@link #overrides}
   * and {@link #nonDefaultFlagIds} to lock-free readers without {@code volatile} reads (JLS
   * &sect;17.5).
   */
  private static final class FlagState {

    private final boolean canaryModeEnabled;
    private final SparseBooleanArray overrides;
    private final int[] nonDefaultFlagIds;

    private FlagState(boolean canaryModeEnabled, SparseBooleanArray overrides) {
      this.canaryModeEnabled = canaryModeEnabled;
      this.overrides = overrides;
      this.nonDefaultFlagIds = buildNonDefaultFlagIds(canaryModeEnabled, overrides);
    }

    private static int[] buildNonDefaultFlagIds(
        boolean canaryModeEnabled, SparseBooleanArray overrides) {
      int count = 0;
      for (int i = 0; i < overrides.size(); i++) {
        if (overrides.valueAt(i) != canaryModeEnabled) {
          count++;
        }
      }
      for (int i = 0; i < STATIC_FLAG_STATES.size(); i++) {
        if (STATIC_FLAG_STATES.valueAt(i) != canaryModeEnabled
            && !Util.contains(overrides, STATIC_FLAG_STATES.keyAt(i))) {
          count++;
        }
      }
      int[] nonDefaultFlagIds = new int[count];
      int index = 0;
      for (int i = 0; i < overrides.size(); i++) {
        if (overrides.valueAt(i) != canaryModeEnabled) {
          nonDefaultFlagIds[index++] = overrides.keyAt(i);
        }
      }
      for (int i = 0; i < STATIC_FLAG_STATES.size(); i++) {
        int flag = STATIC_FLAG_STATES.keyAt(i);
        if (STATIC_FLAG_STATES.valueAt(i) != canaryModeEnabled && !Util.contains(overrides, flag)) {
          nonDefaultFlagIds[index++] = flag;
        }
      }
      Arrays.sort(nonDefaultFlagIds);
      return nonDefaultFlagIds;
    }
  }
}
