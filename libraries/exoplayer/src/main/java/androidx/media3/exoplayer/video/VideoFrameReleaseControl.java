/*
 * Copyright 2023 The Android Open Source Project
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
package androidx.media3.exoplayer.video;

import static androidx.media3.common.util.Util.msToUs;
import static androidx.media3.exoplayer.video.MediaCodecVideoRenderer.DEFAULT_EARLY_SCHEDULING_THRESHOLD_US;
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_IMMEDIATELY;
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED;
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_WHEN_STARTED;
import static com.google.common.base.Preconditions.checkArgument;
import static java.lang.Math.min;
import static java.lang.annotation.ElementType.TYPE_USE;

import android.content.Context;
import android.os.SystemClock;
import android.view.Surface;
import androidx.annotation.FloatRange;
import androidx.annotation.IntDef;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.ExoPlaybackException;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.jspecify.annotations.Nullable;

/** Controls the releasing of video frames. */
@UnstableApi
public final class VideoFrameReleaseControl {

  /**
   * The frame release action returned by {@link #getFrameReleaseAction(long, long, long, long,
   * boolean, boolean, long, long, FrameReleaseInfo)} or {@link #probeFrameReleaseAction(long, long,
   * long, long, long, long, FrameReleaseInfo)}.
   *
   * <p>One of {@link #FRAME_RELEASE_IMMEDIATELY}, {@link #FRAME_RELEASE_SCHEDULED}, {@link
   * #FRAME_RELEASE_DROP}, {@link #FRAME_RELEASE_IGNORE}, {@link #FRAME_RELEASE_SKIP} or {@link
   * #FRAME_RELEASE_TRY_AGAIN_LATER}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @UnstableApi
  @IntDef({
    FRAME_RELEASE_IMMEDIATELY,
    FRAME_RELEASE_SCHEDULED,
    FRAME_RELEASE_DROP,
    FRAME_RELEASE_SKIP,
    FRAME_RELEASE_IGNORE,
    FRAME_RELEASE_TRY_AGAIN_LATER
  })
  public @interface FrameReleaseAction {}

  /** Signals a frame should be released immediately. */
  public static final int FRAME_RELEASE_IMMEDIATELY = 0;

  /**
   * Signals a frame should be scheduled for release. The release timestamp will be returned by
   * {@link FrameReleaseInfo#getReleaseTimeNs()}.
   */
  public static final int FRAME_RELEASE_SCHEDULED = 1;

  /** Signals a frame should be dropped. */
  public static final int FRAME_RELEASE_DROP = 2;

  /** Signals that a frame should be skipped. */
  public static final int FRAME_RELEASE_SKIP = 3;

  /** Signals that a frame should be ignored. */
  public static final int FRAME_RELEASE_IGNORE = 4;

  /** Signals that a frame should not be released and the caller should try again later. */
  public static final int FRAME_RELEASE_TRY_AGAIN_LATER = 5;

  /**
   * The fractional threshold of a vsync duration allowed when detecting frame starvation.
   *
   * <p>When checking if starvation caused a frame to miss its intended vsync, the gap between frame
   * releases is expected to exceed the intended presentation gap by at least one vsync duration.
   * Applying this threshold reduces the required gap to {@code STARVATION_TOLERANCE *
   * vsyncDurationNs} to account for minor timing fluctuations in vsync arrival or release
   * execution.
   */
  private static final float STARVATION_TOLERANCE = 0.85f;

  /** Per {@link FrameReleaseAction} metadata. */
  public static class FrameReleaseInfo {
    private long earlyUs;
    private long releaseTimeNs;

    /** Resets this instances state. */
    public FrameReleaseInfo() {
      earlyUs = C.TIME_UNSET;
      releaseTimeNs = C.TIME_UNSET;
    }

    /**
     * Returns this frame's early time compared to the playback position, before any release time
     * adjustment to the screen vsync slots.
     */
    public long getEarlyUs() {
      return earlyUs;
    }

    /**
     * Returns the release time for the frame, in nanoseconds, or {@link C#TIME_UNSET} if the frame
     * should not be released yet.
     */
    public long getReleaseTimeNs() {
      return releaseTimeNs;
    }

    private void reset() {
      earlyUs = C.TIME_UNSET;
      releaseTimeNs = C.TIME_UNSET;
    }
  }

  /** Decides whether a frame should be forced to be released, or dropped. */
  public interface FrameTimingEvaluator {
    /**
     * Whether a frame should be forced for release.
     *
     * @param earlyUs The time until the buffer should be presented in microseconds. A negative
     *     value indicates that the buffer is late.
     * @param elapsedSinceLastReleaseUs The elapsed time since the last frame was released, in
     *     microseconds.
     * @return Whether the video frame should be force released.
     */
    boolean shouldForceReleaseFrame(long earlyUs, long elapsedSinceLastReleaseUs);

    /**
     * Returns whether the frame should be dropped.
     *
     * @param earlyUs The time until the buffer should be presented in microseconds. A negative
     *     value indicates that the buffer is late.
     * @param elapsedRealtimeUs {@link android.os.SystemClock#elapsedRealtime()} in microseconds,
     *     measured at the start of the current iteration of the rendering loop.
     * @param isLastFrame Whether the buffer is the last buffer in the current stream.
     */
    boolean shouldDropFrame(long earlyUs, long elapsedRealtimeUs, boolean isLastFrame);

    /**
     * Returns whether this frame should be ignored.
     *
     * @param earlyUs The time until the buffer should be presented in microseconds. A negative
     *     value indicates that the buffer is late.
     * @param positionUs The playback position, in microseconds.
     * @param elapsedRealtimeUs {@link android.os.SystemClock#elapsedRealtime()} in microseconds,
     *     measured at the start of the current iteration of the rendering loop.
     * @param isLastFrame Whether the buffer is the last buffer in the current stream.
     * @param treatDroppedBuffersAsSkipped Whether dropped buffers should be treated as
     *     intentionally skipped.
     * @return Whether this frame should be ignored.
     * @throws ExoPlaybackException If an error occurs.
     */
    boolean shouldIgnoreFrame(
        long earlyUs,
        long positionUs,
        long elapsedRealtimeUs,
        boolean isLastFrame,
        boolean treatDroppedBuffersAsSkipped)
        throws ExoPlaybackException;
  }

  private long earlySchedulingThresholdUs;

  private final FrameTimingEvaluator frameTimingEvaluator;
  private final VideoFrameReleaseHelper frameReleaseHelper;
  private final long allowedJoiningTimeMs;
  private final boolean skipBuffersWithIdenticalReleaseTime;

  private boolean started;
  private @C.FirstFrameState int firstFrameState;
  private long initialPositionUs;
  private long lastReleaseRealtimeUs;
  private long joiningDeadlineMs;
  private boolean joiningCatchUpPending;
  private boolean hasStartedSinceJoining;
  private boolean joiningRenderNextFrameImmediately;
  private float playbackSpeed;
  private Clock clock;
  private boolean hasOutputSurface;
  private boolean hasOutputBufferRenderer;
  private boolean frameReadyWithoutSurface;
  private boolean disableAdvancingTimestampChecks;
  private boolean requiresOutputSurface;
  private long lastFrameReleaseTimeNs;
  private long prevFrameReleaseTimeNs;
  private long lastFramePresentationTimeUs;
  private long prevFramePresentationTimeUs;

  /**
   * Creates an instance.
   *
   * @param applicationContext The application context.
   * @param frameTimingEvaluator The {@link FrameTimingEvaluator} that will assist in {@linkplain
   *     #getFrameReleaseAction(long, long, long, long, boolean, boolean, long, long,
   *     FrameReleaseInfo) frame release actions}.
   * @param allowedJoiningTimeMs The maximum duration in milliseconds for which the caller can
   *     attempt to seamlessly join an ongoing playback.
   * @param skipBuffersWithIdenticalReleaseTime Whether to skip buffers that have an identical
   *     release time as the previous released buffer.
   */
  public VideoFrameReleaseControl(
      Context applicationContext,
      FrameTimingEvaluator frameTimingEvaluator,
      long allowedJoiningTimeMs,
      boolean skipBuffersWithIdenticalReleaseTime) {
    this.frameTimingEvaluator = frameTimingEvaluator;
    this.allowedJoiningTimeMs = allowedJoiningTimeMs;
    this.skipBuffersWithIdenticalReleaseTime = skipBuffersWithIdenticalReleaseTime;
    frameReleaseHelper = new VideoFrameReleaseHelper(applicationContext);
    firstFrameState = C.FIRST_FRAME_NOT_RENDERED_ONLY_ALLOWED_IF_STARTED;
    initialPositionUs = C.TIME_UNSET;
    joiningDeadlineMs = C.TIME_UNSET;
    playbackSpeed = 1f;
    clock = Clock.DEFAULT;
    requiresOutputSurface = true;
    earlySchedulingThresholdUs = DEFAULT_EARLY_SCHEDULING_THRESHOLD_US;
    resetReleasedFrameState();
  }

  /**
   * Sets the threshold for how early a frame may be scheduled for release on the surface.
   *
   * <p>Frames that are earlier than this threshold will be held and 'release' will be tried again
   * later.
   *
   * <p>This value is in microseconds. The default value is {@link
   * MediaCodecVideoRenderer#DEFAULT_EARLY_SCHEDULING_THRESHOLD_US}.
   *
   * <p>This method is experimental and will be renamed or removed in a future release.
   *
   * @param earlySchedulingThresholdUs The maximum early time threshold in microseconds.
   */
  @ExperimentalApi // TODO: b/505688667 - Remove method once threshold is fine-tuned.
  public void setEarlySchedulingThresholdUs(long earlySchedulingThresholdUs) {
    this.earlySchedulingThresholdUs = earlySchedulingThresholdUs;
  }

  /**
   * Called when the stream changes.
   *
   * <p>Must also be called for the first stream.
   */
  public void onStreamChanged(
      @VideoSink.FirstFrameReleaseInstruction int firstFrameReleaseInstruction) {
    switch (firstFrameReleaseInstruction) {
      case RELEASE_FIRST_FRAME_IMMEDIATELY:
        firstFrameState = C.FIRST_FRAME_NOT_RENDERED;
        break;
      case RELEASE_FIRST_FRAME_WHEN_STARTED:
        firstFrameState = C.FIRST_FRAME_NOT_RENDERED_ONLY_ALLOWED_IF_STARTED;
        break;
      case RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED:
        lowerFirstFrameState(C.FIRST_FRAME_NOT_RENDERED_AFTER_STREAM_CHANGE);
        break;
      default:
        throw new IllegalStateException();
    }
    frameReleaseHelper.onPositionReset();
  }

  /** Called when rendering starts. */
  public void onStarted() {
    started = true;
    if (joiningCatchUpPending && !hasStartedSinceJoining) {
      if (joiningDeadlineMs != C.TIME_UNSET && clock.elapsedRealtime() < joiningDeadlineMs) {
        hasStartedSinceJoining = true;
      } else {
        joiningDeadlineMs = C.TIME_UNSET;
        joiningCatchUpPending = false;
      }
    }
    lastReleaseRealtimeUs = msToUs(clock.elapsedRealtime());
    frameReleaseHelper.onStarted();
  }

  /** Called when rendering stops. */
  public void onStopped() {
    started = false;
    joiningDeadlineMs = C.TIME_UNSET;
    if (!hasStartedSinceJoining) {
      joiningCatchUpPending = false;
    }
    frameReleaseHelper.onStopped();
    resetReleasedFrameState();
  }

  /** Called when the display surface changed. */
  public void setOutputSurface(@Nullable Surface outputSurface) {
    hasOutputSurface = outputSurface != null;
    frameReadyWithoutSurface = false;
    frameReleaseHelper.onSurfaceChanged(outputSurface);
    lowerFirstFrameState(C.FIRST_FRAME_NOT_RENDERED);
  }

  /** Sets the surface media frame rate. */
  public void setSurfaceMediaFrameRate(float surfaceMediaFrameRate) {
    frameReleaseHelper.setSurfaceMediaFrameRate(surfaceMediaFrameRate);
  }

  /**
   * Sets whether an output surface is required for the release control to release frames.
   *
   * <p>The default value is {@code true}.
   */
  public void setRequiresOutputSurface(boolean requiresOutputSurface) {
    this.requiresOutputSurface = requiresOutputSurface;
  }

  /**
   * Called when a frame has been released.
   *
   * @return Whether this is the first released frame.
   */
  public boolean onFrameReleasedIsFirstFrame() {
    boolean firstFrame = firstFrameState != C.FIRST_FRAME_RENDERED;
    firstFrameState = C.FIRST_FRAME_RENDERED;
    lastReleaseRealtimeUs = msToUs(clock.elapsedRealtime());
    joiningCatchUpPending = false;
    hasStartedSinceJoining = false;
    return firstFrame;
  }

  /** Sets the clock that will be used. */
  public void setClock(Clock clock) {
    this.clock = clock;
  }

  /**
   * Allows the frame control to indicate the first frame can be released before this instance is
   * started.
   */
  public void allowReleaseFirstFrameBeforeStarted() {
    if (firstFrameState == C.FIRST_FRAME_NOT_RENDERED_ONLY_ALLOWED_IF_STARTED) {
      firstFrameState = C.FIRST_FRAME_NOT_RENDERED;
    }
  }

  /**
   * Whether the release control is ready to start playback.
   *
   * @param otherwiseReady Whether the caller is ready except for the release control.
   * @return Whether the release control is ready.
   */
  public boolean isReady(boolean otherwiseReady) {
    if (otherwiseReady && hasReadyFrame()) {
      // Ready. If we were joining then we've now joined, so clear the joining state.
      joiningDeadlineMs = C.TIME_UNSET;
      joiningCatchUpPending = false;
      hasStartedSinceJoining = false;
      return true;
    } else if (joiningDeadlineMs == C.TIME_UNSET) {
      // Not joining or joining deadline has already been exceeded.
      return false;
    } else if (clock.elapsedRealtime() < joiningDeadlineMs) {
      // Joining and still within the deadline.
      return true;
    } else {
      // The joining deadline has been exceeded. Give up pretending to be ready and clear the
      // deadline, while keeping joiningCatchUpPending if rendering has started so playback catches
      // up before releasing the first frame.
      joiningDeadlineMs = C.TIME_UNSET;
      if (!hasStartedSinceJoining) {
        joiningCatchUpPending = false;
      }
      return false;
    }
  }

  /**
   * Joins the release control to a new stream.
   *
   * <p>If {@code allowedJoiningTimeMs > 0}, the release control pretends to be {@linkplain #isReady
   * ready} for up to {@code allowedJoiningTimeMs} even if the first frame hasn't been rendered yet
   * to avoid interrupting an ongoing playback. Has no effect if {@code allowedJoiningTimeMs <= 0}.
   *
   * @param renderNextFrameImmediately Whether the next frame should be released as soon as
   *     possible, or only after catching up with the playback position.
   */
  public void join(boolean renderNextFrameImmediately) {
    joiningRenderNextFrameImmediately = renderNextFrameImmediately;
    if (allowedJoiningTimeMs > 0) {
      joiningDeadlineMs = clock.elapsedRealtime() + allowedJoiningTimeMs;
      hasStartedSinceJoining = started;
      joiningCatchUpPending =
          !renderNextFrameImmediately
              && Flags.isEnabled(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    } else {
      joiningDeadlineMs = C.TIME_UNSET;
      hasStartedSinceJoining = false;
      joiningCatchUpPending = false;
    }
  }

  /** Returns whether the release control is currently joining. */
  public boolean isJoining() {
    return joiningDeadlineMs != C.TIME_UNSET;
  }

  /**
   * Returns a {@link FrameReleaseAction} for a video frame which instructs the caller what to do
   * with the frame.
   *
   * @param presentationTimeUs The presentation time of the video frame, in microseconds.
   * @param positionUs The current playback position, in microseconds.
   * @param elapsedRealtimeUs {@link android.os.SystemClock#elapsedRealtime()} in microseconds,
   *     taken approximately at the time the playback position was {@code positionUs}.
   * @param outputStreamStartPositionUs The stream's start position, in microseconds.
   * @param isDecodeOnlyFrame Whether the frame is decode-only because its presentation time is
   *     before the intended start time.
   * @param isLastFrame Whether the frame is known to contain the last frame of the current stream.
   * @param frameDurationNs The estimated fixed frame duration in nanoseconds, or {@link
   *     C#TIME_UNSET} if unknown.
   * @param frameIndex A monotonically increasing index for the frame, or {@link C#INDEX_UNSET} if
   *     unknown.
   * @param frameReleaseInfo A {@link FrameReleaseInfo} that will be filled with detailed data only
   *     if the method returns {@link #FRAME_RELEASE_IMMEDIATELY} or {@link
   *     #FRAME_RELEASE_SCHEDULED}.
   * @return A {@link FrameReleaseAction} that should instruct the caller whether to release the
   *     frame or not.
   */
  public @FrameReleaseAction int getFrameReleaseAction(
      long presentationTimeUs,
      long positionUs,
      long elapsedRealtimeUs,
      long outputStreamStartPositionUs,
      boolean isDecodeOnlyFrame,
      boolean isLastFrame,
      long frameDurationNs,
      long frameIndex,
      FrameReleaseInfo frameReleaseInfo)
      throws ExoPlaybackException {
    return getFrameReleaseActionInternal(
        presentationTimeUs,
        positionUs,
        elapsedRealtimeUs,
        outputStreamStartPositionUs,
        isDecodeOnlyFrame,
        isLastFrame,
        frameDurationNs,
        frameIndex,
        /* onlyProbe= */ false,
        frameReleaseInfo);
  }

  /**
   * Probes the expected {@link FrameReleaseAction} and populates {@code frameReleaseInfo} for a
   * pending video frame without mutating release state or invoking {@link
   * FrameTimingEvaluator#shouldIgnoreFrame}.
   *
   * @param presentationTimeUs The presentation time of the video frame, in microseconds.
   * @param positionUs The current playback position, in microseconds.
   * @param elapsedRealtimeUs {@link android.os.SystemClock#elapsedRealtime()} in microseconds,
   *     taken approximately at the time the playback position was {@code positionUs}.
   * @param outputStreamStartPositionUs The stream's start position, in microseconds.
   * @param frameDurationNs The estimated fixed frame duration in nanoseconds, or {@link
   *     C#TIME_UNSET} if unknown.
   * @param frameIndex A monotonically increasing index for the frame, or {@link C#INDEX_UNSET} if
   *     unknown.
   * @param frameReleaseInfo A {@link FrameReleaseInfo} that will be filled with timing details.
   * @return The expected {@link FrameReleaseAction} for the frame.
   */
  public @FrameReleaseAction int probeFrameReleaseAction(
      long presentationTimeUs,
      long positionUs,
      long elapsedRealtimeUs,
      long outputStreamStartPositionUs,
      long frameDurationNs,
      long frameIndex,
      FrameReleaseInfo frameReleaseInfo) {
    try {
      return getFrameReleaseActionInternal(
          presentationTimeUs,
          positionUs,
          elapsedRealtimeUs,
          outputStreamStartPositionUs,
          /* isDecodeOnlyFrame= */ false,
          /* isLastFrame= */ false,
          frameDurationNs,
          frameIndex,
          /* onlyProbe= */ true,
          frameReleaseInfo);
    } catch (ExoPlaybackException e) {
      // Never thrown when onlyProbe is true because shouldIgnoreFrame is not called.
      throw new IllegalStateException(e);
    }
  }

  /** Resets the release control. */
  public void reset() {
    frameReleaseHelper.onPositionReset();
    initialPositionUs = C.TIME_UNSET;
    lowerFirstFrameState(C.FIRST_FRAME_NOT_RENDERED);
    joiningDeadlineMs = C.TIME_UNSET;
    hasStartedSinceJoining = false;
    joiningCatchUpPending = false;
    frameReadyWithoutSurface = false;
    resetReleasedFrameState();
  }

  /**
   * Sets the vsync timing data.
   *
   * @param vsyncSampleTimeNs The vsync sample time in nanoseconds.
   * @param vsyncDurationNs The vsync duration in nanoseconds.
   */
  @VisibleForTesting
  public void setVsyncData(long vsyncSampleTimeNs, long vsyncDurationNs) {
    frameReleaseHelper.setVsyncData(vsyncSampleTimeNs, vsyncDurationNs);
  }

  /**
   * Changes the {@link C.VideoChangeFrameRateStrategy} used when calling {@link
   * Surface#setFrameRate}.
   *
   * <p>The default value is {@link C#VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS}.
   */
  public void setChangeFrameRateStrategy(
      @C.VideoChangeFrameRateStrategy int changeFrameRateStrategy) {
    frameReleaseHelper.setChangeFrameRateStrategy(changeFrameRateStrategy);
  }

  /** Sets the playback speed. */
  public void setPlaybackSpeed(@FloatRange(from = 0, fromInclusive = false) float speed) {
    checkArgument(speed > 0);
    if (speed == playbackSpeed) {
      return;
    }
    this.playbackSpeed = speed;
    frameReleaseHelper.onPlaybackSpeed(speed);
  }

  /**
   * Sets whether a non-surface output buffer renderer is attached and usable by the active codec.
   *
   * <p>Must not be {@code true} while an output surface is set. When the state changes, only lowers
   * {@link C#FIRST_FRAME_RENDERED} to {@link C#FIRST_FRAME_NOT_RENDERED}, preserving {@link
   * C#FIRST_FRAME_NOT_RENDERED_AFTER_STREAM_CHANGE} and {@link
   * C#FIRST_FRAME_NOT_RENDERED_ONLY_ALLOWED_IF_STARTED}.
   *
   * @return Whether the state changed.
   */
  @CanIgnoreReturnValue
  /* package */ boolean setHasOutputBufferRenderer(boolean hasOutputBufferRenderer) {
    if (this.hasOutputBufferRenderer == hasOutputBufferRenderer) {
      return false;
    }
    this.hasOutputBufferRenderer = hasOutputBufferRenderer;
    frameReadyWithoutSurface = false;
    if (firstFrameState == C.FIRST_FRAME_RENDERED) {
      firstFrameState = C.FIRST_FRAME_NOT_RENDERED;
    }
    return true;
  }

  /**
   * Returns whether a first frame has been rendered or a frame is ready while no output is
   * attached, without mutating joining state.
   */
  /* package */ boolean hasReadyFrame() {
    boolean hasOutput = hasOutputSurface || hasOutputBufferRenderer;
    return firstFrameState == C.FIRST_FRAME_RENDERED
        || (frameReadyWithoutSurface && (!hasOutput || !requiresOutputSurface));
  }

  /**
   * Experimental setter to ignore the checks for advancing timestamps before checking whether a
   * late frame needs to be force released.
   */
  // TODO: b/417646815 - Remove this workaround method once it's no longer needed
  /* package */ void experimentalDisableAdvancingTimestampChecks() {
    this.disableAdvancingTimestampChecks = true;
  }

  private void lowerFirstFrameState(@C.FirstFrameState int firstFrameState) {
    this.firstFrameState = min(this.firstFrameState, firstFrameState);
  }

  /**
   * Calculates the time interval between the current player position and the frame presentation
   * time.
   *
   * @param positionUs The current media time in microseconds, measured at the start of the current
   *     iteration of the rendering loop.
   * @param elapsedRealtimeUs {@link SystemClock#elapsedRealtime()} in microseconds, measured at the
   *     start of the current iteration of the rendering loop.
   * @param framePresentationTimeUs The presentation time of the frame in microseconds.
   * @return The calculated early time, in microseconds.
   */
  private long calculateEarlyTimeUs(
      long positionUs, long elapsedRealtimeUs, long framePresentationTimeUs) {
    // Calculate how early we are. In other words, calculate the realtime duration that needs to
    // elapse before the frame should be rendered. A negative value means that we're already late.
    // Note: Use of double rather than float is intentional for accuracy in the calculations below.
    long earlyUs = (long) ((framePresentationTimeUs - positionUs) / (double) playbackSpeed);
    if (started) {
      // Account for the elapsed time since the start of this iteration of the rendering loop.
      earlyUs -= Util.msToUs(clock.elapsedRealtime()) - elapsedRealtimeUs;
    }

    return earlyUs;
  }

  /** Returns whether a frame should be force released. */
  private boolean shouldForceRelease(
      long positionUs,
      long earlyUs,
      long elapsedRealtimeUs,
      long outputStreamStartPositionUs,
      boolean isLastFrame,
      boolean isWithinJoiningDeadline,
      boolean isJoiningCatchUpPending) {
    if (!joiningRenderNextFrameImmediately
        && (isWithinJoiningDeadline
            || (isJoiningCatchUpPending
                && started
                && frameTimingEvaluator.shouldDropFrame(
                    earlyUs, elapsedRealtimeUs, isLastFrame)))) {
      // No force releasing of the initial or late frames within the joining deadline unless
      // requested, or of late frames after the deadline expired.
      return false;
    }
    switch (firstFrameState) {
      case C.FIRST_FRAME_NOT_RENDERED_ONLY_ALLOWED_IF_STARTED:
        return started;
      case C.FIRST_FRAME_NOT_RENDERED:
        return true;
      case C.FIRST_FRAME_NOT_RENDERED_AFTER_STREAM_CHANGE:
        return positionUs >= outputStreamStartPositionUs;
      case C.FIRST_FRAME_RENDERED:
        long elapsedTimeSinceLastReleaseUs =
            msToUs(clock.elapsedRealtime()) - lastReleaseRealtimeUs;
        return started
            && (disableAdvancingTimestampChecks
                || (initialPositionUs != C.TIME_UNSET && initialPositionUs != positionUs))
            && frameTimingEvaluator.shouldForceReleaseFrame(earlyUs, elapsedTimeSinceLastReleaseUs);
      default:
        throw new IllegalStateException();
    }
  }

  /**
   * Returns a {@link FrameReleaseAction} for a video frame which instructs the caller what to do
   * with the frame.
   *
   * <p>When {@code onlyProbe} is {@code true}, this method evaluates the release action and
   * populates {@code frameReleaseInfo} without mutating release state or calling {@link
   * FrameTimingEvaluator#shouldIgnoreFrame}.
   */
  private @FrameReleaseAction int getFrameReleaseActionInternal(
      long presentationTimeUs,
      long positionUs,
      long elapsedRealtimeUs,
      long outputStreamStartPositionUs,
      boolean isDecodeOnlyFrame,
      boolean isLastFrame,
      long frameDurationNs,
      long frameIndex,
      boolean onlyProbe,
      FrameReleaseInfo frameReleaseInfo)
      throws ExoPlaybackException {
    frameReleaseInfo.reset();

    boolean joiningDeadlineExceeded =
        joiningCatchUpPending
            && joiningDeadlineMs != C.TIME_UNSET
            && clock.elapsedRealtime() >= joiningDeadlineMs;
    if (!onlyProbe && joiningDeadlineExceeded) {
      joiningDeadlineMs = C.TIME_UNSET;
      if (!hasStartedSinceJoining) {
        joiningCatchUpPending = false;
      }
    }
    boolean isWithinJoiningDeadline = joiningDeadlineMs != C.TIME_UNSET && !joiningDeadlineExceeded;
    boolean isJoiningCatchUpPending =
        joiningCatchUpPending && (hasStartedSinceJoining || isWithinJoiningDeadline);

    if (!onlyProbe && started && initialPositionUs == C.TIME_UNSET) {
      initialPositionUs = positionUs;
    }

    frameReleaseInfo.earlyUs =
        calculateEarlyTimeUs(positionUs, elapsedRealtimeUs, presentationTimeUs);

    if (isDecodeOnlyFrame && !isLastFrame) {
      return FRAME_RELEASE_SKIP;
    }
    boolean hasOutput = hasOutputSurface || hasOutputBufferRenderer;
    if (!started && isJoiningCatchUpPending && !isWithinJoiningDeadline) {
      boolean treatDropAsSkip = !hasOutput && requiresOutputSurface;
      if (!onlyProbe
          && frameTimingEvaluator.shouldIgnoreFrame(
              frameReleaseInfo.earlyUs,
              positionUs,
              elapsedRealtimeUs,
              isLastFrame,
              treatDropAsSkip)) {
        return FRAME_RELEASE_IGNORE;
      }
      if (frameTimingEvaluator.shouldDropFrame(
          frameReleaseInfo.earlyUs, elapsedRealtimeUs, isLastFrame)) {
        return treatDropAsSkip ? FRAME_RELEASE_SKIP : FRAME_RELEASE_DROP;
      }
    }
    if (!hasOutput && requiresOutputSurface) {
      // Skip frames in sync with playback, so we'll be at the right frame if an output is set.
      if (!onlyProbe
          && frameTimingEvaluator.shouldIgnoreFrame(
              frameReleaseInfo.earlyUs,
              positionUs,
              elapsedRealtimeUs,
              isLastFrame,
              /* treatDroppedBuffersAsSkipped= */ true)) {
        return FRAME_RELEASE_IGNORE;
      }
      if (started && frameReleaseInfo.earlyUs < 30_000) {
        return FRAME_RELEASE_SKIP;
      }
      if (!onlyProbe
          && (!isJoiningCatchUpPending
              || !frameTimingEvaluator.shouldDropFrame(
                  frameReleaseInfo.earlyUs, elapsedRealtimeUs, isLastFrame))) {
        onFrameReadyWithoutSurface();
      }
      return FRAME_RELEASE_TRY_AGAIN_LATER;
    }
    if (!onlyProbe && !requiresOutputSurface && !isJoiningCatchUpPending) {
      onFrameReadyWithoutSurface();
    }
    if (shouldForceRelease(
        positionUs,
        frameReleaseInfo.earlyUs,
        elapsedRealtimeUs,
        outputStreamStartPositionUs,
        isLastFrame,
        isWithinJoiningDeadline,
        isJoiningCatchUpPending)) {
      if (!onlyProbe) {
        if (!requiresOutputSurface) {
          onFrameReadyWithoutSurface();
        }
        updateReleasedFrameState(clock.nanoTime(), presentationTimeUs);
      }
      return FRAME_RELEASE_IMMEDIATELY;
    }
    if (!started || initialPositionUs == C.TIME_UNSET || positionUs == initialPositionUs) {
      if (!onlyProbe
          && !requiresOutputSurface
          && !frameTimingEvaluator.shouldDropFrame(
              frameReleaseInfo.earlyUs, elapsedRealtimeUs, isLastFrame)) {
        onFrameReadyWithoutSurface();
      }
      return FRAME_RELEASE_TRY_AGAIN_LATER;
    }

    long systemTimeNs = clock.nanoTime();
    long unadjustedReleaseTimeNs = systemTimeNs + (frameReleaseInfo.earlyUs * 1_000);
    frameReleaseInfo.releaseTimeNs =
        onlyProbe
            ? frameReleaseHelper.probeAdjustedReleaseTime(
                unadjustedReleaseTimeNs, presentationTimeUs, frameDurationNs, frameIndex)
            : frameReleaseHelper.adjustReleaseTime(
                unadjustedReleaseTimeNs, presentationTimeUs, frameDurationNs, frameIndex);
    frameReleaseInfo.earlyUs = (frameReleaseInfo.releaseTimeNs - systemTimeNs) / 1_000;

    // While joining within the deadline, late frames are skipped while we catch up with the
    // playback position.
    boolean treatDropAsSkip = isWithinJoiningDeadline && !joiningRenderNextFrameImmediately;
    if (!onlyProbe
        && frameTimingEvaluator.shouldIgnoreFrame(
            frameReleaseInfo.earlyUs,
            positionUs,
            elapsedRealtimeUs,
            isLastFrame,
            treatDropAsSkip)) {
      return FRAME_RELEASE_IGNORE;
    }
    if (frameTimingEvaluator.shouldDropFrame(
        frameReleaseInfo.earlyUs, elapsedRealtimeUs, isLastFrame)) {
      // While joining within the deadline, dropped buffers are considered skipped.
      return treatDropAsSkip ? FRAME_RELEASE_SKIP : FRAME_RELEASE_DROP;
    } else if (frameReleaseInfo.earlyUs > earlySchedulingThresholdUs) {
      if (!onlyProbe && !requiresOutputSurface) {
        onFrameReadyWithoutSurface();
      }
      return FRAME_RELEASE_TRY_AGAIN_LATER;
    } else if (skipBuffersWithIdenticalReleaseTime
        && frameReleaseInfo.releaseTimeNs == lastFrameReleaseTimeNs) {
      return treatSameReleaseTimeAsDropped() ? FRAME_RELEASE_DROP : FRAME_RELEASE_SKIP;
    }
    if (!onlyProbe) {
      if (!requiresOutputSurface) {
        onFrameReadyWithoutSurface();
      }
      updateReleasedFrameState(frameReleaseInfo.releaseTimeNs, presentationTimeUs);
    }
    return FRAME_RELEASE_SCHEDULED;
  }

  private void onFrameReadyWithoutSurface() {
    frameReadyWithoutSurface = true;
    joiningCatchUpPending = false;
    hasStartedSinceJoining = false;
  }

  private void resetReleasedFrameState() {
    lastFrameReleaseTimeNs = C.TIME_UNSET;
    prevFrameReleaseTimeNs = C.TIME_UNSET;
    lastFramePresentationTimeUs = C.TIME_UNSET;
    prevFramePresentationTimeUs = C.TIME_UNSET;
  }

  private void updateReleasedFrameState(long releaseTimeNs, long presentationTimeUs) {
    prevFrameReleaseTimeNs = lastFrameReleaseTimeNs;
    lastFrameReleaseTimeNs = releaseTimeNs;
    prevFramePresentationTimeUs = lastFramePresentationTimeUs;
    lastFramePresentationTimeUs = presentationTimeUs;
  }

  /**
   * Evaluates whether two buffers scheduled for identical release times collided because of slow
   * decoding starvation (DROP) or intentional high-FPS subsampling (SKIP).
   *
   * <p>If the actual release timestamp gap between the previous two rendered frames exceeds the
   * intended presentation timestamp gap by roughly a vsync duration, the renderer fell behind due
   * to slow decoding and missed a vsync (return {@code true} -> DROP). Otherwise, the renderer is
   * keeping up with playback speed and duplicate vsync assignments occur due to high content frame
   * rate exceeding display refresh rate (return {@code false} -> SKIP).
   */
  private boolean treatSameReleaseTimeAsDropped() {
    long vsyncDurationNs = frameReleaseHelper.getVsyncDurationNs();
    if (lastFrameReleaseTimeNs == C.TIME_UNSET
        || prevFrameReleaseTimeNs == C.TIME_UNSET
        || lastFramePresentationTimeUs == C.TIME_UNSET
        || prevFramePresentationTimeUs == C.TIME_UNSET
        || vsyncDurationNs == C.TIME_UNSET) {
      return true;
    }

    long actualReleaseGapNs = lastFrameReleaseTimeNs - prevFrameReleaseTimeNs;
    long presentationTimeGapUs = lastFramePresentationTimeUs - prevFramePresentationTimeUs;
    long intendedReleaseGapNs = (long) ((presentationTimeGapUs * 1000) / (double) playbackSpeed);
    long toleranceNs = (long) (vsyncDurationNs * STARVATION_TOLERANCE);

    return actualReleaseGapNs >= intendedReleaseGapNs + toleranceNs;
  }
}
