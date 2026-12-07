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
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_IMMEDIATELY;
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED;
import static androidx.media3.exoplayer.video.VideoSink.RELEASE_FIRST_FRAME_WHEN_STARTED;
import static com.google.common.truth.Truth.assertThat;

import android.graphics.SurfaceTexture;
import android.view.Surface;
import androidx.media3.common.Flags;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link VideoFrameReleaseControl}. */
@RunWith(AndroidJUnit4.class)
public class VideoFrameReleaseControlTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private Surface surface;
  private FixedFrameRateEstimator frameRateEstimator;

  @Before
  public void setUp() {
    surface = new Surface(new SurfaceTexture(/* texName= */ 0));
    frameRateEstimator = new FixedFrameRateEstimator(frameRate -> {});
  }

  @After
  public void tearDown() {
    surface.release();
  }

  @Test
  public void isReady_onNewInstance_returnsFalse() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ false)).isFalse();
  }

  @Test
  public void isReady_afterReleasingFrame_returnsTrue() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isTrue();
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();
  }

  @Test
  public void isReady_requiresOutputSurfaceFalse_returnsFalseOnNewInstance() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
  }

  @Test
  public void isReady_withoutSurfaceFirstFrameNotReady_returnsFalse() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);

    // Process decode-only frame to ensure it doesn't make the release control ready.
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ true,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
  }

  @Test
  public void isReady_withoutSurfaceFirstFrameReady_returnsFalse() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);

    // Process first frame.
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();
  }

  @Test
  public void isReady_withoutSurfaceAfterReset_returnsFalse() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);

    // Process first frame.
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();

    videoFrameReleaseControl.reset();

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
  }

  @Test
  public void isReady_requiresOutputSurfaceFalse_returnsTrueAfterFirstFrame() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);

    // Process first frame.
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();
  }

  @Test
  public void isReady_requiresOutputSurfaceFalse_returnsFalseAfterReset() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);

    // Process first frame.
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();

    videoFrameReleaseControl.reset();

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
  }

  @Test
  public void isReady_withinJoiningDeadlineWhenRenderingNextFrameImmediately_returnsTrue() {
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        createVideoFrameReleaseControl(/* allowedJoiningTimeMs= */ 100);
    videoFrameReleaseControl.setClock(clock);

    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ true);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ false)).isTrue();
  }

  @Test
  public void isReady_withinJoiningDeadlineWhenNotRenderingNextFrameImmediately_returnsTrue() {
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        createVideoFrameReleaseControl(/* allowedJoiningTimeMs= */ 100);
    videoFrameReleaseControl.setClock(clock);

    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ false)).isTrue();
  }

  @Test
  public void isReady_joiningDeadlineExceededWhenRenderingNextFrameImmediately_returnsFalse() {
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        createVideoFrameReleaseControl(/* allowedJoiningTimeMs= */ 100);
    videoFrameReleaseControl.setClock(clock);

    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ true);
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ false)).isTrue();

    clock.advanceTime(/* timeDiffMs= */ 101);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ false)).isFalse();
  }

  @Test
  public void isReady_joiningDeadlineExceededWhenNotRenderingNextFrameImmediately_returnsFalse() {
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        createVideoFrameReleaseControl(/* allowedJoiningTimeMs= */ 100);
    videoFrameReleaseControl.setClock(clock);

    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ false)).isTrue();

    clock.advanceTime(/* timeDiffMs= */ 101);

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ false)).isFalse();
  }

  @Test
  public void isReady_noSurfaceRequiredPastDeadline_falseWhenLate() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    int lateFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean isReadyAfterLateFrame = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    int caughtUpFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    boolean isReadyAfterCaughtUpFrame =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(lateFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
    assertThat(isReadyAfterLateFrame).isFalse();
    assertThat(caughtUpFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    assertThat(isReadyAfterCaughtUpFrame).isTrue();
  }

  @Test
  public void isReady_noSurfaceRequiredStartedJoining_falseForLate() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();

    int initialStartedAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 1_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    int advancingStartedAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 1_010_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAfterDeadlineExceeded =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    videoFrameReleaseControl.onStopped();
    int postDeadlineLateAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 2L,
            frameReleaseInfo);

    assertThat(initialStartedAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(advancingStartedAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
    assertThat(isReadyAfterDeadlineExceeded).isFalse();
    assertThat(postDeadlineLateAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
  }

  @Test
  public void isReady_noSurfaceStoppedJoining_falsePastDeadline() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);

    int lateActionBeforeDeadline =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 1_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAfterDeadlineExceeded =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);

    assertThat(lateActionBeforeDeadline)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(isReadyAfterDeadlineExceeded).isFalse();
  }

  @Test
  public void onFrameReleasedIsFirstFrame_resetsAfterOnStreamChanged() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();

    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isFalse();
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isTrue();
  }

  @Test
  public void onFrameReleasedIsFirstFrame_resetsAfterSetOutputSurface() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isTrue();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);

    assertThat(videoFrameReleaseControl.onFrameReleasedIsFirstFrame()).isTrue();
  }

  @Test
  public void isReady_afterReset_returnsFalse() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();

    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();
    videoFrameReleaseControl.reset();

    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
  }

  @Test
  public void getFrameReleaseAction_firstFrameAllowedBeforeStart_returnsReleaseImmediately()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_firstFrameNotAllowedBeforeStart_returnsTryAgainLater()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);

    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void
      getFrameReleaseAction_firstFrameNotAllowedBeforeStartAndStarted_returnsReleaseImmediately()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);

    videoFrameReleaseControl.onStarted();

    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_secondFrameWhileStartedAndPositionAdvancing_returnsScheduled()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();

    // First frame released.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Second frame, advancing position.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 500,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
  }

  @Test
  public void getFrameReleaseAction_secondFrameWhileNotStarted_returnsTryAgainLater()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    long frameIndex = 0L;

    // First frame released.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Second frame, advancing position.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 500,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void getFrameReleaseAction_secondFrameWhilePositionNotAdvancing_returnsTryAgainLater()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    long frameIndex = 0L;

    // First frame released.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Second frame, without advancing position.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void
      getFrameReleaseAction_secondFrameWhileStatedButPositionAlreadyAdvanced_returnsTryAgainLaterUntilAdvancing()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    long frameIndex = 0L;

    // First frame released.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Second frame, position already advanced when started.
    videoFrameReleaseControl.onStarted();
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 500,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);

    // Advancing position while started.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 600,
                /* elapsedRealtimeUs= */ 2,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
  }

  @Test
  public void getFrameReleaseAction_secondFrameEarly_returnsTryAgainLater()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    videoFrameReleaseControl.onStarted();
    long frameIndex = 0L;

    // First frame released.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(/* timeDiffMs= */ 10);

    // Second frame is 90 ms too soon.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 100_000,
                /* positionUs= */ 10_000,
                /* elapsedRealtimeUs= */ 10_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void getFrameReleaseAction_customEarlySchedulingThreshold_returnsFrameReleaseScheduled()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.setEarlySchedulingThresholdUs(100_000);
    videoFrameReleaseControl.onStarted();

    long frameIndex = 0L;
    // First frame released.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(/* timeDiffMs= */ 10);

    // Second frame is 60 ms too soon (presentationTimeUs = 100_000, positionUs = 40_000).
    // Default threshold is 50ms, so it would return TRY_AGAIN_LATER.
    // With 100ms threshold, it should return FRAME_RELEASE_SCHEDULED.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 100_000,
                /* positionUs= */ 40_000,
                /* elapsedRealtimeUs= */ 10_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
  }

  @Test
  public void
      getFrameReleaseAction_forceReleaseWhileStartedAndPositionAdvancing_returnsReleaseImmediately()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ true,
                /* shouldDropFrame= */ false,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    long frameIndex = 0L;

    // First frame released.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // New frame, advancing position.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 500,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_forceReleaseWhileNotStarted_returnsTryAgainLater()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ true,
                /* shouldDropFrame= */ false,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    // First frame released.
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Second frame, position advancing.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 500,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void getFrameReleaseAction_forceReleaseWhilePositionNotAdvancing_returnsTryAgainLater()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ true,
                /* shouldDropFrame= */ false,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();

    // First frame released.
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // New frame, but same position as before.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void
      getFrameReleaseAction_withExperimentalDisableAdvancingTimestampCheckAndForceReleaseWhilePositionNotAdvancing_returnsReleaseImmediately()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ true,
                /* shouldDropFrame= */ false,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    // First frame released.
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // New frame, but same position as before.
    videoFrameReleaseControl.experimentalDisableAdvancingTimestampChecks();
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void
      getFrameReleaseAction_forceReleaseWhileStartedButPositionAlreadyAdvanced_returnsTryAgainLaterUntilAdvancing()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ true,
                /* shouldDropFrame= */ false,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    // First frame released.
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // New frame, position already advanced when started.
    videoFrameReleaseControl.onStarted();
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 500,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);

    // Advancing position while started.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 600,
                /* elapsedRealtimeUs= */ 1,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_frameLate_returnsDrop() throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ true,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    videoFrameReleaseControl.onStarted();

    // First frame released.
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(/* timeDiffMs= */ 40);

    // Second frame.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 10_000,
                /* positionUs= */ 10_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
  }

  @Test
  public void
      getFrameReleaseAction_lateFrameWhileJoiningWhenNotRenderingFirstFrameImmediately_returnsSkip()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ true,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 1234,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();

    // Start joining.
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);

    // First output is TRY_AGAIN_LATER because the time hasn't moved yet
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 5_000,
                /* positionUs= */ 10_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    // Late frame should be marked as skipped
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 5_000,
                /* positionUs= */ 11_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
  }

  @Test
  public void
      getFrameReleaseAction_lateFrameWhileJoiningWhenRenderingFirstFrameImmediately_returnsDropAfterInitialImmediateRelease()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ true,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 1234,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();

    // Start joining.
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ true);

    // First output is to force render the next frame.
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 5_000,
                /* positionUs= */ 10_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    // Further late frames should be marked as dropped.
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 6_000,
                /* positionUs= */ 11_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
  }

  @Test
  public void getFrameReleaseAction_stoppedPastDeadline_dropsLate() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    List<Boolean> shouldIgnoreTreatAsSkippedArgs = new ArrayList<>();
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }

              @Override
              public boolean shouldIgnoreFrame(
                  long earlyUs,
                  long positionUs,
                  long elapsedRealtimeUs,
                  boolean isLastFrame,
                  boolean treatDroppedBuffersAsSkipped) {
                if (earlyUs < -500_000 && !isLastFrame) {
                  shouldIgnoreTreatAsSkippedArgs.add(treatDroppedBuffersAsSkipped);
                  return true;
                }
                return false;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();

    // Advance past the 5 s joining deadline with no frames; playback buffers and stops.
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    boolean isJoiningAfterDeadlineExceeded = videoFrameReleaseControl.isJoining();
    videoFrameReleaseControl.onStopped();
    // Delayed frames prior to 5 s arrive while stopped/buffering and are dropped until caught up.
    long frameIndex = 0L;
    int veryLateFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    int moderatelyLateFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 4_900_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    // On-time frame at 5 s releases immediately to exit buffering and complete catch-up.
    int caughtUpFirstFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(isJoiningAfterDeadlineExceeded).isFalse();
    assertThat(veryLateFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IGNORE);
    assertThat(shouldIgnoreTreatAsSkippedArgs).containsExactly(false);
    assertThat(moderatelyLateFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
    assertThat(caughtUpFirstFrameAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_startedPastDeadline_dropsLate() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ true,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();

    // Exceed the joining deadline without calling isReady() first so getFrameReleaseAction expires
    // joiningDeadlineMs directly while started remains true.
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    long frameIndex = 0L;
    int initialStartedAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    boolean isJoiningAfterExactDeadlineTick = videoFrameReleaseControl.isJoining();
    int advancingStartedAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_010_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);

    assertThat(initialStartedAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(isJoiningAfterExactDeadlineTick).isFalse();
    assertThat(advancingStartedAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
  }

  // Verifies an already caught-up first frame arriving on the exact deadline tick while started
  // releases immediately instead of returning TRY_AGAIN_LATER and triggering a buffering cycle.
  @Test
  public void getFrameReleaseAction_startedCaughtUp_releasesNow() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();

    clock.advanceTime(/* timeDiffMs= */ 5_000);
    int caughtUpAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(caughtUpAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    assertThat(videoFrameReleaseControl.isJoining()).isFalse();
  }

  // Verifies pre-enabling a renderer > allowedJoiningTimeMs before onStarted() does not leave
  // joiningCatchUpPending armed once the period actually starts.
  @Test
  public void getFrameReleaseAction_neverStarted_releasesFirst() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);

    clock.advanceTime(/* timeDiffMs= */ 5_000);
    int preStartedActionPastDeadline =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 100_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.allowReleaseFirstFrameBeforeStarted();
    videoFrameReleaseControl.onStarted();
    int firstFrameAfterStartAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 100_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(preStartedActionPastDeadline)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(firstFrameAfterStartAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void onStarted_pastDeadlineBeforeFirstStart_clearsJoin() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);

    clock.advanceTime(/* timeDiffMs= */ 5_000);
    videoFrameReleaseControl.onStarted();
    boolean isJoiningAfterStart = videoFrameReleaseControl.isJoining();
    int firstFrameAfterStartAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 100_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(isJoiningAfterStart).isFalse();
    assertThat(firstFrameAfterStartAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_resetPastDeadline_releasesFirst() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ true,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    videoFrameReleaseControl.reset();
    int firstFrameAfterResetAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 100_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(firstFrameAfterResetAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_surfaceAfterReady_releasesFirst() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    // Prepare an on-time frame without a surface so frameReadyWithoutSurface becomes true.
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean isReadyWithoutSurface = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    // Attach surface while stopped; since catch-up already completed without a surface, the first
    // frame for the new surface releases immediately even if slightly behind positionUs.
    videoFrameReleaseControl.setOutputSurface(surface);
    int firstFrameWithSurfaceAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_100_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(isReadyWithoutSurface).isTrue();
    assertThat(firstFrameWithSurfaceAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  // Verifies catching up without a surface clears joiningCatchUpPending immediately, even if
  // setOutputSurface is called before isReady(true).
  @Test
  public void getFrameReleaseAction_surfaceBeforeReady_releasesNow() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.setOutputSurface(surface);
    int firstFrameWithSurfaceAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_100_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(firstFrameWithSurfaceAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_stoppedBeforeDeadline_retries() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    List<Boolean> shouldIgnoreTreatAsSkippedArgs = new ArrayList<>();
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }

              @Override
              public boolean shouldIgnoreFrame(
                  long earlyUs,
                  long positionUs,
                  long elapsedRealtimeUs,
                  boolean isLastFrame,
                  boolean treatDroppedBuffersAsSkipped) {
                if (earlyUs < -500_000 && !isLastFrame) {
                  shouldIgnoreTreatAsSkippedArgs.add(treatDroppedBuffersAsSkipped);
                  return true;
                }
                return false;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);

    // While stopped before the joining deadline expires, late frames must not be dropped.
    long frameIndex = 0L;
    int veryLateFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    int moderatelyLateFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 4_900_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    boolean isJoining = videoFrameReleaseControl.isJoining();

    assertThat(veryLateFrameAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(moderatelyLateFrameAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(shouldIgnoreTreatAsSkippedArgs).isEmpty();
    assertThat(isJoining).isTrue();
  }

  @Test
  public void getFrameReleaseAction_noSurfacePastDeadline_skipsLate() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    List<Boolean> shouldIgnoreTreatAsSkippedArgs = new ArrayList<>();
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }

              @Override
              public boolean shouldIgnoreFrame(
                  long earlyUs,
                  long positionUs,
                  long elapsedRealtimeUs,
                  boolean isLastFrame,
                  boolean treatDroppedBuffersAsSkipped) {
                if (earlyUs < -500_000 && !isLastFrame) {
                  shouldIgnoreTreatAsSkippedArgs.add(treatDroppedBuffersAsSkipped);
                  return true;
                }
                return false;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    long frameIndex = 0L;
    int veryLateFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    boolean isReadyAfterVeryLateFrame =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    int moderatelyLateFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 4_900_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    boolean isReadyAfterModeratelyLateFrame =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    int caughtUpFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            frameIndex++,
            frameReleaseInfo);
    boolean isReadyAfterCaughtUpFrame =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(veryLateFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IGNORE);
    assertThat(shouldIgnoreTreatAsSkippedArgs).containsExactly(true);
    assertThat(isReadyAfterVeryLateFrame).isFalse();
    assertThat(moderatelyLateFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
    assertThat(isReadyAfterModeratelyLateFrame).isFalse();
    assertThat(caughtUpFrameAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(isReadyAfterCaughtUpFrame).isTrue();
  }

  @Test
  public void onFrameReleasedIsFirstFrame_pastDeadline_clearsJoin() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    // Release the caught-up frame and call onFrameReleasedIsFirstFrame() without calling
    // isReady(true) first.
    int caughtUpFirstFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean wasFirstFrame = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    // Re-attaching a surface while stopped lowers firstFrameState; a subsequent slightly late frame
    // must force-release rather than be dropped because joiningCatchUpPending was already cleared.
    videoFrameReleaseControl.setOutputSurface(surface);
    int subsequentFirstFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 5_000_000,
            /* positionUs= */ 5_100_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(caughtUpFirstFrameAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    assertThat(wasFirstFrame).isTrue();
    assertThat(subsequentFirstFrameAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_flagDisabled_forcesStaleFirst() throws ExoPlaybackException {
    Flags.disableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    int staleFirstFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(staleFirstFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_joinImmediate_releasesFirst() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ true);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    int firstFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(firstFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_lastFramePastDeadline_releases() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }

              @Override
              public boolean shouldIgnoreFrame(
                  long earlyUs,
                  long positionUs,
                  long elapsedRealtimeUs,
                  boolean isLastFrame,
                  boolean treatDroppedBuffersAsSkipped) {
                return earlyUs < -500_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    int lastFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ true,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(lastFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_shouldIgnore() throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ false,
                /* shouldIgnoreFrame= */ true),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    videoFrameReleaseControl.onStarted();

    // First frame released.
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(/* timeDiffMs= */ 1_000);

    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 1_000,
                /* positionUs= */ 1_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IGNORE);
  }

  @Test
  public void getFrameReleaseAction_decodeOnlyFrame_returnsSkip() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ true,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
  }

  @Test
  public void getFrameReleaseAction_decodeOnlyAndLastFrame_returnsReleaseImmediately()
      throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ true,
                /* isLastFrame= */ true,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(RELEASE_FIRST_FRAME_IMMEDIATELY);
  }

  @Test
  public void getFrameReleaseAction_decodeOnlyFrameWithoutSurface_returnsSkip() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ true,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
  }

  @Test
  public void getFrameReleaseAction_withoutSurfaceOnTime_returnsTryAgainLater() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 100_000,
                /* positionUs= */ 50_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void getFrameReleaseAction_withoutSurfaceShouldIgnore_returnsIgnore() throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ false,
                /* shouldIgnoreFrame= */ true),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 100_000,
                /* positionUs= */ 50_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IGNORE);
  }

  @Test
  public void getFrameReleaseAction_withoutSurfaceFrameLateNotStarted_returnsTryAgainLater()
      throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 100_000,
                /* positionUs= */ 90_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
  }

  @Test
  public void getFrameReleaseAction_withoutSurfaceFrameLateAndStarted_returnsSkip()
      throws Exception {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    videoFrameReleaseControl.onStarted();
    long frameIndex = 0L;
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 100_000,
                /* positionUs= */ 90_000,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                frameRateEstimator.getFrameDurationNs(),
                frameIndex++,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
  }

  @Test
  public void getFrameReleaseAction_duplicateReleaseTimeAndHighFps_returnsSkip()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.setVsyncData(
        /* vsyncSampleTimeNs= */ 0, /* vsyncDurationNs= */ 16_666_666);

    // Frame 0 (First frame, released immediately)
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333, // 120fps
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Frame 1 (120fps, snaps to vsync 0 = -13.33ms)
    clock.advanceTime(8); // ms
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 8_333,
                /* positionUs= */ 8_333,
                /* elapsedRealtimeUs= */ 8_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333,
                /* frameIndex= */ 1L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(frameReleaseInfo.getReleaseTimeNs()).isEqualTo(-13_333_332);

    // Frame 2 (120fps, snaps to vsync 1 = 3.33ms)
    clock.advanceTime(8); // ms (total 16ms)
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 16_666,
                /* positionUs= */ 16_666,
                /* elapsedRealtimeUs= */ 16_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333,
                /* frameIndex= */ 2L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(frameReleaseInfo.getReleaseTimeNs()).isEqualTo(3_333_334);

    // Frame 3 (120fps, also snaps to vsync 1 = 3.33ms -> COLLISION, keeping up -> SKIP)
    clock.advanceTime(8); // ms (total 24ms)
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 25_000,
                /* positionUs= */ 25_000,
                /* elapsedRealtimeUs= */ 24_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333,
                /* frameIndex= */ 3L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
  }

  @Test
  public void getFrameReleaseAction_duplicateReleaseTimeAndStarved_returnsDrop()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.setVsyncData(
        /* vsyncSampleTimeNs= */ 0, /* vsyncDurationNs= */ 16_666_666);

    // Frame 0 (First frame, released immediately)
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333, // 120fps
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Frame 1 (120fps, snaps to vsync 0 = -13.33ms)
    clock.advanceTime(8); // ms
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 8_333,
                /* positionUs= */ 8_333,
                /* elapsedRealtimeUs= */ 8_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333,
                /* frameIndex= */ 1L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(frameReleaseInfo.getReleaseTimeNs()).isEqualTo(-13_333_332);

    // Frame 2 (120fps, delayed, snaps to vsync 3 = 36.67ms)
    clock.advanceTime(41); // ms (total 49ms)
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 16_667,
                /* positionUs= */ 16_667,
                /* elapsedRealtimeUs= */ 49_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333,
                /* frameIndex= */ 2L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(frameReleaseInfo.getReleaseTimeNs()).isEqualTo(36_666_666);

    // Frame 3 (120fps, wants vsync 3 = 36.67ms -> COLLISION, starved -> DROP)
    // No clock advance, still 49ms
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 25_000,
                /* positionUs= */ 16_667, // position is still at Frame 2
                /* elapsedRealtimeUs= */ 49_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 8_333_333,
                /* frameIndex= */ 3L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
  }

  @Test
  public void getFrameReleaseAction_afterPauseAndResume_returnsScheduled()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.setVsyncData(
        /* vsyncSampleTimeNs= */ 0, /* vsyncDurationNs= */ 16_666_666);

    // Frame 0 (First frame, released immediately)
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 0,
                /* positionUs= */ 0,
                /* elapsedRealtimeUs= */ 0,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 16_666_666,
                /* frameIndex= */ 0L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    // Frame 1 (Scheduled frame at PTS 16.6ms)
    clock.advanceTime(16);
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 16_666,
                /* positionUs= */ 16_666,
                /* elapsedRealtimeUs= */ 16_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 16_666_666,
                /* frameIndex= */ 1L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);

    // Pause playback
    videoFrameReleaseControl.onStopped();
    clock.advanceTime(100);

    // Resume playback
    videoFrameReleaseControl.onStarted();

    // Frame 2 (First frame after resume, scheduled at PTS 116.6ms)
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 116_666,
                /* positionUs= */ 116_666,
                /* elapsedRealtimeUs= */ 116_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 16_666_666,
                /* frameIndex= */ 2L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);

    // Frame 3 (Second frame after resume, scheduled at PTS 133.3ms)
    clock.advanceTime(17);
    assertThat(
            videoFrameReleaseControl.getFrameReleaseAction(
                /* presentationTimeUs= */ 133_333,
                /* positionUs= */ 133_333,
                /* elapsedRealtimeUs= */ 133_000,
                /* outputStreamStartPositionUs= */ 0,
                /* isDecodeOnlyFrame= */ false,
                /* isLastFrame= */ false,
                /* frameDurationNs= */ 16_666_666,
                /* frameIndex= */ 3L,
                frameReleaseInfo))
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
  }

  @Test
  public void
      probeFrameReleaseAction_withSamePresentationTimeBeforeRelease_returnsScheduledWithoutColliding()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.setVsyncData(
        /* vsyncSampleTimeNs= */ 0, /* vsyncDurationNs= */ 16_666_666);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(8);

    int probeAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 8_333,
            /* positionUs= */ 8_333,
            /* elapsedRealtimeUs= */ 8_000,
            /* outputStreamStartPositionUs= */ 0,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    long probedReleaseTimeNs = frameReleaseInfo.getReleaseTimeNs();
    int releaseAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 8_333,
            /* positionUs= */ 8_333,
            /* elapsedRealtimeUs= */ 8_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    long releasedReleaseTimeNs = frameReleaseInfo.getReleaseTimeNs();

    assertThat(probeAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(releaseAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(releasedReleaseTimeNs).isEqualTo(probedReleaseTimeNs);
  }

  @Test
  public void probeFrameReleaseAction_withSamePresentationTime_isIdempotentForSkip()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.setVsyncData(
        /* vsyncSampleTimeNs= */ 0, /* vsyncDurationNs= */ 16_666_666);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(8);
    unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 8_333,
            /* positionUs= */ 8_333,
            /* elapsedRealtimeUs= */ 8_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    clock.advanceTime(8);
    unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 16_666,
            /* positionUs= */ 16_666,
            /* elapsedRealtimeUs= */ 16_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 2L,
            frameReleaseInfo);
    clock.advanceTime(8);

    int probedSkipAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 25_000,
            /* positionUs= */ 25_000,
            /* elapsedRealtimeUs= */ 24_000,
            /* outputStreamStartPositionUs= */ 0,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 3L,
            frameReleaseInfo);
    int nonProbedSkipAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 25_000,
            /* positionUs= */ 25_000,
            /* elapsedRealtimeUs= */ 24_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 3L,
            frameReleaseInfo);

    assertThat(probedSkipAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
    assertThat(nonProbedSkipAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
  }

  @Test
  public void probeFrameReleaseAction_withSamePresentationTime_isIdempotentForDrop()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.setVsyncData(
        /* vsyncSampleTimeNs= */ 0, /* vsyncDurationNs= */ 16_666_666);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(8);
    unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 8_333,
            /* positionUs= */ 8_333,
            /* elapsedRealtimeUs= */ 8_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    clock.advanceTime(41);
    unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 16_667,
            /* positionUs= */ 16_667,
            /* elapsedRealtimeUs= */ 49_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 2L,
            frameReleaseInfo);

    int probedDropAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 25_000,
            /* positionUs= */ 16_667,
            /* elapsedRealtimeUs= */ 49_000,
            /* outputStreamStartPositionUs= */ 0,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 3L,
            frameReleaseInfo);
    int nonProbedDropAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 25_000,
            /* positionUs= */ 16_667,
            /* elapsedRealtimeUs= */ 49_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 3L,
            frameReleaseInfo);

    assertThat(probedDropAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
    assertThat(nonProbedDropAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
  }

  @Test
  public void
      probeFrameReleaseAction_withDifferentPresentationTime_doesNotMutateStateForSubsequentFrames()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.setVsyncData(
        /* vsyncSampleTimeNs= */ 0, /* vsyncDurationNs= */ 16_666_666);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(8);
    unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 8_333,
            /* positionUs= */ 8_333,
            /* elapsedRealtimeUs= */ 8_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    clock.advanceTime(8);

    int probedAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 16_666,
            /* positionUs= */ 16_666,
            /* elapsedRealtimeUs= */ 16_000,
            /* outputStreamStartPositionUs= */ 0,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 2L,
            frameReleaseInfo);
    clock.advanceTime(8);
    int nextFrameAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 25_000,
            /* positionUs= */ 25_000,
            /* elapsedRealtimeUs= */ 24_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 8_333_333,
            /* frameIndex= */ 3L,
            frameReleaseInfo);

    assertThat(probedAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(nextFrameAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
    assertThat(frameReleaseInfo.getReleaseTimeNs()).isEqualTo(3_333_334);
  }

  @Test
  public void probeFrameReleaseAction_whenShouldIgnoreFrameIsTrue_returnsDropInsteadOfIgnore()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ false,
                /* shouldDropFrame= */ true,
                /* shouldIgnoreFrame= */ true),
            /* allowedJoiningTimeMs= */ 0,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 16_666_666,
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    clock.advanceTime(600);

    int probedAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 16_666,
            /* positionUs= */ 600_000,
            /* elapsedRealtimeUs= */ 600_000,
            /* outputStreamStartPositionUs= */ 0,
            /* frameDurationNs= */ 16_666_666,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    int nonProbedAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 16_666,
            /* positionUs= */ 600_000,
            /* elapsedRealtimeUs= */ 600_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 16_666_666,
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(probedAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
    assertThat(nonProbedAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IGNORE);
  }

  @Test
  public void probeFrameReleaseAction_stoppedPastDeadline_dropsOnly() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    List<Boolean> shouldIgnoreInvocations = new ArrayList<>();
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }

              @Override
              public boolean shouldIgnoreFrame(
                  long earlyUs,
                  long positionUs,
                  long elapsedRealtimeUs,
                  boolean isLastFrame,
                  boolean treatDroppedBuffersAsSkipped) {
                shouldIgnoreInvocations.add(treatDroppedBuffersAsSkipped);
                return earlyUs < -500_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    clock.advanceTime(/* timeDiffMs= */ 5_000);
    boolean isReadyAtJoiningDeadline =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ false);
    videoFrameReleaseControl.onStopped();

    int probedAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(isReadyAtJoiningDeadline).isFalse();
    assertThat(probedAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
    assertThat(shouldIgnoreInvocations).isEmpty();
  }

  @Test
  public void probeFrameReleaseAction_startedAtDeadline_dropsOnly() throws ExoPlaybackException {
    Flags.enableFlag(Flags.FLAG_KEEP_VIDEO_JOINING_CATCH_UP_AFTER_DEADLINE);
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    List<Boolean> shouldIgnoreInvocations = new ArrayList<>();
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator() {
              @Override
              public boolean shouldDropFrame(
                  long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
                return earlyUs < -30_000 && !isLastFrame;
              }

              @Override
              public boolean shouldIgnoreFrame(
                  long earlyUs,
                  long positionUs,
                  long elapsedRealtimeUs,
                  boolean isLastFrame,
                  boolean treatDroppedBuffersAsSkipped) {
                shouldIgnoreInvocations.add(treatDroppedBuffersAsSkipped);
                return earlyUs < -500_000 && !isLastFrame;
              }
            },
            /* allowedJoiningTimeMs= */ 5_000,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);
    videoFrameReleaseControl.onStarted();
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 1_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    clock.advanceTime(/* timeDiffMs= */ 5_000);
    int probedAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 5_000_000,
            /* elapsedRealtimeUs= */ msToUs(clock.elapsedRealtime()),
            /* outputStreamStartPositionUs= */ 0,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(probedAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_DROP);
    assertThat(shouldIgnoreInvocations).isEmpty();
    assertThat(videoFrameReleaseControl.isJoining()).isTrue();
  }

  @Test
  public void probeFrameReleaseAction_rightAfterOnStarted_doesNotMutateInitialPositionUs()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 16_666_666,
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    videoFrameReleaseControl.onStarted();

    int probeAtStartAction =
        videoFrameReleaseControl.probeFrameReleaseAction(
            /* presentationTimeUs= */ 16_666,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* frameDurationNs= */ 16_666_666,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    int firstNonProbeAtStartAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 16_666,
            /* positionUs= */ 10_000,
            /* elapsedRealtimeUs= */ 10_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 16_666_666,
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    int secondNonProbeAfterAdvancingAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 16_666,
            /* positionUs= */ 16_000,
            /* elapsedRealtimeUs= */ 16_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            /* frameDurationNs= */ 16_666_666,
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(probeAtStartAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(firstNonProbeAtStartAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(secondNonProbeAfterAdvancingAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SCHEDULED);
  }

  @Test
  public void
      getFrameReleaseAction_withOutputBufferRendererDuringCatchUpJoin_skipsLateFramesWithoutClearingJoinDeadline()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ false);
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(
                /* shouldForceRelease= */ true,
                /* shouldDropFrame= */ true,
                /* shouldIgnoreFrame= */ false),
            /* allowedJoiningTimeMs= */ 100,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setClock(clock);
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    videoFrameReleaseControl.join(/* renderNextFrameImmediately= */ false);

    int initialPositionAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 50_000,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean readyDuringJoin = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    boolean stillJoiningAfterReadyCheck = videoFrameReleaseControl.isJoining();
    clock.advanceTime(/* timeDiffMs= */ 10);
    int lateCatchUpAction =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 60_000,
            /* elapsedRealtimeUs= */ 10_000,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    clock.advanceTime(/* timeDiffMs= */ 95);
    boolean readyAfterJoinDeadlineExceeded =
        videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);

    assertThat(initialPositionAction)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(readyDuringJoin).isTrue();
    assertThat(stillJoiningAfterReadyCheck).isTrue();
    assertThat(lateCatchUpAction).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_SKIP);
    assertThat(readyAfterJoinDeadlineExceeded).isFalse();
  }

  @Test
  public void
      getFrameReleaseAction_withOutputBufferRendererAndFirstFrameWhenStarted_staysNotReadyUntilAllowed()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);

    int actionBeforeAllowed =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean readyBeforeAllowed = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    videoFrameReleaseControl.allowReleaseFirstFrameBeforeStarted();
    int actionAfterAllowed =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean isFirstFrame = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    boolean readyAfterReleased = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);

    assertThat(actionBeforeAllowed)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(readyBeforeAllowed).isFalse();
    assertThat(actionAfterAllowed).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
    assertThat(isFirstFrame).isTrue();
    assertThat(readyAfterReleased).isTrue();
  }

  @Test
  public void onStreamChanged_withoutSurfaceAfterFrameReady_preservesReadyState()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean readyInFirstStream = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    boolean hasReadyFrameInFirstStream = videoFrameReleaseControl.hasReadyFrame();

    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED);
    boolean readyAfterStreamChange = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    boolean hasReadyFrameAfterStreamChange = videoFrameReleaseControl.hasReadyFrame();

    assertThat(readyInFirstStream).isTrue();
    assertThat(hasReadyFrameInFirstStream).isTrue();
    assertThat(readyAfterStreamChange).isTrue();
    assertThat(hasReadyFrameAfterStreamChange).isTrue();
  }

  @Test
  public void setHasOutputBufferRenderer_unchangedValue_returnsFalseAndPreservesFirstFrameState() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    boolean unused = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    boolean changed = videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    boolean readyAfterCall = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    boolean nextFrameIsFirst = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    assertThat(changed).isFalse();
    assertThat(readyAfterCall).isTrue();
    assertThat(nextFrameIsFirst).isFalse();
  }

  @Test
  public void setHasOutputBufferRenderer_changedToTrue_clearsFrameReadyWithoutSurface()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    boolean changed = videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    boolean readyAfterChange = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);

    assertThat(changed).isTrue();
    assertThat(readyAfterChange).isFalse();
  }

  @Test
  public void setHasOutputBufferRenderer_changedToFalseAfterFirstFrame_lowersFirstFrameState() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    boolean unused = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    boolean changed = videoFrameReleaseControl.setHasOutputBufferRenderer(false);
    boolean readyAfterChange = videoFrameReleaseControl.isReady(/* otherwiseReady= */ true);
    boolean hasReadyFrameAfterChange = videoFrameReleaseControl.hasReadyFrame();

    assertThat(changed).isTrue();
    assertThat(readyAfterChange).isFalse();
    assertThat(hasReadyFrameAfterChange).isFalse();
  }

  @Test
  public void
      setHasOutputBufferRenderer_toggledAcrossStreamChange_preservesAfterStreamChangeReleaseRule()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    boolean unused = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_PREVIOUS_STREAM_PROCESSED);

    videoFrameReleaseControl.setHasOutputBufferRenderer(false);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    @VideoFrameReleaseControl.FrameReleaseAction
    int actionBeforeStreamStart =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 100_000,
            /* positionUs= */ 50_000,
            /* elapsedRealtimeUs= */ 50_000,
            /* outputStreamStartPositionUs= */ 100_000,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);
    @VideoFrameReleaseControl.FrameReleaseAction
    int actionAtStreamStart =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 100_000,
            /* positionUs= */ 100_000,
            /* elapsedRealtimeUs= */ 100_000,
            /* outputStreamStartPositionUs= */ 100_000,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(actionBeforeStreamStart)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(actionAtStreamStart).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void setHasOutputBufferRenderer_toggledAfterBackwardSeekWhilePaused_releasesImmediately()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    videoFrameReleaseControl.onStarted();
    boolean unused = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    videoFrameReleaseControl.onStopped();
    videoFrameReleaseControl.reset();
    videoFrameReleaseControl.onStarted();
    unused = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();
    videoFrameReleaseControl.onStopped();

    videoFrameReleaseControl.setHasOutputBufferRenderer(false);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    @VideoFrameReleaseControl.FrameReleaseAction
    int actionAfterBackwardSeek =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 20_000_000,
            /* positionUs= */ 20_000_000,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 600_000_000,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 1L,
            frameReleaseInfo);

    assertThat(actionAfterBackwardSeek)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  @Test
  public void setHasOutputBufferRenderer_changedToFalse_clearsFrameReadyWithoutSurface()
      throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);
    int unused =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    boolean hasReadyFrameBeforeClear = videoFrameReleaseControl.hasReadyFrame();

    boolean changed = videoFrameReleaseControl.setHasOutputBufferRenderer(false);

    assertThat(hasReadyFrameBeforeClear).isTrue();
    assertThat(changed).isTrue();
    assertThat(videoFrameReleaseControl.hasReadyFrame()).isFalse();
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
  }

  @Test
  public void setHasOutputBufferRenderer_changedToTrueAfterFirstFrame_lowersFirstFrameState() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setRequiresOutputSurface(false);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);
    boolean unused = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    boolean changed = videoFrameReleaseControl.setHasOutputBufferRenderer(true);

    assertThat(changed).isTrue();
    assertThat(videoFrameReleaseControl.hasReadyFrame()).isFalse();
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isFalse();
  }

  @Test
  public void
      setOutputSurface_setToNullWhileHasOutputBufferRendererTrue_preservesHasOutputBufferRenderer() {
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_IMMEDIATELY);

    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    boolean changed = videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    boolean unused = videoFrameReleaseControl.onFrameReleasedIsFirstFrame();

    assertThat(changed).isFalse();
    assertThat(videoFrameReleaseControl.isReady(/* otherwiseReady= */ true)).isTrue();
  }

  @Test
  public void
      setHasOutputBufferRenderer_toggledWhileOnlyAllowedIfStarted_preservesOnlyAllowedIfStartedState()
          throws ExoPlaybackException {
    VideoFrameReleaseControl.FrameReleaseInfo frameReleaseInfo =
        new VideoFrameReleaseControl.FrameReleaseInfo();
    VideoFrameReleaseControl videoFrameReleaseControl = createVideoFrameReleaseControl();
    videoFrameReleaseControl.setOutputSurface(/* outputSurface= */ null);
    videoFrameReleaseControl.onStreamChanged(RELEASE_FIRST_FRAME_WHEN_STARTED);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);
    videoFrameReleaseControl.setHasOutputBufferRenderer(false);
    videoFrameReleaseControl.setHasOutputBufferRenderer(true);

    int actionWhileStopped =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);
    videoFrameReleaseControl.onStarted();
    int actionAfterStarted =
        videoFrameReleaseControl.getFrameReleaseAction(
            /* presentationTimeUs= */ 0,
            /* positionUs= */ 0,
            /* elapsedRealtimeUs= */ 0,
            /* outputStreamStartPositionUs= */ 0,
            /* isDecodeOnlyFrame= */ false,
            /* isLastFrame= */ false,
            frameRateEstimator.getFrameDurationNs(),
            /* frameIndex= */ 0L,
            frameReleaseInfo);

    assertThat(actionWhileStopped)
        .isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_TRY_AGAIN_LATER);
    assertThat(actionAfterStarted).isEqualTo(VideoFrameReleaseControl.FRAME_RELEASE_IMMEDIATELY);
  }

  private VideoFrameReleaseControl createVideoFrameReleaseControl() {
    return createVideoFrameReleaseControl(/* allowedJoiningTimeMs= */ 0);
  }

  private VideoFrameReleaseControl createVideoFrameReleaseControl(long allowedJoiningTimeMs) {
    VideoFrameReleaseControl videoFrameReleaseControl =
        new VideoFrameReleaseControl(
            ApplicationProvider.getApplicationContext(),
            new TestFrameTimingEvaluator(),
            allowedJoiningTimeMs,
            /* skipBuffersWithIdenticalReleaseTime= */ true);
    videoFrameReleaseControl.setOutputSurface(surface);
    frameRateEstimator =
        new FixedFrameRateEstimator(
            frameRate -> videoFrameReleaseControl.setSurfaceMediaFrameRate(frameRate));
    return videoFrameReleaseControl;
  }

  private static class TestFrameTimingEvaluator
      implements VideoFrameReleaseControl.FrameTimingEvaluator {

    private final boolean shouldForceRelease;
    private final boolean shouldDropFrame;
    private final boolean shouldIgnoreFrame;

    public TestFrameTimingEvaluator() {
      this(/* shouldForceRelease= */ false);
    }

    public TestFrameTimingEvaluator(boolean shouldForceRelease) {
      this(shouldForceRelease, /* shouldDropFrame= */ false, /* shouldIgnoreFrame= */ false);
    }

    public TestFrameTimingEvaluator(
        boolean shouldForceRelease, boolean shouldDropFrame, boolean shouldIgnoreFrame) {
      this.shouldForceRelease = shouldForceRelease;
      this.shouldDropFrame = shouldDropFrame;
      this.shouldIgnoreFrame = shouldIgnoreFrame;
    }

    @Override
    public boolean shouldForceReleaseFrame(long earlyUs, long elapsedSinceLastReleaseUs) {
      return shouldForceRelease;
    }

    @Override
    public boolean shouldDropFrame(long earlyUs, long elapsedRealtimeUs, boolean isLastFrame) {
      return shouldDropFrame;
    }

    @Override
    public boolean shouldIgnoreFrame(
        long earlyUs,
        long positionUs,
        long elapsedRealtimeUs,
        boolean isLastFrame,
        boolean treatDroppedBuffersAsSkipped) {
      return shouldIgnoreFrame;
    }
  }
}
