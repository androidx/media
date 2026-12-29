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

import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AVC;
import static androidx.media3.transformer.EditedMediaItemSequence.withVideoFrom;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.media.MediaCodec;
import android.media.MediaCodec.BufferInfo;
import android.media.metrics.LogSessionId;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ConstantRateTimestampIterator;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.ListenerSet;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameProcessor;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.HardwareBufferFrame;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.test.utils.FakeFrameProcessor;
import androidx.media3.test.utils.FakeFrameWriter;
import androidx.media3.test.utils.FakeHardwareBufferJniWrapper;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.media3.transformer.PacketConsumerVideoSampleExporter.FrameWriterEncoderFactory;
import androidx.media3.transformer.PacketConsumerVideoSampleExporter.MetadataRecordingFrameWriter;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link PacketConsumerVideoSampleExporter}. */
@RunWith(AndroidJUnit4.class)
public final class PacketConsumerVideoSampleExporterTest {

  // Generous timeout for async thread assertions on slow CI hosts.
  private static final long TIMEOUT_MS = 10_000;
  private static final int TEST_BITMAP_SIZE = 64;
  // Name of the exporter thread created by PacketConsumerVideoSampleExporter.
  private static final String EXPORTER_THREAD_NAME =
      "Transformer:PacketConsumerVideoSampleExporter";
  private static final Format LANDSCAPE_FORMAT =
      new Format.Builder()
          .setWidth(1920)
          .setHeight(1080)
          .setFrameRate(30)
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();

  @Rule
  public final ShadowMediaCodecConfig shadowMediaCodecConfig =
      ShadowMediaCodecConfig.withCodecs(
          /* decoders= */ ImmutableList.of(), /* encoders= */ ImmutableList.of(CODEC_INFO_AVC));

  private FakeEncoderFactory fakeEncoderFactory;
  private PacketConsumerVideoSampleExporter exporter;

  @Before
  public void setUp() {
    fakeEncoderFactory = new FakeEncoderFactory();
    exporter =
        createExporter(new FakeFrameProcessor.Factory(/* shouldCompleteIncomingFrames= */ true));
  }

  @After
  public void tearDown() {
    exporter.release();
  }

  @Test
  public void isVideoFormatSupported_withDifferentFormatMimeType_ignoresFormatMimeType() {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));

    boolean isSupported =
        factory.isVideoFormatSupported(
            LANDSCAPE_FORMAT.buildUpon().setSampleMimeType(MimeTypes.IMAGE_RAW).build());

    assertThat(isSupported).isTrue();
    assertThat(fakeEncoderFactory.checkedFormats.get(0).sampleMimeType)
        .isEqualTo(MimeTypes.VIDEO_H264);
  }

  @Test
  public void
      isVideoFormatSupported_whenRequestedMimeTypeUnsupportedByDevice_fallsBackToSupportedMimeType() {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H265,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(
                MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264));

    boolean isSupported = factory.isVideoFormatSupported(LANDSCAPE_FORMAT);

    assertThat(isSupported).isTrue();
    assertThat(fakeEncoderFactory.checkedFormats.get(0).sampleMimeType)
        .isEqualTo(MimeTypes.VIDEO_H264);
  }

  @Test
  public void isVideoFormatSupported_whenNoMimeTypeSupportedByBothEncoderAndMuxer_returnsFalse() {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_VP9));

    boolean isSupported = factory.isVideoFormatSupported(LANDSCAPE_FORMAT);

    assertThat(isSupported).isFalse();
    assertThat(fakeEncoderFactory.checkedFormats).isEmpty();
  }

  @Test
  public void isVideoFormatSupported_hdrColorWithoutHdrEncoder_returnsFalse() {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));
    Format hdrFormat =
        LANDSCAPE_FORMAT
            .buildUpon()
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(C.COLOR_SPACE_BT2020)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setColorTransfer(C.COLOR_TRANSFER_HLG)
                    .build())
            .build();

    boolean isSupported = factory.isVideoFormatSupported(hdrFormat);

    assertThat(isSupported).isFalse();
    assertThat(fakeEncoderFactory.checkedFormats).isEmpty();
  }

  @Test
  public void isVideoFormatSupported_noColorInfo_checksMimeTypeWithEncoder() {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));

    boolean isSupported =
        factory.isVideoFormatSupported(LANDSCAPE_FORMAT.buildUpon().setColorInfo(null).build());

    assertThat(isSupported).isTrue();
    assertThat(fakeEncoderFactory.checkedFormats.get(0).sampleMimeType)
        .isEqualTo(MimeTypes.VIDEO_H264);
  }

  @Test
  public void isVideoFormatSupported_rotatedFormat_checksUnrotatedSize() {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));

    boolean isSupported =
        factory.isVideoFormatSupported(
            LANDSCAPE_FORMAT.buildUpon().setRotationDegrees(270).build());

    assertThat(isSupported).isTrue();
    Format checkedFormat = fakeEncoderFactory.checkedFormats.get(0);
    assertThat(checkedFormat.rotationDegrees).isEqualTo(0);
    assertThat(checkedFormat.width).isEqualTo(1920);
    assertThat(checkedFormat.height).isEqualTo(1080);
  }

  @Test
  public void isVideoFormatSupported_withInputFormat_passesOnlyEncoderFields() {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));
    Format formatWithInputFields =
        LANDSCAPE_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs("hvc1.1.6.L93.B0")
            .setAverageBitrate(10_000_000)
            .setPixelFormat(PixelFormat.RGBA_8888)
            .setRotationDegrees(90)
            .build();

    boolean isSupported = factory.isVideoFormatSupported(formatWithInputFields);

    assertThat(isSupported).isTrue();
    assertThat(fakeEncoderFactory.checkedFormats)
        .containsExactly(
            new Format.Builder()
                .setWidth(1920)
                .setHeight(1080)
                .setFrameRate(30)
                .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
                .setPixelFormat(PixelFormat.RGBA_8888)
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .build());
  }

  @Test
  public void isVideoFormatSupported_encoderFactoryRejectsFormat_returnsFalse() {
    fakeEncoderFactory.setIsSupported(false);
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));

    boolean isSupported = factory.isVideoFormatSupported(LANDSCAPE_FORMAT);

    assertThat(isSupported).isFalse();
  }

  @Test
  public void createForVideoEncoding_afterSupportCheck_createsEncoderWithSameFormatAsSupportCheck()
      throws Exception {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));
    Format format =
        LANDSCAPE_FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.IMAGE_RAW)
            .setRotationDegrees(270)
            .build();

    boolean unusedIsSupported = factory.isVideoFormatSupported(format);
    Codec unusedEncoder = factory.createForVideoEncoding(format, /* logSessionId= */ null);

    assertThat(fakeEncoderFactory.createdFormats)
        .containsExactlyElementsIn(fakeEncoderFactory.checkedFormats);
  }

  @Test
  public void createForVideoEncoding_rotatedFormat_setsExporterMuxerInputFormatRotation()
      throws Exception {
    FrameWriterEncoderFactory factory =
        createFactory(
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));
    Format rotatedFormat = LANDSCAPE_FORMAT.buildUpon().setRotationDegrees(270).build();

    Codec unusedEncoder = factory.createForVideoEncoding(rotatedFormat, /* logSessionId= */ null);

    assertThat(exporter.getMuxerInputFormat())
        .isEqualTo(
            LANDSCAPE_FORMAT
                .buildUpon()
                .setSampleMimeType(MimeTypes.VIDEO_H264)
                .setRotationDegrees(270)
                .build());
  }

  @Test
  public void queueInputFrame_withHagcPayload_forwardsFrameAndAttachesSupplementalData()
      throws Exception {
    setUpEncoderWithOutputBuffer(/* presentationTimeUs= */ 12_345);
    FakeFrameWriter fakeFrameWriter = new FakeFrameWriter();
    MetadataRecordingFrameWriter frameWriter =
        exporter.new MetadataRecordingFrameWriter(fakeFrameWriter);
    Frame frame =
        createFrame(
            /* contentTimeUs= */ 12_345,
            ImmutableMap.of(Frame.KEY_HDR_ST2094_50_INFO, new byte[] {1, 2, 3}));

    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);
    DecoderInputBuffer muxerInputBuffer = checkNotNull(exporter.getMuxerInputBuffer());

    assertThat(fakeFrameWriter.queuedFrames).containsExactly(frame);
    assertThat(muxerInputBuffer.hasSupplementalData()).isTrue();
    byte[] supplementalData = new byte[checkNotNull(muxerInputBuffer.supplementalData).remaining()];
    muxerInputBuffer.supplementalData.get(supplementalData);
    // 5-byte HAGC (ST 2094-50) ITU-T T.35 header followed by the {1, 2, 3} payload queued above.
    assertThat(supplementalData)
        .isEqualTo(new byte[] {(byte) 0xB5, 0x00, (byte) 0x90, 0x00, 0x01, 1, 2, 3});
  }

  @Test
  public void queueInputFrame_withoutHagcPayload_forwardsFrameWithoutSupplementalData()
      throws Exception {
    setUpEncoderWithOutputBuffer(/* presentationTimeUs= */ 12_345);
    FakeFrameWriter fakeFrameWriter = new FakeFrameWriter();
    MetadataRecordingFrameWriter frameWriter =
        exporter.new MetadataRecordingFrameWriter(fakeFrameWriter);
    Frame frame = createFrame(/* contentTimeUs= */ 12_345, /* metadata= */ ImmutableMap.of());

    frameWriter.queueInputFrame(frame, /* writeCompleteFence= */ null);
    DecoderInputBuffer muxerInputBuffer = checkNotNull(exporter.getMuxerInputBuffer());

    assertThat(fakeFrameWriter.queuedFrames).containsExactly(frame);
    assertThat(muxerInputBuffer.hasSupplementalData()).isFalse();
  }

  @Test
  public void getMuxerInputBuffer_retriedForSameBuffer_keepsHagcPayload() throws Exception {
    setUpEncoderWithOutputBuffer(/* presentationTimeUs= */ 12_345);
    MetadataRecordingFrameWriter frameWriter =
        exporter.new MetadataRecordingFrameWriter(new FakeFrameWriter());
    frameWriter.queueInputFrame(
        createFrame(
            /* contentTimeUs= */ 12_345,
            ImmutableMap.of(Frame.KEY_HDR_ST2094_50_INFO, new byte[] {1, 2, 3})),
        /* writeCompleteFence= */ null);

    boolean firstBufferHasSupplementalData =
        checkNotNull(exporter.getMuxerInputBuffer()).hasSupplementalData();
    // Request the same buffer again, simulating the muxer not accepting the previous call.
    boolean secondBufferHasSupplementalData =
        checkNotNull(exporter.getMuxerInputBuffer()).hasSupplementalData();
    exporter.releaseMuxerInputBuffer();
    boolean bufferAfterReleaseHasSupplementalData =
        checkNotNull(exporter.getMuxerInputBuffer()).hasSupplementalData();

    assertThat(firstBufferHasSupplementalData).isTrue();
    assertThat(secondBufferHasSupplementalData).isTrue();
    assertThat(bufferAfterReleaseHasSupplementalData).isFalse();
  }

  @Test
  public void getInput_withQueuedBitmap_runsCallbacksOnExporterThread() throws Exception {
    exporter.release();
    RecordingFrameProcessor.Factory frameProcessorFactory =
        new RecordingFrameProcessor.Factory(/* notifyListenerOnQueue= */ true);
    exporter = createExporter(frameProcessorFactory);
    RecordingFrameProcessor frameProcessor = checkNotNull(frameProcessorFactory.createdProcessor);

    queueSingleBitmapFrame(exporter);
    boolean frameQueued = frameProcessor.frameQueuedLatch.await(TIMEOUT_MS, MILLISECONDS);
    boolean listenerCalled = frameProcessor.listenerCallbackLatch.await(TIMEOUT_MS, MILLISECONDS);

    assertThat(frameQueued).isTrue();
    assertThat(listenerCalled).isTrue();
    // Incoming frames are posted onto the exporter thread before aggregation and FrameProcessor
    // queueing, and FrameProcessor.Listener callbacks are dispatched on the same thread.
    Thread exporterThread = checkNotNull(frameProcessor.queueThread.get());
    assertThat(exporterThread.getName()).isEqualTo(EXPORTER_THREAD_NAME);
    assertThat(frameProcessor.listenerThread.get()).isSameInstanceAs(exporterThread);
  }

  @Test
  @Config(minSdk = 28) // SequenceFrameReader outputs HardwareBufferFrame only on API 28+.
  public void release_withInFlightFrame_closesProcessorBeforeFramesAndQuits() throws Exception {
    exporter.release();
    // Leave the queued frame in flight (skip onFrameProcessed) so release() must tear it down.
    RecordingFrameProcessor.Factory frameProcessorFactory =
        new RecordingFrameProcessor.Factory(/* notifyListenerOnQueue= */ false);
    exporter = createExporter(frameProcessorFactory);
    RecordingFrameProcessor frameProcessor = checkNotNull(frameProcessorFactory.createdProcessor);
    queueSingleBitmapFrame(exporter);
    assertThat(frameProcessor.frameQueuedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();

    exporter.release();
    // Capture isClosed() immediately on return to verify release() drained the queued
    // frame-release callback before returning and quitting the exporter thread.
    HardwareBufferFrame hardwareBufferFrame =
        (HardwareBufferFrame) checkNotNull(frameProcessor.inFlightFrame.get());
    boolean bufferClosedOnReleaseReturn = hardwareBufferFrame.getHardwareBuffer().isClosed();
    Thread exporterThread = checkNotNull(frameProcessor.queueThread.get());
    exporterThread.join(TIMEOUT_MS);

    assertThat(frameProcessor.closeThread.get()).isSameInstanceAs(exporterThread);
    // FrameProcessor.close() must run before the in-flight frame handle is released.
    assertThat(frameProcessor.frameReleasedDuringProcessorClose.get()).isFalse();
    assertThat(bufferClosedOnReleaseReturn).isTrue();
    assertThat(exporterThread.isAlive()).isFalse();
  }

  @Test
  public void release_whenProcessorCloseThrows_throwsExceptionAndQuits() throws Exception {
    exporter.release();
    RuntimeException closeException = new RuntimeException("close failure");
    AtomicReference<Thread> closeThread = new AtomicReference<>();
    exporter =
        createExporter(/* frameProcessorFactory= */ (output, listenerExecutor, listener) ->
            new FrameProcessor() {
              @Override
              public boolean queue(List<AsyncFrame> frames) {
                return true;
              }

              @Override
              public void signalEndOfStream() {}

              @Override
              public void close() {
                closeThread.set(Thread.currentThread());
                throw closeException;
              }
            });

    IllegalStateException thrown = assertThrows(IllegalStateException.class, exporter::release);
    Thread exporterThread = checkNotNull(closeThread.get());
    exporterThread.join(TIMEOUT_MS);

    assertThat(thrown).hasCauseThat().hasCauseThat().isSameInstanceAs(closeException);
    assertThat(exporterThread.isAlive()).isFalse();
  }

  @Test
  public void createForVideoEncoding_duringRelease_releasesEncoderAndThrows() throws Exception {
    Codec createdEncoder = mock(Codec.class);
    when(createdEncoder.getOutputFormat()).thenReturn(LANDSCAPE_FORMAT);
    Codec.EncoderFactory releasingEncoderFactory =
        new Codec.EncoderFactory() {
          @Override
          public Codec createForAudioEncoding(Format format, @Nullable LogSessionId logSessionId) {
            throw new UnsupportedOperationException();
          }

          @Override
          public Codec createForVideoEncoding(Format format, @Nullable LogSessionId logSessionId) {
            // Simulate release() completing while codec creation is blocked outside lock.
            exporter.release();
            return createdEncoder;
          }
        };
    FrameWriterEncoderFactory factory =
        exporter
        .new FrameWriterEncoderFactory(
            releasingEncoderFactory,
            /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
            /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264));

    assertThrows(
        ExportException.class,
        () -> factory.createForVideoEncoding(LANDSCAPE_FORMAT, /* logSessionId= */ null));

    verify(createdEncoder).release();
    assertThat(exporter.getMuxerInputFormat()).isNull();
  }

  private PacketConsumerVideoSampleExporter createExporter(
      FrameProcessor.Factory frameProcessorFactory) {
    Composition composition =
        new Composition.Builder(
                withVideoFrom(
                    ImmutableList.of(new EditedMediaItem.Builder(MediaItem.EMPTY).build())))
            .build();
    TransformationRequest transformationRequest = new TransformationRequest.Builder().build();
    Looper mainLooper = checkNotNull(Looper.myLooper());
    HandlerWrapper mainHandlerWrapper =
        Clock.DEFAULT.createHandler(mainLooper, /* callback= */ null);
    FallbackListener fallbackListener =
        new FallbackListener(
            composition,
            new ListenerSet<>(
                mainLooper, Clock.DEFAULT, /* iterationFinishedEvent= */ (listener, flags) -> {}),
            mainHandlerWrapper,
            transformationRequest);
    fallbackListener.setTrackCount(1);
    return new PacketConsumerVideoSampleExporter(
        ApplicationProvider.getApplicationContext(),
        composition,
        LANDSCAPE_FORMAT.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build(),
        transformationRequest,
        frameProcessorFactory,
        new FakeHardwareBufferJniWrapper(),
        fakeEncoderFactory,
        new MuxerWrapper(
            /* outputPath= */ "unused",
            new InAppMp4Muxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MuxerWrapper.MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null),
        /* errorConsumer= */ e -> {},
        fallbackListener,
        /* initialTimestampOffsetUs= */ 0,
        /* allowedEncodingRotationDegrees= */ ImmutableList.of(0, 90, 180, 270),
        /* logSessionId= */ null,
        Clock.DEFAULT);
  }

  private static void queueSingleBitmapFrame(PacketConsumerVideoSampleExporter targetExporter) {
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(MediaItem.EMPTY).build();
    Format videoFormat =
        LANDSCAPE_FORMAT.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H264).build();
    GraphInput input = targetExporter.getInput(editedMediaItem, videoFormat, /* inputIndex= */ 0);
    input.onMediaItemChanged(
        editedMediaItem,
        /* durationUs= */ C.MICROS_PER_SECOND,
        /* decodedFormat= */ videoFormat,
        /* isLast= */ true,
        /* positionOffsetUs= */ 0);
    Bitmap bitmap =
        Bitmap.createBitmap(
            /* width= */ TEST_BITMAP_SIZE, /* height= */ TEST_BITMAP_SIZE, Bitmap.Config.ARGB_8888);
    // 1 second at 1 fps emits a single frame at t = 0.
    assertThat(
            input.queueInputBitmap(
                bitmap,
                new ConstantRateTimestampIterator(
                    /* durationUs= */ C.MICROS_PER_SECOND, /* frameRate= */ 1f)))
        .isEqualTo(GraphInput.INPUT_RESULT_SUCCESS);
  }

  private void setUpEncoderWithOutputBuffer(long presentationTimeUs) throws ExportException {
    Codec encoder =
        createFactory(
                /* requestedSampleMimeType= */ MimeTypes.VIDEO_H264,
                /* muxerSupportedSampleMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H264))
            .createForVideoEncoding(LANDSCAPE_FORMAT, /* logSessionId= */ null);
    int bufferSize = 10;
    BufferInfo bufferInfo = new BufferInfo();
    bufferInfo.set(
        /* newOffset= */ 0,
        /* newSize= */ bufferSize,
        presentationTimeUs,
        MediaCodec.BUFFER_FLAG_KEY_FRAME);
    when(encoder.getOutputBuffer()).thenReturn(ByteBuffer.allocateDirect(bufferSize));
    when(encoder.getOutputBufferInfo()).thenReturn(bufferInfo);
  }

  private FrameWriterEncoderFactory createFactory(
      String requestedSampleMimeType, List<String> muxerSupportedSampleMimeTypes) {
    return exporter
    .new FrameWriterEncoderFactory(
        fakeEncoderFactory, requestedSampleMimeType, muxerSupportedSampleMimeTypes);
  }

  private static Frame createFrame(long contentTimeUs, ImmutableMap<String, Object> metadata) {
    return new Frame() {
      @Override
      public Format getFormat() {
        return LANDSCAPE_FORMAT;
      }

      @Override
      public ImmutableMap<String, Object> getMetadata() {
        return metadata;
      }

      @Override
      public long getContentTimeUs() {
        return contentTimeUs;
      }
    };
  }

  private static final class NoOpMuxerListenerImpl implements MuxerWrapper.Listener {

    @Override
    public void onTrackEnded(
        @C.TrackType int trackType, Format format, int averageBitrate, int sampleCount) {}

    @Override
    public void onSampleWrittenOrDropped() {}

    @Override
    public void onEnded(long approximateDurationMs) {}

    @Override
    public void onFileSizeBytesAvailable(long fileSizeBytes) {}

    @Override
    public void onError(ExportException exportException) {}
  }

  private static final class FakeEncoderFactory implements Codec.EncoderFactory {

    private final List<Format> checkedFormats = new ArrayList<>();
    private final List<Format> createdFormats = new ArrayList<>();
    private boolean isSupported = true;

    private void setIsSupported(boolean isSupported) {
      this.isSupported = isSupported;
    }

    @Override
    public boolean isVideoFormatSupported(Format format) {
      checkedFormats.add(format);
      return isSupported;
    }

    @Override
    public Codec createForAudioEncoding(Format format, @Nullable LogSessionId logSessionId) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Codec createForVideoEncoding(Format format, @Nullable LogSessionId logSessionId)
        throws ExportException {
      createdFormats.add(format);
      Codec fakeEncoder = mock(Codec.class);
      when(fakeEncoder.getOutputFormat()).thenReturn(format);
      return fakeEncoder;
    }
  }

  private static final class RecordingFrameProcessor implements FrameProcessor {

    static final class Factory implements FrameProcessor.Factory {

      private final boolean notifyListenerOnQueue;
      @Nullable RecordingFrameProcessor createdProcessor;

      Factory(boolean notifyListenerOnQueue) {
        this.notifyListenerOnQueue = notifyListenerOnQueue;
      }

      @Override
      public FrameProcessor create(
          FrameWriter output, Executor listenerExecutor, FrameProcessor.Listener listener) {
        RecordingFrameProcessor frameProcessor =
            new RecordingFrameProcessor(notifyListenerOnQueue, listenerExecutor, listener);
        createdProcessor = frameProcessor;
        return frameProcessor;
      }
    }

    final CountDownLatch frameQueuedLatch;
    final CountDownLatch listenerCallbackLatch;
    final AtomicReference<Thread> queueThread;
    final AtomicReference<Thread> listenerThread;
    final AtomicReference<Thread> closeThread;
    final AtomicReference<Frame> inFlightFrame;
    final AtomicBoolean frameReleasedDuringProcessorClose;
    private final boolean notifyListenerOnQueue;
    private final Executor listenerExecutor;
    private final Listener listener;

    RecordingFrameProcessor(
        boolean notifyListenerOnQueue, Executor listenerExecutor, Listener listener) {
      this.notifyListenerOnQueue = notifyListenerOnQueue;
      this.listenerExecutor = listenerExecutor;
      this.listener = listener;
      frameQueuedLatch = new CountDownLatch(/* count= */ 1);
      listenerCallbackLatch = new CountDownLatch(/* count= */ 1);
      queueThread = new AtomicReference<>();
      listenerThread = new AtomicReference<>();
      closeThread = new AtomicReference<>();
      inFlightFrame = new AtomicReference<>();
      frameReleasedDuringProcessorClose = new AtomicBoolean(/* initialValue= */ true);
    }

    @Override
    public boolean queue(List<AsyncFrame> frames) {
      queueThread.set(Thread.currentThread());
      inFlightFrame.set(frames.get(0).frame);
      frameQueuedLatch.countDown();
      if (notifyListenerOnQueue) {
        listenerExecutor.execute(() -> {
          listenerThread.set(Thread.currentThread());
          listener.onFrameProcessed(frames.get(0).frame, /* onCompleteFence= */ null);
          listenerCallbackLatch.countDown();
        });
      }
      return true;
    }

    @Override
    public void signalEndOfStream() {}

    @Override
    public void close() {
      closeThread.set(Thread.currentThread());
      if (inFlightFrame.get() instanceof HardwareBufferFrame) {
        HardwareBufferFrame frame = (HardwareBufferFrame) inFlightFrame.get();
        try {
          // buildUpon() throws IllegalStateException synchronously once the frame handle is
          // released, even before the queued frame-release callback closes the HardwareBuffer.
          Object unused = frame.buildUpon();
          frameReleasedDuringProcessorClose.set(false);
        } catch (IllegalStateException e) {
          frameReleasedDuringProcessorClose.set(true);
        }
      }
    }
  }
}
