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
package androidx.media3.extractor.text;

import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Tests for {@link SubtitleFormatUtil}. */
@RunWith(AndroidJUnit4.class)
public final class SubtitleFormatUtilTest {

  @Test
  public void isBitmapSubtitle_onlyMatchesOriginalBitmapFormats() {
    Format pgs = new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_PGS).build();

    assertThat(SubtitleFormatUtil.isBitmapSubtitle(pgs)).isTrue();
    assertThat(
            SubtitleFormatUtil.isBitmapSubtitle(
                pgs.buildUpon().setSampleMimeType(MimeTypes.APPLICATION_DVBSUBS).build()))
        .isTrue();
    assertThat(
            SubtitleFormatUtil.isBitmapSubtitle(
                pgs.buildUpon().setSampleMimeType(MimeTypes.APPLICATION_VOBSUB).build()))
        .isTrue();
    assertThat(
            SubtitleFormatUtil.isBitmapSubtitle(
                SubtitleFormatUtil.getOutputFormat(pgs, new DefaultSubtitleParserFactory())))
        .isFalse();
    assertThat(
            SubtitleFormatUtil.isBitmapSubtitle(
                pgs.buildUpon().setSampleMimeType(MimeTypes.APPLICATION_TTML).build()))
        .isFalse();
  }

  @Test
  public void getOutputFormat_withSupportedFormat_updatesMimeTypeCodecsAndSubsampleOffset() {
    Format sourceFormat =
        new Format.Builder()
            .setId("1")
            .setLanguage("en")
            .setSampleMimeType(MimeTypes.APPLICATION_MP4VTT)
            .setCodecs("wvtt")
            .setSubsampleOffsetUs(1000)
            .build();

    Format outputFormat =
        SubtitleFormatUtil.getOutputFormat(sourceFormat, new DefaultSubtitleParserFactory());

    assertThat(outputFormat)
        .isEqualTo(
            sourceFormat
                .buildUpon()
                .setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
                .setCodecs(MimeTypes.APPLICATION_MP4VTT + " wvtt")
                .setSubsampleOffsetUs(Format.OFFSET_SAMPLE_RELATIVE)
                .build());
    assertThat(outputFormat.cueReplacementBehavior)
        .isEqualTo(Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE);
  }

  @Test
  public void getOutputFormat_withNullCodecs_setsCodecsToSampleMimeType() {
    Format sourceFormat =
        new Format.Builder()
            .setId("1")
            .setLanguage("en")
            .setSampleMimeType(MimeTypes.APPLICATION_TTML)
            .build();

    Format outputFormat =
        SubtitleFormatUtil.getOutputFormat(sourceFormat, Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE);

    assertThat(outputFormat)
        .isEqualTo(
            sourceFormat
                .buildUpon()
                .setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
                .setCodecs(MimeTypes.APPLICATION_TTML)
                .setSubsampleOffsetUs(Format.OFFSET_SAMPLE_RELATIVE)
                .build());
    assertThat(outputFormat.cueReplacementBehavior)
        .isEqualTo(Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE);
  }

  @Test
  public void getOutputFormat_withNullSampleMimeType_preservesNullCodecs() {
    Format sourceFormat = new Format.Builder().build();

    Format outputFormat =
        SubtitleFormatUtil.getOutputFormat(sourceFormat, Format.CUE_REPLACEMENT_BEHAVIOR_MERGE);

    assertThat(outputFormat.sampleMimeType).isEqualTo(MimeTypes.APPLICATION_MEDIA3_CUES);
    assertThat(outputFormat.codecs).isNull();
  }

  @Test
  public void getOutputFormat_withNullSampleMimeTypeAndNonNullCodecs_preservesCodecs() {
    Format sourceFormat = new Format.Builder().setCodecs("wvtt").build();

    Format outputFormat =
        SubtitleFormatUtil.getOutputFormat(sourceFormat, Format.CUE_REPLACEMENT_BEHAVIOR_MERGE);

    assertThat(outputFormat.sampleMimeType).isEqualTo(MimeTypes.APPLICATION_MEDIA3_CUES);
    assertThat(outputFormat.codecs).isEqualTo("wvtt");
  }

  @Test
  public void getOutputFormat_withUnsupportedFormat_returnsSourceFormatUnchanged() {
    Format sourceFormat = new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build();

    Format outputFormat =
        SubtitleFormatUtil.getOutputFormat(sourceFormat, new DefaultSubtitleParserFactory());

    assertThat(outputFormat).isSameInstanceAs(sourceFormat);
  }
}
