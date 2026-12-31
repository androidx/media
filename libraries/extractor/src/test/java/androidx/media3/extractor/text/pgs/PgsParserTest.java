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
package androidx.media3.extractor.text.pgs;

import static androidx.media3.common.Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE;
import static com.google.common.truth.Truth.assertThat;

import androidx.media3.common.Flags;
import androidx.media3.common.text.Cue;
import androidx.media3.common.util.Util;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.SubtitleParser.OutputOptions;
import androidx.media3.test.utils.Media3FlagsRule;
import com.google.common.collect.Iterables;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link PgsParser}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class PgsParserTest {

  /** Minimal PGS sample defining a 2x2 opaque white bitmap on a 16x8 plane at (4, 2). */
  private static final byte[] samplePgsCue =
      new byte[] {
        // Palette section: type=0x14, length=7
        0x14,
        0x00,
        0x07,
        0x00,
        0x00, // palette id and version
        0x01, // entry index = 1
        (byte) 0xFF, // Y = 255
        (byte) 0x80, // Cr = 128
        (byte) 0x80, // Cb = 128
        (byte) 0xFF, // Alpha = 255
        // Bitmap picture section: type=0x15, length=15
        0x15,
        0x00,
        0x0F,
        0x00,
        0x00,
        0x00, // object id and version
        (byte) 0x80, // first-in-sequence flag
        0x00,
        0x00,
        0x08, // total data length = 8 (width + height + 4 RLE bytes)
        0x00,
        0x02, // width = 2
        0x00,
        0x02, // height = 2
        0x01,
        0x01,
        0x01,
        0x01, // 4 pixels of color index 1
        // Identifier section: type=0x16, length=19
        0x16,
        0x00,
        0x13,
        0x00,
        0x10, // plane width = 16
        0x00,
        0x08, // plane height = 8
        0x00,
        0x00,
        0x00,
        0x00,
        0x00,
        0x00,
        0x01, // one composition object
        0x00,
        0x00, // object id = 0
        0x00,
        0x00, // window id and flags
        0x00,
        0x04, // bitmapX = 4
        0x00,
        0x02, // bitmapY = 2
        // End section: type=0x80, length=0
        (byte) 0x80,
        0x00,
        0x00
      };

  private static final String normalComposition =
      "1600130010000810000100000001" + "0000000000020001"; // Object 0, palette 0 at (2, 1).
  private static final String whitePalette = "140007000001FF8080FF";
  private static final String onePixelObject = "15000E000000C000000700010001010000";
  private static final String end = "800000";

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Test
  public void getCueReplacementBehavior_returnsReplace() {
    PgsParser parser = new PgsParser();

    assertThat(parser.getCueReplacementBehavior()).isEqualTo(CUE_REPLACEMENT_BEHAVIOR_REPLACE);
  }

  @Test
  public void parse_uncompressedInputAfterReset_emitsExpectedCue(
      @TestParameter boolean skipZlibDecompression) {
    if (skipZlibDecompression) {
      Flags.enableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    } else {
      Flags.disableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    }
    PgsParser parser = new PgsParser();
    List<CuesWithTiming> firstOutput = new ArrayList<>();
    List<CuesWithTiming> secondOutput = new ArrayList<>();

    parser.parse(samplePgsCue, OutputOptions.allCues(), firstOutput::add);
    parser.reset();
    parser.parse(samplePgsCue, OutputOptions.allCues(), secondOutput::add);

    Cue firstCue = Iterables.getOnlyElement(Iterables.getOnlyElement(firstOutput).cues);
    assertThat(firstCue.bitmap).isNotNull();
    assertThat(firstCue.bitmap.getWidth()).isEqualTo(2);
    assertThat(firstCue.bitmap.getHeight()).isEqualTo(2);
    assertThat(firstCue.bitmap.getPixel(0, 0)).isEqualTo(0xFFFFFFFF);
    Cue secondCue = Iterables.getOnlyElement(Iterables.getOnlyElement(secondOutput).cues);
    assertThat(secondCue.bitmap).isNotNull();
    assertThat(secondCue.bitmap.getWidth()).isEqualTo(2);
    assertThat(secondCue.bitmap.getHeight()).isEqualTo(2);
    assertThat(secondCue.bitmap.getPixel(0, 0)).isEqualTo(0xFFFFFFFF);
    assertThat(secondCue.position).isEqualTo(0.25f);
    assertThat(secondCue.line).isEqualTo(0.25f);
    assertThat(secondCue.size).isEqualTo(0.125f);
    assertThat(secondCue.bitmapHeight).isEqualTo(0.25f);
  }

  @Test
  public void parse_multipleObjectsInOneDisplaySet_matchesBitmapsByIdInCompositionOrder() {
    byte[] sample =
        Util.getBytesFromHexString(
            "16001B0010000810000080000002" // 16x8 plane, two objects
                + "0101000000020001" // Object 257 at (2, 1)
                + "0001010000080006" // Object 1 at (8, 6)
                + "14000C000001FF8080FF02008080FF" // White and black
                + "15000E000100C000000700010001020000" // Object 1: 1x1 black
                + "15000F010100C00000080002000101010000" // Object 257: 2x1 white
                + "800000");
    List<CuesWithTiming> output = new ArrayList<>();

    new PgsParser().parse(sample, OutputOptions.allCues(), output::add);

    List<Cue> cues = Iterables.getOnlyElement(output).cues;
    assertThat(cues).hasSize(2);
    Cue first = cues.get(0);
    assertThat(first.position).isEqualTo(0.125f);
    assertThat(first.line).isEqualTo(0.125f);
    assertThat(first.size).isEqualTo(0.125f);
    assertThat(first.bitmap).isNotNull();
    assertThat(first.bitmap.getPixel(1, 0)).isEqualTo(0xFFFFFFFF);
    Cue second = cues.get(1);
    assertThat(second.position).isEqualTo(0.5f);
    assertThat(second.line).isEqualTo(0.75f);
    assertThat(second.size).isEqualTo(0.0625f);
    assertThat(second.bitmap).isNotNull();
    assertThat(second.bitmap.getPixel(0, 0)).isEqualTo(0xFF000000);
  }

  @Test
  public void parse_interleavedBitmapSections_assemblesOnlyCompleteObjects() {
    byte[] sample =
        Util.getBytesFromHexString(
            "1600230010000810000080000002" // 16x8 plane, two objects
                + "00000080000200010000000000010001" // Object 0 with a cropping rectangle
                + "0001010000080006" // Object 1 at (8, 6)
                + "140007000001FF8080FF" // White
                + "15000C000100800000080002000101" // First pixel of object 1
                + "15000C000000800000070001000101" // Incomplete object 0
                + "15000700010040010000" // Second pixel and end of line for object 1
                + "800000");
    List<CuesWithTiming> output = new ArrayList<>();

    new PgsParser().parse(sample, OutputOptions.allCues(), output::add);

    Cue cue = Iterables.getOnlyElement(Iterables.getOnlyElement(output).cues);
    assertThat(cue.position).isEqualTo(0.5f);
    assertThat(cue.line).isEqualTo(0.75f);
    assertThat(cue.bitmap).isNotNull();
    assertThat(cue.bitmap.getPixel(1, 0)).isEqualTo(0xFFFFFFFF);
  }

  @Test
  public void parse_noCompositionObjects_emitsNoCues() {
    byte[] sample =
        Util.getBytesFromHexString(
            "16000B0010000810000080000000" // 16x8 plane, no objects
                + "140007000001FF8080FF"
                + "15000E000000C000000700010001010000" // Unreferenced bitmap
                + "800000");
    List<CuesWithTiming> output = new ArrayList<>();

    new PgsParser().parse(sample, OutputOptions.allCues(), output::add);

    assertThat(Iterables.getOnlyElement(output).cues).isEmpty();
  }

  @Test
  public void parse_compressedInputAndFlagEnabled_emitsNoCues() throws Exception {
    Flags.enableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    PgsParser parser = new PgsParser();
    byte[] compressedSample = deflate(samplePgsCue);
    List<CuesWithTiming> output = new ArrayList<>();

    parser.parse(compressedSample, OutputOptions.allCues(), output::add);

    assertThat(Iterables.getOnlyElement(output).cues).isEmpty();
  }

  @Test
  public void parse_afterResetWithCompressedInput_emitsExpectedCue() throws Exception {
    Flags.disableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    PgsParser parser = new PgsParser();
    byte[] compressedSample = deflate(samplePgsCue);
    List<CuesWithTiming> firstOutput = new ArrayList<>();
    List<CuesWithTiming> secondOutput = new ArrayList<>();

    parser.parse(compressedSample, OutputOptions.allCues(), firstOutput::add);
    parser.reset();
    parser.parse(compressedSample, OutputOptions.allCues(), secondOutput::add);

    Cue firstCue = Iterables.getOnlyElement(Iterables.getOnlyElement(firstOutput).cues);
    assertThat(firstCue.bitmap).isNotNull();
    assertThat(firstCue.bitmap.getWidth()).isEqualTo(2);
    assertThat(firstCue.bitmap.getHeight()).isEqualTo(2);
    assertThat(firstCue.bitmap.getPixel(0, 0)).isEqualTo(0xFFFFFFFF);
    Cue secondCue = Iterables.getOnlyElement(Iterables.getOnlyElement(secondOutput).cues);
    assertThat(secondCue.bitmap).isNotNull();
    assertThat(secondCue.bitmap.getWidth()).isEqualTo(2);
    assertThat(secondCue.bitmap.getHeight()).isEqualTo(2);
    assertThat(secondCue.bitmap.getPixel(0, 0)).isEqualTo(0xFFFFFFFF);
    assertThat(secondCue.position).isEqualTo(0.25f);
    assertThat(secondCue.line).isEqualTo(0.25f);
    assertThat(secondCue.size).isEqualTo(0.125f);
    assertThat(secondCue.bitmapHeight).isEqualTo(0.25f);
  }

  @Test
  public void parse_paletteChanges_recolorsCachedPixelsByPaletteId() {
    PgsParser parser = new PgsParser();
    List<Cue> original = parseHex(parser, normalComposition + whitePalette + onePixelObject + end);
    List<Cue> black =
        parseHex(
            parser,
            "1600130010000810000200000101"
                + "0000000000040002" // Select palette 1, move object 0.
                + "140007010001008080FF"
                + end);
    List<Cue> white = parseHex(parser, normalComposition + end);
    List<Cue> updated = parseHex(parser, normalComposition + "140007000101008080FF" + end);

    assertThat(Iterables.getOnlyElement(original).bitmap.getPixel(0, 0)).isEqualTo(0xFFFFFFFF);
    assertThat(Iterables.getOnlyElement(black).bitmap.getPixel(0, 0)).isEqualTo(0xFF000000);
    assertThat(Iterables.getOnlyElement(black).position).isEqualTo(0.25f);
    assertThat(Iterables.getOnlyElement(white).bitmap.getPixel(0, 0)).isEqualTo(0xFFFFFFFF);
    assertThat(Iterables.getOnlyElement(updated).bitmap.getPixel(0, 0)).isEqualTo(0xFF000000);
  }

  @Test
  public void parse_clearHidesObjects_resetDiscardsResources() {
    PgsParser parser = new PgsParser();
    parseHex(parser, normalComposition + whitePalette + onePixelObject + end);

    assertThat(parseHex(parser, "16000B0010000810000200000000" + end)).isEmpty();
    assertThat(parseHex(parser, normalComposition + end)).hasSize(1);
    parser.reset();
    assertThat(parseHex(parser, normalComposition + whitePalette + end)).isEmpty();
    parser.reset();
    assertThat(parseHex(parser, normalComposition + onePixelObject + end)).isEmpty();
  }

  @Test
  public void parse_newCompositionState_discardsObjectsAndPalettes(
      @TestParameter({"40", "80", "C0"}) String state) {
    PgsParser parser = new PgsParser();
    String boundary = "16001300100008100002" + state + "0000010000000000020001";
    parseHex(parser, normalComposition + whitePalette + onePixelObject + end);

    assertThat(parseHex(parser, boundary + whitePalette + end)).isEmpty();
    assertThat(parseHex(parser, boundary + onePixelObject + end)).isEmpty();
  }

  @Test
  public void parse_incompleteReplacement_doesNotRevivePreviousBitmap() {
    PgsParser parser = new PgsParser();
    parseHex(parser, normalComposition + whitePalette + onePixelObject + end);

    assertThat(parseHex(parser, normalComposition + "15000C000001800000070001000101" + end))
        .isEmpty();
    assertThat(parseHex(parser, normalComposition + end)).isEmpty();
    assertThat(parseHex(parser, normalComposition + onePixelObject + end)).hasSize(1);
  }

  private static List<Cue> parseHex(PgsParser parser, String hex) {
    List<CuesWithTiming> output = new ArrayList<>();
    parser.parse(Util.getBytesFromHexString(hex), OutputOptions.allCues(), output::add);
    return Iterables.getOnlyElement(output).cues;
  }

  private static byte[] deflate(byte[] input) throws Exception {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    try (DeflaterOutputStream deflaterOutputStream =
        new DeflaterOutputStream(outputStream, new Deflater(Deflater.BEST_SPEED))) {
      deflaterOutputStream.write(input);
    }
    return outputStream.toByteArray();
  }
}
