/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.extractor.mkv;

import static androidx.media3.extractor.mkv.MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA;

import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.ExtractorAsserts;
import com.google.common.base.Joiner;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.ParameterizedRobolectricTestRunner;
import org.robolectric.ParameterizedRobolectricTestRunner.Parameter;
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters;
import org.robolectric.annotation.Config;

/** Tests for {@link MatroskaExtractor} using {@link ExtractorAsserts}. */
@RunWith(ParameterizedRobolectricTestRunner.class)
public final class MatroskaExtractorAssertsTest {

  @Parameters(name = "{0},subtitlesParsedDuringExtraction={1}")
  public static List<Object[]> params() {
    List<Object[]> parameterList = new ArrayList<>();
    for (ExtractorAsserts.SimulationConfig config : ExtractorAsserts.configs()) {
      parameterList.add(new Object[] {config, /* subtitlesParsedDuringExtraction */ true});
      parameterList.add(new Object[] {config, /* subtitlesParsedDuringExtraction */ false});
    }
    return parameterList;
  }

  @Parameter(0)
  public ExtractorAsserts.SimulationConfig simulationConfig;

  @Parameter(1)
  public boolean subtitlesParsedDuringExtraction;

  @Test
  public void mkvSample() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample.mkv",
        simulationConfig);
  }

  @Test
  public void mkvSample_withLinkedSeekHeads() throws Exception {
    // The sample adds two SeekHeads between the original SeekHead and Cues references.
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_linked_seek_heads.mkv",
        new ExtractorAsserts.AssertionConfig.Builder()
            .setDumpFilesPrefix("extractordumps/mkv/sample.mkv")
            .build(),
        simulationConfig);
  }

  @Test
  public void mkvSampleWithMultipleKeyFrames() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_multiple_key_frames.mkv",
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withSubripSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_srt.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_srt.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withNullTerminatedSubripSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_null_terminated_srt.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_null_terminated_srt.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withOverlappingSubripSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_overlapping_srt.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_overlapping_srt.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  /**
   * Test with CodecId = S_TEST/SSA (https://github.com/androidx/media/issues/2384)
   *
   * <p>The subtitle data is identical to {@code sample_with_ass_subtitles.mkv} so the same dump
   * files are used.
   */
  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withSsaSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_ssa_subtitles.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_ssa_subtitles.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  /**
   * Test with CodecId = S_TEST/ASS
   *
   * <p>The subtitle data is identical to {@code sample_with_ssa_subtitles.mkv} so the same dump
   * files are used.
   */
  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withAssSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_ass_subtitles.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_ssa_subtitles.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  // https://github.com/google/ExoPlayer/pull/8265
  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withNullTerminatedSsaSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_null_terminated_ssa_subtitles.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_null_terminated_ssa_subtitles.mkv",
            subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withOverlappingSsaSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_overlapping_ssa_subtitles.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_overlapping_ssa_subtitles.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withVttSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_vtt_subtitles.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_vtt_subtitles.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvSample_withNullTerminatedVttSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_null_terminated_vtt_subtitles.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_null_terminated_vtt_subtitles.mkv",
            subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void webmSample_withWebVttSubtitlesAndCaptions() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_webm_webvtt.webm",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_webm_webvtt.webm", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  // Bitmap encoding produces different hashes on earlier Robolectric SDKs.
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(minSdk = 26, maxSdk = 31)
  public void mkvSample_withPgsSubtitles() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_pgs_subtitles.mkv",
        getAssertionConfigWithPrefix(
            "media/mkv/sample_with_pgs_subtitles.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  public void mkvSample_withVorbisAudio() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_vorbis_audio.mkv",
        simulationConfig);
  }

  @Test
  public void mkvSample_withOpusAudio() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_opus_audio.mkv",
        simulationConfig);
  }

  @Test
  public void mkvSample_withHtcRotationInfoInTrackName() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_htc_rotation_track_name.mkv",
        simulationConfig);
  }

  @Test
  // TODO: b/507050745 - Suppressed due to failure with subtitlesParsedDuringExtraction=true on SDK
  // >= 32.
  @Config(maxSdk = 31)
  public void mkvFullBlocksSample() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/full_blocks.mkv",
        getAssertionConfigWithPrefix("media/mkv/full_blocks.mkv", subtitlesParsedDuringExtraction),
        simulationConfig);
  }

  @Test
  public void webmSubsampleEncryption() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/subsample_encrypted_noaltref.webm",
        simulationConfig);
  }

  @Test
  public void webmSubsampleEncryptionWithAltrefFrames() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/subsample_encrypted_altref.webm",
        simulationConfig);
  }

  @Test
  public void mkvSample_withDts() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_dts.mkv",
        simulationConfig);
  }

  @Test
  public void mkaSample_withDtsExpress() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mka/sample_with_dts_express.mka",
        simulationConfig);
  }

  @Test
  public void mkvSample_withDtsHdMa() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_dts_hd_ma.mkv",
        simulationConfig);
  }

  @Test
  public void mkvSample_withDtsX() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_dts_x.mkv",
        simulationConfig);
  }

  @Test
  public void mkaSample_withFpcm64le() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mka/bear-pcm-f64le.mka",
        simulationConfig);
  }

  @Test
  public void mkaSample_withFlac16bit() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mka/bear-flac-16bit.mka",
        simulationConfig);
  }

  @Test
  public void mkaSample_withFlac24bit() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mka/bear-flac-24bit.mka",
        simulationConfig);
  }

  @Test
  public void mkaSample_withFlac32bit() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mka/bear-flac-32bit.mka",
        simulationConfig);
  }

  @Test
  public void mkaSample_withAlac() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mka/bear-alac.mka",
        simulationConfig);
  }

  @Test
  public void mkvSample_withAv1() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_av1.mkv",
        simulationConfig);
  }

  @Test
  public void mkvSample_withChapters() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_with_chapters.mkv",
        simulationConfig);
  }

  @Test
  public void mkaSample_withNestedChapters() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mka/bear-flac-16bit-nested-chapters.mka",
        simulationConfig);
  }

  @Test
  public void mkvSampleLastCluster() throws Exception {
    ExtractorAsserts.assertBehavior(
        getExtractorFactory(subtitlesParsedDuringExtraction),
        "media/mkv/sample_last_cluster.mkv",
        simulationConfig);
  }

  private static ExtractorAsserts.ExtractorFactory getExtractorFactory(
      boolean subtitlesParsedDuringExtraction) {
    SubtitleParser.Factory subtitleParserFactory;
    @MatroskaExtractor.Flags int flags;
    if (subtitlesParsedDuringExtraction) {
      subtitleParserFactory = new DefaultSubtitleParserFactory();
      flags = 0;
    } else {
      subtitleParserFactory = SubtitleParser.Factory.UNSUPPORTED;
      flags = FLAG_EMIT_RAW_SUBTITLE_DATA;
    }

    return () -> new MatroskaExtractor(subtitleParserFactory, flags);
  }

  private ExtractorAsserts.AssertionConfig getAssertionConfigWithPrefix(
      String filename, boolean subtitlesParsedDuringExtraction) {
    String[] path = filename.split("/");
    path[0] = "extractordumps";
    String defaultExtractorDumps = Joiner.on('/').join(path);
    path[1] = "mkv_subtitle_transcoding";
    String subtitledExtractorDumps = Joiner.on('/').join(path);
    String prefix =
        subtitlesParsedDuringExtraction ? subtitledExtractorDumps : defaultExtractorDumps;
    return new ExtractorAsserts.AssertionConfig.Builder().setDumpFilesPrefix(prefix).build();
  }
}
