/*
 * Copyright 2021 The Android Open Source Project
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
package androidx.media3.transformer;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.C.TRACK_TYPE_VIDEO;
import static androidx.media3.effect.FrameProcessorUtils.runAllAndAccumulateExceptions;
import static androidx.media3.transformer.FrameAggregator.STRATEGY_EXPECT_NO_FRAMES;
import static androidx.media3.transformer.FrameAggregator.STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET;
import static androidx.media3.transformer.FrameAggregator.STRATEGY_MATCH_FRAME_CLOSEST_TO_TARGET;
import static androidx.media3.transformer.TransformerUtil.END_OF_STREAM_ASYNC_FRAME;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.util.concurrent.MoreExecutors.listeningDecorator;

import android.content.Context;
import android.media.MediaCodec.BufferInfo;
import android.media.metrics.LogSessionId;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.LongSparseArray;
import androidx.annotation.GuardedBy;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.HandlerExecutor;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Util;
import androidx.media3.common.video.AsyncFrame;
import androidx.media3.common.video.Frame;
import androidx.media3.common.video.FrameProcessor;
import androidx.media3.common.video.FrameWriter;
import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.effect.DefaultGlObjectsProvider;
import androidx.media3.effect.HardwareBufferJniWrapper;
import androidx.media3.transformer.Codec.EncoderFactory;
import androidx.media3.transformer.FrameAggregator.AggregationStrategy;
import com.google.common.collect.ImmutableList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.checkerframework.checker.initialization.qual.Initialized;
import org.jspecify.annotations.Nullable;

/**
 * Processes, encodes and muxes raw video frames.
 *
 * <p>This class uses three threads: the Transformer internal thread, a dedicated exporter thread,
 * and the {@link FrameProcessor} thread.
 *
 * <p>The Transformer internal thread drains encoded samples to the muxer and initiates {@link
 * #release()}.
 *
 * <p>The exporter thread runs frame aggregation, {@link FrameProcessor} callbacks, {@link
 * FrameWriter} callbacks, and teardown.
 *
 * <p>The {@link FrameProcessor} thread creates the encoder and records output frame metadata.
 */
/* package */ final class PacketConsumerVideoSampleExporter extends SampleExporter {

  private static final String TAG = "PacketConsumerVSE";
  private static final String DEFAULT_OUTPUT_MIME_TYPE = MimeTypes.VIDEO_H265;
  // Timeout for release(), sized to cover FrameProcessor (1.5s), FrameWriter (1s), and encoder
  // teardown.
  private static final long RELEASE_TIMEOUT_MS = 3_000;
  private static final byte[] hagcT35Header = CodecSpecificDataUtil.getHagcT35Header();

  private final Clock clock;
  private final HandlerThread handlerThread;
  private final HandlerWrapper handlerWrapper;
  private final AtomicBoolean isReleased;
  private final Object lock;

  // Only accessed on the Transformer internal thread.
  private final DecoderInputBuffer encoderOutputBuffer;

  // Only accessed on the exporter thread.
  private final Consumer<ExportException> errorConsumer;
  private final FrameProcessor frameProcessor;
  private final FrameAggregator frameAggregator;
  private final Queue<ImmutableList<AsyncFrame>> pendingPackets;
  private final InFlightFrameManager inFlightFrameManager;

  // Used on the FrameProcessor thread and closed on the exporter thread on release.
  private final FrameWriter frameWriter;
  // Indexed from AssetLoader threads and released on the exporter thread.
  private final ImmutableList<HardwareBufferSampleConsumer> sampleConsumers;

  // Written on the FrameProcessor thread, read on the Transformer internal thread, and cleared on
  // the exporter thread on release.
  @GuardedBy("lock")
  private final LongSparseArray<byte[]> hagcPayloadsByPresentationTimeUs;

  // Only accessed on the exporter thread.
  private boolean hasPendingEos;
  private boolean hasSignaledEndOfStream;

  // Only accessed on the Transformer internal thread.
  private long lastMuxerInputBufferTimestampUs;
  private boolean hasMuxedTimestampZero;

  /**
   * The timestamp of the last buffer processed before frame processing has ended.
   *
   * <p>Written on the exporter thread and read on the Transformer internal thread.
   */
  @GuardedBy("lock")
  private long finalFramePresentationTimeUs;

  // Written on the FrameProcessor thread and read on the Transformer internal thread.
  @GuardedBy("lock")
  private boolean hasProducedFrameWithTimestampZero;

  // Written on the FrameProcessor thread and read on the Transformer internal thread.
  @GuardedBy("lock")
  private int outputRotationDegrees;

  // Written on the FrameProcessor thread, read on the Transformer internal and exporter threads,
  // and cleared on the exporter thread on release.
  @GuardedBy("lock")
  private @Nullable Codec encoder;

  public PacketConsumerVideoSampleExporter(
      Context context,
      Composition composition,
      Format firstInputFormat,
      TransformationRequest transformationRequest,
      FrameProcessor.Factory frameProcessorFactory,
      HardwareBufferJniWrapper hardwareBufferJniWrapper,
      EncoderFactory encoderFactory,
      MuxerWrapper muxerWrapper,
      Consumer<ExportException> errorConsumer,
      FallbackListener fallbackListener,
      long initialTimestampOffsetUs,
      ImmutableList<Integer> allowedEncodingRotationDegrees,
      @Nullable LogSessionId logSessionId,
      Clock clock) {
    // TODO: b/278259383 - Consider delaying configuration of VideoSampleExporter to use the decoder
    //  output format instead of the extractor output format, to match AudioSampleExporter behavior.
    super(firstInputFormat, muxerWrapper);
    this.clock = clock;
    this.errorConsumer = errorConsumer;
    this.pendingPackets = new ArrayDeque<>();
    this.inFlightFrameManager = new InFlightFrameManager();
    this.isReleased = new AtomicBoolean();
    this.lock = new Object();
    this.hagcPayloadsByPresentationTimeUs = new LongSparseArray<>();
    finalFramePresentationTimeUs = C.TIME_UNSET;
    lastMuxerInputBufferTimestampUs = C.TIME_UNSET;
    encoderOutputBuffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED);

    handlerThread = new HandlerThread("Transformer:PacketConsumerVideoSampleExporter");
    handlerThread.start();
    Looper looper = handlerThread.getLooper();
    handlerWrapper = clock.createHandler(looper, /* callback= */ null);

    @SuppressWarnings("nullness:assignment")
    @Initialized
    PacketConsumerVideoSampleExporter thisRef = this;

    ComponentListener componentListener = new ComponentListener();
    Executor handlerExecutor = new HandlerExecutor(handlerWrapper, componentListener);

    Codec.EncoderFactory strictEncoderFactory = encoderFactory;
    if (encoderFactory instanceof DefaultEncoderFactory) {
      strictEncoderFactory =
          ((DefaultEncoderFactory) encoderFactory)
              .buildUpon()
              .setEnableFormatFallback(false)
              .build();
    }

    Codec.EncoderFactory frameWriterEncoderFactory =
        thisRef
        .new FrameWriterEncoderFactory(
            strictEncoderFactory,
            getRequestedOutputMimeType(firstInputFormat, transformationRequest),
            muxerWrapper.getSupportedSampleMimeTypes(TRACK_TYPE_VIDEO));

    if (SDK_INT >= 33) {
      frameWriter =
          new EncoderFrameWriter(
              frameWriterEncoderFactory,
              componentListener,
              /* listenerExecutor= */ handlerExecutor,
              /* imageReleaseHandler= */ Util.createHandler(looper, /* callback= */ null),
              logSessionId);
    } else {
      frameWriter =
          new GlEncoderFrameWriter(
              context,
              frameWriterEncoderFactory,
              componentListener,
              /* listenerExecutor= */ handlerExecutor,
              new DefaultGlObjectsProvider(),
              listeningDecorator(Util.newSingleThreadExecutor("GlEncoderFrameWriter::Thread")),
              hardwareBufferJniWrapper,
              logSessionId);
    }
    frameProcessor =
        frameProcessorFactory.create(
            thisRef.new MetadataRecordingFrameWriter(frameWriter),
            /* listenerExecutor= */ handlerExecutor,
            /* listener= */ componentListener);

    frameAggregator =
        new FrameAggregator(
            composition.sequences.size(),
            composition.videoFrameAggregationParameters.frameRate,
            thisRef::queueAggregatedFrames,
            /* onFlush= */ unused -> {});
    // Create the per sequence consumers that feed buffers from the decoders into the
    // FrameAggregator.
    ImmutableList.Builder<HardwareBufferSampleConsumer> sampleConsumerBuilder =
        new ImmutableList.Builder<>();
    for (int i = 0; i < composition.sequences.size(); i++) {
      int sequenceIndex = i;
      Consumer<AsyncFrame> frameConsumer =
          // TODO: b/478781219 - Remove the handlerWrapper.post once HardwareBufferSampleConsumer is
          // only accessed from a single thread.
          asyncFrame -> {
            // Release immediately if release() has already started. A sample consumer can emit a
            // frame on the exporter thread while release() is starting, so posting here would
            // queue release behind teardown.
            if (isReleased.get()) {
              TransformerUtil.releaseIfNeeded(asyncFrame.frame, /* releaseFence= */ null);
              return;
            }
            boolean posted =
                handlerWrapper.post(() -> {
                  // Frames may be produced by the underlying players after Transformer has been
                  // canceled. Immediately release these frames.
                  if (isReleased.get()) {
                    TransformerUtil.releaseIfNeeded(asyncFrame.frame, /* releaseFence= */ null);
                    return;
                  }
                  if (asyncFrame == END_OF_STREAM_ASYNC_FRAME) {
                    checkNotNull(frameAggregator).queueEndOfStream(sequenceIndex);
                  } else {
                    checkNotNull(frameAggregator).queueFrame(asyncFrame, sequenceIndex);
                  }
                });
            if (!posted) {
              // Release immediately if posting fails (for example, if the exporter thread has
              // already quit).
              TransformerUtil.releaseIfNeeded(asyncFrame.frame, /* releaseFence= */ null);
            }
          };
      HardwareBufferSampleConsumer sampleConsumer =
          new HardwareBufferSampleConsumer(
              composition,
              sequenceIndex,
              initialTimestampOffsetUs,
              /* playbackLooper= */ looper,
              /* listenerHandler= */ handlerWrapper,
              frameConsumer,
              errorConsumer,
              hardwareBufferJniWrapper);
      sampleConsumerBuilder.add(sampleConsumer);
      // TODO: b/496585841 - Handle single asset items with TRACK_TYPE_NONE.
      boolean sequenceContainsVideo =
          composition.sequences.get(sequenceIndex).trackTypes.contains(TRACK_TYPE_VIDEO);
      @AggregationStrategy int aggregationStrategy;
      if (!sequenceContainsVideo) {
        // Audio only sequences never produce video frames.
        aggregationStrategy = STRATEGY_EXPECT_NO_FRAMES;
      } else if (SequenceFrameReader.CAPACITY >= 3) {
        // Retaining the previous frame in FrameAggregator requires reader capacity >= 3 since
        // InFlightFrameManager also holds a frame in flight downstream.
        aggregationStrategy = STRATEGY_MATCH_FRAME_CLOSEST_TO_TARGET;
      } else {
        aggregationStrategy = STRATEGY_MATCH_FRAME_AT_OR_AFTER_TARGET;
      }
      frameAggregator.registerSequence(sequenceIndex, aggregationStrategy);
    }
    sampleConsumers = sampleConsumerBuilder.build();
  }

  private void queueAggregatedFrames(ImmutableList<AsyncFrame> frames) {
    checkState(isExporterThread());
    if (frames.get(0) == END_OF_STREAM_ASYNC_FRAME) {
      if (pendingPackets.isEmpty()) {
        frameProcessor.signalEndOfStream();
      } else {
        hasPendingEos = true;
      }
      return;
    }

    pendingPackets.add(frames);
    drainPendingPackets();
  }

  @Override
  public GraphInput getInput(EditedMediaItem editedMediaItem, Format format, int inputIndex) {
    return sampleConsumers.get(inputIndex);
  }

  @Override
  public void release() {
    checkState(!isExporterThread());
    if (isReleased.getAndSet(true)) {
      return;
    }
    ConditionVariable releasedCondition = new ConditionVariable(clock);
    AtomicReference<@Nullable VideoFrameProcessingException> releaseException =
        new AtomicReference<>();
    if (!handlerWrapper.post(() -> releaseInternal(releasedCondition, releaseException))) {
      return;
    }
    if (!releasedCondition.blockUninterruptible(RELEASE_TIMEOUT_MS)) {
      Log.w(TAG, "Timed out waiting for release.");
    }
    @Nullable VideoFrameProcessingException exception = releaseException.get();
    if (exception != null) {
      throw new IllegalStateException(exception);
    }
  }

  @Override
  protected @Nullable Format getMuxerInputFormat() throws ExportException {
    @Nullable Codec encoder;
    int outputRotationDegrees;
    synchronized (lock) {
      encoder = this.encoder;
      outputRotationDegrees = this.outputRotationDegrees;
    }
    if (encoder != null) {
      @Nullable Format outputFormat = encoder.getOutputFormat();
      if (outputFormat != null && outputRotationDegrees != 0) {
        outputFormat = outputFormat.buildUpon().setRotationDegrees(outputRotationDegrees).build();
      }
      return outputFormat;
    }
    return null;
  }

  @Override
  protected @Nullable DecoderInputBuffer getMuxerInputBuffer() throws ExportException {
    @Nullable Codec encoder;
    boolean hasProducedFrameWithTimestampZero;
    long finalFramePresentationTimeUs;
    synchronized (lock) {
      encoder = this.encoder;
      hasProducedFrameWithTimestampZero = this.hasProducedFrameWithTimestampZero;
      finalFramePresentationTimeUs = this.finalFramePresentationTimeUs;
    }
    if (encoder == null) {
      return null;
    }
    encoderOutputBuffer.data = encoder.getOutputBuffer();
    if (encoderOutputBuffer.data == null) {
      return null;
    }
    BufferInfo bufferInfo = checkNotNull(encoder.getOutputBufferInfo());
    if (bufferInfo.presentationTimeUs == 0) {
      // Internal ref b/235045165: Some encoder incorrectly set a zero presentation time on the
      // penultimate buffer (before EOS), and sets the actual timestamp on the EOS buffer. Use the
      // last processed frame presentation time instead.
      if (hasProducedFrameWithTimestampZero == hasMuxedTimestampZero
          && finalFramePresentationTimeUs != C.TIME_UNSET
          && bufferInfo.size > 0) {
        bufferInfo.presentationTimeUs = finalFramePresentationTimeUs;
      }
    }
    encoderOutputBuffer.timeUs = bufferInfo.presentationTimeUs;
    encoderOutputBuffer.setFlags(bufferInfo.flags);
    lastMuxerInputBufferTimestampUs = bufferInfo.presentationTimeUs;

    byte @Nullable [] payload;
    synchronized (lock) {
      // Removed in releaseMuxerInputBuffer() once the muxer accepts the sample.
      payload = hagcPayloadsByPresentationTimeUs.get(bufferInfo.presentationTimeUs);
    }
    if (payload != null) {
      encoderOutputBuffer.resetSupplementalData(hagcT35Header.length + payload.length);
      checkNotNull(encoderOutputBuffer.supplementalData).put(hagcT35Header).put(payload).flip();
      encoderOutputBuffer.addFlag(C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA);
    }

    return encoderOutputBuffer;
  }

  @Override
  protected void releaseMuxerInputBuffer() throws ExportException {
    if (lastMuxerInputBufferTimestampUs == 0) {
      hasMuxedTimestampZero = true;
    }
    @Nullable Codec encoder;
    synchronized (lock) {
      hagcPayloadsByPresentationTimeUs.remove(lastMuxerInputBufferTimestampUs);
      encoder = this.encoder;
    }
    if (encoder != null) {
      encoder.releaseOutputBuffer(/* render= */ false);
    }
  }

  @Override
  protected boolean isMuxerInputEnded() {
    @Nullable Codec encoder;
    synchronized (lock) {
      encoder = this.encoder;
    }
    return encoder != null && encoder.isEnded();
  }

  /**
   * Listener callbacks for {@link FrameWriter}, {@link FrameProcessor}, and {@link
   * HandlerExecutor}, called on the exporter thread.
   */
  private final class ComponentListener
      implements GlEncoderFrameWriter.Listener,
          EncoderFrameWriter.Listener,
          FrameProcessor.Listener,
          HandlerExecutor.Listener {

    @Override
    public void onEndOfStream() {
      checkState(!hasSignaledEndOfStream);
      synchronized (lock) {
        if (encoder != null) {
          hasSignaledEndOfStream = true;
        }
        finalFramePresentationTimeUs = C.TIME_UNSET;
      }
    }

    // FrameProcessor.Listener methods

    @Override
    public void onWakeup() {
      if (isReleased.get()) {
        return;
      }
      drainPendingPackets();
    }

    @Override
    public void onFrameProcessed(Frame frame, @Nullable SyncFenceWrapper releaseFence) {
      inFlightFrameManager.onFrameProcessed(frame, releaseFence);
    }

    @Override
    public void onError(VideoFrameProcessingException e) {
      errorConsumer.accept(ExportException.createForVideoFrameProcessingException(e));
    }

    // HandlerExecutor.Listener methods

    @Override
    public void onError(RuntimeException e) {
      onError(VideoFrameProcessingException.from(e));
    }
  }

  private void drainPendingPackets() {
    checkState(isExporterThread());
    while (!pendingPackets.isEmpty()) {
      ImmutableList<AsyncFrame> packet = pendingPackets.peek();
      if (packet == null) {
        break;
      }
      boolean queued = inFlightFrameManager.trackIfSuccessful(frameProcessor::queue, packet);
      if (queued) {
        pendingPackets.poll();
      } else {
        break;
      }
    }
    if (pendingPackets.isEmpty() && hasPendingEos) {
      frameProcessor.signalEndOfStream();
      hasPendingEos = false;
    }
  }

  private void releaseInternal(
      ConditionVariable releasedCondition,
      AtomicReference<@Nullable VideoFrameProcessingException> releaseException) {
    checkState(isExporterThread());
    try {
      runAllAndAccumulateExceptions(
          /* errorConsumer= */ releaseException::set,
          // Close frameProcessor first so it stops reading input frames and writing into encoder
          // buffers before frameWriter and encoder are torn down.
          frameProcessor::close,
          frameWriter::close,
          () -> {
            @Nullable Codec encoder;
            synchronized (lock) {
              encoder = this.encoder;
              this.encoder = null;
            }
            if (encoder != null) {
              encoder.release();
            }
          },
          () -> {
            synchronized (lock) {
              hagcPayloadsByPresentationTimeUs.clear();
            }
          },
          this::releasePendingPackets,
          inFlightFrameManager::releaseAll,
          frameAggregator::close,
          () -> {
            for (int i = 0; i < sampleConsumers.size(); i++) {
              sampleConsumers.get(i).release();
            }
          });
    } finally {
      // Block release() until teardown tasks queued on the exporter thread complete, then quit the
      // thread. Releasing pending frames, in-flight frames, and sample consumers triggers
      // frame-release callbacks that post cleanup onto the exporter thread.
      handlerWrapper.post(() -> {
        handlerThread.quitSafely();
        releasedCondition.open();
      });
    }
  }

  private boolean isExporterThread() {
    return Looper.myLooper() == handlerThread.getLooper();
  }

  private void releasePendingPackets() {
    @Nullable ImmutableList<AsyncFrame> packet;
    while ((packet = pendingPackets.poll()) != null) {
      releasePacket(packet);
    }
  }

  private static void releasePacket(@Nullable List<AsyncFrame> packet) {
    if (packet == null) {
      return;
    }
    for (int i = 0; i < packet.size(); i++) {
      TransformerUtil.releaseIfNeeded(packet.get(i).frame, /* releaseFence= */ null);
    }
  }

  private static String getRequestedOutputMimeType(
      Format inputFormat, TransformationRequest transformationRequest) {
    String inputSampleMimeType = checkNotNull(inputFormat.sampleMimeType);
    if (transformationRequest.videoMimeType != null) {
      return transformationRequest.videoMimeType;
    } else if (MimeTypes.isImage(inputSampleMimeType)) {
      return DEFAULT_OUTPUT_MIME_TYPE;
    } else {
      return inputSampleMimeType;
    }
  }

  /**
   * A {@link Codec.EncoderFactory} for the {@link FrameWriter} implementation that writes to an
   * encoder. Encoders are created by the wrapped factory.
   *
   * <p>The caller of the {@link FrameWriter} sets the size, {@link ColorInfo}, frame rate, pixel
   * format and rotation of the frames. For the output {@linkplain Format#sampleMimeType MIME type},
   * this factory uses the MIME type requested at construction when the muxer and a device encoder
   * support it, or falls back to a MIME type that is supported by the muxer, for example, {@link
   * MimeTypes#VIDEO_H264}. The MIME type choice doesn't depend on the size. For HDR, only encoders
   * that support the {@link ColorInfo} count. The encoder created by {@link
   * #createForVideoEncoding} is configured with a rotation of 0, and the frame rotation is saved on
   * the outer {@link PacketConsumerVideoSampleExporter} to be written as container metadata.
   */
  /* package */ final class FrameWriterEncoderFactory extends ForwardingEncoderFactory {

    private final String requestedSampleMimeType;
    private final ImmutableList<String> muxerSupportedSampleMimeTypes;

    /**
     * Creates an instance.
     *
     * @param encoderFactory The {@link Codec.EncoderFactory} to forward to.
     * @param requestedSampleMimeType The preferred output {@linkplain MimeTypes MIME type}.
     * @param muxerSupportedSampleMimeTypes The video {@linkplain MimeTypes MIME types} that the
     *     muxer supports.
     */
    public FrameWriterEncoderFactory(
        Codec.EncoderFactory encoderFactory,
        String requestedSampleMimeType,
        List<String> muxerSupportedSampleMimeTypes) {
      super(encoderFactory);
      this.requestedSampleMimeType = requestedSampleMimeType;
      this.muxerSupportedSampleMimeTypes = ImmutableList.copyOf(muxerSupportedSampleMimeTypes);
    }

    @Override
    public boolean isVideoFormatSupported(Format format) {
      Format encoderFormat = getEncoderFormat(format);
      return encoderFormat.sampleMimeType != null && super.isVideoFormatSupported(encoderFormat);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Called on the {@link FrameProcessor} thread.
     */
    @Override
    public Codec createForVideoEncoding(Format format, @Nullable LogSessionId logSessionId)
        throws ExportException {
      synchronized (lock) {
        checkState(PacketConsumerVideoSampleExporter.this.encoder == null);
      }
      // Create the encoder outside lock so blocking codec initialization does not stall the
      // Transformer internal thread.
      Codec encoder = super.createForVideoEncoding(getEncoderFormat(format), logSessionId);
      synchronized (lock) {
        if (!isReleased.get()) {
          // TODO: b/523216171 - Check allowedEncodingRotationDegrees and prioritise landscape.
          // The encoder doesn't rotate frames, so the muxer writes the rotation as metadata.
          outputRotationDegrees = format.rotationDegrees;
          hasProducedFrameWithTimestampZero = true;
          PacketConsumerVideoSampleExporter.this.encoder = encoder;
          return encoder;
        }
      }
      // Teardown already started (and may have passed encoder release while this.encoder was null),
      // so release the newly created codec and throw to prevent the downstream FrameWriter from
      // using the released codec.
      encoder.release();
      throw ExportException.createForUnexpected(
          new IllegalStateException("Exporter released while creating encoder"));
    }

    /**
     * Returns the {@link Format} to configure the encoder with for frames in the given {@link
     * Format}.
     *
     * <p>The returned format's {@linkplain Format#sampleMimeType MIME type} is null if no MIME type
     * is supported.
     */
    private Format getEncoderFormat(Format format) {
      // Create a new Format to control exactly which fields are passed into the encoder, which
      // avoids encoder failures if an app sets an unsupported field on the format.
      Format.Builder formatBuilder =
          new Format.Builder()
              .setWidth(format.width)
              .setHeight(format.height)
              .setFrameRate(format.frameRate)
              .setPixelFormat(format.pixelFormat)
              .setColorInfo(format.colorInfo)
              // The encoder doesn't rotate frames, so the encoder's rotation is set to 0. The
              // requested rotation will be applied as container metadata.
              .setRotationDegrees(0);
      @Nullable String sampleMimeType =
          findSupportedMimeTypeForEncoderAndMuxer(
              formatBuilder.setSampleMimeType(requestedSampleMimeType).build(),
              muxerSupportedSampleMimeTypes);
      return formatBuilder.setSampleMimeType(sampleMimeType).build();
    }
  }

  /**
   * A {@link FrameWriter} that records {@linkplain Frame#KEY_HDR_ST2094_50_INFO HAGC (ST 2094-50)
   * payloads} by presentation time on the GL thread in {@link #queueInputFrame} before forwarding
   * frames to the wrapped {@link FrameWriter}, so {@link #getMuxerInputBuffer()} can attach them on
   * the Transformer internal thread.
   */
  /* package */ final class MetadataRecordingFrameWriter implements FrameWriter {

    private final FrameWriter frameWriter;

    /* package */ MetadataRecordingFrameWriter(FrameWriter frameWriter) {
      this.frameWriter = frameWriter;
    }

    @Override
    public Info getInfo() {
      return frameWriter.getInfo();
    }

    @Override
    public void configure(Format format, @Frame.Usage long usage) {
      frameWriter.configure(format, usage);
    }

    @Override
    public @Nullable AsyncFrame dequeueInputFrame(
        Executor wakeupExecutor, Runnable wakeupListener) {
      return frameWriter.dequeueInputFrame(wakeupExecutor, wakeupListener);
    }

    @Override
    public void queueInputFrame(Frame frame, @Nullable SyncFenceWrapper writeCompleteFence) {
      @Nullable Object hagcPayload = frame.getMetadata().get(Frame.KEY_HDR_ST2094_50_INFO);
      if (hagcPayload instanceof byte[]) {
        synchronized (lock) {
          hagcPayloadsByPresentationTimeUs.put(frame.getContentTimeUs(), (byte[]) hagcPayload);
        }
      }
      frameWriter.queueInputFrame(frame, writeCompleteFence);
    }

    @Override
    public void signalEndOfStream() {
      frameWriter.signalEndOfStream();
    }

    @Override
    public void close() {
      frameWriter.close();
    }
  }
}
