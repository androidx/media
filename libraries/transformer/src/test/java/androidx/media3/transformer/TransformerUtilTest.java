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
package androidx.media3.transformer;

import static androidx.media3.common.MimeTypes.VIDEO_H264;
import static androidx.media3.common.util.CodecSpecificDataUtil.buildDolbyVisionCodecString;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static androidx.media3.transformer.EditedMediaItemSequence.withAudioAndVideoFrom;
import static androidx.media3.transformer.EditedMediaItemSequence.withAudioFrom;
import static androidx.media3.transformer.MuxerWrapper.MUXER_MODE_DEFAULT;
import static androidx.media3.transformer.TestUtil.ASSET_URI_PREFIX;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_VIDEO;
import static androidx.media3.transformer.TransformerUtil.getAlternativeTransmuxMimeType;
import static androidx.media3.transformer.TransformerUtil.shouldTranscodeAudio;
import static androidx.media3.transformer.TransformerUtil.shouldTranscodeVideo;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Effect;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Timeline;
import androidx.media3.common.audio.SpeedProvider;
import androidx.media3.common.audio.ToInt16PcmAudioProcessor;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.effect.GlEffect;
import androidx.media3.effect.Presentation;
import androidx.media3.effect.ScaleAndRotateTransformation;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.transformer.TestUtil.NoOpMuxerListenerImpl;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.testing.junit.testparameterinjector.TestParameter;
import com.google.testing.junit.testparameterinjector.TestParameterValuesProvider;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link TransformerUtil}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class TransformerUtilTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  public static final Format FORMAT =
      new Format.Builder()
          .setSampleMimeType(VIDEO_H264)
          .setWidth(1080)
          .setHeight(720)
          .setFrameRate(29.97f)
          .setCodecs("avc1.64001F")
          .build();

  public static final SpeedProvider DOUBLE_SPEED_PROVIDER =
      new SpeedProvider() {
        @Override
        public float getSpeed(long timeUs) {
          return 2f;
        }

        @Override
        public long getNextSpeedChangeTimeUs(long timeUs) {
          return C.TIME_UNSET;
        }
      };

  @Test
  public void shouldTranscodeVideo_regularRotationAndTranscodingPresentation_returnsTrue()
      throws Exception {
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    GlEffect regularRotation =
        new ScaleAndRotateTransformation.Builder().setRotationDegrees(90).build();
    ImmutableList<Effect> videoEffects =
        ImmutableList.of(regularRotation, Presentation.createForHeight(FORMAT.height));
    Effects effects = new Effects(/* audioProcessors= */ ImmutableList.of(), videoEffects);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setEffects(effects).build();
    Composition composition =
        new Composition.Builder(withAudioAndVideoFrom(ImmutableList.of(editedMediaItem))).build();
    MuxerWrapper muxerWrapper =
        new MuxerWrapper(
            temporaryFolder.newFile().getPath(),
            new DefaultMuxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null);

    assertThat(
            shouldTranscodeVideo(
                FORMAT,
                composition,
                /* sequenceIndex= */ 0,
                new TransformationRequest.Builder().build(),
                new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
                muxerWrapper,
                /* hasFrameProcessorFactory= */ false))
        .isTrue();
  }

  @Test
  public void shouldTranscodeVideo_dolbyVisionProfile20_returnsTrue() throws Exception {
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(withAudioAndVideoFrom(ImmutableList.of(editedMediaItem))).build();
    MuxerWrapper muxerWrapper =
        new MuxerWrapper(
            temporaryFolder.newFile().getPath(),
            new InAppMp4Muxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null);
    Format dolbyVisionProfile20Format =
        FORMAT
            .buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvh1.20.01")
            .build();

    assertThat(
            shouldTranscodeVideo(
                dolbyVisionProfile20Format,
                composition,
                /* sequenceIndex= */ 0,
                new TransformationRequest.Builder().build(),
                new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
                muxerWrapper,
                /* hasFrameProcessorFactory= */ false))
        .isTrue();
  }

  @Test
  public void shouldTranscodeVideo_dolbyVisionWithNullCodecs_returnsTrue() throws Exception {
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(withAudioAndVideoFrom(ImmutableList.of(editedMediaItem))).build();
    MuxerWrapper muxerWrapper =
        new MuxerWrapper(
            temporaryFolder.newFile().getPath(),
            new InAppMp4Muxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null);
    Format dolbyVisionNullCodecsFormat =
        FORMAT.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs(null).build();

    assertThat(
            shouldTranscodeVideo(
                dolbyVisionNullCodecsFormat,
                composition,
                /* sequenceIndex= */ 0,
                new TransformationRequest.Builder().build(),
                new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
                muxerWrapper,
                /* hasFrameProcessorFactory= */ false))
        .isTrue();
  }

  @Test
  public void shouldTranscodeVideo_alternativeTransmuxMimeType_returnsExpected(
      @TestParameter(valuesProvider = TransmuxCompatibilityCaseProvider.class)
          TransmuxCompatibilityCase testCase) {
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(withAudioAndVideoFrom(ImmutableList.of(editedMediaItem))).build();
    // Support only base-layer MIME types so Dolby Vision, MV-HEVC, and DivX all exercise the
    // alternative transmux MIME type lookup rather than matching the muxer directly.
    NoWriteMuxer.Factory muxerFactory =
        new NoWriteMuxer.Factory(
            /* audioMimeTypes= */ ImmutableList.of(),
            /* videoMimeTypes= */ ImmutableList.of(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_MP4V));

    boolean shouldTranscode =
        shouldTranscodeVideo(
            testCase.inputFormat,
            composition,
            /* sequenceIndex= */ 0,
            new TransformationRequest.Builder()
                .setVideoMimeType(testCase.requestedVideoMimeType)
                .build(),
            new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
            muxerFactory,
            /* hasFrameProcessorFactory= */ false);

    assertThat(shouldTranscode).isEqualTo(testCase.expectedShouldTranscode);
  }

  @Test
  public void shouldTranscodeVideo_irregularRotationAndPresentation_returnsTrue() throws Exception {
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    GlEffect irregularRotation =
        new ScaleAndRotateTransformation.Builder().setRotationDegrees(45).build();
    ImmutableList<Effect> videoEffects =
        ImmutableList.of(
            irregularRotation, Presentation.createForHeight(FORMAT.height), irregularRotation);
    Effects effects = new Effects(/* audioProcessors= */ ImmutableList.of(), videoEffects);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setEffects(effects).build();
    Composition composition =
        new Composition.Builder(withAudioAndVideoFrom(ImmutableList.of(editedMediaItem))).build();
    MuxerWrapper muxerWrapper =
        new MuxerWrapper(
            temporaryFolder.newFile().getPath(),
            new DefaultMuxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null);

    assertThat(
            shouldTranscodeVideo(
                FORMAT,
                composition,
                /* sequenceIndex= */ 0,
                new TransformationRequest.Builder().build(),
                new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
                muxerWrapper,
                /* hasFrameProcessorFactory= */ false))
        .isTrue();
  }

  @Test
  public void shouldTranscodeAudio_withSpeedProvider_returnsTrue() throws Exception {
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY).setSpeed(DOUBLE_SPEED_PROVIDER).build();
    Composition composition =
        new Composition.Builder(EditedMediaItemSequence.withAudioFrom(ImmutableList.of(item)))
            .build();
    Format format =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, /* channels= */ 1, /* sampleRate= */ 44100);
    MuxerWrapper muxerWrapper =
        new MuxerWrapper(
            temporaryFolder.newFile().getPath(),
            new DefaultMuxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null);

    assertThat(
            shouldTranscodeAudio(
                format,
                composition,
                /* sequenceIndex= */ 0,
                new TransformationRequest.Builder().build(),
                new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
                muxerWrapper))
        .isTrue();
  }

  @Test
  public void shouldTranscodeAudio_withOnlyPreProcessingEffects_returnsFalse() throws Exception {
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.EMPTY)
            .setPreProcessingAudioProcessors(ImmutableList.of(new ToInt16PcmAudioProcessor()))
            .build();

    Composition composition =
        new Composition.Builder(EditedMediaItemSequence.withAudioFrom(ImmutableList.of(item)))
            .build();
    Format format =
        Util.getPcmFormat(C.ENCODING_PCM_24BIT, /* channels= */ 1, /* sampleRate= */ 44100);
    MuxerWrapper muxerWrapper =
        new MuxerWrapper(
            temporaryFolder.newFile().getPath(),
            new DefaultMuxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null);

    assertThat(
            shouldTranscodeAudio(
                format,
                composition,
                /* sequenceIndex= */ 0,
                new TransformationRequest.Builder().build(),
                new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
                muxerWrapper))
        .isFalse();
  }

  @Test
  public void shouldTranscodeVideo_withPacketProcessor_returnsTrue() throws Exception {
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(withAudioAndVideoFrom(ImmutableList.of(editedMediaItem))).build();
    MuxerWrapper muxerWrapper =
        new MuxerWrapper(
            temporaryFolder.newFile().getPath(),
            new DefaultMuxer.Factory(),
            new NoOpMuxerListenerImpl(),
            MUXER_MODE_DEFAULT,
            /* dropSamplesBeforeFirstVideoSample= */ false,
            /* appendVideoFormat= */ null);

    assertThat(
            shouldTranscodeVideo(
                FORMAT,
                composition,
                /* sequenceIndex= */ 0,
                new TransformationRequest.Builder().build(),
                new DefaultEncoderFactory.Builder(getApplicationContext()).build(),
                muxerWrapper,
                /* hasFrameProcessorFactory= */ true))
        .isTrue();
  }

  @Test
  public void getAlternativeTransmuxMimeType_forFormat_returnsExpected(
      @TestParameter(valuesProvider = AlternativeTransmuxMimeTypeCaseProvider.class)
          AlternativeTransmuxMimeTypeCase testCase) {
    @Nullable String alternativeMimeType = getAlternativeTransmuxMimeType(testCase.inputFormat);

    assertThat(alternativeMimeType).isEqualTo(testCase.expectedMimeType);
  }

  @Test
  public void getEditedMediaItemIndex_nonLoopingSequence_returnsPeriodIndex() {
    EditedMediaItem item1 =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO)).build();
    EditedMediaItem item2 =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO)).build();
    EditedMediaItemSequence sequence = withAudioFrom(ImmutableList.of(item1, item2));
    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(
            new FakeTimeline(new TimelineWindowDefinition.Builder().setPeriodCount(2).build()),
            sequence);

    assertThat(
            TransformerUtil.getEditedMediaItemIndex(
                timeline, new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))))
        .isEqualTo(0);
    assertThat(
            TransformerUtil.getEditedMediaItemIndex(
                timeline, new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(1))))
        .isEqualTo(1);
  }

  @Test
  public void getEditedMediaItemIndex_loopingSequence_returnsModuloWrappedIndex() {
    EditedMediaItem item1 =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO)).build();
    EditedMediaItem item2 =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO)).build();
    EditedMediaItemSequence sequence =
        new EditedMediaItemSequence.Builder(ImmutableSet.of(C.TRACK_TYPE_AUDIO))
            .addItems(ImmutableList.of(item1, item2))
            .setIsLooping(true)
            .build();
    Timeline timeline =
        new CompositionPlayer.CompositionForwardingTimeline(
            new FakeTimeline(new TimelineWindowDefinition.Builder().setPeriodCount(5).build()),
            sequence);

    // Repetitions wrap: 0, 1, 0, 1, 0
    assertThat(
            TransformerUtil.getEditedMediaItemIndex(
                timeline, new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))))
        .isEqualTo(0);
    assertThat(
            TransformerUtil.getEditedMediaItemIndex(
                timeline, new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(1))))
        .isEqualTo(1);
    assertThat(
            TransformerUtil.getEditedMediaItemIndex(
                timeline, new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(2))))
        .isEqualTo(0);
    assertThat(
            TransformerUtil.getEditedMediaItemIndex(
                timeline, new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(3))))
        .isEqualTo(1);
    assertThat(
            TransformerUtil.getEditedMediaItemIndex(
                timeline, new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(4))))
        .isEqualTo(0);
  }

  @Test
  public void getHagcPayload_withValidHagcSupplementalData_stripsHeader() {
    DecoderInputBuffer buffer =
        createBufferWithSupplementalData(createByteArray(0xB5, 0x00, 0x90, 0x00, 0x01, 1, 2, 3));

    assertThat(TransformerUtil.getHagcPayload(buffer)).isEqualTo(new byte[] {1, 2, 3});
  }

  @Test
  public void getHagcPayload_noSupplementalData_returnsNull() {
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);

    assertThat(TransformerUtil.getHagcPayload(buffer)).isNull();
  }

  @Test
  public void getHagcPayload_nonHagcSupplementalData_returnsNull() {
    DecoderInputBuffer buffer = createBufferWithSupplementalData(new byte[] {1, 2, 3});

    assertThat(TransformerUtil.getHagcPayload(buffer)).isNull();
  }

  @Test
  public void getHagcPayload_emptyPayload_returnsNull() {
    DecoderInputBuffer buffer =
        createBufferWithSupplementalData(createByteArray(0xB5, 0x00, 0x90, 0x00, 0x01));

    assertThat(TransformerUtil.getHagcPayload(buffer)).isNull();
  }

  @Test
  public void getNextExpectedFrameTimestampUs_noPreviousFrame_returnsOneStepAfterFrame() {
    assertThat(
            TransformerUtil.getNextExpectedFrameTimestampUs(
                /* previousExpectedTimestampUs= */ C.TIME_UNSET,
                /* keptFrameTimestampUs= */ 10_000,
                /* targetFrameIntervalUs= */ 33_333))
        .isEqualTo(43_333);
  }

  @Test
  public void getNextExpectedFrameTimestampUs_frameBeforeNextExpectedInterval_spacesByInterval() {
    assertThat(
            TransformerUtil.getNextExpectedFrameTimestampUs(
                /* previousExpectedTimestampUs= */ 33_333,
                /* keptFrameTimestampUs= */ 50_000,
                /* targetFrameIntervalUs= */ 33_333))
        .isEqualTo(66_666);
  }

  @Test
  public void getNextExpectedFrameTimestampUs_frameAtOrAfterNextStep_skipsToFirstStepAfterFrame() {
    assertThat(
            TransformerUtil.getNextExpectedFrameTimestampUs(
                /* previousExpectedTimestampUs= */ 33_333,
                /* keptFrameTimestampUs= */ 66_666,
                /* targetFrameIntervalUs= */ 33_333))
        .isEqualTo(99_999);
    assertThat(
            TransformerUtil.getNextExpectedFrameTimestampUs(
                /* previousExpectedTimestampUs= */ 33_333,
                /* keptFrameTimestampUs= */ 200_000,
                /* targetFrameIntervalUs= */ 33_333))
        .isEqualTo(233_331);
  }

  private static Format createDolbyVisionFormat(int profile, int level) {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
        .setCodecs(buildDolbyVisionCodecString(profile, level))
        .build();
  }

  private static Format createDolbyVisionFormat(
      int profile,
      int level,
      @C.ColorSpace int colorSpace,
      @C.ColorTransfer int colorTransfer,
      @C.ColorRange int colorRange) {
    return new Format.Builder()
        .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
        .setCodecs(buildDolbyVisionCodecString(profile, level))
        .setColorInfo(
            new ColorInfo.Builder()
                .setColorSpace(colorSpace)
                .setColorTransfer(colorTransfer)
                .setColorRange(colorRange)
                .build())
        .build();
  }

  private static DecoderInputBuffer createBufferWithSupplementalData(byte[] supplementalData) {
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    buffer.addFlag(C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA);
    buffer.supplementalData = ByteBuffer.wrap(supplementalData);
    return buffer;
  }

  private static final class TransmuxCompatibilityCase {
    final Format inputFormat;
    final @Nullable String requestedVideoMimeType;
    final boolean expectedShouldTranscode;

    TransmuxCompatibilityCase(
        Format inputFormat,
        @Nullable String requestedVideoMimeType,
        boolean expectedShouldTranscode) {
      this.inputFormat = inputFormat;
      this.requestedVideoMimeType = requestedVideoMimeType;
      this.expectedShouldTranscode = expectedShouldTranscode;
    }
  }

  private static final class TransmuxCompatibilityCaseProvider extends TestParameterValuesProvider {
    @Override
    protected ImmutableList<?> provideValues(TestParameterValuesProvider.Context context) {
      Format dolbyVisionProfile8Format = createDolbyVisionFormat(/* profile= */ 8, /* level= */ 2);
      Format divxFormat = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DIVX).build();
      return ImmutableList.of(
          value(
                  new TransmuxCompatibilityCase(
                      dolbyVisionProfile8Format,
                      /* requestedVideoMimeType= */ null,
                      /* expectedShouldTranscode= */ false))
              .withName("dolbyVisionProfile8"),
          value(
                  new TransmuxCompatibilityCase(
                      dolbyVisionProfile8Format,
                      /* requestedVideoMimeType= */ MimeTypes.VIDEO_H265,
                      /* expectedShouldTranscode= */ false))
              .withName("dolbyVisionProfile8RequestedHevc"),
          value(
                  new TransmuxCompatibilityCase(
                      createDolbyVisionFormat(/* profile= */ 5, /* level= */ 1),
                      /* requestedVideoMimeType= */ null,
                      /* expectedShouldTranscode= */ true))
              .withName("dolbyVisionProfile5"),
          value(
                  new TransmuxCompatibilityCase(
                      new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_MV_HEVC).build(),
                      /* requestedVideoMimeType= */ null,
                      /* expectedShouldTranscode= */ false))
              .withName("mvHevc"),
          value(
                  new TransmuxCompatibilityCase(
                      divxFormat,
                      /* requestedVideoMimeType= */ null,
                      /* expectedShouldTranscode= */ true))
              .withName("divx"),
          value(
                  new TransmuxCompatibilityCase(
                      divxFormat,
                      /* requestedVideoMimeType= */ MimeTypes.VIDEO_MP4V,
                      /* expectedShouldTranscode= */ true))
              .withName("divxRequestedMp4v"));
    }
  }

  private static final class AlternativeTransmuxMimeTypeCase {
    final Format inputFormat;
    final @Nullable String expectedMimeType;

    AlternativeTransmuxMimeTypeCase(Format inputFormat, @Nullable String expectedMimeType) {
      this.inputFormat = inputFormat;
      this.expectedMimeType = expectedMimeType;
    }
  }

  private static final class AlternativeTransmuxMimeTypeCaseProvider
      extends TestParameterValuesProvider {
    @Override
    protected ImmutableList<?> provideValues(TestParameterValuesProvider.Context context) {
      return ImmutableList.of(
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_MV_HEVC).build(),
                      /* expectedMimeType= */ MimeTypes.VIDEO_H265))
              .withName("mvHevc"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(/* profile= */ 4, /* level= */ 1),
                      /* expectedMimeType= */ MimeTypes.VIDEO_H265))
              .withName("dolbyVisionProfile4"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(/* profile= */ 8, /* level= */ 2),
                      /* expectedMimeType= */ MimeTypes.VIDEO_H265))
              .withName("dolbyVisionProfile8"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(/* profile= */ 9, /* level= */ 1),
                      /* expectedMimeType= */ MimeTypes.VIDEO_H264))
              .withName("dolbyVisionProfile9"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 7,
                          /* level= */ 6,
                          C.COLOR_SPACE_BT2020,
                          C.COLOR_TRANSFER_ST2084,
                          C.COLOR_RANGE_LIMITED),
                      /* expectedMimeType= */ MimeTypes.VIDEO_H265))
              .withName("dolbyVisionProfile7LimitedRangePq"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(/* profile= */ 7, /* level= */ 6),
                      /* expectedMimeType= */ MimeTypes.VIDEO_H265))
              .withName("dolbyVisionProfile7NoColorInfo"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 7,
                          /* level= */ 6,
                          C.COLOR_SPACE_BT2020,
                          C.COLOR_TRANSFER_HLG,
                          C.COLOR_RANGE_FULL),
                      /* expectedMimeType= */ MimeTypes.VIDEO_H265))
              .withName("dolbyVisionProfile7FullRangeHlg"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 7,
                          /* level= */ 6,
                          C.COLOR_SPACE_BT2020,
                          C.COLOR_TRANSFER_ST2084,
                          C.COLOR_RANGE_FULL),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionProfile7FullRangePq"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 7,
                          /* level= */ 6,
                          /* colorSpace= */ Format.NO_VALUE,
                          /* colorTransfer= */ Format.NO_VALUE,
                          C.COLOR_RANGE_FULL),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionProfile7FullRangeUnspecifiedTransfer"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 10,
                          /* level= */ 1,
                          C.COLOR_SPACE_BT2020,
                          C.COLOR_TRANSFER_ST2084,
                          C.COLOR_RANGE_LIMITED),
                      /* expectedMimeType= */ MimeTypes.VIDEO_AV1))
              .withName("dolbyVisionProfile10LimitedRangePq"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(/* profile= */ 10, /* level= */ 1),
                      /* expectedMimeType= */ MimeTypes.VIDEO_AV1))
              .withName("dolbyVisionProfile10NoColorInfo"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 10,
                          /* level= */ 1,
                          C.COLOR_SPACE_BT2020,
                          C.COLOR_TRANSFER_HLG,
                          C.COLOR_RANGE_FULL),
                      /* expectedMimeType= */ MimeTypes.VIDEO_AV1))
              .withName("dolbyVisionProfile10FullRangeHlg"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 10,
                          /* level= */ 1,
                          C.COLOR_SPACE_BT2020,
                          C.COLOR_TRANSFER_ST2084,
                          C.COLOR_RANGE_FULL),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionProfile10FullRangePq"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(
                          /* profile= */ 10,
                          /* level= */ 1,
                          /* colorSpace= */ Format.NO_VALUE,
                          /* colorTransfer= */ Format.NO_VALUE,
                          C.COLOR_RANGE_FULL),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionProfile10FullRangeUnspecifiedTransfer"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(/* profile= */ 5, /* level= */ 1),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionProfile5"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      createDolbyVisionFormat(/* profile= */ 20, /* level= */ 1),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionProfile20"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).build(),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionNullCodecs"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder()
                          .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                          .setCodecs("dvhe.invalid")
                          .build(),
                      /* expectedMimeType= */ null))
              .withName("dolbyVisionMalformedCodecs"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DIVX).build(),
                      /* expectedMimeType= */ null))
              .withName("divx"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC).build(),
                      /* expectedMimeType= */ null))
              .withName("eac3Joc"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_HD).build(),
                      /* expectedMimeType= */ null))
              .withName("dtsHd"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_DTS_UHD_P2).build(),
                      /* expectedMimeType= */ null))
              .withName("dtsUhdP2"),
          // H.264 High 10 uses CodecProfileLevel constant 0x10, matching DolbyVisionProfileDvheDtr.
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder()
                          .setSampleMimeType(MimeTypes.VIDEO_H264)
                          .setCodecs("avc1.6E001F")
                          .build(),
                      /* expectedMimeType= */ null))
              .withName("h264High10"),
          value(
                  new AlternativeTransmuxMimeTypeCase(
                      new Format.Builder().build(), /* expectedMimeType= */ null))
              .withName("nullMimeType"));
    }
  }
}
