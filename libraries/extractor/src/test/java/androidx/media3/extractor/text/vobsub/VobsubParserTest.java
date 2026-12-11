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
package androidx.media3.extractor.text.vobsub;

import static androidx.media3.common.Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;

import androidx.media3.common.Flags;
import androidx.media3.common.text.Cue;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.SubtitleParser.OutputOptions;
import androidx.media3.test.utils.Media3FlagsRule;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link VobsubParser}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class VobsubParserTest {

  private static final ImmutableList<byte[]> sampleIdx =
      ImmutableList.of("size: 16x8\npalette: 000000, ffffff".getBytes(UTF_8));

  /** Minimal VobSub SPU defining a 2x2 opaque white bitmap on a 16x8 plane at (4, 2). */
  private static final byte[] sampleVobsubSpu =
      new byte[] {
        // SPU size = 36 bytes
        0x00,
        0x24,
        // Control sequence table offset = 6
        0x00,
        0x06,
        // Even field RLE (offset 4): 2 pixels of color index 1 (nibble 0x9 = length 2, color 1)
        (byte) 0x90,
        // Odd field RLE (offset 5): 2 pixels of color index 1
        (byte) 0x90,
        // Control sequence 0 (offset 6): time = 0, next sequence offset = 30
        0x00,
        0x00,
        0x00,
        0x1E,
        // CMD_START
        0x01,
        // CMD_COLORS: color[1] = palette[1] (white)
        0x03,
        0x00,
        0x10,
        // CMD_ALPHA: color[1] alpha = 0xF (opaque)
        0x04,
        0x00,
        (byte) 0xF0,
        // CMD_AREA: left=4, right=5, top=2, bottom=3
        0x05,
        0x00,
        0x40,
        0x05,
        0x00,
        0x20,
        0x03,
        // CMD_OFFSETS: even=4, odd=5
        0x06,
        0x00,
        0x04,
        0x00,
        0x05,
        // CMD_END
        (byte) 0xFF,
        // Control sequence 1 (offset 30): time = 100 (1,000,000 us), next sequence offset = 30
        0x00,
        0x64,
        0x00,
        0x1E,
        // CMD_STOP
        0x02,
        // CMD_END
        (byte) 0xFF
      };

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Test
  public void getCueReplacementBehavior_returnsReplace() {
    VobsubParser parser = new VobsubParser(sampleIdx);

    assertThat(parser.getCueReplacementBehavior()).isEqualTo(CUE_REPLACEMENT_BEHAVIOR_REPLACE);
  }

  @Test
  public void parse_uncompressedInput_emitsExpectedCue(
      @TestParameter boolean skipZlibDecompression) {
    if (skipZlibDecompression) {
      Flags.enableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    } else {
      Flags.disableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    }
    VobsubParser parser = new VobsubParser(sampleIdx);
    List<CuesWithTiming> output = new ArrayList<>();

    parser.parse(sampleVobsubSpu, OutputOptions.allCues(), output::add);

    assertExpectedCuesWithTiming(Iterables.getOnlyElement(output));
  }

  @Test
  public void parse_compressedInputAndFlagEnabled_emitsNoCues() throws Exception {
    Flags.enableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    VobsubParser parser = new VobsubParser(sampleIdx);
    byte[] compressedSample = deflate(sampleVobsubSpu);
    List<CuesWithTiming> output = new ArrayList<>();

    parser.parse(compressedSample, OutputOptions.allCues(), output::add);

    assertThat(Iterables.getOnlyElement(output).cues).isEmpty();
  }

  @Test
  public void parse_compressedInputAndFlagDisabled_emitsExpectedCue() throws Exception {
    Flags.disableFlag(Flags.FLAG_SKIP_PGS_AND_VOBSUB_ZLIB_DECOMPRESSION);
    VobsubParser parser = new VobsubParser(sampleIdx);
    byte[] compressedSample = deflate(sampleVobsubSpu);
    List<CuesWithTiming> output = new ArrayList<>();

    parser.parse(compressedSample, OutputOptions.allCues(), output::add);

    assertExpectedCuesWithTiming(Iterables.getOnlyElement(output));
  }

  private static void assertExpectedCuesWithTiming(CuesWithTiming cuesWithTiming) {
    assertThat(cuesWithTiming.startTimeUs).isEqualTo(0);
    assertThat(cuesWithTiming.durationUs).isEqualTo(1_000_000);
    Cue cue = Iterables.getOnlyElement(cuesWithTiming.cues);
    assertThat(cue.bitmap).isNotNull();
    assertThat(cue.bitmap.getWidth()).isEqualTo(2);
    assertThat(cue.bitmap.getHeight()).isEqualTo(2);
    assertThat(cue.bitmap.getPixel(0, 0)).isEqualTo(0xFFFFFFFF);
    assertThat(cue.bitmap.getPixel(0, 1)).isEqualTo(0xFFFFFFFF);
    assertThat(cue.position).isEqualTo(0.25f);
    assertThat(cue.line).isEqualTo(0.25f);
    assertThat(cue.size).isEqualTo(0.125f);
    assertThat(cue.bitmapHeight).isEqualTo(0.25f);
  }

  private static byte[] deflate(byte[] input) throws IOException {
    ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
    try (DeflaterOutputStream deflaterOutputStream = new DeflaterOutputStream(outputStream)) {
      deflaterOutputStream.write(input);
    }
    return outputStream.toByteArray();
  }
}
