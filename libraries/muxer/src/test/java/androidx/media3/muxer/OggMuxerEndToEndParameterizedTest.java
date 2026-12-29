/*
 * Copyright 2026 The Android Open Source Project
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

package androidx.media3.muxer;

import static androidx.media3.muxer.MuxerTestUtil.feedInputDataToMuxer;
import static androidx.media3.test.utils.AssetInfo.OPUS_OGG_ASSET;
import static androidx.media3.test.utils.AssetInfo.VORBIS_OGG_ASSET;
import static com.google.common.base.Preconditions.checkNotNull;

import android.content.Context;
import androidx.media3.common.C;
import androidx.media3.extractor.ogg.OggExtractor;
import androidx.media3.test.utils.DumpFileAsserts;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.ParameterizedRobolectricTestRunner;
import org.robolectric.ParameterizedRobolectricTestRunner.Parameter;
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters;

/** End to end parameterized tests for {@link OggMuxer}. */
@RunWith(ParameterizedRobolectricTestRunner.class)
public final class OggMuxerEndToEndParameterizedTest {
  @Parameters(name = "{0}")
  public static ImmutableList<String> mediaSamples() {
    return ImmutableList.of(OPUS_OGG_ASSET.uri, VORBIS_OGG_ASSET.uri);
  }

  @Parameter public @MonotonicNonNull String inputFile;
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  private final Context context = ApplicationProvider.getApplicationContext();
  private @MonotonicNonNull String outputPath;
  private @MonotonicNonNull FileOutputStream outputStream;

  @Before
  public void setUp() throws Exception {
    outputPath = temporaryFolder.newFile("muxeroutput.ogg").getPath();
    outputStream = new FileOutputStream(outputPath);
  }

  @After
  public void tearDown() throws IOException {
    checkNotNull(outputStream).close();
  }

  @Test
  public void createOggFile_fromInputFileSampleData_matchesExpected() throws Exception {
    try (OggMuxer oggMuxer =
        new OggMuxer.Builder(outputStream.getChannel()).setVendorString("Media3 Muxer").build()) {
      feedInputDataToMuxer(context, oggMuxer, checkNotNull(inputFile));
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(new OggExtractor(), checkNotNull(outputPath));
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedDumpFilePath(checkNotNull(inputFile)));
  }

  @Test
  public void writeSampleData_withEndOfStreamSample_ignoresEmptySample() throws Exception {
    try (OggMuxer oggMuxer =
        new OggMuxer.Builder(outputStream.getChannel()).setVendorString("Media3 Muxer").build()) {
      feedInputDataToMuxer(context, oggMuxer, checkNotNull(inputFile));
      oggMuxer.writeSampleData(
          /* trackId= */ 0,
          ByteBuffer.allocate(0),
          new BufferInfo(
              /* presentationTimeUs= */ 100_000_000L, /* size= */ 0, C.BUFFER_FLAG_END_OF_STREAM));
    }

    FakeExtractorOutput fakeExtractorOutput =
        TestUtil.extractAllSamplesFromFilePath(new OggExtractor(), checkNotNull(outputPath));
    // The empty end of stream sample must not add any data to the output.
    DumpFileAsserts.assertOutput(
        context,
        fakeExtractorOutput,
        MuxerTestUtil.getExpectedDumpFilePath(checkNotNull(inputFile)));
  }
}
