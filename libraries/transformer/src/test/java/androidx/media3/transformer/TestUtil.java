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

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.test.utils.TestUtil.createByteArray;
import static androidx.media3.test.utils.TestUtil.extractAllSamplesFromFile;
import static androidx.media3.test.utils.TestUtil.extractAllSamplesFromFilePath;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.collect.ImmutableList.toImmutableList;
import static com.google.common.truth.Truth.assertWithMessage;

import android.graphics.SurfaceTexture;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;
import android.os.Handler;
import android.util.Rational;
import android.view.Surface;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.ChannelMixingAudioProcessor;
import androidx.media3.common.audio.ChannelMixingMatrix;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.common.video.DefaultImagePlanesFrame.DefaultPlane;
import androidx.media3.common.video.FrameProcessor;
import androidx.media3.common.video.ImagePlanesFrame;
import androidx.media3.effect.HardwareBufferJniWrapper;
import androidx.media3.extractor.mp4.Mp4Extractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.test.utils.AssetInfo;
import androidx.media3.test.utils.CapturingFrameProcessor;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeHardwareBufferJniWrapper;
import androidx.media3.test.utils.FakeTrackOutput;
import androidx.media3.test.utils.PassthroughAudioProcessor;
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Iterables;
import java.io.IOException;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.StringJoiner;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.robolectric.shadows.MediaCodecInfoBuilder;

/** Utility class for {@link Transformer} unit tests */
@UnstableApi
public final class TestUtil {

  public static final String ASSET_URI_PREFIX = "asset:///media/";
  public static final String FILE_VIDEO_ONLY = "mp4/sample_18byte_nclx_colr.mp4";
  public static final String FILE_AUDIO_ONLY = "mp4/sample_audio_only.mp4";
  public static final String FILE_AUDIO_VIDEO = "mp4/sample.mp4";
  public static final String FILE_AUDIO_RAW_AAC = "aac/bbb_1ch_8kHz_aac_lc.aac";
  public static final String FILE_AUDIO_VIDEO_STEREO = "mp4/testvid_1022ms.mp4";
  public static final String FILE_AUDIO_RAW_VIDEO = "mp4/sowt-with-video.mov";
  public static final String FILE_AUDIO_VIDEO_INCREASING_TIMESTAMPS_15S =
      "mp4/sample_with_increasing_timestamps_320w_240h.mp4";
  public static final String FILE_AUDIO_RAW = "wav/sample.wav";
  public static final String FILE_AUDIO_RAW_STEREO_48000KHZ = "wav/sample_rf64.wav";
  public static final String FILE_WITH_SUBTITLES = "mkv/sample_with_srt.mkv";
  public static final String FILE_WITH_SEF_SLOW_MOTION = "mp4/sample_sef_slow_motion.mp4";
  public static final String FILE_AUDIO_AMR_WB = "amr/sample_wb.amr";
  public static final String FILE_AUDIO_AMR_NB = "amr/sample_nb.amr";
  public static final String FILE_AUDIO_AC3_UNSUPPORTED_BY_MUXER = "mp4/sample_ac3.mp4";
  public static final String FILE_UNKNOWN_DURATION =
      "mp4/sample_with_increasing_timestamps_320w_240h_fragmented.mp4";
  public static final String FILE_AUDIO_ELST_SKIP_500MS = "mp4/long_edit_list_audioonly.mp4";
  public static final String FILE_VIDEO_ELST_TRIM_IDR_DURATION =
      "mp4/iibbibb_editlist_videoonly.mp4";
  public static final String FILE_MP4_POSITIVE_SHIFT_EDIT_LIST = "mp4/edit_list_positive_shift.mp4";
  public static final String FILE_MP4_VISUAL_TIMESTAMPS =
      "mp4/internal_emulator_transformer_output_visual_timestamps.mp4";
  public static final String FILE_JPG_PIXEL_MOTION_PHOTO =
      "jpeg/pixel-motion-photo-2-hevc-tracks.jpg";
  public static final String FILE_MP4_TRIM_OPTIMIZATION_270 =
      "mp4/internal_emulator_transformer_output_270_rotated.mp4";
  public static final String FILE_MP4_TRIM_OPTIMIZATION_180 =
      "mp4/internal_emulator_transformer_output_180_rotated.mp4";
  public static final String FILE_PNG = "png/media3test.png";
  private static final String DUMP_FILE_OUTPUT_DIRECTORY = "transformerdumps";
  private static final String DUMP_FILE_EXTENSION = "dump";
  public static final Rational FPS_10 = new Rational(10, 1);
  public static final Rational FPS_30 = new Rational(30, 1);
  public static final Rational FPS_60 = new Rational(60, 1);
  public static final Rational FPS_HALF = new Rational(1, 2);

  /**
   * An H.264 {@link Format} with the SPS and PPS that muxers need to write the samples from {@link
   * #createFakeVideoSample()}.
   */
  public static final Format FAKE_VIDEO_TRACK_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.VIDEO_H264)
          .setWidth(1080)
          .setHeight(720)
          .setInitializationData(
              ImmutableList.of(
                  // Annex-B start code, then an SPS NAL unit (0x67): High profile (0x64), level 3.1
                  // (0x1F), 4:2:0, 8-bit, 1080x720.
                  createByteArray(
                      0x00, 0x00, 0x00, 0x01, 0x67, 0x64, 0x00, 0x1F, 0xAC, 0xD9, 0x40, 0x44, 0x05,
                      0xBE, 0x5F, 0x01, 0x10, 0x00, 0x00, 0x3E, 0x90, 0x00, 0x0E, 0xA6, 0x00, 0xF1,
                      0x83, 0x19, 0x60),
                  // Annex-B start code, then a PPS NAL unit (0x68) that refers to the SPS above.
                  createByteArray(0x00, 0x00, 0x00, 0x01, 0x68, 0xEB, 0xE3, 0xCB, 0x22, 0xC0)))
          .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
          .build();

  /** An AAC {@link Format} with the initialization data that muxers need. */
  public static final Format FAKE_AUDIO_TRACK_FORMAT =
      new Format.Builder()
          .setSampleMimeType(MimeTypes.AUDIO_AAC)
          .setSampleRate(40000)
          .setChannelCount(2)
          .setInitializationData(ImmutableList.of(createByteArray(0x12, 0x08)))
          .build();

  private TestUtil() {}

  public static Effects createAudioEffects(AudioProcessor... audioProcessors) {
    return new Effects(
        ImmutableList.copyOf(audioProcessors), /* videoEffects= */ ImmutableList.of());
  }

  /** Creates a Robolectric video encoder {@link MediaCodecInfo} with the given supported range. */
  public static MediaCodecInfo createVideoEncoderInfo(
      String name,
      String mimeType,
      int minWidth,
      int maxWidth,
      int minHeight,
      int maxHeight,
      CodecProfileLevel... profileLevels) {
    MediaFormat encoderSupportedFormat = new MediaFormat();
    encoderSupportedFormat.setString(MediaFormat.KEY_MIME, mimeType);
    encoderSupportedFormat.setInteger(MediaFormat.KEY_WIDTH, minWidth);
    encoderSupportedFormat.setInteger(MediaFormat.KEY_MAX_WIDTH, maxWidth);
    encoderSupportedFormat.setInteger(MediaFormat.KEY_HEIGHT, minHeight);
    encoderSupportedFormat.setInteger(MediaFormat.KEY_MAX_HEIGHT, maxHeight);
    return MediaCodecInfoBuilder.newBuilder()
        .setName(name)
        .setIsEncoder(true)
        .setCapabilities(
            MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
                .setMediaFormat(encoderSupportedFormat)
                .setIsEncoder(true)
                .setColorFormats(
                    new int[] {MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible})
                .setProfileLevels(profileLevels)
                .build())
        .build();
  }

  public static SonicAudioProcessor createSampleRateChangingAudioProcessor(int sampleRate) {
    SonicAudioProcessor sonicAudioProcessor = new SonicAudioProcessor();
    sonicAudioProcessor.setOutputSampleRateHz(sampleRate);
    return sonicAudioProcessor;
  }

  public static SonicAudioProcessor createPitchChangingAudioProcessor(float pitch) {
    SonicAudioProcessor sonicAudioProcessor = new SonicAudioProcessor();
    sonicAudioProcessor.setPitch(pitch);
    return sonicAudioProcessor;
  }

  public static SonicAudioProcessor createSpeedChangingAudioProcessor(float speed) {
    SonicAudioProcessor sonicAudioProcessor = new SonicAudioProcessor();
    sonicAudioProcessor.setSpeed(speed);
    return sonicAudioProcessor;
  }

  public static ChannelMixingAudioProcessor createVolumeScalingAudioProcessor(float scale) {
    ChannelMixingAudioProcessor audioProcessor = new ChannelMixingAudioProcessor();
    for (int channel = 1; channel <= 6; channel++) {
      audioProcessor.putChannelMixingMatrix(
          ChannelMixingMatrix.createForConstantGain(
                  /* inputChannelCount= */ channel, /* outputChannelCount= */ channel)
              .scaleBy(scale));
    }
    return audioProcessor;
  }

  public static ChannelMixingAudioProcessor createChannelCountChangingAudioProcessor(
      int outputChannelCount) {
    ChannelMixingAudioProcessor audioProcessor = new ChannelMixingAudioProcessor();
    for (int inputChannelCount = 1; inputChannelCount <= 2; inputChannelCount++) {
      audioProcessor.putChannelMixingMatrix(
          ChannelMixingMatrix.createForConstantGain(inputChannelCount, outputChannelCount));
    }
    return audioProcessor;
  }

  public static String getDumpFileName(String originalFileName, String... modifications) {
    String fileName = DUMP_FILE_OUTPUT_DIRECTORY + '/' + originalFileName + '/';
    if (modifications.length == 0) {
      fileName += "original";
    } else {
      fileName += String.join("_", modifications);
    }
    return fileName + '.' + DUMP_FILE_EXTENSION;
  }

  public static String getSubstitutedPath(String originalAssetPath, String newSubDir) {
    return originalAssetPath.replaceFirst("[^/]+/", newSubDir + "/");
  }

  /**
   * Returns the file path of the sequence export dump file, based on the item summaries provided.
   *
   * <p>The file path is built such that each item in the sequence is a subdirectory. For example, a
   * sequence with 3 items (audio1.wav, audio2.wav_lowPitch, audio3.wav) has the dump file path:
   * {@code transformerdumps/sequence/audio1.wav/audio2.wav_lowPitch/audio3.wav.dump}.
   */
  public static String getSequenceDumpFilePath(List<String> sequenceItemSummaries) {
    StringJoiner stringJoiner =
        new StringJoiner(
            /* delimiter= */ "/",
            /* prefix= */ DUMP_FILE_OUTPUT_DIRECTORY + "/sequence/",
            /* suffix= */ "." + DUMP_FILE_EXTENSION);
    for (String item : sequenceItemSummaries) {
      stringJoiner.add(item);
    }

    return stringJoiner.toString();
  }

  /** Returns the file path of the composition export dump file, based on the summary provided. */
  public static String getCompositionDumpFilePath(String compositionSummary) {
    return DUMP_FILE_OUTPUT_DIRECTORY
        + "/composition/"
        + compositionSummary
        + "."
        + DUMP_FILE_EXTENSION;
  }

  /**
   * Returns an H.264 key frame sample of SPS, PPS and IDR slice NAL units, each with an Annex-B
   * start code.
   */
  public static ByteBuffer createFakeVideoSample() {
    return ByteBuffer.wrap(
        createByteArray(
            0x00, 0x00, 0x00, 0x01, 0x67, 0xF4, 0x00, 0x0A, 0x91, 0x9B, 0x2B, 0xF3, 0xCB, 0x36,
            0x40, 0x00, 0x00, 0x03, 0x00, 0x40, 0x00, 0x00, 0x0C, 0x83, 0xC4, 0x89, 0x65, 0x80,
            0x00, 0x00, 0x00, 0x01, 0x68, 0xEB, 0xE3, 0xC4, 0x48, 0x00, 0x00, 0x01, 0x65, 0x88,
            0x84, 0x00, 0x2B, 0xFF, 0xFE, 0xF5, 0xDB, 0xF3, 0x2C, 0xAE, 0x4A, 0x43, 0xFF));
  }

  /** Extracts all samples of the MP4 file at {@code filePath} with an {@link Mp4Extractor}. */
  public static FakeExtractorOutput extractAllSamplesFromMp4File(String filePath)
      throws IOException {
    return extractAllSamplesFromFilePath(
        new Mp4Extractor(new DefaultSubtitleParserFactory()), filePath);
  }

  /**
   * Returns the video timestamps of the given file from the {@link FakeTrackOutput}.
   *
   * @param filePath The {@link String filepath} to get video timestamps for.
   * @return The {@link List} of video timestamps.
   */
  public static ImmutableList<Long> getVideoSampleTimesUs(String filePath) throws IOException {
    Mp4Extractor mp4Extractor = new Mp4Extractor(new DefaultSubtitleParserFactory());
    FakeExtractorOutput fakeExtractorOutput =
        extractAllSamplesFromFilePath(mp4Extractor, checkNotNull(filePath));
    return Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(C.TRACK_TYPE_VIDEO))
        .getSampleTimesUs();
  }

  /**
   * Returns the audio timestamps of the given file from the {@link FakeTrackOutput}.
   *
   * @param filePath The {@link String filepath} to get audio timestamps for.
   * @return The {@link List} of audio timestamps.
   */
  public static ImmutableList<Long> getAudioSampleTimesUs(String filePath) throws IOException {
    Mp4Extractor mp4Extractor = new Mp4Extractor(new DefaultSubtitleParserFactory());
    FakeExtractorOutput fakeExtractorOutput =
        extractAllSamplesFromFilePath(mp4Extractor, checkNotNull(filePath));
    return Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(C.TRACK_TYPE_AUDIO))
        .getSampleTimesUs();
  }

  /**
   * Returns the sample data of the {@code it35} track of an MP4 asset, keyed by sample time.
   *
   * <p>The asset must not have other metadata tracks.
   *
   * @param assetPath The path of the asset, relative to the assets directory.
   */
  public static ImmutableMap<Long, byte[]> getIt35SampleDataByTimeUs(String assetPath)
      throws IOException {
    Mp4Extractor mp4Extractor = new Mp4Extractor(new DefaultSubtitleParserFactory());
    FakeExtractorOutput fakeExtractorOutput =
        extractAllSamplesFromFile(mp4Extractor, getApplicationContext(), assetPath);
    FakeTrackOutput it35TrackOutput =
        Iterables.getOnlyElement(fakeExtractorOutput.getTrackOutputsForType(C.TRACK_TYPE_METADATA));
    ImmutableMap.Builder<Long, byte[]> sampleDataByTimeUs = new ImmutableMap.Builder<>();
    for (int i = 0; i < it35TrackOutput.getSampleCount(); i++) {
      sampleDataByTimeUs.put(it35TrackOutput.getSampleTimeUs(i), it35TrackOutput.getSampleData(i));
    }
    return sampleDataByTimeUs.buildOrThrow();
  }

  /**
   * Returns a new {@link CompositionPlayer} built using {@link
   * #createTestCompositionPlayerBuilder()}.
   */
  public static CompositionPlayer createTestCompositionPlayer() {
    return createTestCompositionPlayerBuilder().build();
  }

  /**
   * Returns a new {@link CompositionPlayer.Builder} configured for unit tests.
   *
   * <p>This method sets an auto advancing {@link FakeClock} and {@link
   * ApplicationProvider#getApplicationContext()} as context.
   */
  public static CompositionPlayer.Builder createTestCompositionPlayerBuilder() {
    return new CompositionPlayer.Builder(getApplicationContext())
        .setClock(new FakeClock(/* isAutoAdvancing= */ true));
  }

  /**
   * Returns a new {@link CompositionPlayer.Builder} configured for unit tests that runs the {@link
   * HardwareBuffer} based pipeline.
   *
   * <p>This method sets an auto advancing {@link FakeClock}, uses a fake {@link
   * ImageReaderAdapter.Factory} to allow running unit tests on videos and sets fake {@link
   * HardwareBufferJniWrapper}.
   */
  public static CompositionPlayer.Builder createTestHardwareBufferCompositionPlayerBuilder(
      FrameProcessor.Factory factory) {
    return new CompositionPlayer.Builder(getApplicationContext())
        .setClock(new FakeClock(/* isAutoAdvancing= */ true))
        .setNativeHardwareBufferHelpers(new FakeHardwareBufferJniWrapper())
        .setImageReaderAdapterFactory(new FakeImageReaderAdapterFactory())
        .setFrameProcessorFactory(factory)
        .experimentalSetLateThresholdToDropInputUs(C.TIME_UNSET);
  }

  /**
   * Sets up a {@link CompositionPlayer} with fake hardware buffer components, sets the given {@link
   * Composition}, and prepares the player, waiting for it to reach {@link Player#STATE_READY}.
   *
   * @param composition The {@link Composition} to set.
   * @param frameProcessorFactory The {@link FrameProcessor.Factory} to use.
   * @return The prepared {@link CompositionPlayer} in {@link Player#STATE_READY} state.
   * @throws PlaybackException If a fatal playback error occurs during preparation.
   * @throws TimeoutException If the player fails to reach {@link Player#STATE_READY} within the
   *     timeout.
   */
  public static CompositionPlayer setupAndPrepareHardwareBufferPlayer(
      Composition composition, FrameProcessor.Factory frameProcessorFactory)
      throws PlaybackException, TimeoutException {
    CompositionPlayer player =
        createTestHardwareBufferCompositionPlayerBuilder(frameProcessorFactory).build();
    player.setComposition(composition);
    player.prepare();
    TestPlayerRunHelper.advance(player).untilState(Player.STATE_READY);
    return player;
  }

  /**
   * Asserts that the deltas between consecutive timestamps match the expected frame rate.
   *
   * @param timestampsUs The list of timestamps in microseconds.
   * @param expectedFps The expected frame rate.
   */
  public static void assertTimestampsMatchFrameRate(List<Long> timestampsUs, Rational expectedFps) {
    assertWithMessage("Expected at least two timestamps to verify frame rate")
        .that(timestampsUs.size())
        .isAtLeast(2);
    long expectedDeltaUs =
        Util.scaleLargeValue(
            1_000_000L,
            expectedFps.getDenominator(),
            expectedFps.getNumerator(),
            RoundingMode.HALF_UP);
    for (int i = 1; i < timestampsUs.size(); i++) {
      long deltaUs = timestampsUs.get(i) - timestampsUs.get(i - 1);
      // Absolute timestamps rounded to the nearest microsecond can cause
      // deltas to fluctuate by 1us from the exact mathematical duration.
      assertWithMessage(
              "Time between frames %s (%s) and %s (%s) does not match expected %s fps",
              i - 1, timestampsUs.get(i - 1), i, timestampsUs.get(i), expectedFps)
          .that(deltaUs)
          .isWithin(1L)
          .of(expectedDeltaUs);
    }
  }

  /**
   * Extracts the first timestamp of each queued frame group from the {@link
   * CapturingFrameProcessor}.
   *
   * @param frameProcessor The {@link CapturingFrameProcessor} to query.
   * @return An {@link ImmutableList} of queued content timestamps in microseconds.
   */
  public static ImmutableList<Long> getQueuedContentTimesUs(
      CapturingFrameProcessor frameProcessor) {
    return frameProcessor.getQueuedContentTimesUs().stream()
        .map(list -> Iterables.getFirst(list, C.TIME_UNSET))
        .filter(timeUs -> timeUs != C.TIME_UNSET)
        .collect(toImmutableList());
  }

  /**
   * Builds a {@link Composition} from a list of asset sequences.
   *
   * <p>The composition is configured with the specified video frame aggregation frame rate.
   *
   * @param sequencesAssets A list of sequences, where each sequence is a list of {@link
   *     AssetInfo}s.
   * @param aggregationFrameRate The target frame rate for video frame aggregation, or {@code null}
   *     to use the default aggregation behavior (follows the primary sequence's physical
   *     timestamps).
   * @return The constructed {@link Composition}.
   */
  public static Composition buildComposition(
      List<List<AssetInfo>> sequencesAssets, @Nullable Rational aggregationFrameRate) {
    ImmutableList.Builder<EditedMediaItemSequence> sequences = ImmutableList.builder();
    for (List<AssetInfo> sequenceAssets : sequencesAssets) {
      ImmutableList.Builder<EditedMediaItem> editedMediaItems = ImmutableList.builder();
      for (AssetInfo asset : sequenceAssets) {
        checkArgument(
            asset.videoDurationUs != C.TIME_UNSET, "Asset duration is unset: %s", asset.uri);
        editedMediaItems.add(
            new EditedMediaItem.Builder(MediaItem.fromUri(asset.uri))
                .setDurationUs(asset.videoDurationUs)
                .build());
      }
      sequences.add(EditedMediaItemSequence.withAudioAndVideoFrom(editedMediaItems.build()));
    }
    return new Composition.Builder(sequences.build())
        .setVideoFrameAggregationParameters(
            new VideoFrameAggregationParameters.Builder()
                .setFrameRate(aggregationFrameRate)
                .build())
        .build();
  }

  public static final class FormatCapturingAudioProcessor extends PassthroughAudioProcessor {
    public final AtomicReference<AudioFormat> inputFormat = new AtomicReference<>();

    @Override
    protected AudioFormat onConfigure(AudioFormat inputAudioFormat)
        throws UnhandledAudioFormatException {
      inputFormat.set(inputAudioFormat);
      return super.onConfigure(inputAudioFormat);
    }
  }

  /**
   * A fake implementation of {@link ImageAdapter} for testing.
   *
   * <p>This class holds a presentation timestamp and an optional {@link HardwareBuffer}, and
   * returns 16x16 YUV 4:2:0 {@linkplain #getPlanes() planes} without relying on a real platform
   * {@link android.media.Image}.
   */
  public static final class FakeImageAdapter implements ImageAdapter {
    private final long timestampNs;
    private final @Nullable HardwareBuffer hardwareBuffer;

    public FakeImageAdapter(long timestampNs, @Nullable HardwareBuffer hardwareBuffer) {
      this.timestampNs = timestampNs;
      this.hardwareBuffer = hardwareBuffer;
    }

    @Override
    public long getTimestampNs() {
      return timestampNs;
    }

    @Override
    public @Nullable HardwareBuffer getHardwareBuffer() {
      return hardwareBuffer;
    }

    @Override
    public ImmutableList<ImagePlanesFrame.Plane> getPlanes() {
      return ImmutableList.of(
          new DefaultPlane(
              ByteBuffer.allocateDirect(16 * 16), /* rowStride= */ 16, /* pixelStride= */ 1),
          new DefaultPlane(
              ByteBuffer.allocateDirect(8 * 8), /* rowStride= */ 8, /* pixelStride= */ 1),
          new DefaultPlane(
              ByteBuffer.allocateDirect(8 * 8), /* rowStride= */ 8, /* pixelStride= */ 1));
    }

    @Override
    public @Nullable Image getInternalImage() {
      return null;
    }

    @Override
    public void close() {
      if (hardwareBuffer != null) {
        hardwareBuffer.close();
      }
    }
  }

  /**
   * A fake implementation of {@link ImageReaderAdapter} for testing.
   *
   * <p>Instead of receiving frames from a real hardware {@link Surface}, this fake manages an
   * internal queue of {@link FakeImageAdapter} instances. Tests can simulate frames being queued by
   * calling {@link #notifyFrameQueued(long)}.
   */
  public static final class FakeImageReaderAdapter implements ImageReaderAdapter {
    private final Queue<ImageAdapter> images;
    private @Nullable Consumer<ImageReaderAdapter> listener;
    private @Nullable Handler handler;
    private @Nullable SurfaceTexture surfaceTexture;
    private @Nullable Surface surface;
    private boolean isClosed;

    public FakeImageReaderAdapter() {
      images = new ArrayDeque<>();
    }

    @Override
    public @Nullable ImageAdapter acquireNextImage() {
      return images.poll();
    }

    @Override
    public Surface getSurface() {
      if (surfaceTexture == null) {
        surfaceTexture = new SurfaceTexture(/* texName= */ 0);
        surface = new Surface(surfaceTexture);
      }
      return surface;
    }

    @Override
    public void setOnImageAvailableListener(
        Consumer<ImageReaderAdapter> listener, Handler handler) {
      this.handler = handler;
      this.listener = listener;
    }

    @Override
    public void notifyFrameQueued(long presentationTimeUs) {
      @Nullable HardwareBuffer hardwareBuffer = null;
      if (SDK_INT >= 26) {
        hardwareBuffer =
            HardwareBuffer.create(
                /* width= */ 16,
                /* height= */ 16,
                HardwareBuffer.RGBA_8888,
                /* layers= */ 1,
                HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE);
      }
      images.add(
          new FakeImageAdapter(/* timestampNs= */ presentationTimeUs * 1000, hardwareBuffer));
      if (handler != null && listener != null) {
        handler.post(() -> listener.accept(this));
      }
    }

    @Override
    public void close() {
      isClosed = true;
      if (surface != null) {
        surface.release();
      }
      if (surfaceTexture != null) {
        surfaceTexture.release();
      }
      while (!images.isEmpty()) {
        checkNotNull(images.poll()).close();
      }
    }

    public boolean isClosed() {
      return isClosed;
    }
  }

  /** A factory that returns a pre-configured {@link FakeImageReaderAdapter}. */
  public static final class FakeImageReaderAdapterFactory implements ImageReaderAdapter.Factory {
    public FakeImageReaderAdapterFactory() {}

    @Override
    public ImageReaderAdapter create(int width, int height, int format, int maxImages, long usage) {
      return new FakeImageReaderAdapter();
    }
  }

  /**
   * An {@link AssetLoader.Listener} that records the frames registered to its {@link
   * SampleConsumer}, with their metadata.
   */
  public static final class MetadataRecordingAssetLoaderListener implements AssetLoader.Listener {

    /**
     * The metadata of each registered video frame, keyed by the presentation time of the frame in
     * microseconds.
     */
    public final Map<Long, ImmutableMap<String, Object>> metadataByFrameTimeUs;

    /** Whether the end of the video input has been signaled. */
    public final AtomicBoolean videoInputEnded;

    /** The reported error, or {@code null} if there is none. */
    public final AtomicReference<ExportException> exception;

    MetadataRecordingAssetLoaderListener() {
      metadataByFrameTimeUs = Collections.synchronizedMap(new HashMap<>());
      videoInputEnded = new AtomicBoolean();
      exception = new AtomicReference<>();
    }

    @Override
    public void onDurationUs(long durationUs) {}

    @Override
    public void onTrackCount(int trackCount) {}

    @Override
    public boolean onTrackAdded(Format inputFormat, int supportedOutputTypes) {
      return true;
    }

    @Override
    public SampleConsumer onOutputFormat(Format format) {
      return new SampleConsumer() {
        private final Surface surface = new Surface(new SurfaceTexture(/* texName= */ 1));

        @Override
        public Surface getInputSurface() {
          return surface;
        }

        @Override
        public int getPendingVideoFrameCount() {
          return 0;
        }

        @Override
        public boolean registerVideoFrame(long presentationTimeUs) {
          return registerVideoFrame(
              presentationTimeUs, /* additionalMetadata= */ ImmutableMap.of());
        }

        @Override
        public boolean registerVideoFrame(
            long presentationTimeUs, ImmutableMap<String, Object> additionalMetadata) {
          metadataByFrameTimeUs.put(presentationTimeUs, additionalMetadata);
          return true;
        }

        @Override
        public void signalEndOfVideoInput() {
          videoInputEnded.set(true);
        }
      };
    }

    @Override
    public void onError(ExportException exportException) {
      exception.set(exportException);
    }
  }

  /** A no-op {@link MuxerWrapper.Listener}. */
  public static final class NoOpMuxerListenerImpl implements MuxerWrapper.Listener {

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
}
