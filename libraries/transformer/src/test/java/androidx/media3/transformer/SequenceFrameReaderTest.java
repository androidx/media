/*
 * Copyright 2025 The Android Open Source Project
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

import static androidx.media3.test.utils.AssetInfo.MP4_ADVANCED_ASSET;
import static androidx.media3.test.utils.BitmapPixelTestUtil.createArgb8888BitmapWithSolidColor;
import static androidx.media3.test.utils.BitmapPixelTestUtil.getBitmapAveragePixelAbsoluteDifferenceArgb8888;
import static androidx.media3.test.utils.BitmapPixelTestUtil.readBitmap;
import static androidx.media3.transformer.Composition.KEY_COMPOSITION_ITEM_INDEX;
import static androidx.media3.transformer.EditedMediaItemSequence.withAudioFrom;
import static androidx.media3.transformer.SequenceFrameReader.CAPACITY;
import static androidx.media3.transformer.TransformerUtil.END_OF_STREAM_ASYNC_FRAME;
import static androidx.media3.transformer.TransformerUtil.releaseIfNeeded;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.lang.Math.round;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Gainmap;
import android.graphics.ImageFormat;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ConstantRateTimestampIterator;
import androidx.media3.common.util.SystemClock;
import androidx.media3.common.util.TimestampIterator;
import androidx.media3.common.util.Util;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.DefaultHardwareBufferFrame;
import androidx.media3.common.video.DefaultImagePlanesFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.common.video.ImagePlanesFrame;
import androidx.media3.effect.HardwareBufferJniWrapper;
import androidx.media3.test.utils.FakeHardwareBufferJniWrapper;
import androidx.media3.transformer.SequenceFrameReader.InputSurface;
import androidx.media3.transformer.SequenceFrameReader.RendererWakeupListener;
import androidx.media3.transformer.TestUtil.FakeImageReaderAdapter;
import androidx.media3.transformer.TestUtil.FakeImageReaderAdapterFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Robolectric tests for {@link SequenceFrameReader}. */
@RunWith(AndroidJUnit4.class)
public class SequenceFrameReaderTest {

  private static final String TEST_PNG_ASSET_PATH = "media/png/media3test_srgb.png";

  private List<AsyncFrame> receivedFrames;
  private SequenceFrameReader sequenceFrameReader;
  private InputSurface inputSurface;
  private HandlerThread handlerThread;
  private AtomicReference<Exception> sequenceFrameReaderException;

  @Before
  public void setUp() {
    EditedMediaItem editedMediaItem1 =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri)).build();
    EditedMediaItem editedMediaItem2 =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri)).build();
    EditedMediaItemSequence sequence =
        withAudioFrom(ImmutableList.of(editedMediaItem1, editedMediaItem2));
    Composition composition = new Composition.Builder(sequence).build();
    handlerThread = new HandlerThread("SequenceFrameReaderTest");
    handlerThread.start();
    sequenceFrameReaderException = new AtomicReference<>();
    receivedFrames = new ArrayList<>();

    HardwareBufferJniWrapper mockJniWrapper = mock(HardwareBufferJniWrapper.class);
    when(mockJniWrapper.nativeCopyBitmapToHardwareBuffer(any(), any())).thenReturn(true);
    sequenceFrameReader =
        new SequenceFrameReader.Builder()
            .setComposition(composition)
            .setSequenceIndex(0)
            .setFrameConsumer(receivedFrames::add)
            .setPlaybackLooper(handlerThread.getLooper())
            .setImageReaderAdapterFactory(new DefaultImageReaderAdapter.Factory())
            .setListener(
                e -> sequenceFrameReaderException.set(e),
                SystemClock.DEFAULT.createHandler(
                    Util.getCurrentOrMainLooper(), /* callback= */ null))
            .setHardwareBufferJniWrapper(mockJniWrapper)
            .build();
    inputSurface = sequenceFrameReader.createInputSurface();
  }

  @After
  public void tearDown() {
    sequenceFrameReader.release();
    for (AsyncFrame frame : receivedFrames) {
      releaseIfNeeded(frame.frame, /* releaseFence= */ null);
    }
    shadowOf(handlerThread.getLooper()).idle();
    handlerThread.quit();
  }

  @Test
  public void canAcceptFrame_returnsTrue() {
    assertThat(inputSurface.canAcceptFrame()).isTrue();
  }

  @Test
  public void canAcceptFrame_afterSurfaceFrame_returnsFalse() {
    inputSurface.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());

    assertThat(inputSurface.canAcceptFrame()).isFalse();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void canAcceptFrame_withPendingFrameOnOtherInputSurface_returnsFalse() {
    InputSurface inputSurface2 = sequenceFrameReader.createInputSurface();

    inputSurface.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());

    assertThat(inputSurface2.canAcceptFrame()).isFalse();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void canAcceptFrame_afterSequenceOfBitmaps_returnsFalse() {
    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 30f),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    assertThat(inputSurface.canAcceptFrame()).isFalse();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void canAcceptFrame_afterSingleBitmap_returnsTrue() {
    // A timestamp iterator that will produce only a single output frame.
    TimestampIterator singleFrame =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000, /* frameRate= */ 1f);

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ singleFrame,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    assertThat(singleFrame.hasNext()).isFalse();
    assertThat(inputSurface.canAcceptFrame()).isTrue();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void outputBitmap_outputsBitmapsUpToCapacityImmediately() {
    TimestampIterator thirtyFrames =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 30f);

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ thirtyFrames,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    // Trying to output 30 frames. Stop outputting when the output capacity is reached.
    assertThat(thirtyFrames.hasNext()).isTrue();
    assertThat(inputSurface.canAcceptFrame()).isFalse();
    assertThat(receivedFrames).hasSize(CAPACITY);
    assertFramePresentationTimes(
        receivedFrames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void releaseFrame_outputsMoreBitmaps() {
    TimestampIterator thirtyFrames =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 30f);

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ thirtyFrames,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    // Trying to output 30 frames. Stop outputting when the output capacity is reached.
    assertThat(receivedFrames).hasSize(CAPACITY);

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    // Once a frame is released, more output can be generated.
    assertThat(receivedFrames).hasSize(CAPACITY + 1);
    assertFramePresentationTimes(
        receivedFrames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void addWakeupListenerProvider_releaseFrame_callsRendererWakeupListener() {
    TimestampIterator capacityFrames = createTimestampIterator(CAPACITY);
    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ capacityFrames,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    AtomicBoolean onWakeupCalled = new AtomicBoolean();
    sequenceFrameReader.addRendererWakeupListener(() -> onWakeupCalled.set(true));
    assertThat(inputSurface.canAcceptFrame()).isFalse();

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(onWakeupCalled.get()).isTrue();
    assertThat(inputSurface.canAcceptFrame()).isTrue();
  }

  @Test
  public void releaseFrame_afterRemoveWakeupListenerProvider_doesNotRendererWakeupListener() {
    AtomicBoolean onWakeupCalled = new AtomicBoolean();
    RendererWakeupListener rendererWakeupListener = () -> onWakeupCalled.set(true);
    TimestampIterator capacityFrames = createTimestampIterator(CAPACITY);

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ capacityFrames,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    sequenceFrameReader.addRendererWakeupListener(rendererWakeupListener);
    assertThat(inputSurface.canAcceptFrame()).isFalse();

    sequenceFrameReader.removeRendererWakeupListener(rendererWakeupListener);
    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(onWakeupCalled.get()).isFalse();
    assertThat(inputSurface.canAcceptFrame()).isTrue();
  }

  @Test
  public void releaseFrame_afterRelease_doesNotCallRendererWakeupListener() {
    AtomicBoolean onWakeupCalled = new AtomicBoolean();
    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ createTimestampIterator(CAPACITY),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    sequenceFrameReader.addRendererWakeupListener(() -> onWakeupCalled.set(true));

    sequenceFrameReader.release();
    for (AsyncFrame asyncFrame : receivedFrames) {
      releaseIfNeeded(asyncFrame.frame, /* releaseFence= */ null);
    }
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(onWakeupCalled.get()).isFalse();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void release_withPendingBitmapsAndQueuedEos_stopsAllOutput() {
    // Queue more bitmap frames than CAPACITY so output blocks with pending frames still queued.
    TimestampIterator bitmapTimestamps = createTimestampIterator(CAPACITY + 1);
    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        bitmapTimestamps,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    sequenceFrameReader.queueEndOfStream();
    assertThat(bitmapTimestamps.hasNext()).isTrue();
    ImmutableList<AsyncFrame> framesBeforeRelease = ImmutableList.copyOf(receivedFrames);
    receivedFrames.clear();

    sequenceFrameReader.release();
    shadowOf(handlerThread.getLooper()).idle();
    assertThat(receivedFrames).isEmpty();

    for (AsyncFrame asyncFrame : framesBeforeRelease) {
      releaseIfNeeded(asyncFrame.frame, /* releaseFence= */ null);
    }
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(receivedFrames).isEmpty();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void outputBitmap_afterRelease_doesNotOutputFrames() {
    sequenceFrameReader.release();

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ createTimestampIterator(1),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(receivedFrames).isEmpty();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void queueEndOfStream_afterRelease_doesNotOutputEosFrame() {
    sequenceFrameReader.release();

    sequenceFrameReader.queueEndOfStream();
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(receivedFrames).isEmpty();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void createInputSurface_afterRelease_throwsIllegalStateException() {
    sequenceFrameReader.release();

    assertThrows(IllegalStateException.class, () -> sequenceFrameReader.createInputSurface());
  }

  @Test
  public void canAcceptFrame_afterRelease_returnsFalse() {
    sequenceFrameReader.release();

    assertThat(inputSurface.canAcceptFrame()).isFalse();
  }

  @Test
  public void canAcceptFrame_afterInputSurfaceRelease_returnsFalse() {
    inputSurface.release();

    assertThat(inputSurface.canAcceptFrame()).isFalse();
  }

  @Test
  public void queueFrame_afterRelease_doesNotNotifyImageReader() {
    AtomicBoolean notifyFrameQueuedCalled = new AtomicBoolean();
    FakeImageReaderAdapter delegate = new FakeImageReaderAdapter();
    SequenceFrameReader frameReader =
        createFrameReader((width, height, format, maxImages, usage) ->
            new ImageReaderAdapter() {
              @Override
              public @Nullable ImageAdapter acquireNextImage() {
                return delegate.acquireNextImage();
              }

              @Override
              public Surface getSurface() {
                return delegate.getSurface();
              }

              @Override
              public void setOnImageAvailableListener(
                  Consumer<ImageReaderAdapter> listener, Handler handler) {
                delegate.setOnImageAvailableListener(listener, handler);
              }

              @Override
              public void notifyFrameQueued(long presentationTimeUs) {
                notifyFrameQueuedCalled.set(true);
                delegate.notifyFrameQueued(presentationTimeUs);
              }

              @Override
              public void close() {
                delegate.close();
              }
            });
    InputSurface surface = frameReader.createInputSurface();
    frameReader.release();

    surface.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(notifyFrameQueuedCalled.get()).isFalse();
    assertThat(receivedFrames).isEmpty();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void release_duringFrameConsumerAccept_stopsRemainingOutput() {
    AtomicReference<SequenceFrameReader> frameReaderRef = new AtomicReference<>();
    SequenceFrameReader frameReader =
        createFrameReaderBuilder(new FakeImageReaderAdapterFactory())
            .setHardwareBufferJniWrapper(new FakeHardwareBufferJniWrapper())
            .setFrameConsumer(asyncFrame -> {
              receivedFrames.add(asyncFrame);
              checkNotNull(frameReaderRef.get()).release();
            })
            .build();
    frameReaderRef.set(frameReader);

    frameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ createTimestampIterator(CAPACITY + 1),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    frameReader.queueEndOfStream();
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(receivedFrames).hasSize(1);
    assertThat(sequenceFrameReaderException.get()).isNull();
    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
  }

  @Test
  public void release_duringEosAccept_stopsRemainingEos() {
    AtomicReference<SequenceFrameReader> frameReaderRef = new AtomicReference<>();
    SequenceFrameReader frameReader =
        createFrameReaderBuilder(new FakeImageReaderAdapterFactory())
            .setHardwareBufferJniWrapper(new FakeHardwareBufferJniWrapper())
            .setFrameConsumer(asyncFrame -> {
              receivedFrames.add(asyncFrame);
              if (asyncFrame == END_OF_STREAM_ASYNC_FRAME) {
                checkNotNull(frameReaderRef.get()).release();
              }
            })
            .build();
    frameReaderRef.set(frameReader);
    frameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ createTimestampIterator(CAPACITY + 1),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    frameReader.queueEndOfStream();
    frameReader.queueEndOfStream();
    ImmutableList<AsyncFrame> framesBeforeEos = ImmutableList.copyOf(receivedFrames);
    receivedFrames.clear();

    for (AsyncFrame asyncFrame : framesBeforeEos) {
      releaseIfNeeded(asyncFrame.frame, /* releaseFence= */ null);
    }
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(receivedFrames).hasSize(2);
    assertThat(receivedFrames.get(1)).isEqualTo(END_OF_STREAM_ASYNC_FRAME);
    assertThat(sequenceFrameReaderException.get()).isNull();
    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
  }

  @Test
  public void flush_duringFrameConsumerAccept_stopsRemainingOutput() {
    AtomicReference<SequenceFrameReader> frameReaderRef = new AtomicReference<>();
    SequenceFrameReader frameReader =
        createFrameReaderBuilder(new FakeImageReaderAdapterFactory())
            .setHardwareBufferJniWrapper(new FakeHardwareBufferJniWrapper())
            .setFrameConsumer(asyncFrame -> {
              receivedFrames.add(asyncFrame);
              checkNotNull(frameReaderRef.get()).flush();
            })
            .build();
    frameReaderRef.set(frameReader);

    frameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ createTimestampIterator(CAPACITY),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(receivedFrames).hasSize(1);
    assertThat(sequenceFrameReaderException.get()).isNull();
    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    frameReader.release();
  }

  @Test
  public void release_duringRendererWakeup_stopsSubsequentWakeupListeners() {
    AtomicBoolean secondListenerCalled = new AtomicBoolean();
    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ createTimestampIterator(CAPACITY),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    sequenceFrameReader.addRendererWakeupListener(() -> sequenceFrameReader.release());
    sequenceFrameReader.addRendererWakeupListener(() -> secondListenerCalled.set(true));

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(secondListenerCalled.get()).isFalse();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void release_concurrentWithRendererWakeup_waitsForWakeup() throws Exception {
    CountDownLatch wakeupStarted = new CountDownLatch(1);
    CountDownLatch allowWakeupToFinish = new CountDownLatch(1);
    CountDownLatch releaseStarted = new CountDownLatch(1);
    CountDownLatch releaseFinished = new CountDownLatch(1);
    AtomicBoolean wakeupFinished = new AtomicBoolean();
    AtomicBoolean wakeupFinishedBeforeReleaseReturned = new AtomicBoolean();
    AtomicReference<Throwable> threadError = new AtomicReference<>();
    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ createTimestampIterator(CAPACITY),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    sequenceFrameReader.addRendererWakeupListener(() -> {
      wakeupStarted.countDown();
      try {
        if (!allowWakeupToFinish.await(5, SECONDS)) {
          threadError.compareAndSet(null, new AssertionError("Timed out waiting to finish wakeup"));
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        threadError.compareAndSet(null, e);
      }
      wakeupFinished.set(true);
    });
    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);

    Thread idleThread =
        new Thread(
            () -> {
              try {
                shadowOf(handlerThread.getLooper()).idle();
              } catch (Throwable t) {
                threadError.compareAndSet(null, t);
                wakeupStarted.countDown();
              }
            },
            "IdleHandlerThread");
    Thread releaseThread =
        new Thread(
            () -> {
              try {
                releaseStarted.countDown();
                sequenceFrameReader.release();
                wakeupFinishedBeforeReleaseReturned.set(wakeupFinished.get());
              } catch (Throwable t) {
                threadError.compareAndSet(null, t);
              } finally {
                releaseFinished.countDown();
              }
            },
            "ReleaseSequenceFrameReaderThread");
    try {
      idleThread.start();
      assertThat(wakeupStarted.await(5, SECONDS)).isTrue();
      releaseThread.start();
      assertThat(releaseStarted.await(5, SECONDS)).isTrue();
      assertThat(releaseFinished.await(/* timeout= */ 100, MILLISECONDS)).isFalse();
    } finally {
      allowWakeupToFinish.countDown();
    }
    idleThread.join(5_000);
    releaseThread.join(5_000);
    shadowOf(Util.getCurrentOrMainLooper()).idle();

    assertThat(idleThread.isAlive()).isFalse();
    assertThat(releaseThread.isAlive()).isFalse();
    assertThat(threadError.get()).isNull();
    assertThat(wakeupFinishedBeforeReleaseReturned.get()).isTrue();
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void queueEndOfStream_outputsEosFrame() {
    sequenceFrameReader.queueEndOfStream();
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(sequenceFrameReaderException.get()).isNull();
    assertThat(receivedFrames).containsExactly(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void outputBitmap_thenQueueEndOfStream_outputsBitmapThenEos() {
    TimestampIterator singleFrameIterator =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000, /* frameRate= */ 1f);
    Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);

    sequenceFrameReader.outputBitmap(
        bitmap, singleFrameIterator, /* sequenceOffsetUs= */ 0, /* indexOfItem= */ 0);
    sequenceFrameReader.queueEndOfStream();
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(sequenceFrameReaderException.get()).isNull();
    assertThat(receivedFrames).hasSize(2);
    assertThat(getInternalImage(receivedFrames.get(0))).isInstanceOf(Bitmap.class);
    assertThat(getPresentationTimeUs(receivedFrames.get(0))).isEqualTo(0);
    assertThat(receivedFrames.get(0).frame.getContentTimeUs()).isEqualTo(0);
    assertThat(receivedFrames.get(1)).isEqualTo(END_OF_STREAM_ASYNC_FRAME);
  }

  @Test
  public void outputBitmap_withSequenceOffset_outputsFramesWithIncreasingSequenceTime() {
    TimestampIterator thirtyFrames =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 30f);
    long sequenceOffsetUs = 100_000;

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ thirtyFrames,
        sequenceOffsetUs,
        /* indexOfItem= */ 1);

    assertThat(receivedFrames).hasSize(CAPACITY);
    assertFramePresentationTimes(receivedFrames, /* firstFrameIndex= */ 0, sequenceOffsetUs);
    for (AsyncFrame frame : receivedFrames) {
      assertThat(frame.frame.getMetadata().get(KEY_COMPOSITION_ITEM_INDEX)).isEqualTo(1);
    }

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    // Check that as presentation time increments, sequence time also correctly increments.\
    assertThat(receivedFrames).hasSize(CAPACITY + 1);
    assertFramePresentationTimes(receivedFrames, /* firstFrameIndex= */ 0, sequenceOffsetUs);
  }

  @Test
  public void queueEndOfStream_thenOutputBitmap_outputsEosThenBitmap() {
    // Use a single frame iterator to avoid capacity issues blocking immediate output
    TimestampIterator singleFrameIterator =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000, /* frameRate= */ 1f);
    Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);

    sequenceFrameReader.queueEndOfStream();
    sequenceFrameReader.outputBitmap(
        bitmap, singleFrameIterator, /* sequenceOffsetUs= */ 0, /* indexOfItem= */ 0);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(sequenceFrameReaderException.get()).isNull();
    assertThat(receivedFrames).hasSize(2);
    assertThat(receivedFrames.get(0)).isEqualTo(END_OF_STREAM_ASYNC_FRAME);
    assertThat(getInternalImage(receivedFrames.get(1))).isInstanceOf(Bitmap.class);
    assertThat(getPresentationTimeUs(receivedFrames.get(1))).isEqualTo(0);
    assertThat(receivedFrames.get(1).frame.getContentTimeUs()).isEqualTo(0);
  }

  @Test
  public void queueEndOfStream_multipleTimes_outputsMultipleEosFrames() {
    sequenceFrameReader.queueEndOfStream();
    sequenceFrameReader.queueEndOfStream();
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(sequenceFrameReaderException.get()).isNull();
    assertThat(receivedFrames)
        .containsExactly(END_OF_STREAM_ASYNC_FRAME, END_OF_STREAM_ASYNC_FRAME)
        .inOrder();
  }

  @Test
  public void queueEndOfStream_afterBitmapsFillCapacity_isOutputAfterBitmapsReleased() {
    TimestampIterator capacityPlusOneFrames = createTimestampIterator(CAPACITY + 1);
    Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
    // Queue one more bitmap than the capacity, and EOS. Only the bitmaps filling the capacity
    // should be output immediately.
    sequenceFrameReader.outputBitmap(
        bitmap, capacityPlusOneFrames, /* sequenceOffsetUs= */ 0, /* indexOfItem= */ 0);
    sequenceFrameReader.queueEndOfStream();
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(receivedFrames).hasSize(CAPACITY);
    assertFramePresentationTimes(
        receivedFrames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);

    releaseIfNeeded(receivedFrames.remove(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    // The last bitmap is output, keeping the capacity filled.
    assertThat(receivedFrames).hasSize(CAPACITY);
    assertFramePresentationTimes(
        receivedFrames, /* firstFrameIndex= */ 1, /* sequenceOffsetUs= */ 0);
    assertThat(capacityPlusOneFrames.hasNext()).isFalse();

    releaseIfNeeded(receivedFrames.remove(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    // With no bitmaps left, EOS is output after the remaining bitmaps.
    assertThat(receivedFrames).hasSize(CAPACITY);
    assertFramePresentationTimes(
        receivedFrames.subList(0, CAPACITY - 1),
        /* firstFrameIndex= */ 2,
        /* sequenceOffsetUs= */ 0);
    assertThat(receivedFrames.get(CAPACITY - 1)).isEqualTo(END_OF_STREAM_ASYNC_FRAME);
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void flush_preventsMoreFramesFromBeingOutput() {
    TimestampIterator thirtyFrames =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 30f);

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
        /* timestampIterator= */ thirtyFrames,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    // Trying to output 30 frames, but SequenceFrameReader#CAPACITY is smaller.
    assertThat(receivedFrames).hasSize(CAPACITY);

    sequenceFrameReader.flush();

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    // Once a frame is released, more output can be accepted downstream. But calling flush()
    // clears the remaining frames from the thirtyFrames timestamp iterator.
    assertThat(receivedFrames).hasSize(CAPACITY);
    assertFramePresentationTimes(
        receivedFrames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  public void outputBitmap_withSdrBitmap_outputsImageRawFormatWithSdrColorTransfer() {
    Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
    TimestampIterator singleFrame =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000, /* frameRate= */ 1f);

    sequenceFrameReader.outputBitmap(
        bitmap,
        /* timestampIterator= */ singleFrame,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    assertThat(receivedFrames).hasSize(1);
    Format format = receivedFrames.get(0).frame.getFormat();
    assertThat(format.sampleMimeType).isEqualTo(MimeTypes.IMAGE_RAW);
    assertThat(format.colorInfo).isNotNull();
    assertThat(format.colorInfo.colorTransfer).isEqualTo(C.COLOR_TRANSFER_SDR);
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Config(sdk = 34)
  @Test
  public void outputBitmap_withUltraHdrBitmap_outputsImageJpegRFormatWithSrgbColorTransfer() {
    Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
    Bitmap gainmapBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8);
    Gainmap gainmap = new Gainmap(gainmapBitmap);
    bitmap.setGainmap(gainmap);
    TimestampIterator singleFrame =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000, /* frameRate= */ 1f);

    sequenceFrameReader.outputBitmap(
        bitmap,
        /* timestampIterator= */ singleFrame,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    assertThat(receivedFrames).hasSize(1);
    Format format = receivedFrames.get(0).frame.getFormat();
    assertThat(format.sampleMimeType).isEqualTo(MimeTypes.IMAGE_JPEG_R);
    assertThat(format.colorInfo).isNotNull();
    assertThat(format.colorInfo.colorTransfer).isEqualTo(C.COLOR_TRANSFER_SRGB);
    assertThat(format.colorInfo.colorSpace).isEqualTo(C.COLOR_SPACE_BT709);
    assertThat(format.colorInfo.colorRange).isEqualTo(C.COLOR_RANGE_FULL);
    assertThat(sequenceFrameReaderException.get()).isNull();
  }

  @Test
  @Config(minSdk = 28)
  public void
      outputBitmap_withBitmapToHardwareBufferConverter_reusesHardwareBufferForRepeatedBitmap() {
    HardwareBufferJniWrapper mockJniWrapper = mock(HardwareBufferJniWrapper.class);
    when(mockJniWrapper.nativeCopyBitmapToHardwareBuffer(any(), any())).thenReturn(true);

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri)).build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem))).build();
    List<AsyncFrame> frames = new ArrayList<>();
    SequenceFrameReader frameReader =
        new SequenceFrameReader.Builder()
            .setComposition(composition)
            .setSequenceIndex(0)
            .setFrameConsumer(frames::add)
            .setPlaybackLooper(handlerThread.getLooper())
            .setImageReaderAdapterFactory(new DefaultImageReaderAdapter.Factory())
            .setListener(
                e -> sequenceFrameReaderException.set(e),
                SystemClock.DEFAULT.createHandler(
                    Util.getCurrentOrMainLooper(), /* callback= */ null))
            .setHardwareBufferJniWrapper(mockJniWrapper)
            .build();

    TimestampIterator thirtyFrames =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 30f);
    Bitmap bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);

    frameReader.outputBitmap(bitmap, thirtyFrames, /* sequenceOffsetUs= */ 0, /* indexOfItem= */ 0);

    assertThat(frames).hasSize(CAPACITY);
    for (int i = 0; i < CAPACITY; i++) {
      DefaultHardwareBufferFrame frame = (DefaultHardwareBufferFrame) frames.get(i).frame;
      assertThat(frame).isNotNull();
      assertThat(frame.getHardwareBuffer())
          .isSameInstanceAs(((DefaultHardwareBufferFrame) frames.get(0).frame).getHardwareBuffer());
      assertThat(frame.getInternalImage()).isSameInstanceAs(bitmap);
    }
    assertFramePresentationTimes(frames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);

    releaseIfNeeded(frames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(frames).hasSize(CAPACITY + 1);
    DefaultHardwareBufferFrame frame = (DefaultHardwareBufferFrame) frames.get(CAPACITY).frame;
    assertThat(frame.getHardwareBuffer())
        .isSameInstanceAs(((DefaultHardwareBufferFrame) frames.get(0).frame).getHardwareBuffer());
    assertThat(frame.getInternalImage()).isSameInstanceAs(bitmap);
    assertFramePresentationTimes(frames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);
    assertThat(sequenceFrameReaderException.get()).isNull();

    frameReader.release();
    for (int i = 1; i < frames.size(); i++) {
      releaseIfNeeded(frames.get(i).frame, /* releaseFence= */ null);
    }
  }

  @Test
  @Config(minSdk = 28)
  public void outputBitmap_withConverterAndDifferentBitmap_createsNewHardwareBuffer() {
    HardwareBufferJniWrapper mockJniWrapper = mock(HardwareBufferJniWrapper.class);
    when(mockJniWrapper.nativeCopyBitmapToHardwareBuffer(any(), any())).thenReturn(true);

    EditedMediaItem editedMediaItem1 =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri)).build();
    EditedMediaItem editedMediaItem2 =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri)).build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem1, editedMediaItem2)))
            .build();
    List<AsyncFrame> frames = new ArrayList<>();
    SequenceFrameReader frameReader =
        new SequenceFrameReader.Builder()
            .setComposition(composition)
            .setSequenceIndex(0)
            .setFrameConsumer(frames::add)
            .setPlaybackLooper(handlerThread.getLooper())
            .setImageReaderAdapterFactory(new DefaultImageReaderAdapter.Factory())
            .setListener(
                e -> sequenceFrameReaderException.set(e),
                SystemClock.DEFAULT.createHandler(
                    Util.getCurrentOrMainLooper(), /* callback= */ null))
            .setHardwareBufferJniWrapper(mockJniWrapper)
            .build();

    TimestampIterator singleFrame1 =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000, /* frameRate= */ 1f);
    TimestampIterator singleFrame2 =
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000, /* frameRate= */ 1f);
    Bitmap bitmap1 = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888);
    Bitmap bitmap2 = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888);

    frameReader.outputBitmap(
        bitmap1, singleFrame1, /* sequenceOffsetUs= */ 0, /* indexOfItem= */ 0);
    frameReader.outputBitmap(
        bitmap2, singleFrame2, /* sequenceOffsetUs= */ 10_000, /* indexOfItem= */ 1);

    assertThat(frames).hasSize(2);
    assertThat(getHardwareBuffer(frames.get(0))).isNotNull();
    assertThat(getHardwareBuffer(frames.get(1))).isNotNull();
    assertThat(getHardwareBuffer(frames.get(0)))
        .isNotSameInstanceAs(getHardwareBuffer(frames.get(1)));

    frameReader.release();
    for (AsyncFrame frame : frames) {
      releaseIfNeeded(frame.frame, /* releaseFence= */ null);
    }
  }

  @Test
  @Config(maxSdk = 27)
  public void outputBitmap_belowApi28_outputsRgba8888ImagePlanesFrameMatchingBitmap()
      throws Exception {
    Bitmap bitmap = readBitmap(TEST_PNG_ASSET_PATH);

    sequenceFrameReader.outputBitmap(
        bitmap,
        createTimestampIterator(/* frameCount= */ 1),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    assertThat(receivedFrames).hasSize(1);
    ImagePlanesFrame frame = (ImagePlanesFrame) receivedFrames.get(0).frame;
    assertThat(frame.getFormat().pixelFormat).isEqualTo(PixelFormat.RGBA_8888);
    assertThat(frame.getPlanes()).hasSize(1);
    ImagePlanesFrame.Plane plane = frame.getPlanes().get(0);
    assertThat(plane.getBuffer().isDirect()).isTrue();
    assertThat(plane.getRowStride()).isEqualTo(bitmap.getRowBytes());
    assertThat(plane.getPixelStride()).isEqualTo(4);
    Bitmap actualBitmap = createBitmapFromImagePlanesFrame(frame);
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceArgb8888(
                bitmap, actualBitmap, /* testId= */ null))
        .isEqualTo(0);
  }

  @Test
  @Config(maxSdk = 27)
  public void outputBitmap_belowApi28WithRepeatedFrames_outputsFramesMatchingBitmap()
      throws Exception {
    Bitmap bitmap = readBitmap(TEST_PNG_ASSET_PATH);

    sequenceFrameReader.outputBitmap(
        bitmap,
        createTimestampIterator(/* frameCount= */ 2),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);

    assertThat(receivedFrames).hasSize(2);
    assertFramePresentationTimes(
        receivedFrames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);
    Bitmap firstFrameBitmap =
        createBitmapFromImagePlanesFrame((ImagePlanesFrame) receivedFrames.get(0).frame);
    Bitmap secondFrameBitmap =
        createBitmapFromImagePlanesFrame((ImagePlanesFrame) receivedFrames.get(1).frame);
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceArgb8888(
                bitmap, firstFrameBitmap, /* testId= */ null))
        .isEqualTo(0);
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceArgb8888(
                bitmap, secondFrameBitmap, /* testId= */ null))
        .isEqualTo(0);
  }

  @Test
  @Config(maxSdk = 27)
  public void outputBitmap_belowApi28WithDifferentBitmap_outputsFramesMatchingEachBitmap()
      throws Exception {
    Bitmap bitmap1 = readBitmap(TEST_PNG_ASSET_PATH);
    Bitmap bitmap2 =
        createArgb8888BitmapWithSolidColor(/* width= */ 2, /* height= */ 2, Color.BLUE);

    sequenceFrameReader.outputBitmap(
        bitmap1,
        createTimestampIterator(/* frameCount= */ 1),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    sequenceFrameReader.outputBitmap(
        bitmap2,
        createTimestampIterator(/* frameCount= */ 1),
        /* sequenceOffsetUs= */ 10_000,
        /* indexOfItem= */ 1);

    assertThat(receivedFrames).hasSize(2);
    Bitmap actualBitmap1 =
        createBitmapFromImagePlanesFrame((ImagePlanesFrame) receivedFrames.get(0).frame);
    Bitmap actualBitmap2 =
        createBitmapFromImagePlanesFrame((ImagePlanesFrame) receivedFrames.get(1).frame);
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceArgb8888(
                bitmap1, actualBitmap1, /* testId= */ null))
        .isEqualTo(0);
    assertThat(
            getBitmapAveragePixelAbsoluteDifferenceArgb8888(
                bitmap2, actualBitmap2, /* testId= */ null))
        .isEqualTo(0);
  }

  @Test
  @Config(maxSdk = 27)
  public void outputBitmap_belowApi28WithNonArgb8888Bitmap_throwsIllegalArgumentException() {
    Bitmap rgb565Bitmap =
        Bitmap.createBitmap(/* width= */ 2, /* height= */ 2, Bitmap.Config.RGB_565);
    TimestampIterator timestampIterator = createTimestampIterator(/* frameCount= */ 1);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            sequenceFrameReader.outputBitmap(
                rgb565Bitmap, timestampIterator, /* sequenceOffsetUs= */ 0, /* indexOfItem= */ 0));
  }

  @Test
  public void createInputSurface_returnsNewSurface() {
    SequenceFrameReader frameReader = createFrameReader(new FakeImageReaderAdapterFactory());

    Surface surface1 = frameReader.createInputSurface().getSurface();
    Surface surface2 = frameReader.createInputSurface().getSurface();

    assertThat(surface1).isNotSameInstanceAs(surface2);
    frameReader.release();
  }

  @Test
  public void release_closesAllInputSurfaceImageReaders() {
    List<FakeImageReaderAdapter> imageReaders = new ArrayList<>();
    SequenceFrameReader frameReader =
        createFrameReader((width, height, format, maxImages, usage) -> {
          FakeImageReaderAdapter imageReader = new FakeImageReaderAdapter();
          imageReaders.add(imageReader);
          return imageReader;
        });
    InputSurface unused1 = frameReader.createInputSurface();
    InputSurface unused2 = frameReader.createInputSurface();

    frameReader.release();

    assertThat(imageReaders).hasSize(2);
    assertThat(imageReaders.get(0).isClosed()).isTrue();
    assertThat(imageReaders.get(1).isClosed()).isTrue();
  }

  @Test
  public void releaseInputSurface_closesImageReader() {
    FakeImageReaderAdapter imageReader = new FakeImageReaderAdapter();
    SequenceFrameReader frameReader =
        createFrameReader((width, height, format, maxImages, usage) -> imageReader);
    InputSurface inputSurface = frameReader.createInputSurface();

    inputSurface.release();

    assertThat(imageReader.isClosed()).isTrue();
    frameReader.release();
  }

  @Test
  @Config(sdk = Config.ALL_SDKS) // TODO(b/507008072): Remove when ALL_SDKS is the default.
  public void releaseInputSurface_withFrameInUse_doesNotCloseImageReader() {
    FakeImageReaderAdapter imageReader = new FakeImageReaderAdapter();
    SequenceFrameReader frameReader =
        createFrameReader((width, height, format, maxImages, usage) -> imageReader);
    InputSurface surface = frameReader.createInputSurface();
    surface.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();

    surface.release();

    assertThat(imageReader.isClosed()).isFalse();
  }

  @Test
  @Config(sdk = Config.ALL_SDKS) // TODO(b/507008072): Remove when ALL_SDKS is the default.
  public void
      releaseFrame_afterInputSurfaceReleasedWithRemainingFrameInUse_doesNotCloseImageReader() {
    FakeImageReaderAdapter imageReader = new FakeImageReaderAdapter();
    SequenceFrameReader frameReader =
        createFrameReader((width, height, format, maxImages, usage) -> imageReader);
    InputSurface surface = frameReader.createInputSurface();
    surface.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();
    surface.queueFrame(
        /* presentationTimeUs= */ 33_333,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();
    surface.release();

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(imageReader.isClosed()).isFalse();
  }

  @Test
  @Config(sdk = Config.ALL_SDKS) // TODO(b/507008072): Remove when ALL_SDKS is the default.
  public void releaseFrame_afterInputSurfaceReleased_closesImageReader() {
    FakeImageReaderAdapter imageReader = new FakeImageReaderAdapter();
    SequenceFrameReader frameReader =
        createFrameReader((width, height, format, maxImages, usage) -> imageReader);
    InputSurface surface = frameReader.createInputSurface();
    surface.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();
    surface.release();

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(imageReader.isClosed()).isTrue();
  }

  @Test
  public void queueFrame_withDifferentInputSurfaces_outputsFramesInOrder() {
    SequenceFrameReader frameReader = createFrameReader(new FakeImageReaderAdapterFactory());
    InputSurface inputSurface1 = frameReader.createInputSurface();
    InputSurface inputSurface2 = frameReader.createInputSurface();

    inputSurface1.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();
    inputSurface2.queueFrame(
        /* presentationTimeUs= */ 33_333,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 1,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(sequenceFrameReaderException.get()).isNull();
    assertThat(receivedFrames).hasSize(2);
    assertFramePresentationTimes(
        receivedFrames, /* firstFrameIndex= */ 0, /* sequenceOffsetUs= */ 0);
    frameReader.release();
  }

  @Test
  public void queueFrame_withAdditionalMetadata_addsItToFrameMetadata() {
    SequenceFrameReader frameReader = createFrameReader(new FakeImageReaderAdapterFactory());
    InputSurface inputSurface = frameReader.createInputSurface();

    inputSurface.queueFrame(
        /* presentationTimeUs= */ 0,
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0,
        new Format.Builder().build(),
        /* additionalMetadata= */ ImmutableMap.of("key", "value"));
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(receivedFrames).hasSize(1);
    assertThat(receivedFrames.get(0).frame.getMetadata()).containsEntry("key", "value");
    frameReader.release();
  }

  @Test
  @Config(maxSdk = 27)
  public void createInputSurface_belowApi28_createsImageReaderWithYuv420Format() {
    AtomicInteger capturedPixelFormat = new AtomicInteger();
    SequenceFrameReader frameReader =
        createFrameReader(createPixelFormatCapturingImageReaderFactory(capturedPixelFormat));

    InputSurface unused = frameReader.createInputSurface();

    assertThat(capturedPixelFormat.get()).isEqualTo(ImageFormat.YUV_420_888);
    frameReader.release();
  }

  @Test
  @Config(minSdk = 28)
  public void createInputSurface_fromApi28_createsImageReaderWithPrivateFormatByDefault() {
    AtomicInteger capturedPixelFormat = new AtomicInteger();
    SequenceFrameReader frameReader =
        createFrameReader(createPixelFormatCapturingImageReaderFactory(capturedPixelFormat));

    InputSurface unused = frameReader.createInputSurface();

    assertThat(capturedPixelFormat.get()).isEqualTo(ImageFormat.PRIVATE);
    frameReader.release();
  }

  @Test
  @Config(minSdk = 28)
  public void createInputSurface_fromApi28WithCustomSurfacePixelFormat_usesProvidedFormat() {
    AtomicInteger capturedPixelFormat = new AtomicInteger();
    SequenceFrameReader frameReader =
        createFrameReaderBuilder(createPixelFormatCapturingImageReaderFactory(capturedPixelFormat))
            .setSurfacePixelFormat(ImageFormat.YUV_420_888)
            .build();

    InputSurface unused = frameReader.createInputSurface();

    assertThat(capturedPixelFormat.get()).isEqualTo(ImageFormat.YUV_420_888);
    frameReader.release();
  }

  @Test
  @Config(maxSdk = 27)
  public void queueFrame_belowApi28_outputsImagePlanesFrameWithYuv420Format() {
    SequenceFrameReader frameReader = createFrameReader(new FakeImageReaderAdapterFactory());
    InputSurface surface = frameReader.createInputSurface();

    surface.queueFrame(
        /* presentationTimeUs= */ 0L,
        /* sequenceOffsetUs= */ 0L,
        /* indexOfItem= */ 0,
        new Format.Builder().setWidth(16).setHeight(16).build(),
        /* additionalMetadata= */ ImmutableMap.of());
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(receivedFrames).hasSize(1);
    assertThat(receivedFrames.get(0).frame).isInstanceOf(ImagePlanesFrame.class);
    ImagePlanesFrame frame = (ImagePlanesFrame) receivedFrames.get(0).frame;
    assertThat(frame.getFormat().pixelFormat).isEqualTo(ImageFormat.YUV_420_888);
    assertThat(frame.getPlanes()).hasSize(3);
    frameReader.release();
  }

  @Test
  @Config(maxSdk = 27)
  public void releaseFrame_afterQueueFrameBelowApi28_freesCapacity() {
    SequenceFrameReader frameReader = createFrameReader(new FakeImageReaderAdapterFactory());
    Format inputFormat = new Format.Builder().setWidth(16).setHeight(16).build();
    InputSurface surface = frameReader.createInputSurface();
    for (int i = 0; i < CAPACITY; i++) {
      surface.queueFrame(
          /* presentationTimeUs= */ i * 33_333L,
          /* sequenceOffsetUs= */ 0L,
          /* indexOfItem= */ 0,
          inputFormat,
          /* additionalMetadata= */ ImmutableMap.of());
      shadowOf(handlerThread.getLooper()).idle();
    }

    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(surface.canAcceptFrame()).isTrue();
    assertThat(sequenceFrameReaderException.get()).isNull();
    frameReader.release();
  }

  private SequenceFrameReader createFrameReader(
      ImageReaderAdapter.Factory imageReaderAdapterFactory) {
    return createFrameReaderBuilder(imageReaderAdapterFactory).build();
  }

  private SequenceFrameReader.Builder createFrameReaderBuilder(
      ImageReaderAdapter.Factory imageReaderAdapterFactory) {
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(MP4_ADVANCED_ASSET.uri)).build();
    Composition composition =
        new Composition.Builder(withAudioFrom(ImmutableList.of(editedMediaItem, editedMediaItem)))
            .build();
    return new SequenceFrameReader.Builder()
        .setComposition(composition)
        .setSequenceIndex(0)
        .setFrameConsumer(receivedFrames::add)
        .setPlaybackLooper(handlerThread.getLooper())
        .setImageReaderAdapterFactory(imageReaderAdapterFactory)
        .setListener(
            e -> sequenceFrameReaderException.set(e),
            SystemClock.DEFAULT.createHandler(Util.getCurrentOrMainLooper(), /* callback= */ null))
        .setHardwareBufferJniWrapper(mock(HardwareBufferJniWrapper.class));
  }

  private static ImageReaderAdapter.Factory createPixelFormatCapturingImageReaderFactory(
      AtomicInteger capturedPixelFormat) {
    return (width, height, format, maxImages, usage) -> {
      capturedPixelFormat.set(format);
      return new FakeImageReaderAdapter();
    };
  }

  private static long getPresentationTimeUs(AsyncFrame asyncFrame) {
    Long presentationTimeUs =
        (Long) asyncFrame.frame.getMetadata().get(Frame.KEY_PRESENTATION_TIME_US);
    return presentationTimeUs != null ? presentationTimeUs : asyncFrame.frame.getContentTimeUs();
  }

  private static @Nullable Object getInternalImage(AsyncFrame asyncFrame) {
    if (asyncFrame.frame instanceof DefaultImagePlanesFrame) {
      return ((DefaultImagePlanesFrame) asyncFrame.frame).getInternalImage();
    }
    return ((DefaultHardwareBufferFrame) asyncFrame.frame).getInternalImage();
  }

  private static HardwareBuffer getHardwareBuffer(AsyncFrame asyncFrame) {
    return ((HardwareBufferFrame) asyncFrame.frame).getHardwareBuffer();
  }

  private static Bitmap createBitmapFromImagePlanesFrame(ImagePlanesFrame frame) {
    Format format = frame.getFormat();
    Bitmap bitmap = Bitmap.createBitmap(format.width, format.height, Bitmap.Config.ARGB_8888);
    bitmap.copyPixelsFromBuffer(frame.getPlanes().get(0).getBuffer());
    return bitmap;
  }

  /** Returns a 30 fps {@link TimestampIterator} producing exactly {@code frameCount} timestamps. */
  private static TimestampIterator createTimestampIterator(int frameCount) {
    return new ConstantRateTimestampIterator(
        /* durationUs= */ round(frameCount * (C.MICROS_PER_SECOND / 30f)), /* frameRate= */ 30f);
  }

  /**
   * Asserts that {@code frames} have the presentation times of the 30 fps frames starting at {@code
   * firstFrameIndex}, with sequence presentation times shifted by {@code sequenceOffsetUs}.
   */
  private static void assertFramePresentationTimes(
      List<AsyncFrame> frames, int firstFrameIndex, long sequenceOffsetUs) {
    for (int i = 0; i < frames.size(); i++) {
      long presentationTimeUs = round((firstFrameIndex + i) * (C.MICROS_PER_SECOND / 30f));
      assertThat(getPresentationTimeUs(frames.get(i))).isEqualTo(presentationTimeUs);
      assertThat(frames.get(i).frame.getContentTimeUs())
          .isEqualTo(presentationTimeUs + sequenceOffsetUs);
    }
  }
}
