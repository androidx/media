/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.transformer;

import static androidx.media3.common.util.Util.getBytesFromHexString;
import static androidx.media3.test.utils.TestUtil.createSyncFence;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;

import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.SystemClock;
import android.util.Size;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.SurfaceHolderFrameWriter;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Instrumentation tests for {@link SurfaceViewFrameWriter}. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 35)
public final class SurfaceViewFrameWriterAndroidTest {

  private static final long TEST_TIMEOUT_MS = 10_000L;
  // Distinct from WIDTH/HEIGHT so tests exercise SurfaceHolder resizing.
  private static final int INITIAL_VIEW_SIZE = 100;
  private static final int WIDTH = 64;
  private static final int HEIGHT = 48;
  private static final Format SDR_FORMAT =
      new Format.Builder()
          .setWidth(WIDTH)
          .setHeight(HEIGHT)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();
  private static final Format HLG_FORMAT =
      new Format.Builder()
          .setWidth(WIDTH)
          .setHeight(HEIGHT)
          .setColorInfo(
              new ColorInfo.Builder()
                  .setColorSpace(C.COLOR_SPACE_BT2020)
                  .setColorTransfer(C.COLOR_TRANSFER_HLG)
                  .setColorRange(C.COLOR_RANGE_LIMITED)
                  .build())
          .build();

  @Rule
  public final ActivityScenarioRule<SurfaceTestActivity> activityRule =
      new ActivityScenarioRule<>(SurfaceTestActivity.class);

  private SurfaceView surfaceView;
  private SurfaceViewFrameWriter frameWriter;
  private FakeListener listener;

  @Before
  public void setUp() throws Exception {
    CountDownLatch surfaceReadyLatch = new CountDownLatch(1);
    activityRule
        .getScenario()
        .onActivity(activity -> {
          surfaceView = new SurfaceView(activity);
          surfaceView
              .getHolder()
              .addCallback(
                  new SurfaceHolder.Callback() {
                    @Override
                    public void surfaceCreated(SurfaceHolder holder) {}

                    @Override
                    public void surfaceChanged(
                        SurfaceHolder holder, int format, int width, int height) {
                      if (width == INITIAL_VIEW_SIZE && height == INITIAL_VIEW_SIZE) {
                        surfaceReadyLatch.countDown();
                      }
                    }

                    @Override
                    public void surfaceDestroyed(SurfaceHolder holder) {}
                  });
          activity.setContentView(
              surfaceView, new ViewGroup.LayoutParams(INITIAL_VIEW_SIZE, INITIAL_VIEW_SIZE));
        });
    checkState(surfaceReadyLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS));
    listener = new FakeListener();
    frameWriter = new SurfaceViewFrameWriter(listener, /* listenerExecutor= */ directExecutor());
  }

  @After
  public void tearDown() {
    if (frameWriter != null) {
      frameWriter.close();
    }
    activityRule.getScenario().close();
    if (listener != null) {
      assertThat(listener.error.get()).isNull();
    }
  }

  @Test
  public void getInfo_supportedFormats_returnsTrue() {
    boolean sdrSupported =
        frameWriter.getInfo().isSupported(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    boolean hlgSupported =
        frameWriter.getInfo().isSupported(HLG_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);

    assertThat(sdrSupported).isTrue();
    assertThat(hlgSupported).isTrue();
  }

  @Test
  public void getInfo_invalidFormats_returnsFalse() {
    FrameWriter.Info info = frameWriter.getInfo();
    Format missingColorInfoFormat = new Format.Builder().setWidth(WIDTH).setHeight(HEIGHT).build();
    Format zeroWidthFormat = SDR_FORMAT.buildUpon().setWidth(0).build();
    Format zeroHeightFormat = SDR_FORMAT.buildUpon().setHeight(0).build();
    Format rotatedFormat = SDR_FORMAT.buildUpon().setRotationDegrees(90).build();
    Format blobFormat = SDR_FORMAT.buildUpon().setPixelFormat(HardwareBuffer.BLOB).build();

    boolean missingColorInfoSupported =
        info.isSupported(missingColorInfoFormat, Frame.USAGE_GPU_COLOR_OUTPUT);
    boolean zeroWidthSupported = info.isSupported(zeroWidthFormat, Frame.USAGE_GPU_COLOR_OUTPUT);
    boolean zeroHeightSupported = info.isSupported(zeroHeightFormat, Frame.USAGE_GPU_COLOR_OUTPUT);
    boolean rotatedSupported = info.isSupported(rotatedFormat, Frame.USAGE_GPU_COLOR_OUTPUT);
    boolean blobSupported = info.isSupported(blobFormat, Frame.USAGE_GPU_COLOR_OUTPUT);

    assertThat(missingColorInfoSupported).isFalse();
    assertThat(zeroWidthSupported).isFalse();
    assertThat(zeroHeightSupported).isFalse();
    assertThat(rotatedSupported).isFalse();
    assertThat(blobSupported).isFalse();
  }

  @Test
  public void configure_unsupportedFormat_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            frameWriter.configure(
                SDR_FORMAT.buildUpon().setRotationDegrees(90).build(),
                Frame.USAGE_GPU_COLOR_OUTPUT));
  }

  @Test
  public void setSurfaceView_afterDequeue_wakesUpOnceSurfaceResized() throws Exception {
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    AtomicReference<Size> surfaceSizeAtWakeup = new AtomicReference<>();
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    @Nullable AsyncFrame asyncFrameBeforeSurfaceView =
        frameWriter.dequeueInputFrame(
            directExecutor(),
            /* wakeupListener= */ () -> {
              Rect surfaceFrame = surfaceView.getHolder().getSurfaceFrame();
              surfaceSizeAtWakeup.set(new Size(surfaceFrame.width(), surfaceFrame.height()));
              wakeupLatch.countDown();
            });

    frameWriter.setSurfaceView(surfaceView);
    boolean wokeUp = wakeupLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    // Null because no SurfaceView is set yet.
    assertThat(asyncFrameBeforeSurfaceView).isNull();
    assertThat(wokeUp).isTrue();
    assertThat(surfaceSizeAtWakeup.get()).isEqualTo(new Size(WIDTH, HEIGHT));
  }

  @Test
  public void queueInputFrame_withDisplayTime_notifiesListenerOffCallingThread() throws Exception {
    long contentTimeUs = 100_000L;
    long displayTimeNs = System.nanoTime();
    Thread callingThread = Thread.currentThread();
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    Frame frame =
        dequeueInputFrameWithTimeout()
            .buildUpon()
            .setMetadata(ImmutableMap.of(Frame.KEY_DISPLAY_TIME_NS, displayTimeNs))
            .setContentTimeUs(contentTimeUs)
            .build();

    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);
    boolean rendered = listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    assertThat(rendered).isTrue();
    // listenerExecutor is directExecutor(), so the callback runs on the transaction thread.
    assertThat(listener.lastRenderThread).isNotSameInstanceAs(callingThread);
    assertThat(listener.renderedPresentationTimesUs).containsExactly(contentTimeUs);
    assertThat(listener.lastReleaseTimeNs).isEqualTo(displayTimeNs);
    assertThat(listener.renderedFormats).containsExactly(SDR_FORMAT);
  }

  @Test
  public void queueInputFrame_unsetDisplayTime_reportsCurrentReleaseTime() throws Exception {
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    Frame frame =
        dequeueInputFrameWithTimeout()
            .buildUpon()
            .setMetadata(ImmutableMap.of(Frame.KEY_DISPLAY_TIME_NS, C.TIME_UNSET))
            .build();
    long timeBeforeQueueNs = System.nanoTime();

    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);
    boolean rendered = listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    assertThat(rendered).isTrue();
    assertThat(listener.lastReleaseTimeNs).isAtLeast(timeBeforeQueueNs);
  }

  @Test
  public void queueInputFrame_atCapacity_wakesUpAndReusesBuffer() throws Exception {
    CountDownLatch wakeupLatch = new CountDownLatch(1);
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    List<HardwareBufferFrame> frames = new ArrayList<>();
    Set<HardwareBuffer> allocatedBuffers = new HashSet<>();
    // The first dequeue waits for the surface to be ready.
    for (int i = 0; i < SurfaceViewFrameWriter.CAPACITY; i++) {
      HardwareBufferFrame frame = dequeueInputFrameWithTimeout();
      frames.add(frame);
      allocatedBuffers.add(frame.getHardwareBuffer());
    }
    @Nullable AsyncFrame frameOverCapacity =
        frameWriter.dequeueInputFrame(directExecutor(), wakeupLatch::countDown);

    // Each queued frame replaces the previous one on screen, so earlier buffers are released back
    // to the writer.
    for (int i = 0; i < frames.size(); i++) {
      frameWriter.queueInputFrame(frames.get(i), /* writeCompleteFence= */ null);
    }
    boolean wokeUp = wakeupLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);
    @Nullable AsyncFrame reusedAsyncFrame =
        frameWriter.dequeueInputFrame(directExecutor(), /* wakeupListener= */ () -> {});

    assertThat(allocatedBuffers).hasSize(SurfaceViewFrameWriter.CAPACITY);
    assertThat(frameOverCapacity).isNull();
    assertThat(wokeUp).isTrue();
    assertThat(reusedAsyncFrame).isNotNull();
    closeFenceIfPresent(reusedAsyncFrame);
    HardwareBufferFrame reusedFrame = (HardwareBufferFrame) reusedAsyncFrame.frame;
    assertThat(allocatedBuffers).contains(reusedFrame.getHardwareBuffer());
    frameWriter.queueInputFrame(reusedFrame, /* writeCompleteFence= */ null);
  }

  @Test
  public void queueInputFrame_afterResize_dropsOldAndPresentsNewFrame() throws Exception {
    Format newFormat = SDR_FORMAT.buildUpon().setWidth(WIDTH / 2).setHeight(HEIGHT / 2).build();
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    HardwareBufferFrame oldFrame = dequeueInputFrameWithTimeout();
    frameWriter.configure(newFormat, Frame.USAGE_GPU_COLOR_OUTPUT);
    // Dequeuing a frame in the new format proves the surface resize has taken effect.
    HardwareBufferFrame newFrame = dequeueInputFrameWithTimeout();

    frameWriter.queueInputFrame(oldFrame, /* writeCompleteFence= */ null);
    frameWriter.queueInputFrame(newFrame, /* writeCompleteFence= */ null);
    boolean rendered = listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    assertThat(rendered).isTrue();
    assertThat(listener.renderedFormats).containsExactly(newFormat);
  }

  @Test
  public void queueInputFrame_afterSurfaceRecreated_presentsFrame() throws Exception {
    long initialContentTimeUs = 100_000L;
    long recreatedContentTimeUs = 200_000L;
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    frameWriter.queueInputFrame(
        dequeueInputFrameWithTimeout().buildUpon().setContentTimeUs(initialContentTimeUs).build(),
        /* writeCompleteFence= */ null);
    checkState(listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS));
    listener.resetRenderedLatch();
    CountDownLatch surfaceDestroyedLatch = new CountDownLatch(1);
    SurfaceHolder.Callback destroyCallback =
        new SurfaceHolder.Callback() {
          @Override
          public void surfaceCreated(SurfaceHolder holder) {}

          @Override
          public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

          @Override
          public void surfaceDestroyed(SurfaceHolder holder) {
            surfaceDestroyedLatch.countDown();
          }
        };
    activityRule
        .getScenario()
        .onActivity(activity -> {
          surfaceView.getHolder().addCallback(destroyCallback);
          surfaceView.setVisibility(View.GONE);
        });
    checkState(surfaceDestroyedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS));
    AtomicReference<@Nullable AsyncFrame> frameWhileSurfaceDestroyed = new AtomicReference<>();
    activityRule
        .getScenario()
        .onActivity(activity -> {
          frameWhileSurfaceDestroyed.set(
              frameWriter.dequeueInputFrame(directExecutor(), /* wakeupListener= */ () -> {}));
          surfaceView.getHolder().removeCallback(destroyCallback);
          surfaceView.setVisibility(View.VISIBLE);
        });
    Frame recreatedFrame =
        dequeueInputFrameWithTimeout().buildUpon().setContentTimeUs(recreatedContentTimeUs).build();

    frameWriter.queueInputFrame(recreatedFrame, /* writeCompleteFence= */ null);
    boolean rendered = listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    // Dequeuing returns null while the surface is destroyed.
    assertThat(frameWhileSurfaceDestroyed.get()).isNull();
    assertThat(rendered).isTrue();
    assertThat(listener.renderedPresentationTimesUs)
        .containsExactly(initialContentTimeUs, recreatedContentTimeUs)
        .inOrder();
  }

  @Test
  public void setSurfaceView_differentSurfaceView_presentsFrame() throws Exception {
    long firstContentTimeUs = 100_000L;
    long secondContentTimeUs = 200_000L;
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    frameWriter.queueInputFrame(
        dequeueInputFrameWithTimeout().buildUpon().setContentTimeUs(firstContentTimeUs).build(),
        /* writeCompleteFence= */ null);
    checkState(listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS));
    listener.resetRenderedLatch();
    AtomicReference<SurfaceView> secondSurfaceView = new AtomicReference<>();
    activityRule
        .getScenario()
        .onActivity(activity -> {
          SurfaceView newSurfaceView = new SurfaceView(activity);
          activity.addContentView(
              newSurfaceView, new ViewGroup.LayoutParams(INITIAL_VIEW_SIZE, INITIAL_VIEW_SIZE));
          secondSurfaceView.set(newSurfaceView);
        });

    frameWriter.setSurfaceView(secondSurfaceView.get());
    // Dequeuing only succeeds once the frame writer is attached to the second SurfaceView.
    frameWriter.queueInputFrame(
        dequeueInputFrameWithTimeout().buildUpon().setContentTimeUs(secondContentTimeUs).build(),
        /* writeCompleteFence= */ null);
    boolean rendered = listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    assertThat(rendered).isTrue();
    assertThat(listener.renderedPresentationTimesUs)
        .containsExactly(firstContentTimeUs, secondContentTimeUs)
        .inOrder();
  }

  @Test
  public void setSurfaceView_withNullSurfaceView_preventsDequeue() throws Exception {
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    frameWriter.queueInputFrame(dequeueInputFrameWithTimeout(), /* writeCompleteFence= */ null);
    checkState(listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS));

    frameWriter.setSurfaceView(null);
    @Nullable AsyncFrame frameAfterClear =
        frameWriter.dequeueInputFrame(directExecutor(), /* wakeupListener= */ () -> {});

    assertThat(frameAfterClear).isNull();
  }

  @Test
  public void queueInputFrame_withWriteCompleteFence_closesFence() throws Exception {
    SyncFenceWrapper writeCompleteFence = createSyncFence();
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    HardwareBufferFrame frame = dequeueInputFrameWithTimeout();

    frameWriter.queueInputFrame(frame, writeCompleteFence);
    boolean rendered = listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    assertThat(rendered).isTrue();
    // asSyncFence() throws IllegalStateException once the fence is closed.
    assertThrows(IllegalStateException.class, writeCompleteFence::asSyncFence);
  }

  @Test
  public void queueInputFrame_afterClose_closesBufferAndFence() throws Exception {
    SyncFenceWrapper writeCompleteFence = createSyncFence();
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    HardwareBufferFrame frame = dequeueInputFrameWithTimeout();
    frameWriter.close();

    frameWriter.queueInputFrame(frame, writeCompleteFence);

    assertThat(frame.getHardwareBuffer().isClosed()).isTrue();
    // asSyncFence() throws IllegalStateException once the fence is closed.
    assertThrows(IllegalStateException.class, writeCompleteFence::asSyncFence);
    assertThat(listener.renderedLatch.getCount()).isEqualTo(1);
  }

  @Test
  public void signalEndOfStream_afterQueueInputFrame_notifiesOnEndedAfterRender() throws Exception {
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(SDR_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);
    HardwareBufferFrame frame = dequeueInputFrameWithTimeout();

    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);
    frameWriter.signalEndOfStream();
    boolean ended = listener.endedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS);

    assertThat(ended).isTrue();
    assertThat(listener.events).containsExactly("rendered", "ended").inOrder();
  }

  @Test
  @SdkSuppress(minSdkVersion = 37)
  public void queueInputFrame_hlgWithAndWithoutHagc_rendersAllFrames() throws Exception {
    // Version 0, 203-nit reference white, reference white tone mapping with baseline headroom 2.0.
    byte[] hagcPayload = getBytesFromHexString("00404E2080");
    frameWriter.setSurfaceView(surfaceView);
    frameWriter.configure(HLG_FORMAT, Frame.USAGE_GPU_COLOR_OUTPUT);

    queueFrameAndAwaitRender(hagcPayload);
    queueFrameAndAwaitRender(/* hagcPayload= */ null);

    assertThat(listener.renderedFormats).containsExactly(HLG_FORMAT, HLG_FORMAT);
  }

  private static void closeFenceIfPresent(AsyncFrame asyncFrame) {
    if (asyncFrame.acquireFence != null) {
      asyncFrame.acquireFence.close();
    }
  }

  /** Dequeues a frame, waiting for wakeups until one is available, and closes its fence. */
  private HardwareBufferFrame dequeueInputFrameWithTimeout() throws InterruptedException {
    long deadlineMs = SystemClock.elapsedRealtime() + TEST_TIMEOUT_MS;
    while (SystemClock.elapsedRealtime() < deadlineMs) {
      CountDownLatch wakeupLatch = new CountDownLatch(1);
      @Nullable AsyncFrame asyncFrame =
          frameWriter.dequeueInputFrame(directExecutor(), wakeupLatch::countDown);
      if (asyncFrame != null) {
        closeFenceIfPresent(asyncFrame);
        return (HardwareBufferFrame) asyncFrame.frame;
      }
      checkState(
          wakeupLatch.await(deadlineMs - SystemClock.elapsedRealtime(), /* unit= */ MILLISECONDS));
    }
    throw new IllegalStateException("Timed out dequeuing an input frame.");
  }

  private void queueFrameAndAwaitRender(byte @Nullable [] hagcPayload) throws InterruptedException {
    listener.resetRenderedLatch();
    HardwareBufferFrame dequeuedFrame = dequeueInputFrameWithTimeout();
    Frame frame =
        hagcPayload != null
            ? dequeuedFrame
                .buildUpon()
                .setMetadata(ImmutableMap.of(Frame.KEY_HDR_ST2094_50_INFO, hagcPayload))
                .build()
            : dequeuedFrame;
    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);
    checkState(listener.renderedLatch.await(TEST_TIMEOUT_MS, /* unit= */ MILLISECONDS));
  }

  private static final class FakeListener implements SurfaceHolderFrameWriter.Listener {
    private final List<Format> renderedFormats;
    private final List<Long> renderedPresentationTimesUs;
    private final List<String> events;
    private final AtomicReference<@Nullable VideoFrameProcessingException> error;
    private final CountDownLatch endedLatch;
    private volatile CountDownLatch renderedLatch;
    private volatile long lastReleaseTimeNs;
    private volatile @Nullable Thread lastRenderThread;

    private FakeListener() {
      renderedFormats = Collections.synchronizedList(new ArrayList<>());
      renderedPresentationTimesUs = Collections.synchronizedList(new ArrayList<>());
      events = Collections.synchronizedList(new ArrayList<>());
      error = new AtomicReference<>();
      endedLatch = new CountDownLatch(1);
      renderedLatch = new CountDownLatch(1);
    }

    @Override
    public void onFrameAboutToBeRendered(
        long presentationTimeUs, long releaseTimeNs, Format format) {
      lastReleaseTimeNs = releaseTimeNs;
      lastRenderThread = Thread.currentThread();
      renderedPresentationTimesUs.add(presentationTimeUs);
      renderedFormats.add(format);
      events.add("rendered");
      renderedLatch.countDown();
    }

    @Override
    public void onError(VideoFrameProcessingException videoFrameProcessingException) {
      error.compareAndSet(/* expectedValue= */ null, videoFrameProcessingException);
      renderedLatch.countDown();
      endedLatch.countDown();
    }

    @Override
    public void onEnded() {
      events.add("ended");
      endedLatch.countDown();
    }

    private void resetRenderedLatch() {
      renderedLatch = new CountDownLatch(1);
    }
  }
}
