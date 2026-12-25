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

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;

import androidx.annotation.RestrictTo;
import androidx.media3.common.Format;
import androidx.media3.common.Format.CueReplacementBehavior;
import androidx.media3.common.MimeTypes;
import org.jspecify.annotations.Nullable;

/** Utility methods for subtitle formats. */
@RestrictTo(LIBRARY_GROUP)
public final class SubtitleFormatUtil {

  private SubtitleFormatUtil() {}

  /** Returns whether the subtitle format consists of bitmap samples, such as PGS. */
  public static boolean isBitmapSubtitle(Format format) {
    return MimeTypes.APPLICATION_PGS.equals(format.sampleMimeType)
        || MimeTypes.APPLICATION_VOBSUB.equals(format.sampleMimeType)
        || MimeTypes.APPLICATION_DVBSUBS.equals(format.sampleMimeType);
  }

  /**
   * Returns the output {@link Format} for subtitle samples transcoded from {@code sourceFormat}
   * using {@code subtitleParserFactory}, or {@code sourceFormat} unchanged if {@code
   * subtitleParserFactory} does not support it.
   */
  public static Format getOutputFormat(
      Format sourceFormat, SubtitleParser.Factory subtitleParserFactory) {
    if (!subtitleParserFactory.supportsFormat(sourceFormat)) {
      return sourceFormat;
    }
    return getOutputFormat(
        sourceFormat, subtitleParserFactory.getCueReplacementBehavior(sourceFormat));
  }

  /**
   * Returns the output {@link Format} for subtitle samples transcoded from {@code sourceFormat}
   * with the given {@code cueReplacementBehavior}.
   */
  public static Format getOutputFormat(
      Format sourceFormat, @CueReplacementBehavior int cueReplacementBehavior) {
    @Nullable String codecs =
        sourceFormat.sampleMimeType != null
            ? sourceFormat.sampleMimeType
                + (sourceFormat.codecs != null ? " " + sourceFormat.codecs : "")
            : sourceFormat.codecs;
    return sourceFormat
        .buildUpon()
        .setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
        .setCueReplacementBehavior(cueReplacementBehavior)
        .setCodecs(codecs)
        // Reset this value to the default. All non-default timestamp adjustments are done during
        // transcoding and there are no 'subsamples' after transcoding.
        .setSubsampleOffsetUs(Format.OFFSET_SAMPLE_RELATIVE)
        .build();
  }
}
