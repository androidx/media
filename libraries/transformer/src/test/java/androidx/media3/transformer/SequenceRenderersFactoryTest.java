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

import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.oneByteSample;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.sample;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AVC;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_HEVC;
import static androidx.media3.transformer.Composition.KEY_COMPOSITION_ITEM_INDEX;
import static androidx.media3.transformer.DefaultDecoderFactory.KEY_EXYNOS_COMPRESSED_COLOR_FORMAT;
import static androidx.media3.transformer.EditedMediaItemSequence.withAudioFrom;
import static androidx.media3.transformer.EditedMediaItemSequence.withVideoFrom;
import static androidx.media3.transformer.TransformerUtil.releaseIfNeeded;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.Futures.immediateFuture;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Bitmap;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.ConstantRateTimestampIterator;
import androidx.media3.common.util.SystemClock;
import androidx.media3.common.util.Util;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.effect.HardwareBufferJniWrapper;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.image.ExternallyLoadedImageDecoder;
import androidx.media3.exoplayer.metadata.MetadataOutput;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.text.TextOutput;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CodecInfo;
import androidx.media3.transformer.TestUtil.FakeImageReaderAdapter;
import androidx.media3.transformer.TestUtil.FakeImageReaderAdapterFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.base.Supplier;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.primitives.Bytes;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowMediaCodec;
import org.robolectric.shadows.ShadowSystemProperties;

/** Unit test for {@link SequenceRenderersFactory}. */
@RunWith(AndroidJUnit4.class)
public final class SequenceRenderersFactoryTest {

  @Rule
  public final ShadowMediaCodecConfig shadowMediaCodecConfig =
      ShadowMediaCodecConfig.withCodecs(
          /* decoders= */ ImmutableList.of(CODEC_INFO_AVC), /* encoders= */ ImmutableList.of());

  private final List<SequenceFrameReader> createdFrameReaders = new ArrayList<>();
  private final List<AsyncFrame> createdFrames = new ArrayList<>();
  private HandlerThread handlerThread;

  @Before
  public void setUp() {
    handlerThread = new HandlerThread("SequenceRenderersFactoryTest");
    handlerThread.start();
  }

  @After
  public void tearDown() {
    for (SequenceFrameReader frameReader : createdFrameReaders) {
      frameReader.release();
    }
    createdFrameReaders.clear();
    for (AsyncFrame frame : createdFrames) {
      releaseIfNeeded(frame.frame, /* releaseFence= */ null);
    }
    createdFrames.clear();
    shadowOf(handlerThread.getLooper()).idle();
    handlerThread.quitSafely();
    ShadowSystemProperties.reset();
  }

  @Test
  public void hardwareBufferImageRenderer_implementsRendererWakeupListener_andForwardsWakeup()
      throws Exception {
    SequenceRenderersFactory factory =
        createFactoryForHardwareBuffer(/* sequenceFrameReaderSupplier= */ () -> null);
    Renderer imageRenderer = createRenderer(factory, C.TRACK_TYPE_IMAGE);

    assertThat(imageRenderer).isInstanceOf(SequenceFrameReader.RendererWakeupListener.class);
    FakeWakeupListener fakeWakeupListener = new FakeWakeupListener();

    imageRenderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, fakeWakeupListener);
    ((SequenceFrameReader.RendererWakeupListener) imageRenderer).onWakeup();

    assertThat(fakeWakeupListener.onWakeupCalled).isTrue();
  }

  @Test
  public void hardwareBufferImageRenderer_onEnabledRegistersWakeupListener_onDisabledUnregisters()
      throws Exception {
    List<AsyncFrame> receivedFrames = new ArrayList<>();
    EditedMediaItemSequence sequence = createSequence();
    SequenceFrameReader sequenceFrameReader =
        createSequenceFrameReader(sequence, receivedFrames, handlerThread.getLooper());
    SequenceRenderersFactory factory = createFactoryForHardwareBuffer(() -> sequenceFrameReader);
    Renderer imageRenderer = createRenderer(factory, C.TRACK_TYPE_IMAGE);
    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(new FakeTimeline(), sequence);
    enableRenderer(imageRenderer, timeline);
    FakeWakeupListener fakeWakeupListener = new FakeWakeupListener();
    imageRenderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, fakeWakeupListener);

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 2f),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(fakeWakeupListener.onWakeupCalled).isTrue();

    fakeWakeupListener.onWakeupCalled = false;
    imageRenderer.disable();

    releaseIfNeeded(receivedFrames.get(1).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(fakeWakeupListener.onWakeupCalled).isFalse();
  }

  @Test
  public void hardwareBufferVideoRenderer_implementsRendererWakeupListener_andForwardsWakeup()
      throws Exception {
    SequenceRenderersFactory factory =
        createFactoryForHardwareBuffer(/* sequenceFrameReaderSupplier= */ () -> null);
    Renderer videoRenderer = createRenderer(factory, C.TRACK_TYPE_VIDEO);

    assertThat(videoRenderer).isInstanceOf(SequenceFrameReader.RendererWakeupListener.class);
    FakeWakeupListener fakeWakeupListener = new FakeWakeupListener();

    videoRenderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, fakeWakeupListener);
    ((SequenceFrameReader.RendererWakeupListener) videoRenderer).onWakeup();

    assertThat(fakeWakeupListener.onWakeupCalled).isTrue();
  }

  @Test
  public void hardwareBufferVideoRenderer_onEnabledRegistersWakeupListener_onDisabledUnregisters()
      throws Exception {
    List<AsyncFrame> receivedFrames = new ArrayList<>();
    EditedMediaItemSequence sequence = createSequence();
    SequenceFrameReader sequenceFrameReader =
        createSequenceFrameReader(sequence, receivedFrames, handlerThread.getLooper());

    SequenceRenderersFactory factory = createFactoryForHardwareBuffer(() -> sequenceFrameReader);
    Renderer videoRenderer = createRenderer(factory, C.TRACK_TYPE_VIDEO);

    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(new FakeTimeline(), sequence);
    enableRenderer(videoRenderer, timeline);
    FakeWakeupListener fakeWakeupListener = new FakeWakeupListener();
    videoRenderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, fakeWakeupListener);

    sequenceFrameReader.outputBitmap(
        Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888),
        new ConstantRateTimestampIterator(/* durationUs= */ 1_000_000, /* frameRate= */ 2f),
        /* sequenceOffsetUs= */ 0,
        /* indexOfItem= */ 0);
    releaseIfNeeded(receivedFrames.get(0).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(fakeWakeupListener.onWakeupCalled).isTrue();

    fakeWakeupListener.onWakeupCalled = false;
    videoRenderer.disable();

    releaseIfNeeded(receivedFrames.get(1).frame, /* releaseFence= */ null);
    shadowOf(handlerThread.getLooper()).idle();

    assertThat(fakeWakeupListener.onWakeupCalled).isFalse();
  }

  @Test
  public void
      hardwareBufferVideoRenderer_releasingAndReinitializingCodec_closesPreviousInputSurfaceAndCreatesNewOne()
          throws Exception {
    List<AsyncFrame> receivedFrames = new ArrayList<>();
    List<FakeImageReaderAdapter> imageReaders = new ArrayList<>();
    EditedMediaItemSequence sequence = createSequence();
    SequenceFrameReader sequenceFrameReader =
        createSequenceFrameReader(
            sequence,
            receivedFrames,
            handlerThread.getLooper(),
            (width, height, format, maxImages, usage) -> {
              FakeImageReaderAdapter imageReader = new FakeImageReaderAdapter();
              imageReaders.add(imageReader);
              return imageReader;
            });
    SequenceRenderersFactory factory = createFactoryForHardwareBuffer(() -> sequenceFrameReader);
    Renderer videoRenderer = createRenderer(factory, C.TRACK_TYPE_VIDEO);
    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(new FakeTimeline(), sequence);
    Format videoFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(640)
            .setHeight(360)
            .build();

    enableRenderer(videoRenderer, timeline, /* periodIndex= */ 0, videoFormat);
    videoRenderer.render(/* positionUs= */ 0L, /* elapsedRealtimeUs= */ 0L);

    assertThat(imageReaders).hasSize(1);
    assertThat(imageReaders.get(0).isClosed()).isFalse();

    videoRenderer.disable();
    videoRenderer.reset();

    assertThat(imageReaders.get(0).isClosed()).isTrue();

    enableRenderer(videoRenderer, timeline, /* periodIndex= */ 0, videoFormat);
    videoRenderer.render(/* positionUs= */ 0L, /* elapsedRealtimeUs= */ 0L);

    assertThat(imageReaders).hasSize(2);
    assertThat(imageReaders.get(1).isClosed()).isFalse();
  }

  @Test
  public void hardwareBufferVideoRenderer_reenabledAfterStop_doesNotAttachStaleHagc()
      throws Exception {
    List<AsyncFrame> receivedFrames = new ArrayList<>();
    EditedMediaItemSequence sequence = createVideoSequence();
    SequenceFrameReader sequenceFrameReader =
        createSequenceFrameReader(
            sequence,
            receivedFrames,
            handlerThread.getLooper(),
            new FakeImageReaderAdapterFactory());
    Renderer videoRenderer =
        createRenderer(
            createFactoryForHardwareBuffer(() -> sequenceFrameReader), C.TRACK_TYPE_VIDEO);
    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(new FakeTimeline(), sequence);
    Format videoFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(640)
            .setHeight(360)
            .build();

    enableRenderer(
        videoRenderer,
        timeline,
        /* periodIndex= */ 0,
        videoFormat,
        /* fakeSampleStreamItems= */ ImmutableList.of(
            sampleWithHagc(new byte[] {1, 2, 3}), END_OF_STREAM_ITEM));
    renderUntilFrameCount(videoRenderer, receivedFrames, /* frameCount= */ 1);
    // Stopping the player disables the renderer, and preparing it again re-enables it with the
    // same timestamps. Metadata queued before the stop must not be attached after it.
    videoRenderer.disable();
    // Enable the renderer again, with a frame at the same time but without HAGC metadata.
    enableRenderer(videoRenderer, timeline, /* periodIndex= */ 0, videoFormat);
    renderUntilFrameCount(videoRenderer, receivedFrames, /* frameCount= */ 2);

    assertThat(receivedFrames.get(0).frame.getMetadata().get(Frame.KEY_HDR_ST2094_50_INFO))
        .isEqualTo(new byte[] {1, 2, 3});
    assertThat(receivedFrames.get(1).frame.getMetadata())
        .doesNotContainKey(Frame.KEY_HDR_ST2094_50_INFO);
  }

  // TODO: b/390604981 - Once the asynchronous ShadowMediaCodec offers more than one input buffer,
  // test that frames still in the decoder when the renderer moves to the next item keep the HAGC
  // of their item.

  @Test
  @SuppressWarnings("deprecation") // Uses deprecated CompositionFrameMetadata.
  public void hardwareBufferImageRenderer_loopingSequence_wrapsItemIndexInFrameMetadata()
      throws Exception {
    List<AsyncFrame> receivedFrames = new ArrayList<>();
    EditedMediaItemSequence loopingSequence =
        new EditedMediaItemSequence.Builder(ImmutableSet.of(C.TRACK_TYPE_AUDIO))
            .addItems(createSequence().editedMediaItems)
            .setIsLooping(true)
            .build();
    SequenceFrameReader sequenceFrameReader =
        createSequenceFrameReader(loopingSequence, receivedFrames, handlerThread.getLooper());
    Renderer imageRenderer =
        createRenderer(
            createFactoryForHardwareBuffer(() -> sequenceFrameReader), C.TRACK_TYPE_IMAGE);
    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(
            new FakeTimeline(
                new FakeTimeline.TimelineWindowDefinition(/* periodCount= */ 2, /* id= */ 0)),
            loopingSequence);
    enableRenderer(imageRenderer, timeline, /* periodIndex= */ 1);

    while (receivedFrames.isEmpty()) {
      imageRenderer.render(/* positionUs= */ 0L, /* elapsedRealtimeUs= */ 0L);
    }

    CompositionFrameMetadata metadata =
        (CompositionFrameMetadata)
            receivedFrames
                .get(0)
                .frame
                .getMetadata()
                .get(CompositionFrameMetadata.KEY_COMPOSITION_FRAME_METADATA);
    assertThat(metadata.itemIndex).isEqualTo(0);
    assertThat(receivedFrames.get(0).frame.getMetadata().get(KEY_COMPOSITION_ITEM_INDEX))
        .isEqualTo(0);
  }

  @Test
  @Config(sdk = 36)
  public void hardwareBufferVideoRenderer_exynosVendorApiLevel34_disablesSbwc() throws Exception {
    ShadowSystemProperties.override("ro.vendor.api_level", "34");
    AtomicReference<@Nullable MediaFormat> configuredFormat = new AtomicReference<>();
    shadowMediaCodecConfig.addCodec(
        new CodecInfo(
            /* codecName= */ "c2.exynos.hevc.decoder",
            CODEC_INFO_HEVC.mimeType,
            CODEC_INFO_HEVC.profileLevels,
            CODEC_INFO_HEVC.colorFormats),
        /* isEncoder= */ false,
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 0,
            /* outputBufferSize= */ 0,
            new ShadowMediaCodec.CodecConfig.Codec() {
              @Override
              public void process(ByteBuffer in, ByteBuffer out) {}

              @Override
              public void onConfigured(
                  MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
                configuredFormat.set(format);
              }
            }));
    EditedMediaItemSequence sequence = createVideoSequence();
    SequenceFrameReader sequenceFrameReader =
        createSequenceFrameReader(
            sequence,
            /* receivedFrames= */ new ArrayList<>(),
            handlerThread.getLooper(),
            new FakeImageReaderAdapterFactory());
    Renderer videoRenderer =
        createRenderer(
            createFactoryForHardwareBuffer(/* sequenceFrameReaderSupplier= */ () ->
                sequenceFrameReader),
            C.TRACK_TYPE_VIDEO);
    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(new FakeTimeline(), sequence);
    Format videoFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setWidth(1_920)
            .setHeight(1_080)
            .build();

    enableRenderer(videoRenderer, timeline, /* periodIndex= */ 0, videoFormat);
    videoRenderer.render(/* positionUs= */ 0L, /* elapsedRealtimeUs= */ 0L);
    videoRenderer.disable();
    videoRenderer.reset();

    assertThat(checkNotNull(configuredFormat.get()).getInteger(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT))
        .isEqualTo(0);
  }

  private static SequenceRenderersFactory createFactoryForHardwareBuffer(
      Supplier<SequenceFrameReader> sequenceFrameReaderSupplier) {
    return SequenceRenderersFactory.createForHardwareBuffer(
        getApplicationContext(),
        new PlaybackAudioGraphWrapper(
            new DefaultAudioMixer.Factory(),
            new DefaultAudioSink.Builder(getApplicationContext()).build(),
            new FakeClock(/* isAutoAdvancing= */ true)),
        new ExternallyLoadedImageDecoder.Factory(request ->
            immediateFuture(
                Bitmap.createBitmap(/* width= */ 1, /* height= */ 1, Bitmap.Config.ARGB_8888))),
        /* inputIndex= */ 0,
        /* videoPrewarmingEnabled= */ false,
        /* compositionRendererListener= */ mock(
            SequenceRenderersFactory.CompositionRendererListener.class),
        sequenceFrameReaderSupplier,
        /* lateThresholdToDropInputUs= */ 0);
  }

  private static Renderer createRenderer(
      SequenceRenderersFactory factory, @C.TrackType int trackType) {
    Renderer[] renderers =
        factory.createRenderers(
            /* eventHandler= */ new Handler(Looper.getMainLooper()),
            /* videoRendererEventListener= */ mock(VideoRendererEventListener.class),
            /* audioRendererEventListener= */ mock(AudioRendererEventListener.class),
            /* textRendererOutput= */ mock(TextOutput.class),
            /* metadataRendererOutput= */ mock(MetadataOutput.class));
    for (Renderer renderer : renderers) {
      if (renderer.getTrackType() == trackType) {
        return renderer;
      }
    }
    throw new IllegalStateException("No renderer found for track type: " + trackType);
  }

  private static EditedMediaItemSequence createSequence() {
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri("https://example.com"))
            .setDurationUs(1_000_000)
            .build();
    return withAudioFrom(ImmutableList.of(editedMediaItem));
  }

  private static EditedMediaItemSequence createVideoSequence() {
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri("https://example.com"))
            .setDurationUs(1_000_000)
            .build();
    return withVideoFrom(ImmutableList.of(editedMediaItem));
  }

  private SequenceFrameReader createSequenceFrameReader(
      EditedMediaItemSequence sequence, List<AsyncFrame> receivedFrames, Looper looper) {
    return createSequenceFrameReader(
        sequence, receivedFrames, looper, new DefaultImageReaderAdapter.Factory());
  }

  private SequenceFrameReader createSequenceFrameReader(
      EditedMediaItemSequence sequence,
      List<AsyncFrame> receivedFrames,
      Looper looper,
      ImageReaderAdapter.Factory imageReaderAdapterFactory) {
    Composition composition = new Composition.Builder(sequence, createSequence()).build();
    HardwareBufferJniWrapper mockJniWrapper = mock(HardwareBufferJniWrapper.class);
    when(mockJniWrapper.nativeCopyBitmapToHardwareBuffer(any(), any())).thenReturn(true);
    SequenceFrameReader frameReader =
        new SequenceFrameReader.Builder()
            .setComposition(composition)
            .setSequenceIndex(0)
            .setFrameConsumer(frame -> {
              createdFrames.add(frame);
              receivedFrames.add(frame);
            })
            .setPlaybackLooper(looper)
            .setImageReaderAdapterFactory(imageReaderAdapterFactory)
            .setListener(
                e -> {},
                SystemClock.DEFAULT.createHandler(
                    Util.getCurrentOrMainLooper(), /* callback= */ null))
            .setHardwareBufferJniWrapper(mockJniWrapper)
            .build();
    createdFrameReaders.add(frameReader);
    return frameReader;
  }

  private static void enableRenderer(Renderer renderer, Timeline timeline)
      throws ExoPlaybackException {
    enableRenderer(renderer, timeline, /* periodIndex= */ 0);
  }

  private static void enableRenderer(Renderer renderer, Timeline timeline, int periodIndex)
      throws ExoPlaybackException {
    Format imageFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.APPLICATION_EXTERNALLY_LOADED_IMAGE)
            .setTileCountHorizontal(1)
            .setTileCountVertical(1)
            .build();
    enableRenderer(renderer, timeline, periodIndex, imageFormat);
  }

  private static void enableRenderer(
      Renderer renderer, Timeline timeline, int periodIndex, Format format)
      throws ExoPlaybackException {
    enableRenderer(
        renderer,
        timeline,
        periodIndex,
        format,
        ImmutableList.of(
            oneByteSample(/* timeUs= */ 0L, C.BUFFER_FLAG_KEY_FRAME), END_OF_STREAM_ITEM));
  }

  private static void enableRenderer(
      Renderer renderer,
      Timeline timeline,
      int periodIndex,
      Format format,
      List<FakeSampleStreamItem> fakeSampleStreamItems)
      throws ExoPlaybackException {
    FakeSampleStream fakeSampleStream =
        new FakeSampleStream(
            new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
            /* mediaSourceEventDispatcher= */ null,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            format,
            fakeSampleStreamItems);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.init(/* index= */ 0, PlayerId.UNSET, SystemClock.DEFAULT);
    renderer.setTimeline(timeline);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        /* positionUs= */ 0L,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 0L,
        new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(periodIndex)));
  }

  /**
   * Calls {@link Renderer#render} until the frame reader has received {@code frameCount} frames.
   *
   * <p>The renderer hands each frame to the frame reader as soon as the decoder outputs it,
   * whatever the position. This can take several calls: a frame leaves the decoder in a later call
   * than the one that queued its sample, and the frame reader takes one frame at a time.
   */
  private static void renderUntilFrameCount(
      Renderer renderer, List<AsyncFrame> receivedFrames, int frameCount)
      throws ExoPlaybackException {
    while (receivedFrames.size() < frameCount) {
      renderer.render(/* positionUs= */ 0L, /* elapsedRealtimeUs= */ 0L);
    }
  }

  /**
   * Returns a one-byte key frame sample at time zero with the given HAGC payload as supplemental
   * data.
   */
  private static FakeSampleStreamItem sampleWithHagc(byte[] hagcPayload) {
    // The sample size, the sample, then the HAGC T.35 header and payload.
    byte[] sampleData =
        Bytes.concat(createByteArray(0, 0, 0, 1, 0, 0xB5, 0x00, 0x90, 0x00, 0x01), hagcPayload);
    return sample(
        /* timeUs= */ 0L,
        C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
        sampleData);
  }

  private static final class FakeWakeupListener implements Renderer.WakeupListener {
    private boolean onWakeupCalled;

    @Override
    public void onSleep() {}

    @Override
    public void onWakeup() {
      onWakeupCalled = true;
    }
  }
}
