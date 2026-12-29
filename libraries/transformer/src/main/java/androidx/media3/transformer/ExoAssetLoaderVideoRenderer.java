/*
 * Copyright 2022 The Android Open Source Project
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

import static androidx.media3.transformer.TransformerUtil.getDecoderOutputColor;
import static androidx.media3.transformer.TransformerUtil.getNextExpectedFrameTimestampUs;
import static com.google.common.base.Preconditions.checkNotNull;

import android.media.MediaCodec;
import android.media.metrics.LogSessionId;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.video.Frame;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.source.SampleStream;
import com.google.common.collect.ImmutableMap;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;
import org.jspecify.annotations.Nullable;

/* package */ final class ExoAssetLoaderVideoRenderer extends ExoAssetLoaderBaseRenderer {

  private static final String TAG = "ExoAssetLoaderVideoRenderer";

  /**
   * Duration to progress, in microseconds, when {@link #sampleConsumer} supports {@linkplain
   * SampleConsumer#setWakeupListener wakeup notifications}.
   *
   * <p>Wakeup notifications only signal downstream consumer capacity, so periodic {@link #render}
   * calls are still needed to poll the synchronous {@link #decoder}.
   */
  private static final long WAKEUP_SUPPORTED_DURATION_TO_PROGRESS_US = 2_000L;

  private final boolean flattenForSlowMotion;
  private final Codec.DecoderFactory decoderFactory;
  private final @Composition.HdrMode int hdrMode;
  private final int videoDecoderOutputPixelFormat;
  private final List<Long> decodeOnlyPresentationTimestamps;

  /** The metadata of the frames queued to the decoder. */
  private final FrameMetadataQueue pendingFrameMetadata;

  private final long expectedTimestampDeltaUs;
  private final @Nullable LogSessionId logSessionId;

  private @MonotonicNonNull SefSlowMotionFlattener sefVideoSlowMotionFlattener;
  private int maxDecoderPendingFrameCount;
  private long nextDecoderOutputExpectedTimestampUs;
  private volatile @Nullable WakeupListener wakeupListener;
  private boolean sampleConsumerSupportsWakeup;

  public ExoAssetLoaderVideoRenderer(
      boolean flattenForSlowMotion,
      Codec.DecoderFactory decoderFactory,
      @Composition.HdrMode int hdrMode,
      int videoDecoderOutputPixelFormat,
      TransformerMediaClock mediaClock,
      AssetLoader.Listener assetLoaderListener,
      @Nullable LogSessionId logSessionId,
      int targetFrameRate) {
    super(C.TRACK_TYPE_VIDEO, mediaClock, assetLoaderListener);
    this.flattenForSlowMotion = flattenForSlowMotion;
    this.decoderFactory = decoderFactory;
    this.hdrMode = hdrMode;
    this.videoDecoderOutputPixelFormat = videoDecoderOutputPixelFormat;
    this.logSessionId = logSessionId;
    decodeOnlyPresentationTimestamps = new ArrayList<>();
    pendingFrameMetadata = new FrameMetadataQueue();
    maxDecoderPendingFrameCount = C.INDEX_UNSET;
    nextDecoderOutputExpectedTimestampUs = C.TIME_UNSET;
    expectedTimestampDeltaUs =
        targetFrameRate == C.RATE_UNSET_INT ? C.TIME_UNSET : C.MICROS_PER_SECOND / targetFrameRate;
  }

  @Override
  public String getName() {
    return TAG;
  }

  @Override
  public void handleMessage(@MessageType int messageType, @Nullable Object message)
      throws ExoPlaybackException {
    if (messageType == MSG_SET_WAKEUP_LISTENER) {
      wakeupListener = (WakeupListener) message;
    } else {
      super.handleMessage(messageType, message);
    }
  }

  /**
   * {@inheritDoc}
   *
   * <p>When {@link #sampleConsumer} supports {@linkplain SampleConsumer#setWakeupListener wakeup
   * notifications}, returns {@link #WAKEUP_SUPPORTED_DURATION_TO_PROGRESS_US}; otherwise, the
   * duration is calculated based on the number of {@linkplain #maxDecoderPendingFrameCount allowed
   * pending frames}.
   */
  @Override
  public long getDurationToProgressUs(long positionUs, long elapsedRealtimeUs) {
    if (getState() == STATE_ENABLED || isEnded()) {
      return DEFAULT_IDLE_DURATION_TO_PROGRESS_US;
    }
    if (sampleConsumerSupportsWakeup) {
      return WAKEUP_SUPPORTED_DURATION_TO_PROGRESS_US;
    }
    if (maxDecoderPendingFrameCount == C.INDEX_UNSET) {
      return DEFAULT_DURATION_TO_PROGRESS_US;
    }
    // TODO: b/258809496 - Consider using async API and dynamic scheduling when decoder input
    //  slots are available.
    return maxDecoderPendingFrameCount * 2_000L;
  }

  @Override
  protected void onReset() {
    if (sampleConsumer != null) {
      sampleConsumer.setWakeupListener(null);
    }
    sampleConsumerSupportsWakeup = false;
    wakeupListener = null;
    super.onReset();
  }

  @Override
  protected Format overrideInputFormat(Format format) {
    if (hdrMode == Composition.HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR
        && ColorInfo.isTransferHdr(format.colorInfo)) {
      return format.buildUpon().setColorInfo(ColorInfo.SDR_BT709_LIMITED).build();
    }
    return format;
  }

  @Override
  protected Format overrideOutputFormat(Format format) {
    // Gets the expected output color from the decoder, based on the input track format, if
    // tone-mapping is applied.
    ColorInfo validColor = TransformerUtil.getValidColor(format.colorInfo);
    boolean isDecoderToneMappingRequested =
        hdrMode == Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC;
    ColorInfo outputColor = getDecoderOutputColor(validColor, isDecoderToneMappingRequested);

    return format.buildUpon().setColorInfo(outputColor).build();
  }

  @Override
  protected void onInputFormatRead(Format inputFormat) {
    if (flattenForSlowMotion) {
      sefVideoSlowMotionFlattener = new SefSlowMotionFlattener(inputFormat);
    }
  }

  @Override
  protected void onSampleConsumerInitialized(SampleConsumer sampleConsumer) {
    sampleConsumerSupportsWakeup = sampleConsumer.setWakeupListener(this::maybeWakeup);
  }

  @Override
  protected void initDecoder(Format inputFormat) throws ExportException {
    // TODO: b/278259383 - Move surface creation out of sampleConsumer. Init decoder before
    //  sampleConsumer.
    checkNotNull(sampleConsumer);
    boolean isDecoderToneMappingRequired =
        ColorInfo.isTransferHdr(inputFormat.colorInfo)
            && hdrMode == Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_MEDIACODEC;
    Format decoderInputFormat =
        videoDecoderOutputPixelFormat != Format.NO_VALUE
            ? inputFormat.buildUpon().setPixelFormat(videoDecoderOutputPixelFormat).build()
            : inputFormat;
    decoder =
        decoderFactory.createForVideoDecoding(
            decoderInputFormat,
            checkNotNull(sampleConsumer.getInputSurface()),
            isDecoderToneMappingRequired,
            logSessionId);
    maxDecoderPendingFrameCount = decoder.getMaxPendingFrameCount();
  }

  @Override
  protected boolean shouldDropInputBuffer(DecoderInputBuffer inputBuffer) {
    if (inputBuffer.isEndOfStream()) {
      return false;
    }

    ByteBuffer inputBytes = checkNotNull(inputBuffer.data);
    if (sefVideoSlowMotionFlattener != null) {
      long streamOffsetUs = getStreamOffsetUs();
      long presentationTimeUs = inputBuffer.timeUs - streamOffsetUs;
      boolean shouldDropInputBuffer =
          sefVideoSlowMotionFlattener.dropOrTransformSample(inputBytes, presentationTimeUs);
      if (shouldDropInputBuffer) {
        inputBytes.clear();
        return true;
      }
      inputBuffer.timeUs =
          streamOffsetUs + sefVideoSlowMotionFlattener.getSamplePresentationTimeUs();
    }

    if (decoder == null) {
      inputBuffer.timeUs -= streamStartPositionUs;
    }
    return false;
  }

  @Override
  protected void onDecoderInputReady(DecoderInputBuffer inputBuffer) {
    long streamEndPositionUs = getStreamEndPositionUs();
    boolean exceedsStrictDuration =
        ((checkNotNull(getStream()).getFlags() & SampleStream.FLAG_STRICT_DURATION) != 0)
            && streamEndPositionUs != C.TIME_UNSET
            && (inputBuffer.timeUs - getStreamOffsetUs()) >= streamEndPositionUs;
    if (inputBuffer.timeUs < getLastResetPositionUs() || exceedsStrictDuration) {
      decodeOnlyPresentationTimestamps.add(inputBuffer.timeUs);
    }
    byte @Nullable [] hagcPayload = TransformerUtil.getHagcPayload(inputBuffer);
    if (hagcPayload != null) {
      pendingFrameMetadata.add(
          inputBuffer.timeUs, ImmutableMap.of(Frame.KEY_HDR_ST2094_50_INFO, hagcPayload));
    }
  }

  @Override
  @RequiresNonNull({"sampleConsumer", "decoder"})
  protected boolean feedConsumerFromDecoder() throws ExportException {
    if (decoder.isEnded()) {
      sampleConsumer.signalEndOfVideoInput();
      isEnded = true;
      return false;
    }

    MediaCodec.@Nullable BufferInfo decoderOutputBufferInfo = decoder.getOutputBufferInfo();
    if (decoderOutputBufferInfo == null) {
      return false;
    }

    long presentationTimeUs = decoderOutputBufferInfo.presentationTimeUs - streamStartPositionUs;
    // Drop samples with negative timestamp in the transcoding case, to prevent encoder failures.
    if (presentationTimeUs < 0 || isDecodeOnlyBuffer(decoderOutputBufferInfo.presentationTimeUs)) {
      decoder.releaseOutputBuffer(/* render= */ false);
      return true;
    }

    if (shouldDropFrameToMaintainTargetFrameRate(
        presentationTimeUs, nextDecoderOutputExpectedTimestampUs)) {
      decoder.releaseOutputBuffer(/* render= */ false);
      return true;
    }

    if (sampleConsumer.getPendingVideoFrameCount() == maxDecoderPendingFrameCount) {
      return false;
    }

    if (!sampleConsumer.registerVideoFrame(
        presentationTimeUs,
        pendingFrameMetadata.getMetadata(decoderOutputBufferInfo.presentationTimeUs))) {
      return false;
    }

    decoder.releaseOutputBuffer(presentationTimeUs);
    if (shouldMaintainTargetFrameRate()) {
      nextDecoderOutputExpectedTimestampUs =
          getNextExpectedFrameTimestampUs(
              nextDecoderOutputExpectedTimestampUs, presentationTimeUs, expectedTimestampDeltaUs);
    }
    return true;
  }

  private boolean shouldMaintainTargetFrameRate() {
    return expectedTimestampDeltaUs != C.TIME_UNSET;
  }

  private boolean shouldDropFrameToMaintainTargetFrameRate(
      long presentationTimeUs, long nextExpectedPresentationTimeUs) {
    // This algorithm will always pick the first sample that is after desired timestamp and then
    // it will start looking for the next desired timestamp.
    // For example, for a 30 fps, the desired timestamps are 0, 33_333, 66_666....
    // When seeking is performed, the desired timestamps are shifted accordingly.
    // For example, when seeking to 1 sec, the desired timestamps are 1_000_000, 1_033_333,
    // 1_066_666....
    // This algorithm has no impact if the target frame rate is greater that input frame rate.
    return shouldMaintainTargetFrameRate()
        && nextExpectedPresentationTimeUs != C.TIME_UNSET
        && presentationTimeUs < nextExpectedPresentationTimeUs;
  }

  private boolean isDecodeOnlyBuffer(long presentationTimeUs) {
    // We avoid using decodeOnlyPresentationTimestamps.remove(presentationTimeUs) because it would
    // box presentationTimeUs, creating a Long object that would need to be garbage collected.
    int size = decodeOnlyPresentationTimestamps.size();
    for (int i = 0; i < size; i++) {
      if (decodeOnlyPresentationTimestamps.get(i) == presentationTimeUs) {
        decodeOnlyPresentationTimestamps.remove(i);
        return true;
      }
    }
    return false;
  }

  private void maybeWakeup() {
    @Nullable WakeupListener listener = wakeupListener;
    if (listener != null) {
      listener.onWakeup();
    }
  }
}
