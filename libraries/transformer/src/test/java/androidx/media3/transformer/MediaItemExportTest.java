/*
 * Copyright 2020 The Android Open Source Project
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

import static androidx.media3.common.MimeTypes.APPLICATION_ITUT_T35;
import static androidx.media3.test.utils.AssetInfo.IT35_MP4_ASSET;
import static androidx.media3.test.utils.AssetInfo.WAV_ASSET;
import static androidx.media3.test.utils.TestUtil.createByteCountingAudioProcessor;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runLooperUntil;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AAC;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AMR_NB;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_AV1;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_MPEG;
import static androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig.CODEC_INFO_RAW;
import static androidx.media3.transformer.AssetLoader.SUPPORTED_OUTPUT_TYPE_DECODED;
import static androidx.media3.transformer.AssetLoader.SUPPORTED_OUTPUT_TYPE_ENCODED;
import static androidx.media3.transformer.ExportResult.CONVERSION_PROCESS_NA;
import static androidx.media3.transformer.ExportResult.CONVERSION_PROCESS_TRANSMUXED;
import static androidx.media3.transformer.ExportResult.OPTIMIZATION_ABANDONED_KEYFRAME_PLACEMENT_OPTIMAL_FOR_TRIM;
import static androidx.media3.transformer.ExportResult.OPTIMIZATION_FAILED_EXTRACTION_FAILED;
import static androidx.media3.transformer.ExportResult.OPTIMIZATION_NONE;
import static androidx.media3.transformer.TestUtil.ASSET_URI_PREFIX;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_AMR_NB;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_AMR_WB;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_ELST_SKIP_500MS;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_RAW;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_RAW_AAC;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_RAW_VIDEO;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_VIDEO;
import static androidx.media3.transformer.TestUtil.FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S;
import static androidx.media3.transformer.TestUtil.FILE_UNKNOWN_DURATION;
import static androidx.media3.transformer.TestUtil.FILE_VIDEO_ELST_TRIM_IDR_DURATION;
import static androidx.media3.transformer.TestUtil.FILE_VIDEO_ONLY;
import static androidx.media3.transformer.TestUtil.FILE_WITH_SEF_SLOW_MOTION;
import static androidx.media3.transformer.TestUtil.FILE_WITH_SUBTITLES;
import static androidx.media3.transformer.TestUtil.createAudioEffects;
import static androidx.media3.transformer.TestUtil.createPitchChangingAudioProcessor;
import static androidx.media3.transformer.TestUtil.extractAllSamplesFromMp4File;
import static androidx.media3.transformer.TestUtil.getDumpFileName;
import static androidx.media3.transformer.TestUtil.getIt35SampleDataByTimeUs;
import static androidx.media3.transformer.Transformer.PROGRESS_STATE_AVAILABLE;
import static androidx.media3.transformer.Transformer.PROGRESS_STATE_NOT_STARTED;
import static androidx.media3.transformer.Transformer.PROGRESS_STATE_UNAVAILABLE;
import static androidx.media3.transformer.Transformer.PROGRESS_STATE_WAITING_FOR_AVAILABILITY;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.Iterables.getOnlyElement;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCrypto;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Pair;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.C.TrackType;
import androidx.media3.common.Effect;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.common.audio.SpeedProvider;
import androidx.media3.common.audio.ToInt16PcmAudioProcessor;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.video.Frame;
import androidx.media3.container.Mp4Box;
import androidx.media3.container.Mp4TrackReferenceData;
import androidx.media3.effect.Contrast;
import androidx.media3.effect.Presentation;
import androidx.media3.effect.ScaleAndRotateTransformation;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.inspector.MetadataRetriever;
import androidx.media3.muxer.Muxer;
import androidx.media3.muxer.MuxerException;
import androidx.media3.muxer.SeekableMuxerOutput;
import androidx.media3.muxer.WavMuxer;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeTrackOutput;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.PassthroughAudioProcessor;
import androidx.media3.test.utils.TestSpeedProvider;
import androidx.media3.test.utils.TestTransformerBuilder;
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig;
import androidx.media3.transformer.AssetLoader.CompositionSettings;
import androidx.media3.transformer.TestUtil.MetadataRecordingAssetLoaderListener;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import com.google.common.util.concurrent.Uninterruptibles;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Ignore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowMediaCodec;
import org.robolectric.shadows.ShadowSystemClock;

/**
 * End-to-end test for exporting a single {@link MediaItem} or {@link EditedMediaItem} with {@link
 * Transformer}.
 *
 * <p>See {@link ParameterizedItemExportTest} for parameterized cases.
 */
@RunWith(RobolectricTestParameterInjector.class)
public final class MediaItemExportTest {

  private static final long TEST_TIMEOUT_SECONDS = 10;
  private static final String EXPECTED_CODEC_EXCEPTION_MESSAGE = "Unexpected format!";
  private static final ShadowMediaCodec.CodecConfig THROWING_CODEC_CONFIG =
      new ShadowMediaCodec.CodecConfig(
          /* inputBufferSize= */ 100_000,
          /* outputBufferSize= */ 100_000,
          new ShadowMediaCodec.CodecConfig.Codec() {
            @Override
            public void process(ByteBuffer byteBuffer, ByteBuffer byteBuffer1) {
              throw new IllegalStateException();
            }

            @Override
            public void onConfigured(
                MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
              throw new IllegalArgumentException(EXPECTED_CODEC_EXCEPTION_MESSAGE);
            }
          });

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);
  @Rule public final TemporaryFolder outputDir = new TemporaryFolder();

  private final Context context = ApplicationProvider.getApplicationContext();

  @Rule
  public ShadowMediaCodecConfig shadowMediaCodecConfig =
      ShadowMediaCodecConfig.withNoDefaultSupportedCodecs();

  @Test
  public void start_localMp3WithTrailingId3v1Tag_exportsOnlyAudioSamples() throws Exception {
    // MPEG-1 Layer III at 32 kb/s and 32 kHz. The ID3v1 tag adds 32 ms to a size-based estimate.
    int frameCount = 336;
    int frameSize = 144;
    byte[] pcmFrame = new byte[1152 * 2]; // Mono PCM16.
    ByteBuffer mp3 = ByteBuffer.allocate(frameCount * frameSize + 128);
    for (int i = 0; i < frameCount; i++) {
      mp3.putInt(i * frameSize, 0xFFFB18C0);
    }
    mp3.putInt(frameCount * frameSize, 0x54414700); // "TAG" followed by a zero byte.
    File input = outputDir.newFile("input.mp3");
    try (FileOutputStream stream = new FileOutputStream(input)) {
      stream.write(mp3.array());
    }
    shadowMediaCodecConfig.addCodec(
        CODEC_INFO_MPEG,
        /* isEncoder= */ false,
        new ShadowMediaCodec.CodecConfig(
            /* inputBufferSize= */ 100_000,
            /* outputBufferSize= */ 100_000,
            new ShadowMediaCodec.CodecConfig.Codec() {
              @Override
              public void onConfigured(
                  MediaFormat format, Surface surface, MediaCrypto crypto, int flags) {
                format.setString(MediaFormat.KEY_MIME, MimeTypes.AUDIO_RAW);
              }

              @Override
              public void process(ByteBuffer in, ByteBuffer out) {
                if (in.hasRemaining()) {
                  in.position(in.limit());
                  out.put(pcmFrame);
                }
              }
            }));
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    AtomicInteger outputBytes = new AtomicInteger();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input)))
                            .build())))
            .setEffects(createAudioEffects(createByteCountingAudioProcessor(outputBytes)))
            .build();
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(new WavMuxerFactory()).build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    assertThat(outputBytes.get()).isEqualTo(frameCount * pcmFrame.length);
  }

  @Test
  public void start_gapOnlyExport_outputsSilence() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();

    EditedMediaItemSequence gapSequence =
        new EditedMediaItemSequence.Builder(ImmutableSet.of(C.TRACK_TYPE_AUDIO))
            .addGap(500_000)
            .build();

    transformer.start(new Composition.Builder(gapSequence).build(), outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // TODO: b/443998866 - Use MetadataRetriever to get exact duration.
    assertThat(result.approximateDurationMs).isAtLeast(450);
    assertThat(result.approximateDurationMs).isAtMost(500);

    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName("gap", "500ms"));
  }

  @Test
  public void start_withAudioVideoInput_andAudioOnlySequence_exportsAudioOnly() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(ImmutableList.of(editedMediaItem)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */ "novideo"));
  }

  @Test
  public void start_withAudioVideoInput_andVideoOnlySequence_exportsVideoOnly() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withVideoFrom(ImmutableList.of(editedMediaItem)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */ "noaudio"));
  }

  @Test
  public void start_audioAndVideoPassthrough_withClippingStartAtKeyFrame_completesSuccessfully()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(12_500)
                    .setEndPositionMs(14_000)
                    .setStartsAtKeyFrame(true)
                    .build())
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S,
            /* modifications...= */ "clipped"));
  }

  @Test
  public void start_withClippingStartAndEndEqual_completesSuccessfully(
      @TestParameter boolean enableClippingInMediaPeriod) throws Exception {
    if (enableClippingInMediaPeriod) {
      Flags.enableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    } else {
      Flags.disableFlag(Flags.FLAG_ENABLE_CLIPPING_IN_MEDIA_PERIOD);
    }
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Clock clock = new FakeClock(/* isAutoAdvancing= */ true);
    Codec.DecoderFactory decoderFactory = new DefaultDecoderFactory.Builder(context).build();
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .setAssetLoaderFactory(
                new ExoPlayerAssetLoader.Factory(
                    context, decoderFactory, clock, new DefaultMediaSourceFactory(context)))
            .setClock(clock)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(0)
                    .setEndPositionMs(0)
                    .build())
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S,
            /* modifications...= */ "clipped_to_empty"));
  }

  @Test
  public void start_trimOptimizationEnabled_clippingConfigurationUnset_doesNotOptimize()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    assertThat(result.optimizationResult).isEqualTo(OPTIMIZATION_NONE);
  }

  @Test
  public void export_wavFileWithAudioProcessor_outputsRawPcmSamples() throws Exception {
    // TODO(b/562454033): Use default muxer factory once pipeline signals exact audio duration.
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(new WavMuxerFactory()).build();
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
            .setEffects(createAudioEffects(new PassthroughAudioProcessor()))
            .build();
    String outputFile = outputDir.newFile().getPath();

    transformer.start(item, outputFile);
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    assertThat(result.audioMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(result.approximateDurationMs).isEqualTo(1_000);

    try (MetadataRetriever r =
        new MetadataRetriever.Builder(context, MediaItem.fromUri(outputFile)).build()) {
      assertThat(r.retrieveTrackGroups().get().get(0).getFormat(0).sampleMimeType)
          .isEqualTo(MimeTypes.AUDIO_RAW);
      assertThat(r.retrieveDurationUs().get()).isEqualTo(1_000_000);
    }
  }

  @Test
  public void export_mp4WithMetadataToWavMuxer_completesSuccessfully() throws Exception {
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(new WavMuxerFactory()).build();
    // FILE_AUDIO_RAW_VIDEO contains a raw PCM audio track along with Mp4AlternateGroupData and
    // Mp4TimestampData metadata.
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW_VIDEO))
            .setRemoveVideo(true)
            .build();
    String outputFile = outputDir.newFile().getPath();

    transformer.start(item, outputFile);
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    assertThat(result.audioMimeType).isEqualTo(MimeTypes.AUDIO_RAW);
    assertThat(result.exportException).isNull();
  }

  @Test
  public void setSpeed_onRawAudioTrackWithNoOtherEffects_appliesEffect() throws Exception {
    // TODO(b/562454033): Use default muxer factory once pipeline signals exact audio duration.
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(new WavMuxerFactory()).build();
    SpeedProvider speedProvider =
        TestSpeedProvider.createWithStartTimes(
            new long[] {0L, 300_000, 600_000}, new float[] {4f, 0.5f, 2f});
    // Use a WAV file without any effects so that the EditedMediaItem is a candidate for
    // transmuxing.
    EditedMediaItem input =
        new EditedMediaItem.Builder(MediaItem.fromUri(WAV_ASSET.uri))
            .setSpeed(speedProvider)
            .build();

    String outputPath = outputDir.newFile().getPath();
    transformer.start(input, outputPath);
    TransformerTestRunner.runLooper(transformer);

    try (MetadataRetriever retriever =
        new MetadataRetriever.Builder(context, MediaItem.fromUri(outputPath)).build()) {
      assertThat(retriever.retrieveTrackGroups().get().get(0).getFormat(0).sampleMimeType)
          .isEqualTo(MimeTypes.AUDIO_RAW);
      // Allow one sample of tolerance per speed region (3 * 1_000_000 / 44_100 Hz = ~68us)
      assertThat(retriever.retrieveDurationUs().get()).isWithin(68).of(875_000);
    }
  }

  @Test
  public void start_trimOptimizationEnabled_withClippingStartAtKeyFrame_completesSuccessfully()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);

    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(12_500)
                    .setEndPositionMs(14_000)
                    .build())
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    assertThat(result.optimizationResult)
        .isEqualTo(OPTIMIZATION_ABANDONED_KEYFRAME_PLACEMENT_OPTIMAL_FOR_TRIM);
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S,
            /* modifications...= */ "clipped"));
    assertThat(result.videoConversionProcess).isEqualTo(CONVERSION_PROCESS_TRANSMUXED);
    assertThat(result.audioConversionProcess).isEqualTo(CONVERSION_PROCESS_TRANSMUXED);
  }

  @Test
  public void start_trimOptimizationEnabledWithMediaStoreOutput_completesSuccessfully()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    // Clip starting at a keyframe so TrimOptimizedExportOperation completes via transmuxing
    // without requiring OpenGL video transcoding (which is not supported in Robolectric).
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(12_500)
                    .setEndPositionMs(14_000)
                    .build())
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(
                    ImmutableList.of(new EditedMediaItem.Builder(mediaItem).build())))
            .build();
    TransformerOutput mediaStoreOutput =
        TransformerOutput.create(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, new ContentValues());

    transformer.start(composition, mediaStoreOutput);
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    assertThat(result.optimizationResult)
        .isEqualTo(OPTIMIZATION_ABANDONED_KEYFRAME_PLACEMENT_OPTIMAL_FOR_TRIM);
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S,
            /* modifications...= */ "clipped"));
  }

  @Test
  public void start_trimOptimizationEnabled_fileNotMp4_fallbackToNormalExport() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionUs(500_000)
                    .setEndPositionUs(900_000)
                    .build())
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    assertThat(result.optimizationResult).isEqualTo(OPTIMIZATION_FAILED_EXTRACTION_FAILED);
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(/* originalFileName= */ FILE_AUDIO_RAW, /* modifications...= */ "clipped"));
    assertThat(result.videoConversionProcess).isEqualTo(CONVERSION_PROCESS_NA);
    assertThat(result.audioConversionProcess).isEqualTo(CONVERSION_PROCESS_TRANSMUXED);
  }

  @Test
  public void start_withSubtitlesVideoOnly_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_WITH_SUBTITLES))
            .setRemoveAudio(true)
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_WITH_SUBTITLES, /* modifications...= */ "noaudio"));
  }

  @Test
  public void start_successiveExports_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    // Transform first media item.
    transformer.start(mediaItem, outputDir.newFile("first").getPath());
    TransformerTestRunner.runLooper(transformer);

    // Transform second media item.
    transformer.start(mediaItem, outputDir.newFile("second").getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName(FILE_AUDIO_VIDEO));
  }

  @Test
  public void start_concurrentExports_throwsError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_VIDEO_ONLY);

    transformer.start(mediaItem, outputDir.newFile("first").getPath());

    assertThrows(
        IllegalStateException.class,
        () -> transformer.start(mediaItem, outputDir.newFile("second").getPath()));
  }

  @Test
  public void start_trimOptimizationEnabled_concurrentExports_throwsError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_VIDEO_ONLY)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(1000).build())
            .build();

    transformer.start(mediaItem, outputDir.newFile("first").getPath());

    assertThrows(
        IllegalStateException.class,
        () -> transformer.start(mediaItem, outputDir.newFile("second").getPath()));
  }

  @Test
  public void start_removeAudio_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO))
            .setRemoveAudio(true)
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */ "noaudio"));
  }

  @Test
  public void start_removeVideo_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO))
            .setRemoveVideo(true)
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */ "novideo"));
  }

  @Test
  public void start_audioOnlyItemInAudioOnlySequence_preservesItemAudio() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_AMR_NB);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(ImmutableList.of(editedMediaItem)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName(FILE_AUDIO_AMR_NB));
  }

  @Test
  public void start_audioVideoItemInAudioVideoSequence_preservesItemAudio() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(editedMediaItem)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName(FILE_AUDIO_VIDEO));
  }

  @Test
  public void start_audioVideoItemInAudioVideoSequence_removeAudioWithEffects_generatesSilentAudio()
      throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    SonicAudioProcessor sonicAudioProcessor = new SonicAudioProcessor();
    sonicAudioProcessor.setOutputSampleRateHz(48000);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO))
            .setRemoveAudio(true)
            .setEffects(createAudioEffects(sonicAudioProcessor))
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(editedMediaItem)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */
            "silence",
            "48000hz"));
  }

  @Ignore("Flaky: b/515797237")
  @Test
  public void start_audioVideoItemInAudioOnlySequence_removeVideo_preservesItemAudio()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO))
            .setRemoveVideo(true)
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(ImmutableList.of(editedMediaItem)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */ "novideo"));
  }

  @Test
  public void start_videoOnlyItemInAudioVideoSequence_generatesSilentAudio() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_VIDEO_ONLY);
    EditedMediaItem editedMediaItem = new EditedMediaItem.Builder(mediaItem).build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioAndVideoFrom(ImmutableList.of(editedMediaItem)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_VIDEO_ONLY, /* modifications...= */ "silence"));
  }

  @Test
  public void exportAudio_muxerReceivesExpectedNumberOfBytes() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    AtomicInteger bytesSeenByEffect = new AtomicInteger();
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setEffects(createAudioEffects(createByteCountingAudioProcessor(bytesSeenByEffect)))
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    assertThat(muxerFactory.getCreatedMuxer().getTotalBytesForTrack(C.TRACK_TYPE_AUDIO))
        .isEqualTo(bytesSeenByEffect.get());
  }

  @Test
  public void start_adjustSampleRate_completesSuccessfully() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    SonicAudioProcessor sonicAudioProcessor = new SonicAudioProcessor();
    sonicAudioProcessor.setOutputSampleRateHz(48000);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW);
    AtomicInteger bytesRead = new AtomicInteger();

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setEffects(
                createAudioEffects(
                    sonicAudioProcessor, createByteCountingAudioProcessor(bytesRead)))
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    // Resampling 1 second @ 44100Hz into 48000Hz.
    assertThat(bytesRead.get() / 2).isEqualTo(48000);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(/* originalFileName= */ FILE_AUDIO_RAW, /* modifications...= */ "48000hz"));
  }

  @Test
  public void adjustAudioSpeed_toDoubleSpeed_returnsExpectedNumberOfSamples() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    SonicAudioProcessor sonicAudioProcessor = new SonicAudioProcessor();
    sonicAudioProcessor.setSpeed(2f);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW);
    AtomicInteger bytesRead = new AtomicInteger();

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setEffects(
                createAudioEffects(
                    sonicAudioProcessor, createByteCountingAudioProcessor(bytesRead)))
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    // Time stretching 1 second @ 44100Hz into 22050 samples.
    assertThat(bytesRead.get() / 2).isEqualTo(22050);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_RAW, /* modifications...= */ "doubleSpeed"));
  }

  @Test
  public void start_withRawBigEndianAudioInput_completesSuccessfully() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    ToInt16PcmAudioProcessor toInt16PcmAudioProcessor = new ToInt16PcmAudioProcessor();
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + "mp4/sample_twos_pcm.mp4");

    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setEffects(createAudioEffects(toInt16PcmAudioProcessor))
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ "mp4/sample_twos_pcm.mp4", /* modifications...= */ "toInt16"));
  }

  @Test
  public void start_singleMediaItemAndTransmux_ignoresTransmux() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_RAW);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ true);
    SonicAudioProcessor sonicAudioProcessor = new SonicAudioProcessor();
    sonicAudioProcessor.setOutputSampleRateHz(48000);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setEffects(createAudioEffects(sonicAudioProcessor))
            .build();
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(ImmutableList.of(editedMediaItem)))
            .setTransmuxAudio(true)
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(/* originalFileName= */ FILE_AUDIO_RAW, /* modifications...= */ "48000hz"));
  }

  @Test
  public void start_withMultipleListeners_callsEachOnCompletion() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    ArgumentCaptor<Composition> compositionArgumentCaptor =
        ArgumentCaptor.forClass(Composition.class);
    Transformer.Listener mockListener1 = mock(Transformer.Listener.class);
    Transformer.Listener mockListener2 = mock(Transformer.Listener.class);
    Transformer.Listener mockListener3 = mock(Transformer.Listener.class);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .addListener(mockListener1)
            .addListener(mockListener2)
            .addListener(mockListener3)
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    verify(mockListener1).onCompleted(compositionArgumentCaptor.capture(), any());
    Composition composition = compositionArgumentCaptor.getValue();
    verify(mockListener2).onCompleted(eq(composition), any());
    verify(mockListener3).onCompleted(eq(composition), any());
  }

  @Test
  public void start_withMultipleListeners_callsEachOnError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    ArgumentCaptor<Composition> compositionArgumentCaptor =
        ArgumentCaptor.forClass(Composition.class);
    Transformer.Listener mockListener1 = mock(Transformer.Listener.class);
    Transformer.Listener mockListener2 = mock(Transformer.Listener.class);
    Transformer.Listener mockListener3 = mock(Transformer.Listener.class);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .addListener(mockListener1)
            .addListener(mockListener2)
            .addListener(mockListener3)
            .setAudioMimeType(
                MimeTypes.AUDIO_AAC) // Request transcoding so AMR_WB decoder is needed.
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_AMR_WB);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportException exception =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));

    verify(mockListener1).onError(compositionArgumentCaptor.capture(), any(), eq(exception));
    Composition composition = compositionArgumentCaptor.getValue();
    verify(mockListener2).onError(eq(composition), any(), eq(exception));
    verify(mockListener3).onError(eq(composition), any(), eq(exception));
  }

  @Test
  public void start_afterBuildUponWithListenerRemoved_onlyCallsRemainingListeners()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    ArgumentCaptor<Composition> compositionArgumentCaptor =
        ArgumentCaptor.forClass(Composition.class);
    Transformer.Listener mockListener1 = mock(Transformer.Listener.class);
    Transformer.Listener mockListener2 = mock(Transformer.Listener.class);
    Transformer.Listener mockListener3 = mock(Transformer.Listener.class);
    Transformer transformer1 =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .addListener(mockListener1)
            .addListener(mockListener2)
            .addListener(mockListener3)
            .build();
    Transformer transformer2 = transformer1.buildUpon().removeListener(mockListener2).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer2.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer2);

    verify(mockListener1).onCompleted(compositionArgumentCaptor.capture(), any());
    verify(mockListener2, never()).onCompleted(any(Composition.class), any());
    verify(mockListener3).onCompleted(eq(compositionArgumentCaptor.getValue()), any());
  }

  @Test
  public void start_cancelledImmediately_doesNotReportResult() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    AtomicInteger completedCount = new AtomicInteger();
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .addListener(
                new Transformer.Listener() {
                  @Override
                  public void onCompleted(Composition composition, ExportResult exportResult) {
                    completedCount.incrementAndGet();
                  }

                  @Override
                  public void onError(
                      Composition composition,
                      ExportResult exportResult,
                      ExportException exportException) {
                    throw new AssertionError(exportException);
                  }
                })
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile("first").getPath());
    transformer.cancel();
    // Run a second export to completion so the application looper stays active long enough for any
    // stale callback from the cancelled export to be delivered.
    transformer.start(mediaItem, outputDir.newFile("second").getPath());
    ExportResult exportResult = TransformerTestRunner.runLooper(transformer);

    assertThat(exportResult.exportException).isNull();
    assertThat(completedCount.get()).isEqualTo(1);
  }

  @Test
  public void cancel_whileCreatingAssetLoader_releasesAssetLoaderWithoutReportingResult()
      throws Exception {
    CountDownLatch assetLoaderCreationStartedLatch = new CountDownLatch(1);
    CountDownLatch applicationThreadBlockedLatch = new CountDownLatch(1);
    AtomicBoolean assetLoaderStarted = new AtomicBoolean();
    AtomicBoolean assetLoaderReleased = new AtomicBoolean();
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setClock(
                new FakeClock(/* isAutoAdvancing= */ true) {
                  @Override
                  public synchronized void onThreadBlocked() {
                    super.onThreadBlocked();
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                      applicationThreadBlockedLatch.countDown();
                    }
                  }
                })
            .setAssetLoaderFactory((editedMediaItem, looper, listener, compositionSettings) -> {
              assetLoaderCreationStartedLatch.countDown();
              // Keep creating the AssetLoader until cancel() blocks.
              Uninterruptibles.awaitUninterruptibly(applicationThreadBlockedLatch);
              return new AssetLoader() {
                @Override
                public void start() {
                  assetLoaderStarted.set(true);
                }

                @Override
                public @Transformer.ProgressState int getProgress(ProgressHolder progressHolder) {
                  return PROGRESS_STATE_NOT_STARTED;
                }

                @Override
                public ImmutableMap<Integer, String> getDecoderNames() {
                  return ImmutableMap.of();
                }

                @Override
                public void release() {
                  assetLoaderReleased.set(true);
                }
              };
            })
            .addListener(
                new Transformer.Listener() {
                  @Override
                  public void onCompleted(Composition composition, ExportResult exportResult) {
                    throw new AssertionError("Unexpected onCompleted");
                  }

                  @Override
                  public void onError(
                      Composition composition,
                      ExportResult exportResult,
                      ExportException exportException) {
                    throw new AssertionError(exportException);
                  }
                })
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    transformer.start(mediaItem, outputDir.newFile().getPath());
    runLooperUntil(
        transformer.getApplicationLooper(), () -> assetLoaderCreationStartedLatch.getCount() == 0);

    transformer.cancel();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(assetLoaderStarted.get()).isFalse();
    assertThat(assetLoaderReleased.get()).isTrue();
  }

  @Test
  public void start_assetLoaderCreationThrows_createsAssetLoaderOffMainThreadAndReportsError()
      throws Exception {
    IllegalStateException assetLoaderException =
        new IllegalStateException("AssetLoader creation failed");
    AtomicReference<@Nullable Looper> assetLoaderCreationLooper = new AtomicReference<>();
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setAssetLoaderFactory((editedMediaItem, looper, listener, compositionSettings) -> {
              assetLoaderCreationLooper.set(Looper.myLooper());
              throw assetLoaderException;
            })
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportException exception =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));

    assertThat(assetLoaderCreationLooper.get()).isNotNull();
    assertThat(assetLoaderCreationLooper.get()).isNotEqualTo(Looper.getMainLooper());
    assertThat(exception.errorCode).isEqualTo(ExportException.ERROR_CODE_FAILED_RUNTIME_CHECK);
    assertThat(exception).hasCauseThat().isSameInstanceAs(assetLoaderException);
  }

  @Test
  public void
      start_trimOptimizedAndAssetLoaderCreationThrows_createsAssetLoaderOffMainThreadAndReportsError()
          throws Exception {
    IllegalStateException assetLoaderException =
        new IllegalStateException("AssetLoader creation failed");
    AtomicReference<@Nullable Looper> assetLoaderCreationLooper = new AtomicReference<>();
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setAssetLoaderFactory((editedMediaItem, looper, listener, compositionSettings) -> {
              assetLoaderCreationLooper.set(Looper.myLooper());
              throw assetLoaderException;
            })
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    // Clip starting at a keyframe so that the export falls back to processing the full input.
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(12_500)
                    .setEndPositionMs(14_000)
                    .build())
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportException exception =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));

    assertThat(assetLoaderCreationLooper.get()).isNotNull();
    assertThat(assetLoaderCreationLooper.get()).isNotEqualTo(Looper.getMainLooper());
    assertThat(exception.errorCode).isEqualTo(ExportException.ERROR_CODE_FAILED_RUNTIME_CHECK);
    assertThat(exception).hasCauseThat().isSameInstanceAs(assetLoaderException);
  }

  @Test
  public void start_flattenForSlowMotionVideoOnly_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_WITH_SEF_SLOW_MOTION))
            .setFlattenForSlowMotion(true)
            .setRemoveAudio(true)
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_WITH_SEF_SLOW_MOTION, /* modifications...= */ "noaudio"));
  }

  @Test
  public void start_completesWithValidBitrate() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportResult exportResult = TransformerTestRunner.runLooper(transformer);

    assertThat(exportResult.averageAudioBitrate).isGreaterThan(0);
    assertThat(exportResult.averageVideoBitrate).isGreaterThan(0);
  }

  @Test
  public void start_whenCodecFailsToConfigure_completesWithError() throws Exception {
    shadowMediaCodecConfig.addEncoders(CODEC_INFO_AAC);
    // Add the AMR_NB encoder that throws when configured.
    shadowMediaCodecConfig.addCodec(
        CODEC_INFO_AMR_NB, /* isEncoder= */ true, THROWING_CODEC_CONFIG);
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .setFallbackEnabled(true)
            .setAudioMimeType(MimeTypes.AUDIO_AMR_NB)
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportException exception =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));
    assertThat(exception.errorCode)
        .isEqualTo(ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED);
    assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    assertThat(exception)
        .hasCauseThat()
        .hasMessageThat()
        .isEqualTo(EXPECTED_CODEC_EXCEPTION_MESSAGE);
  }

  @Test
  public void start_withAudioFormatUnsupportedByDecoder_completesWithError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .setAudioMimeType(MimeTypes.AUDIO_AAC) // supported by encoder and muxer
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_AMR_WB);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportException exception =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));
    assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
    assertThat(exception.errorCode)
        .isEqualTo(ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED);
  }

  @Test
  public void start_withIoError_completesWithError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri("asset:///non-existing-path.mp4");

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportException exception =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));
    assertThat(exception).hasCauseThat().hasCauseThat().isInstanceOf(IOException.class);
    assertThat(exception.errorCode).isEqualTo(ExportException.ERROR_CODE_IO_FILE_NOT_FOUND);
  }

  @Test
  public void start_withSlowOutputSampleRate_completesWithError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    // TODO: b/484325763 - Investigate refactoring `WatchdogTimer` to use `Clock` interface for
    //  deterministic testing.
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    MediaSource.Factory mediaSourceFactory =
        new DefaultMediaSourceFactory(
            context, new SlowExtractorsFactory(/* delayBetweenReadsMs= */ 1000));
    Codec.DecoderFactory decoderFactory = new DefaultDecoderFactory.Builder(context).build();
    AssetLoader.Factory assetLoaderFactory =
        new ExoPlayerAssetLoader.Factory(context, decoderFactory, clock, mediaSourceFactory);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setClock(clock)
            .setMuxerFactory(muxerFactory)
            .setMaxDelayBetweenMuxerSamplesMs(500)
            .setAssetLoaderFactory(assetLoaderFactory)
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportException exception =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));
    assertThat(exception).hasCauseThat().isInstanceOf(IllegalStateException.class);
    assertThat(exception.errorCode).isEqualTo(ExportException.ERROR_CODE_MUXING_TIMEOUT);
  }

  @Test
  public void start_withUnsetMaxDelayBetweenSamples_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .setMaxDelayBetweenMuxerSamplesMs(C.TIME_UNSET)
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName(FILE_AUDIO_VIDEO));
  }

  @Test
  public void start_afterCancellation_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile("first").getPath());
    transformer.cancel();

    // This would throw if the previous export had not been cancelled.
    transformer.start(mediaItem, outputDir.newFile("second").getPath());
    ExportResult exportResult = TransformerTestRunner.runLooper(transformer);

    // TODO: b/264974805 - Make export output deterministic and check it against dump file.
    assertThat(exportResult.exportException).isNull();
  }

  @Test
  public void start_withTrimOptimizationEnabledAndCancelledImmediately_doesNotReportResult()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem firstMediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(12_500)
                    .setEndPositionMs(14_000)
                    .build())
            .build();
    MediaItem secondMediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(firstMediaItem, outputDir.newFile("first").getPath());
    transformer.cancel();
    transformer.start(secondMediaItem, outputDir.newFile("second").getPath());
    ExportResult exportResult = TransformerTestRunner.runLooper(transformer);

    assertThat(exportResult.optimizationResult).isEqualTo(OPTIMIZATION_NONE);
    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName(FILE_AUDIO_VIDEO));
  }

  @Test
  public void start_fromSpecifiedThread_completesSuccessfully() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    HandlerThread anotherThread = new HandlerThread("AnotherThread");
    anotherThread.start();
    Looper looper = anotherThread.getLooper();
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).setLooper(looper).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    AtomicReference<Exception> exception = new AtomicReference<>();
    CountDownLatch countDownLatch = new CountDownLatch(1);

    new Handler(looper)
        .post(() -> {
          try {
            transformer.start(mediaItem, outputDir.newFile().getPath());
            TransformerTestRunner.runLooper(transformer);
          } catch (Exception e) {
            exception.set(e);
          } finally {
            countDownLatch.countDown();
          }
        });
    if (!countDownLatch.await(TEST_TIMEOUT_SECONDS, SECONDS)) {
      throw new TimeoutException();
    }

    assertThat(exception.get()).isNull();
    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName(FILE_AUDIO_VIDEO));
  }

  @Test
  public void start_fromWrongThread_throwsError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    HandlerThread anotherThread = new HandlerThread("AnotherThread");
    AtomicReference<IllegalStateException> illegalStateException = new AtomicReference<>();
    CountDownLatch countDownLatch = new CountDownLatch(1);

    String outputPath = outputDir.newFile().getPath();
    anotherThread.start();
    new Handler(anotherThread.getLooper())
        .post(() -> {
          try {
            transformer.start(mediaItem, outputPath);
          } catch (IllegalStateException e) {
            illegalStateException.set(e);
          } finally {
            countDownLatch.countDown();
          }
        });
    if (!countDownLatch.await(TEST_TIMEOUT_SECONDS, SECONDS)) {
      throw new TimeoutException();
    }

    assertThat(illegalStateException.get()).isNotNull();
  }

  @Test
  @Ignore("TODO: b/294389961 - Add valid assertion for whether exporter expects decoded/encoded.")
  public void start_withAssetLoaderAlwaysDecoding_exporterExpectsDecoded() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Format audioFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(44100)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build();
    FakeAssetLoader.Factory assetLoaderFactory =
        new FakeAssetLoader.Factory(ImmutableList.of(audioFormat), SUPPORTED_OUTPUT_TYPE_DECODED);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .setAssetLoaderFactory(assetLoaderFactory)
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    runLooperUntil(
        transformer.getApplicationLooper(),
        () ->
            !assetLoaderFactory.createdAssetLoaders.isEmpty()
                && assetLoaderFactory
                    .createdAssetLoaders
                    .get(0)
                    .sampleConsumersByTrackType
                    .containsKey(C.TRACK_TYPE_AUDIO));

    // Can never be false.
    assertThat(
            assetLoaderFactory
                .createdAssetLoaders
                .get(0)
                .sampleConsumersByTrackType
                .get(C.TRACK_TYPE_AUDIO))
        .isNotInstanceOf(EncodedSampleExporter.class);
  }

  @Test
  public void start_withAssetLoaderNotDecodingAndDecodingNeeded_completesWithError()
      throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Format audioFormat =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setSampleRate(44100)
            .setChannelCount(2)
            .build();
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .setAssetLoaderFactory(
                new FakeAssetLoader.Factory(
                    ImmutableList.of(audioFormat), SUPPORTED_OUTPUT_TYPE_ENCODED))
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem)
            .setEffects(createAudioEffects(createPitchChangingAudioProcessor(/* pitch= */ 2f)))
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    ExportException exportException =
        assertThrows(ExportException.class, () -> TransformerTestRunner.runLooper(transformer));

    assertThat(exportException).hasCauseThat().isInstanceOf(IllegalStateException.class);
  }

  @Test
  public void start_withNoOpEffects_transmuxes() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_VIDEO_ONLY);
    int mediaItemHeightPixels = 720;
    ImmutableList<Effect> videoEffects =
        ImmutableList.of(
            Presentation.createForHeight(mediaItemHeightPixels),
            new ScaleAndRotateTransformation.Builder().build());
    Effects effects = new Effects(/* audioProcessors= */ ImmutableList.of(), videoEffects);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setEffects(effects).build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // Video transcoding in unit tests is not supported.
    DumpFileAsserts.assertOutput(
        context, muxerFactory.getCreatedMuxer(), getDumpFileName(FILE_VIDEO_ONLY));
    assertThat(result.videoConversionProcess).isEqualTo(CONVERSION_PROCESS_TRANSMUXED);
    assertThat(result.audioConversionProcess).isEqualTo(CONVERSION_PROCESS_NA);
  }

  @Test
  public void start_withOnlyRegularRotationEffect_transmuxesAndRotates() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO);
    ImmutableList<Effect> videoEffects =
        ImmutableList.of(
            new ScaleAndRotateTransformation.Builder().setRotationDegrees(270).build());
    Effects effects = new Effects(/* audioProcessors= */ ImmutableList.of(), videoEffects);
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(mediaItem).setEffects(effects).build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // Video transcoding in unit tests is not supported.
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */ "rotated"));
    assertThat(result.videoConversionProcess).isEqualTo(CONVERSION_PROCESS_TRANSMUXED);
    assertThat(result.audioConversionProcess).isEqualTo(CONVERSION_PROCESS_TRANSMUXED);
  }

  @Test
  public void start_regularRotationsAndNoOps_transmuxes() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    // Total rotation is 270.
    ImmutableList<Effect> videoEffects =
        ImmutableList.of(
            new ScaleAndRotateTransformation.Builder().setRotationDegrees(90).build(),
            new Contrast(0f),
            new ScaleAndRotateTransformation.Builder().setRotationDegrees(180).build(),
            Presentation.createForHeight(1080));
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO))
            .setEffects(new Effects(ImmutableList.of(), videoEffects))
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    // Video transcoding in unit tests is not supported.
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_VIDEO, /* modifications...= */ "rotated"));
  }

  @Test
  public void export_withRawAacFile_transmuxesIntoMp4() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    EditedMediaItem editedMediaItem =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW_AAC))
            .build();

    transformer.start(editedMediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    assertThat(result.audioConversionProcess).isEqualTo(CONVERSION_PROCESS_TRANSMUXED);
    assertThat(result.audioEncoderName).isNull();

    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_RAW_AAC, /* modifications...= */ "transmuxed"));
  }

  @Test
  public void analyze_audioOnlyWithItemEffect_completesSuccessfully() throws Exception {
    shadowMediaCodecConfig.addCodec(CODEC_INFO_AAC, /* isEncoder= */ true, THROWING_CODEC_CONFIG);
    Transformer transformer =
        ExperimentalAnalyzerModeFactory.buildAnalyzer(
            getApplicationContext(), new TestTransformerBuilder(getApplicationContext()).build());
    AtomicInteger bytesSeen = new AtomicInteger(0);
    EditedMediaItem item =
        new EditedMediaItem.Builder(MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
            .setEffects(createAudioEffects(createByteCountingAudioProcessor(bytesSeen)))
            .build();

    transformer.start(item, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // Confirm that all the data was seen and no output file was created.
    assertThat(bytesSeen.get()).isEqualTo(88200);
    assertThat(result.fileSizeBytes).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void analyze_audioOnlyWithCompositionEffect_completesSuccessfully() throws Exception {
    shadowMediaCodecConfig.addCodec(CODEC_INFO_AAC, /* isEncoder= */ true, THROWING_CODEC_CONFIG);
    Transformer transformer =
        ExperimentalAnalyzerModeFactory.buildAnalyzer(
            getApplicationContext(), new TestTransformerBuilder(getApplicationContext()).build());
    AtomicInteger bytesSeen = new AtomicInteger(0);
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(
                                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
                            .build())))
            .setEffects(createAudioEffects(createByteCountingAudioProcessor(bytesSeen)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // Confirm that all the data was seen and no output file was created.
    assertThat(bytesSeen.get()).isEqualTo(88200);
    assertThat(result.fileSizeBytes).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void analyze_audioOnly_itemAndMixerOutputMatch() throws Exception {
    shadowMediaCodecConfig.addCodec(CODEC_INFO_AAC, /* isEncoder= */ true, THROWING_CODEC_CONFIG);
    Transformer transformer =
        ExperimentalAnalyzerModeFactory.buildAnalyzer(
            getApplicationContext(), new TestTransformerBuilder(getApplicationContext()).build());
    AtomicInteger itemEffectBytesSeen = new AtomicInteger(0);
    AtomicInteger compositionEffectBytesSeen = new AtomicInteger(0);
    Composition composition =
        new Composition.Builder(
                EditedMediaItemSequence.withAudioFrom(
                    ImmutableList.of(
                        new EditedMediaItem.Builder(
                                MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_RAW))
                            .setEffects(
                                createAudioEffects(
                                    createByteCountingAudioProcessor(itemEffectBytesSeen)))
                            .build())))
            .setEffects(
                createAudioEffects(createByteCountingAudioProcessor(compositionEffectBytesSeen)))
            .build();

    transformer.start(composition, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);

    assertThat(itemEffectBytesSeen.get()).isGreaterThan(0);
    assertThat(itemEffectBytesSeen.get()).isEqualTo(compositionEffectBytesSeen.get());
  }

  @Test
  @Config(minSdk = 37) // HAGC tracks are only merged into the video samples from API 37.
  public void start_withHagcVideo_exportsIt35Track() throws Exception {
    Transformer transformer = new TestTransformerBuilder(context).build();
    MediaItem mediaItem = MediaItem.fromUri(IT35_MP4_ASSET.uri);
    String outputPath = outputDir.newFile().getPath();
    // The input has a different HAGC payload for each frame, so the sparse output keeps them all.
    ImmutableMap<Long, byte[]> inputIt35SampleDataByTimeUs =
        getIt35SampleDataByTimeUs(IT35_MP4_ASSET.uri.replace("asset:///", ""));

    transformer.start(mediaItem, outputPath);
    TransformerTestRunner.runLooper(transformer);

    FakeExtractorOutput extractorOutput = extractAllSamplesFromMp4File(outputPath);
    FakeTrackOutput videoTrackOutput =
        getOnlyElement(extractorOutput.getTrackOutputsForType(C.TRACK_TYPE_VIDEO));
    FakeTrackOutput it35TrackOutput =
        getOnlyElement(extractorOutput.getTrackOutputsForType(C.TRACK_TYPE_METADATA));
    Format it35Format = checkNotNull(it35TrackOutput.lastFormat);
    assertThat(it35Format.sampleMimeType).isEqualTo(APPLICATION_ITUT_T35);
    assertThat(it35Format.initializationData.get(0))
        .isEqualTo(CodecSpecificDataUtil.getHagcT35Header());
    // Each it35 sample has the time of its video frame. Both are rounded to the output timescale,
    // so compare them with each other rather than with the input times.
    assertThat(it35TrackOutput.getSampleTimesUs())
        .containsExactlyElementsIn(videoTrackOutput.getSampleTimesUs())
        .inOrder();
    ImmutableList<byte[]> inputPayloads = inputIt35SampleDataByTimeUs.values().asList();
    assertThat(it35TrackOutput.getSampleCount()).isEqualTo(inputPayloads.size());
    for (int i = 0; i < inputPayloads.size(); i++) {
      assertWithMessage("it35 payload %s", i)
          .that(it35TrackOutput.getSampleData(i))
          .isEqualTo(inputPayloads.get(i));
    }
  }

  @Test
  @Config(minSdk = 37) // HAGC tracks are only merged into the video samples from API 37.
  public void start_withHagcVideo_exportsHagcThatAssetLoaderReadsBackPerFrame() throws Exception {
    shadowMediaCodecConfig.addDecoders(CODEC_INFO_AV1);
    Transformer transformer = new TestTransformerBuilder(context).build();
    String outputPath = outputDir.newFile().getPath();
    ImmutableList<byte[]> inputPayloads =
        getIt35SampleDataByTimeUs(IT35_MP4_ASSET.uri.replace("asset:///", "")).values().asList();
    MetadataRecordingAssetLoaderListener listener = new MetadataRecordingAssetLoaderListener();

    transformer.start(MediaItem.fromUri(IT35_MP4_ASSET.uri), outputPath);
    TransformerTestRunner.runLooper(transformer);
    AssetLoader assetLoader =
        new ExoPlayerAssetLoader.Factory(
                context,
                new DefaultDecoderFactory.Builder(context).build(),
                Clock.DEFAULT,
                /* mediaSourceFactory= */ null,
                /* trackSelectorFactory= */ null,
                /* logSessionId= */ null,
                /* loadControl= */ null)
            .createAssetLoader(
                new EditedMediaItem.Builder(MediaItem.fromUri(outputPath)).build(),
                Looper.myLooper(),
                listener,
                CompositionSettings.DEFAULT);
    assetLoader.start();
    try {
      runLooperUntil(
          Looper.myLooper(),
          () -> {
            ShadowSystemClock.advanceBy(Duration.ofMillis(10));
            return listener.videoInputEnded.get() || listener.exception.get() != null;
          });
    } finally {
      assetLoader.release();
    }

    assertThat(listener.exception.get()).isNull();
    FakeExtractorOutput extractorOutput = extractAllSamplesFromMp4File(outputPath);
    FakeTrackOutput videoTrackOutput =
        getOnlyElement(extractorOutput.getTrackOutputsForType(C.TRACK_TYPE_VIDEO));
    FakeTrackOutput it35TrackOutput =
        getOnlyElement(extractorOutput.getTrackOutputsForType(C.TRACK_TYPE_METADATA));
    int videoTrackId = Integer.parseInt(checkNotNull(checkNotNull(videoTrackOutput.lastFormat).id));
    Format it35Format = checkNotNull(it35TrackOutput.lastFormat);
    assertThat(checkNotNull(it35Format.metadata).getEntriesOfType(Mp4TrackReferenceData.class))
        .containsExactly(
            new Mp4TrackReferenceData(Mp4Box.TYPE_rndr, ImmutableList.of(videoTrackId)));
    assertThat(it35TrackOutput.getDurationUs()).isEqualTo(videoTrackOutput.getDurationUs());
    // The output times are rounded to the output timescale, so match the read-back frames with the
    // input payloads by frame index.
    ImmutableList<Long> frameTimesUs =
        ImmutableList.sortedCopyOf(listener.metadataByFrameTimeUs.keySet());
    assertThat(frameTimesUs)
        .containsExactlyElementsIn(videoTrackOutput.getSampleTimesUs())
        .inOrder();
    assertThat(frameTimesUs).hasSize(inputPayloads.size());
    for (int i = 0; i < frameTimesUs.size(); i++) {
      ImmutableMap<String, Object> frameMetadata =
          checkNotNull(listener.metadataByFrameTimeUs.get(frameTimesUs.get(i)));
      assertWithMessage("HAGC payload of frame %s", i)
          .that(frameMetadata.get(Frame.KEY_HDR_ST2094_50_INFO))
          .isEqualTo(inputPayloads.get(i));
    }
  }

  @Test
  public void getProgress_unknownDuration_returnsConsistentStates() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_UNKNOWN_DURATION);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    Pair<ImmutableList<@Transformer.ProgressState Integer>, ImmutableList<Integer>>
        progressStatesAndValues = runTransformerForProgressStateAndValueUpdates(transformer);
    ImmutableList<@Transformer.ProgressState Integer> progressStates =
        progressStatesAndValues.first;

    assertThat(progressStates).isNotEmpty();
    assertThat(progressStates)
        .containsExactly(
            PROGRESS_STATE_WAITING_FOR_AVAILABILITY,
            PROGRESS_STATE_UNAVAILABLE,
            PROGRESS_STATE_NOT_STARTED)
        .inOrder();
  }

  @Test
  public void getProgress_knownDuration_returnsConsistentStates() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem =
        MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    Pair<ImmutableList<@Transformer.ProgressState Integer>, ImmutableList<Integer>>
        progressStatesAndValues = runTransformerForProgressStateAndValueUpdates(transformer);
    ImmutableList<@Transformer.ProgressState Integer> progressStates =
        progressStatesAndValues.first;

    assertThat(progressStates)
        .containsExactly(
            PROGRESS_STATE_WAITING_FOR_AVAILABILITY,
            PROGRESS_STATE_AVAILABLE,
            PROGRESS_STATE_NOT_STARTED)
        .inOrder();
  }

  @Test
  public void getProgress_knownDuration_givesIncreasingPercentages() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem =
        MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    Pair<ImmutableList<@Transformer.ProgressState Integer>, ImmutableList<Integer>>
        progressStatesAndValues = runTransformerForProgressStateAndValueUpdates(transformer);
    ImmutableList<Integer> progressValues = progressStatesAndValues.second;

    assertThat(progressValues.size()).isAtLeast(2);
    assertThat(progressValues.get(0)).isAtLeast(0);
    assertThat(progressValues).isInStrictOrder();
    assertThat(Iterables.getLast(progressValues)).isAtMost(100);
  }

  @Test
  public void getProgress_noCurrentExport_returnsNotStarted() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_VIDEO_ONLY);
    ProgressHolder progressHolder = new ProgressHolder();
    @Transformer.ProgressState int stateBeforeTransform = transformer.getProgress(progressHolder);
    transformer.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);
    @Transformer.ProgressState int stateAfterTransform = transformer.getProgress(progressHolder);

    assertThat(stateBeforeTransform).isEqualTo(PROGRESS_STATE_NOT_STARTED);
    assertThat(stateAfterTransform).isEqualTo(PROGRESS_STATE_NOT_STARTED);
  }

  @Test
  public void getProgress_fromWrongThread_throwsError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    HandlerThread anotherThread = new HandlerThread("AnotherThread");
    AtomicReference<IllegalStateException> illegalStateException = new AtomicReference<>();
    CountDownLatch countDownLatch = new CountDownLatch(1);

    anotherThread.start();
    new Handler(anotherThread.getLooper())
        .post(() -> {
          try {
            transformer.getProgress(new ProgressHolder());
          } catch (IllegalStateException e) {
            illegalStateException.set(e);
          } finally {
            countDownLatch.countDown();
          }
        });
    if (!countDownLatch.await(TEST_TIMEOUT_SECONDS, SECONDS)) {
      throw new TimeoutException();
    }

    assertThat(illegalStateException.get()).isNotNull();
  }

  @Test
  public void
      getProgress_trimOptimizationEnabledButNotApplied_withClippingConfigurationUnset_givesIncreasingPercentages()
          throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem mediaItem =
        MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    Pair<ImmutableList<@Transformer.ProgressState Integer>, ImmutableList<Integer>>
        progressStatesAndValues = runTransformerForProgressStateAndValueUpdates(transformer);
    ImmutableList<Integer> progressValues = progressStatesAndValues.second;

    assertThat(progressValues.size()).isAtLeast(2);
    assertThat(progressValues.get(0)).isAtLeast(0);
    assertThat(progressValues).isInStrictOrder();
    assertThat(Iterables.getLast(progressValues)).isAtMost(100);
  }

  @Test
  public void
      getProgress_trimOptimizationEnabledButNotApplied_withClippingConfigurationUnset_returnsConsistentStates()
          throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem mediaItem =
        MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    Pair<ImmutableList<@Transformer.ProgressState Integer>, ImmutableList<Integer>>
        progressStatesAndValues = runTransformerForProgressStateAndValueUpdates(transformer);
    ImmutableList<@Transformer.ProgressState Integer> progressStates =
        progressStatesAndValues.first;

    assertThat(progressStates)
        .containsExactly(
            PROGRESS_STATE_WAITING_FOR_AVAILABILITY,
            PROGRESS_STATE_AVAILABLE,
            PROGRESS_STATE_NOT_STARTED)
        .inOrder();
  }

  @Test
  public void
      getProgress_trimOptimizationEnabledButNotApplied_withClippingConfigurationUnset_noCurrentExport_returnsNotStarted()
          throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context)
            .setMuxerFactory(muxerFactory)
            .experimentalSetTrimOptimizationEnabled(true)
            .build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_VIDEO_ONLY);
    ProgressHolder progressHolder = new ProgressHolder();
    @Transformer.ProgressState int stateBeforeTransform = transformer.getProgress(progressHolder);
    transformer.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);
    @Transformer.ProgressState int stateAfterTransform = transformer.getProgress(progressHolder);

    assertThat(stateBeforeTransform).isEqualTo(PROGRESS_STATE_NOT_STARTED);
    assertThat(stateAfterTransform).isEqualTo(PROGRESS_STATE_NOT_STARTED);
  }

  @Test
  public void getProgress_trimOptimizationEnabledButAbandoned_givesIncreasingPercentages()
      throws Exception {
    Transformer transformer =
        new TestTransformerBuilder(context).experimentalSetTrimOptimizationEnabled(true).build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setEndPositionMs(14_000).build())
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ImmutableList<Integer> progressValues =
        runTransformerForProgressStateAndValueUpdates(transformer).second;

    assertThat(progressValues.size()).isAtLeast(2);
    assertThat(progressValues.get(0)).isAtLeast(0);
    assertThat(progressValues).isInStrictOrder();
    assertThat(Iterables.getLast(progressValues)).isAtMost(100);
  }

  @Test
  public void getProgress_trimOptimizationEnabledButAbandoned_returnsConsistentStates()
      throws Exception {
    Transformer transformer =
        new TestTransformerBuilder(context).experimentalSetTrimOptimizationEnabled(true).build();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setUri(ASSET_URI_PREFIX + FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S)
            .setClippingConfiguration(
                new MediaItem.ClippingConfiguration.Builder().setEndPositionMs(14_000).build())
            .build();

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ImmutableList<@Transformer.ProgressState Integer> progressStates =
        runTransformerForProgressStateAndValueUpdates(transformer).first;

    assertThat(progressStates)
        .containsExactly(
            PROGRESS_STATE_WAITING_FOR_AVAILABILITY,
            PROGRESS_STATE_AVAILABLE,
            PROGRESS_STATE_NOT_STARTED)
        .inOrder();
  }

  @Test
  public void cancel_afterCompletion_doesNotThrow() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_VIDEO_ONLY);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    TransformerTestRunner.runLooper(transformer);
    transformer.cancel();
  }

  @Test
  public void cancel_fromWrongThread_throwsError() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    HandlerThread anotherThread = new HandlerThread("AnotherThread");
    AtomicReference<IllegalStateException> illegalStateException = new AtomicReference<>();
    CountDownLatch countDownLatch = new CountDownLatch(1);

    anotherThread.start();
    new Handler(anotherThread.getLooper())
        .post(() -> {
          try {
            transformer.cancel();
          } catch (IllegalStateException e) {
            illegalStateException.set(e);
          } finally {
            countDownLatch.countDown();
          }
        });
    if (!countDownLatch.await(TEST_TIMEOUT_SECONDS, SECONDS)) {
      throw new TimeoutException();
    }

    assertThat(illegalStateException.get()).isNotNull();
  }

  @Test
  @Config(minSdk = 30)
  // This test requires Android SDK >= 30 for MediaMuxer negative PTS support.
  public void transmux_audioWithEditList_api30_correctDuration() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_ELST_SKIP_500MS);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // TODO: b/443998866 - Use MetadataRetriever to get exact duration.
    //  Duration is actually 68267 / 44100 = 1548ms.
    //  Last frame PTS is 67866 / 44100 = 1.53891 which rounds down to 1538ms.
    assertThat(result.approximateDurationMs).isEqualTo(1538);
    // TODO: b/325020444 - Update this test when bugs are fixed.
    //  Dump incorrectly includes the last clipped audio sample from input file.
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_AUDIO_ELST_SKIP_500MS,
            /* modifications...= */ "transmuxed"));
  }

  @Test
  @Config(maxSdk = 29)
  // This test requires Android SDK < 30 with no MediaMuxer negative PTS support.
  public void transmux_audioWithEditList_api29_frameworkMuxerDoesNotThrow() throws Exception {
    // Do not use CapturingMuxer.Factory(), as this test checks for a workaround in
    // FrameworkMuxer.
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(new FrameworkMuxer.Factory()).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_AUDIO_ELST_SKIP_500MS);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // TODO: b/443998866 - Use MetadataRetriever to get exact duration.
    assertThat(result.approximateDurationMs).isEqualTo(1538);
    assertThat(result.exportException).isNull();
  }

  @Test
  @Config(minSdk = 25)
  // This test requires Android SDK < 30 for lack of MediaMuxer negative PTS support
  // and SDK >= 25 for B-frame support.
  public void transmux_trimsFirstIDRDuration() throws Exception {
    CapturingMuxer.Factory muxerFactory = new CapturingMuxer.Factory(/* handleAudioAsPcm= */ false);
    Transformer transformer =
        new TestTransformerBuilder(context).setMuxerFactory(muxerFactory).build();
    MediaItem mediaItem = MediaItem.fromUri(ASSET_URI_PREFIX + FILE_VIDEO_ELST_TRIM_IDR_DURATION);

    transformer.start(mediaItem, outputDir.newFile().getPath());
    ExportResult result = TransformerTestRunner.runLooper(transformer);

    // TODO: b/443998866 - Use MetadataRetriever to get exact duration.
    //  Duration is actually 12_500. Last frame PTS is 11_500.
    assertThat(result.approximateDurationMs).isEqualTo(11_500);
    int inputFrameCount = 13;
    assertThat(result.videoFrameCount).isEqualTo(inputFrameCount);
    DumpFileAsserts.assertOutput(
        context,
        muxerFactory.getCreatedMuxer(),
        getDumpFileName(
            /* originalFileName= */ FILE_VIDEO_ELST_TRIM_IDR_DURATION,
            /* modifications...= */ "transmuxed"));
  }

  private static final class WavMuxerFactory implements Muxer.Factory {
    @Override
    public Muxer create(String path) throws MuxerException {
      try {
        return new WavMuxer(SeekableMuxerOutput.of(path));
      } catch (Exception ex) {
        throw new MuxerException("Failed to create WavMuxer.", ex);
      }
    }

    @Override
    public ImmutableList<String> getSupportedSampleMimeTypes(@TrackType int trackType) {
      return ImmutableList.of(MimeTypes.AUDIO_RAW);
    }
  }

  private Pair<ImmutableList<@Transformer.ProgressState Integer>, ImmutableList<Integer>>
      runTransformerForProgressStateAndValueUpdates(Transformer transformer)
          throws ExportException, TimeoutException {
    ConcurrentLinkedDeque<@Transformer.ProgressState Integer> progressStates =
        new ConcurrentLinkedDeque<>();
    ConcurrentLinkedDeque<Integer> progressValues = new ConcurrentLinkedDeque<>();
    ProgressHolder progressHolder = new ProgressHolder();

    TransformerTestRunner.runLooperWithListener(
        transformer,
        () -> {
          @Transformer.ProgressState int progressState = transformer.getProgress(progressHolder);
          if (progressStates.isEmpty() || progressState != progressStates.getLast()) {
            progressStates.add(progressState);
          }

          if (progressState == PROGRESS_STATE_AVAILABLE
              && (progressValues.isEmpty()
                  || progressHolder.progress != progressValues.getLast())) {
            progressValues.add(progressHolder.progress);
          }
        });

    // Do once more when transformer has finished running.
    @Transformer.ProgressState int progressState = transformer.getProgress(progressHolder);
    if (progressStates.isEmpty() || progressState != progressStates.getLast()) {
      progressStates.add(progressState);
    }
    if (progressState == PROGRESS_STATE_AVAILABLE
        && (progressValues.isEmpty() || progressHolder.progress != progressValues.getLast())) {
      progressValues.add(progressHolder.progress);
    }

    return new Pair<>(ImmutableList.copyOf(progressStates), ImmutableList.copyOf(progressValues));
  }

  private static final class SlowExtractorsFactory implements ExtractorsFactory {

    private final long delayBetweenReadsMs;
    private final ExtractorsFactory defaultExtractorsFactory;

    public SlowExtractorsFactory(long delayBetweenReadsMs) {
      this.delayBetweenReadsMs = delayBetweenReadsMs;
      this.defaultExtractorsFactory = new DefaultExtractorsFactory();
    }

    @Override
    public Extractor[] createExtractors() {
      return slowDownExtractors(defaultExtractorsFactory.createExtractors());
    }

    @Override
    public Extractor[] createExtractors(Uri uri, Map<String, List<String>> responseHeaders) {
      return slowDownExtractors(defaultExtractorsFactory.createExtractors(uri, responseHeaders));
    }

    private Extractor[] slowDownExtractors(Extractor[] extractors) {
      Extractor[] slowExtractors = new Extractor[extractors.length];
      Arrays.setAll(slowExtractors, i -> new SlowExtractor(extractors[i], delayBetweenReadsMs));
      return slowExtractors;
    }

    private static final class SlowExtractor implements Extractor {

      private final Extractor extractor;
      private final long delayBetweenReadsMs;

      public SlowExtractor(Extractor extractor, long delayBetweenReadsMs) {
        this.extractor = extractor;
        this.delayBetweenReadsMs = delayBetweenReadsMs;
      }

      @Override
      public boolean sniff(ExtractorInput input) throws IOException {
        return extractor.sniff(input);
      }

      @Override
      public void init(ExtractorOutput output) {
        extractor.init(output);
      }

      @Override
      public @ReadResult int read(ExtractorInput input, PositionHolder seekPosition)
          throws IOException {
        try {
          Thread.sleep(delayBetweenReadsMs);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(e);
        }
        return extractor.read(input, seekPosition);
      }

      @Override
      public void seek(long position, long timeUs) {
        extractor.seek(position, timeUs);
      }

      @Override
      public void release() {
        extractor.release();
      }
    }
  }
}
