/*
 * Copyright 2024 The Android Open Source Project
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
package androidx.media3.inspector;

import static androidx.media3.common.C.PLAYREADY_UUID;
import static androidx.media3.common.C.WIDEVINE_UUID;
import static androidx.media3.common.MimeTypes.AUDIO_AAC;
import static androidx.media3.common.MimeTypes.VIDEO_H264;
import static androidx.media3.common.MimeTypes.VIDEO_MP4;
import static androidx.media3.test.utils.TestUtil.buildTestData;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.metrics.LogSessionId;
import android.media.metrics.MediaMetricsManager;
import android.media.metrics.PlaybackSession;
import android.net.Uri;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekMap.SeekPoints;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mp4.Mp4Extractor;
import androidx.media3.extractor.mp4.PsshAtomUtil;
import androidx.media3.test.utils.FakeDataSet;
import androidx.media3.test.utils.FakeDataSource;
import androidx.media3.test.utils.ImmutableByteArray;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.common.base.Function;
import com.google.common.collect.ImmutableList;
import com.google.common.io.Files;
import com.google.common.primitives.Bytes;
import com.google.common.truth.Expect;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

/** Tests for {@link MediaExtractorCompat}. */
@RunWith(AndroidJUnit4.class)
public class MediaExtractorCompatTest {

  @Rule public final Expect expect = Expect.create();
  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  /**
   * Placeholder data URI which saves us from mocking the data source which MediaExtractorCompat
   * uses.
   *
   * <p>Note: The created data source will be opened, but no data will be read from it, so the
   * contents are irrelevant.
   */
  private static final Uri PLACEHOLDER_URI = Uri.parse("data:,0123456789");

  private static final Uri PLACEHOLDER_HTTP_URI = Uri.parse("http://example.com/media");

  private static final Format PLACEHOLDER_FORMAT_AUDIO =
      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build();
  private static final Format PLACEHOLDER_FORMAT_VIDEO =
      new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build();
  private static final ImmutableByteArray ENCRYPTED_SAMPLE_INITIALIZATION_VECTOR =
      ImmutableByteArray.ofUnsigned(7, 6, 5, 4, 3, 2, 1, 0, 7, 6, 5, 4, 3, 2, 1, 0);

  private FakeExtractor fakeExtractor;
  private SeekMap fakeSeekMap;
  private MediaExtractorCompat mediaExtractorCompat;
  private ExtractorOutput extractorOutput;

  @Before
  public void setUp() {
    fakeExtractor = new FakeExtractor();
    fakeSeekMap = new FakeSeekMap();
    ExtractorsFactory factory = () -> new Extractor[] {fakeExtractor};
    mediaExtractorCompat =
        new MediaExtractorCompat(
            factory, new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));
  }

  @Test
  public void setDataSource_forEmptyContainerFile_producesZeroTracks() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      extractorOutput.endTracks();
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(0);
  }

  @Test
  public void setDataSource_doesNotPerformMoreReadsThanNecessary() throws IOException {
    TrackOutput[] trackOutputs = new TrackOutput[2];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      trackOutputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_AUDIO);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      trackOutputs[1] = extractorOutput.track(/* id= */ 1, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      // Should be ignored. Tracks have ended and the id doesn't exist.
      extractorOutput.track(/* id= */ 2, C.TRACK_TYPE_TEXT);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      trackOutputs[0].format(PLACEHOLDER_FORMAT_AUDIO);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      // After this read call, the extractor should have enough to finish preparation:
      // formats, seek map, and the tracks have ended.
      trackOutputs[1].format(PLACEHOLDER_FORMAT_VIDEO);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction(MediaExtractorCompatTest::assertionFailureReadAction);

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(2);
    assertThat(mediaExtractorCompat.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
        .isEqualTo(PLACEHOLDER_FORMAT_AUDIO.sampleMimeType);
    assertThat(mediaExtractorCompat.getTrackFormat(1).getString(MediaFormat.KEY_MIME))
        .isEqualTo(PLACEHOLDER_FORMAT_VIDEO.sampleMimeType);
  }

  @Test
  public void setDataSource_withTrackIdReuse_reusesTrackOutput() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput trackOutput1 = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_AUDIO);
      TrackOutput trackOutput2 = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_AUDIO);
      assertThat(trackOutput1).isSameInstanceAs(trackOutput2);
      trackOutput1.format(PLACEHOLDER_FORMAT_AUDIO);
      extractorOutput.endTracks();
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
  }

  @Test
  public void readSampleData_forInterleavedInputSamples_producesExpectedSamples()
      throws IOException {
    TrackOutput[] outputs = new TrackOutput[2];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      outputs[1] = extractorOutput.track(/* id= */ 1, C.TRACK_TYPE_AUDIO);
      outputs[1].format(PLACEHOLDER_FORMAT_AUDIO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2, (byte) 3);
      outputSampleData(outputs[1], /* sampleData...= */ (byte) 4, (byte) 5, (byte) 6);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 4, /* size= */ 1, /* offset= */ 2);
      outputSample(outputs[1], /* timeUs= */ 3, /* size= */ 1, /* offset= */ 2);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 2, /* size= */ 2, /* offset= */ 0);
      outputSample(outputs[1], /* timeUs= */ 1, /* size= */ 2, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction(MediaExtractorCompatTest::assertionFailureReadAction);

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(2);
    mediaExtractorCompat.selectTrack(0);
    mediaExtractorCompat.selectTrack(1);
    assertReadSample(
        /* trackIndex= */ 0, /* timeUs= */ 4, /* size= */ 1, /* sampleData...= */ (byte) 1);
    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertReadSample(
        /* trackIndex= */ 1, /* timeUs= */ 3, /* size= */ 1, /* sampleData...= */ (byte) 4);
    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertReadSample(
        /* trackIndex= */ 0,
        /* timeUs= */ 2,
        /* size= */ 2,
        /* sampleData...= */ (byte) 2,
        (byte) 3);
    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertReadSample(
        /* trackIndex= */ 1,
        /* timeUs= */ 1,
        /* size= */ 2,
        /* sampleData...= */ (byte) 5,
        (byte) 6);
  }

  @Test
  public void getTrackFormat_atEndOfStreamWithFlagLastSample_producesATrackFormat()
      throws IOException {
    // This is a regression test for b/191518632.
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2, (byte) 3);
      outputs[0].sampleMetadata(
          /* timeUs= */ 0,
          /* flags= */ C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_LAST_SAMPLE,
          /* size= */ 3,
          /* offset= */ 0,
          /* cryptoData= */ null);
      return Extractor.RESULT_END_OF_INPUT;
    });

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(1);
    mediaExtractorCompat.selectTrack(0);
    assertThat(mediaExtractorCompat.advance()).isFalse();
    // After skipping the only sample, there should be none left, and getSampleTime and
    // getSampleSize should return -1.
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleFlags()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
        .isEqualTo(PLACEHOLDER_FORMAT_VIDEO.sampleMimeType);
  }

  @Test
  public void setDataSource_withOutOfMemoryError_wrapsError() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      throw new OutOfMemoryError();
    });
    ParserException exception =
        assertThrows(
            ParserException.class,
            () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));
    assertThat(exception).hasCauseThat().isInstanceOf(OutOfMemoryError.class);
  }

  @Test
  public void setDataSource_sniffThrowsOutOfMemoryError_throwsParserException() {
    Extractor sniffFailingExtractor =
        new FakeExtractor() {
          @Override
          public boolean sniff(ExtractorInput input) {
            throw new OutOfMemoryError();
          }
        };
    // The input is only sniffed if there is more than one extractor.
    ExtractorsFactory factory = () -> new Extractor[] {sniffFailingExtractor, fakeExtractor};
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(
            factory, new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));

    ParserException exception =
        assertThrows(
            ParserException.class, () -> extractor.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));

    assertThat(exception).hasCauseThat().isInstanceOf(OutOfMemoryError.class);
  }

  @Test
  public void setDataSource_openThrowsOutOfMemoryError_throwsIOException() {
    AtomicInteger closeCount = new AtomicInteger();
    FakeDataSource dataSource =
        createOpenFailingFakeDataSource(
            /* failOnOpenIndex= */ 0,
            () -> {
              throw new OutOfMemoryError("open failed");
            },
            closeCount);
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(() -> new Extractor[] {fakeExtractor}, () -> dataSource);

    IOException exception =
        assertThrows(
            IOException.class, () -> extractor.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));

    assertThat(exception).isNotInstanceOf(ParserException.class);
    assertThat(exception).hasCauseThat().isInstanceOf(OutOfMemoryError.class);
    assertThat(closeCount.get()).isEqualTo(1);
  }

  @Test
  public void setDataSource_openThrowsIOException_propagatesUnchanged() {
    IOException expectedException = new IOException("open io failed");
    DataSource dataSource =
        new ResolvingDataSource(
            new FakeDataSource(),
            dataSpec -> {
              throw expectedException;
            });
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(() -> new Extractor[] {fakeExtractor}, () -> dataSource);

    IOException thrown =
        assertThrows(
            IOException.class, () -> extractor.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));

    assertThat(thrown).isSameInstanceAs(expectedException);
  }

  @Test
  public void setDataSource_unrecognizedInput_throwsUnrecognizedInputFormatException() {
    Extractor nonMatchingExtractor =
        new FakeExtractor() {
          @Override
          public boolean sniff(ExtractorInput input) {
            return false;
          }
        };
    ExtractorsFactory factory = () -> new Extractor[] {nonMatchingExtractor, nonMatchingExtractor};
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(
            factory, new DefaultDataSource.Factory(ApplicationProvider.getApplicationContext()));

    assertThrows(
        UnrecognizedInputFormatException.class,
        () -> extractor.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));
  }

  @Test
  public void setDataSource_seekToNegativePosition_throwsParserException() {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      seekPosition.position = -1;
      return Extractor.RESULT_SEEK;
    });

    assertThrows(
        ParserException.class,
        () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));
  }

  @Test
  public void setDataSource_seekPositionOverflowsOffset_throwsParserException() {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      seekPosition.position = Long.MAX_VALUE - 5;
      return Extractor.RESULT_SEEK;
    });

    assertThrows(
        ParserException.class,
        () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 10));
  }

  @Test
  public void advance_seekReopenThrowsOutOfMemoryError_staysAtEnd() throws Exception {
    AtomicInteger closeCount = new AtomicInteger();
    FakeDataSource dataSource =
        createOpenFailingFakeDataSource(
            /* failOnOpenIndex= */ 1,
            () -> {
              throw new OutOfMemoryError("reopen failed");
            },
            closeCount);
    addSingleSampleReadActions(fakeExtractor);
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(() -> new Extractor[] {fakeExtractor}, () -> dataSource);
    extractor.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    extractor.selectTrack(/* trackIndex= */ 0);
    extractor.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);

    boolean firstAdvance = extractor.advance();
    long sampleTimeAfterFailure = extractor.getSampleTime();
    boolean secondAdvance = extractor.advance();
    extractor.release();

    assertThat(firstAdvance).isFalse();
    assertThat(sampleTimeAfterFailure).isEqualTo(-1);
    assertThat(secondAdvance).isFalse();
    assertThat(dataSource.getAndClearOpenedDataSpecs()).hasLength(2);
    assertThat(closeCount.get()).isEqualTo(2);
  }

  @Test
  public void seekTo_afterSeekReopenThrowsOutOfMemoryError_recovers() throws Exception {
    AtomicInteger closeCount = new AtomicInteger();
    FakeDataSource dataSource =
        createOpenFailingFakeDataSource(
            /* failOnOpenIndex= */ 1,
            () -> {
              throw new OutOfMemoryError("reopen failed");
            },
            closeCount);
    addSingleSampleReadActions(fakeExtractor);
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(() -> new Extractor[] {fakeExtractor}, () -> dataSource);
    extractor.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    extractor.selectTrack(/* trackIndex= */ 0);
    extractor.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(extractor.advance()).isFalse();

    extractor.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    long sampleTimeAfterRecovery = extractor.getSampleTime();
    extractor.release();

    assertThat(sampleTimeAfterRecovery).isEqualTo(0);
    assertThat(dataSource.getAndClearOpenedDataSpecs()).hasLength(3);
    assertThat(closeCount.get()).isEqualTo(3);
  }

  @Test
  public void seekTo_afterRedirect_reopensWithOriginalUri() throws Exception {
    Uri originalUri = Uri.parse("https://example.com/original.mp4");
    Uri redirectedUri = Uri.parse("https://cdn.other.example/redirected.mp4");
    FakeDataSource fakeDataSource =
        new FakeDataSource(
            new FakeDataSet().setData(originalUri, new byte[] {0}), /* isNetwork= */ true);
    DataSource redirectingDataSource =
        new ResolvingDataSource(
            fakeDataSource,
            new ResolvingDataSource.Resolver() {
              @Override
              public DataSpec resolveDataSpec(DataSpec dataSpec) {
                return dataSpec;
              }

              @Override
              public Uri resolveReportedUri(Uri uri) {
                return redirectedUri;
              }
            });
    addSingleSampleReadActions(fakeExtractor);
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(
            () -> new Extractor[] {fakeExtractor}, () -> redirectingDataSource);
    extractor.setDataSource(originalUri, /* offset= */ 0);
    extractor.selectTrack(/* trackIndex= */ 0);

    extractor.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    long sampleTime = extractor.getSampleTime();
    extractor.release();

    assertThat(sampleTime).isEqualTo(0);
    DataSpec[] openedDataSpecs = fakeDataSource.getAndClearOpenedDataSpecs();
    assertThat(openedDataSpecs).hasLength(2);
    assertThat(openedDataSpecs[0].uri).isEqualTo(originalUri);
    assertThat(openedDataSpecs[1].uri).isEqualTo(originalUri);
  }

  @Test
  public void setDataSource_reopenLengthOverflows_usesLengthUnset() throws Exception {
    long[] observedReopenLength = new long[] {0};
    DataSource oversizedLengthDataSource =
        new BaseDataSource(/* isNetwork= */ false) {
          private boolean openCalled;
          private @Nullable Uri uri;

          @Override
          public long open(DataSpec dataSpec) {
            checkState(!openCalled);
            openCalled = true;
            uri = dataSpec.uri;
            return Long.MAX_VALUE;
          }

          @Override
          public int read(byte[] buffer, int offset, int length) {
            return C.RESULT_END_OF_INPUT;
          }

          @Override
          public @Nullable Uri getUri() {
            return uri;
          }

          @Override
          public void close() {
            checkState(openCalled);
            openCalled = false;
            uri = null;
          }
        };
    fakeExtractor.addReadAction((input, seekPosition) -> {
      seekPosition.position = 10;
      return Extractor.RESULT_SEEK;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      observedReopenLength[0] = input.getLength();
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      return Extractor.RESULT_END_OF_INPUT;
    });
    MediaExtractorCompat extractor =
        new MediaExtractorCompat(
            () -> new Extractor[] {fakeExtractor}, () -> oversizedLengthDataSource);

    extractor.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    extractor.release();

    assertThat(observedReopenLength[0]).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void getSampleTimeAndSize_withOutOfMemoryError_producesEndOfInput() throws IOException {
    // Ensures the end of input is caused by the error and not by a missing read.
    AtomicBoolean outOfMemoryErrorWasThrown = new AtomicBoolean(false);
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outOfMemoryErrorWasThrown.set(true);
      throw new OutOfMemoryError();
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);

    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(-1);
    assertThat(outOfMemoryErrorWasThrown.get()).isTrue();
  }

  @Test
  public void setDataSource_withDolbyVision_generatesCompatibilityTrack() throws IOException {
    TrackOutput[] outputs = new TrackOutput[1];
    byte[] sampleData = new byte[] {(byte) 1, (byte) 2, (byte) 3};
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      outputs[0].format(
          new Format.Builder()
              .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
              .setCodecs("hev1.08.10")
              .build());
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], sampleData);
      outputSample(outputs[0], /* timeUs= */ 7, /* size= */ 3, /* offset= */ 0);
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(2);
    assertThat(mediaExtractorCompat.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
        .isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(mediaExtractorCompat.getTrackFormat(1).getString(MediaFormat.KEY_MIME))
        .isEqualTo(MimeTypes.VIDEO_H265);
    ByteBuffer scratchBuffer = ByteBuffer.allocate(3);

    mediaExtractorCompat.selectTrack(0);
    mediaExtractorCompat.selectTrack(1);

    assertThat(mediaExtractorCompat.getSampleTrackIndex()).isEqualTo(1);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(3);
    assertThat(mediaExtractorCompat.readSampleData(scratchBuffer, /* offset= */ 0)).isEqualTo(3);
    assertThat(scratchBuffer.array()).isEqualTo(sampleData);

    assertThat(mediaExtractorCompat.advance()).isTrue();

    assertThat(mediaExtractorCompat.getSampleTrackIndex()).isEqualTo(0);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(3);
    assertThat(mediaExtractorCompat.readSampleData(scratchBuffer, /* offset= */ 0)).isEqualTo(3);
    assertThat(scratchBuffer.array()).isEqualTo(sampleData);

    assertThat(mediaExtractorCompat.advance()).isFalse();
  }

  @Test
  public void seekTo_resetsSampleQueues() throws IOException {
    fakeExtractor.setSeekStrategy(fakeExtractor::rewindReadActions);
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      outputSampleData(output, /* sampleData...= */ (byte) 0);
      outputSample(output, /* timeUs= */ 7, /* size= */ 1, /* offset= */ 0);
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);
    // Calling getSampleTime forces the extractor to populate the sample queues with the first
    // sample. As a result, to pass this test, the tested implementation must clear the sample
    // queues when seekTo is called.
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(1);
    mediaExtractorCompat.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC);
    // Test the same sample (and only that sample) is read after the seek to the start.
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(1);
    assertThat(mediaExtractorCompat.advance()).isFalse();
  }

  @Test
  public void advance_afterEndOfInput_stopsReadingUntilSeek() throws IOException {
    fakeExtractor.setSeekStrategy(fakeExtractor::rewindReadActions);
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 0);
      outputSample(outputs[0], /* timeUs= */ 7, /* size= */ 1, /* offset= */ 0);
      return Extractor.RESULT_END_OF_INPUT;
    });
    fakeExtractor.addReadAction(MediaExtractorCompatTest::assertionFailureReadAction);
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);

    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.advance()).isFalse();
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.advance()).isFalse();

    mediaExtractorCompat.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC);

    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.advance()).isFalse();
  }

  @Test
  public void advance_afterReadError_stopsReadingUntilSeek() throws IOException {
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      throw new IOException();
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 0);
      outputSample(outputs[0], /* timeUs= */ 7, /* size= */ 1, /* offset= */ 0);
      return Extractor.RESULT_END_OF_INPUT;
    });
    fakeExtractor.addReadAction(MediaExtractorCompatTest::assertionFailureReadAction);
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);

    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.advance()).isFalse();

    mediaExtractorCompat.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC);

    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.advance()).isFalse();
  }

  @Test
  public void readSampleData_usesOffsetArgumentInsteadOfBufferPosition() throws IOException {
    byte[] sampleData =
        new byte[] {
          (byte) 1, (byte) 2, (byte) 3, (byte) 4, (byte) 5, (byte) 6, (byte) 7, (byte) 8, (byte) 9
        };
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      outputSampleData(output, sampleData);
      outputSample(output, /* timeUs= */ 1, /* size= */ 2, /* offset= */ 7);
      outputSample(output, /* timeUs= */ 2, /* size= */ 3, /* offset= */ 4);
      outputSample(output, /* timeUs= */ 3, /* size= */ 4, /* offset= */ 0);
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);
    ByteBuffer byteBuffer = ByteBuffer.allocate(9);
    // Set the position to the limit to test that the position is ignored, like the platform media
    // extractor implementation does.
    byteBuffer.position(byteBuffer.limit());

    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(1);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(2);
    assertThat(mediaExtractorCompat.readSampleData(byteBuffer, /* offset= */ 0)).isEqualTo(2);
    assertThat(byteBuffer.position()).isEqualTo(0);
    assertThat(byteBuffer.limit()).isEqualTo(2);

    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(2);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(3);
    assertThat(mediaExtractorCompat.readSampleData(byteBuffer, /* offset= */ 2)).isEqualTo(3);
    assertThat(byteBuffer.position()).isEqualTo(2);
    assertThat(byteBuffer.limit()).isEqualTo(5);

    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(3);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(4);
    assertThat(mediaExtractorCompat.readSampleData(byteBuffer, /* offset= */ 5)).isEqualTo(4);
    assertThat(byteBuffer.position()).isEqualTo(5);
    assertThat(byteBuffer.limit()).isEqualTo(9);

    assertThat(byteBuffer.array()).isEqualTo(sampleData);
    assertThat(mediaExtractorCompat.advance()).isFalse();
  }

  @Test
  public void advance_releasesMemoryOfSkippedSamples() throws IOException {
    // This is a regression test for b/209801945.
    Allocator allocator = mediaExtractorCompat.getAllocator();
    int individualAllocationSize = allocator.getIndividualAllocationLength();

    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      outputSampleData(output, new byte[individualAllocationSize]);
      outputSample(output, /* timeUs= */ 1, /* size= */ individualAllocationSize, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputSampleData(output, new byte[individualAllocationSize * 2]);
      outputSample(
          output,
          /* timeUs= */ 2,
          /* size= */ individualAllocationSize,
          /* offset= */ individualAllocationSize);
      outputSample(output, /* timeUs= */ 3, /* size= */ individualAllocationSize, /* offset= */ 0);
      return Extractor.RESULT_END_OF_INPUT;
    });
    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(0);

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);

    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(individualAllocationSize);
    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(individualAllocationSize * 2);
    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(individualAllocationSize);
    assertThat(mediaExtractorCompat.advance()).isFalse();
    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(0);
  }

  // Test for b/223910395.
  @Test
  public void seek_withUninterleavedFile_seeksToTheRightPosition() throws IOException {
    // We don't use the global mediaExtractorCompat because we want to use a real extractor in this
    // case, which is the Mp4 extractor.
    MediaExtractorCompat mediaExtractorCompat =
        new MediaExtractorCompat((Context) ApplicationProvider.getApplicationContext());
    // The asset is an uninterleaved mp4 file.
    mediaExtractorCompat.setDataSource(
        Uri.parse("asset:///media/mp4/mv_with_2_top_shots.mp4"), /* offset= */ 0);
    mediaExtractorCompat.selectTrack(1);
    mediaExtractorCompat.seekTo(1773911, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(1773911);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(101040);
  }

  // Test for b/233756471.
  @Test
  public void seek_withException_producesEndOfInput() throws IOException {
    Function<Long, SeekPoints> seekPointsFunction =
        timesUs -> {
          // For the mid seek point we use an invalid position which will cause an IOException. We
          // expect that exception to be treated as the end of input.
          SeekPoint midSeekPoint = new SeekPoint(/* timeUs= */ 14, /* position= */ 1000);
          return timesUs < 14
              ? new SeekPoints(SeekPoint.START, midSeekPoint)
              : new SeekPoints(midSeekPoint);
        };

    fakeExtractor.setSeekStrategy(fakeExtractor::rewindReadActions);
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.seekMap(new FakeSeekMap(/* durationUs= */ 28, seekPointsFunction));
      outputSampleData(output, /* sampleData...= */ (byte) 0, (byte) 1, (byte) 2);
      outputSample(output, /* timeUs= */ 7, /* size= */ 1, /* offset= */ 2);
      outputSample(output, /* timeUs= */ 14, /* size= */ 1, /* offset= */ 1);
      outputSample(output, /* timeUs= */ 21, /* size= */ 1, /* offset= */ 0);
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(1);
    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(14);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(1);
    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(21);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(1);
    assertThat(mediaExtractorCompat.advance()).isFalse();
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(-1);

    // This seek will cause the target position to be invalid, causing an IOException which should
    // be treated as the end of input.
    mediaExtractorCompat.seekTo(/* timeUs= */ 14, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(-1);

    // This seek should go to position 0, which should be handled correctly again.
    mediaExtractorCompat.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(7);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(1);
  }

  @Test
  public void
      setDataSourceUsingMethodExpectingContentUri_useAbsoluteFilePathAsUri_setsTrackCountCorrectly()
          throws IOException {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
    File file = tempFolder.newFile();
    Files.write(fileData, file);
    MediaExtractorCompat mediaExtractorCompat = new MediaExtractorCompat(context);

    mediaExtractorCompat.setDataSource(
        context, Uri.parse(file.getAbsolutePath()), /* headers= */ null);

    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void
      setDataSourceUsingMethodExpectingContentUri_useHttpUri_setsTrackCountAndHeadersCorrectly()
          throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
    try (MockWebServer mockWebServer = new MockWebServer()) {
      mockWebServer.enqueue(new MockResponse().setBody(new Buffer().write(fileData)));
      Map<String, String> headers = new HashMap<>();
      headers.put("k", "v");
      MediaExtractorCompat mediaExtractorCompat = new MediaExtractorCompat(context);

      mediaExtractorCompat.setDataSource(
          context, Uri.parse(mockWebServer.url("/test-path").toString()), headers);

      assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(2);
      assertThat(mockWebServer.takeRequest().getHeaders().get("k")).isEqualTo("v");
    }
  }

  @Test
  public void setDataSourceUsingMethodExpectingContentUri_useContentUri_setsTrackCountCorrectly()
      throws IOException {
    Context context = ApplicationProvider.getApplicationContext();
    Uri contentUri = Uri.parse("asset:///media/mp4/sample.mp4");
    MediaExtractorCompat mediaExtractorCompat = new MediaExtractorCompat(context);

    mediaExtractorCompat.setDataSource(context, contentUri, /* headers= */ null);

    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_encodedSchemeLocalUri_doesNotMakeHttpRequest() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
    try (MockWebServer mockWebServer = new MockWebServer()) {
      mockWebServer.enqueue(new MockResponse().setBody(new Buffer().write(fileData)));
      Uri uri = Uri.parse(mockWebServer.url("/test-path").toString().replace(":", "%3A"));
      assertThat(uri.getScheme()).isNull();
      MediaExtractorCompat mediaExtractorCompat = new MediaExtractorCompat(context);

      assertThrows(
          IOException.class,
          () -> mediaExtractorCompat.setDataSource(context, uri, /* headers= */ null));
      assertThat(mockWebServer.getRequestCount()).isEqualTo(0);
    }
  }

  @Test
  public void readNonSyncSample_whenSyncSampleIsExpected_noSampleIsQueued() throws IOException {
    TrackOutput[] outputs = new TrackOutput[1];
    byte[] sampleData = new byte[] {(byte) 1, (byte) 2, (byte) 3};
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      outputs[0].format(
          new Format.Builder()
              .setSampleMimeType(MimeTypes.VIDEO_H264)
              .setCodecs("avc.123")
              .build());
      return Extractor.RESULT_CONTINUE;
    });
    // Add a non-sync sample. This sample should be ignored as a sync sample is expected
    // at the start of the video.
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], sampleData);
      outputs[0].sampleMetadata(
          /* timeUs= */ 7, /* flags= */ 0, /* size= */ 3, /* offset= */ 0, /* cryptoData= */ null);
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);

    // Assert that when a keyframe is expected, no sample is queued if a non-keyframe sample is
    // read.
    assertThat(mediaExtractorCompat.getSampleTrackIndex()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleFlags()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.readSampleData(ByteBuffer.allocate(0), /* offset= */ 0))
        .isEqualTo(-1);
  }

  @Test
  public void getTrackFormat_withBothTrackAndSeekMapDurationsSet_prioritizesTrackDuration()
      throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      extractorOutput.seekMap(
          new FakeSeekMap(/* durationUs= */ 1_000_000L, timeUs -> new SeekPoints(SeekPoint.START)));
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      output.durationUs(2_000_000L);
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_DURATION)).isTrue();
    assertThat(mediaFormat.getLong(MediaFormat.KEY_DURATION)).isEqualTo(2_000_000L);
  }

  @Test
  public void getTrackFormat_withOnlySeekMapDurationSet_returnsSeekMapDuration()
      throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      extractorOutput.seekMap(
          new FakeSeekMap(/* durationUs= */ 1_000_000L, timeUs -> new SeekPoints(SeekPoint.START)));
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_DURATION)).isTrue();
    assertThat(mediaFormat.getLong(MediaFormat.KEY_DURATION)).isEqualTo(1_000_000L);
  }

  @Test
  public void getTrackFormat_withNoTrackOrSeekMapDurationSet_returnsNoDuration()
      throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(
          new Format.Builder()
              .setSampleMimeType(MimeTypes.VIDEO_H264)
              .setCodecs("avc.123")
              .build());
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_DURATION)).isFalse();
  }

  @Test
  public void getTrackFormat_withMultipleTracks_returnsCorrectTrackId() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output1 = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      TrackOutput output2 = extractorOutput.track(/* id= */ 1, C.TRACK_TYPE_AUDIO);
      extractorOutput.endTracks();
      output1.format(new Format.Builder().setId(1).setSampleMimeType(MimeTypes.VIDEO_H264).build());
      output2.format(new Format.Builder().setId(2).setSampleMimeType(MimeTypes.AUDIO_AAC).build());
      return Extractor.RESULT_CONTINUE;
    });

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat videoFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);
    assertThat(videoFormat.containsKey(MediaFormat.KEY_TRACK_ID)).isTrue();
    assertThat(videoFormat.getInteger(MediaFormat.KEY_TRACK_ID)).isEqualTo(1);

    MediaFormat audioFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 1);
    assertThat(audioFormat.containsKey(MediaFormat.KEY_TRACK_ID)).isTrue();
    assertThat(audioFormat.getInteger(MediaFormat.KEY_TRACK_ID)).isEqualTo(2);
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getLogSessionId_withUnsetSessionId_returnsNone() {
    assertThat(mediaExtractorCompat.getLogSessionId()).isEqualTo(LogSessionId.LOG_SESSION_ID_NONE);
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getLogSessionId_withSetSessionId_returnsSetSessionId() {
    MediaMetricsManager mediaMetricsManager =
        InstrumentationRegistry.getInstrumentation()
            .getTargetContext()
            .getSystemService(MediaMetricsManager.class);
    PlaybackSession playbackSession = mediaMetricsManager.createPlaybackSession();
    LogSessionId logSessionId = playbackSession.getSessionId();

    mediaExtractorCompat.setLogSessionId(logSessionId);

    assertThat(mediaExtractorCompat.getLogSessionId()).isEqualTo(logSessionId);
  }

  // Not a contract test, because platform MediaExtractor.setLogSessionId() crashes after release().
  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void setLogSessionId_afterRelease_throwsIllegalStateException() {
    mediaExtractorCompat.release();

    assertThrows(
        IllegalStateException.class,
        () -> mediaExtractorCompat.setLogSessionId(LogSessionId.LOG_SESSION_ID_NONE));
  }

  // Not a contract test, because platform MediaExtractor has no setDataSource(Uri, long).
  @Test
  public void setDataSource_withUriAfterRelease_throwsIllegalStateException() {
    mediaExtractorCompat.release();

    assertThrows(
        IllegalStateException.class,
        () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));
  }

  @Test
  public void getDrmInitData_withNoTracksHavingDrmInitData_returnsNull() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    assertThat(mediaExtractorCompat.getDrmInitData()).isNull();
  }

  @Test
  public void getDrmInitData_withSingleTrackHavingDrmInitData_returnsDrmInitData()
      throws IOException {
    DrmInitData.SchemeData schemeData =
        new DrmInitData.SchemeData(WIDEVINE_UUID, VIDEO_H264, buildTestData(128, /* seed= */ 1));
    DrmInitData drmInitData = new DrmInitData(schemeData);
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      output.format(PLACEHOLDER_FORMAT_VIDEO.buildUpon().setDrmInitData(drmInitData).build());
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    assertThat(mediaExtractorCompat.getDrmInitData()).isEqualTo(drmInitData);
  }

  @Test
  public void getDrmInitData_withMultipleTracksHavingDrmInitData_returnsFirstNonNullDrmInitData()
      throws IOException {
    DrmInitData.SchemeData firstSchemeData =
        new DrmInitData.SchemeData(WIDEVINE_UUID, AUDIO_AAC, buildTestData(128, /* seed= */ 1));
    DrmInitData firstDrmInitData = new DrmInitData(firstSchemeData);
    DrmInitData.SchemeData secondSchemeData =
        new DrmInitData.SchemeData(PLAYREADY_UUID, AUDIO_AAC, buildTestData(128, /* seed= */ 2));
    DrmInitData secondDrmInitData = new DrmInitData(secondSchemeData);
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput[] outputs = new TrackOutput[3];
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      outputs[1] = extractorOutput.track(/* id= */ 1, C.TRACK_TYPE_AUDIO);
      outputs[1].format(
          PLACEHOLDER_FORMAT_AUDIO.buildUpon().setDrmInitData(firstDrmInitData).build());
      outputs[2] = extractorOutput.track(/* id= */ 2, C.TRACK_TYPE_AUDIO);
      outputs[2].format(
          PLACEHOLDER_FORMAT_AUDIO.buildUpon().setDrmInitData(secondDrmInitData).build());
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    assertThat(mediaExtractorCompat.getDrmInitData()).isEqualTo(firstDrmInitData);
  }

  @Test
  public void getCachedDuration_beforeSetDataSource_returnsMinusOne() {
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void getCachedDuration_dataUri_returnsMinusOne() throws IOException {
    addSingleSampleReadActions(fakeExtractor);

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);

    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
    // Also verify -1/true after a sample is buffered in the sample queue.
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(0);
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void getCachedDuration_nonNetworkDataSource_returnsMinusOne() throws IOException {
    FakeExtractor extractor = new FakeExtractor();
    extractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    extractor.addReadAction(MediaExtractorCompatTest::assertionFailureReadAction);
    MediaExtractorCompat compat =
        createMediaExtractorCompatWithFakeDataSource(
            extractor, PLACEHOLDER_HTTP_URI, /* isNetwork= */ false);

    try {
      compat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0);
      compat.selectTrack(0);

      assertThat(compat.getCachedDuration()).isEqualTo(-1);
      assertThat(compat.hasCacheReachedEndOfStream()).isTrue();
    } finally {
      compat.release();
    }
  }

  @Test
  public void getCachedDuration_httpUriWithContext_returnsNonNegative() throws IOException {
    Context context = ApplicationProvider.getApplicationContext();
    byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
    MediaExtractorCompat compat = new MediaExtractorCompat(context);
    try (MockWebServer mockWebServer = new MockWebServer()) {
      mockWebServer.enqueue(new MockResponse().setBody(new Buffer().write(fileData)));

      compat.setDataSource(
          context, Uri.parse(mockWebServer.url("/test-path").toString()), /* headers= */ null);
      compat.selectTrack(0);

      assertThat(compat.getCachedDuration()).isAtLeast(0);
    } finally {
      compat.release();
    }
  }

  @Test
  public void getCachedDuration_afterFailedRemoteSetDataSource_returnsMinusOne() {
    fakeExtractor.addReadAction((input, seekPosition) -> Extractor.RESULT_END_OF_INPUT);
    mediaExtractorCompat = createRemoteMediaExtractorCompat();

    assertThrows(
        ParserException.class,
        () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0));

    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void getCachedDuration_sourceSwitchesToLocal_returnsMinusOne() throws IOException {
    MediaExtractorCompat compat = createCompositeNetworkToLocalMediaExtractorCompat();

    try {
      compat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0);
      compat.selectTrack(0);

      assertThat(compat.getCachedDuration()).isEqualTo(-1);
    } finally {
      compat.release();
    }
  }

  @Test
  public void hasCacheReachedEndOfStream_sourceSwitchesToLocal_returnsTrue() throws IOException {
    MediaExtractorCompat compat = createCompositeNetworkToLocalMediaExtractorCompat();

    try {
      compat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0);
      compat.selectTrack(0);

      assertThat(compat.hasCacheReachedEndOfStream()).isTrue();
    } finally {
      compat.release();
    }
  }

  @Test
  public void
      getCachedDurationAndHasCacheReachedEndOfStream_withSingleTrackAndNoneSelected_returnsExpectedValues()
          throws IOException {
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2, (byte) 3);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 0, /* size= */ 3, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat = createRemoteMediaExtractorCompat();

    mediaExtractorCompat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0);

    // Sample is queued but discarded since no track is selected.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(0);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void
      getCachedDurationAndHasCacheReachedEndOfStream_withSingleTrackAndSelected_returnsExpectedValues()
          throws IOException {
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2, (byte) 3);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 0, /* size= */ 1, /* offset= */ 2);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 100_000, /* size= */ 1, /* offset= */ 1);
      outputSample(outputs[0], /* timeUs= */ 200_000, /* size= */ 1, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat = createRemoteMediaExtractorCompat();

    mediaExtractorCompat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);

    // First sample queued but not read; returns default duration for last sample.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(10_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isTrue();

    // Remaining two samples queued, first sample read.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(210_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isTrue();

    // Second sample read.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(110_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isFalse();

    // Final sample read; no remaining samples, so cached duration is zero and has reached end of
    // stream.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(0);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void
      getCachedDurationAndHasCacheReachedEndOfStream_withMultipleTracksAndOneSelected_returnsExpectedValues()
          throws IOException {
    TrackOutput[] outputs = new TrackOutput[2];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      outputs[1] = extractorOutput.track(/* id= */ 1, C.TRACK_TYPE_AUDIO);
      outputs[1].format(PLACEHOLDER_FORMAT_AUDIO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2);
      outputSampleData(outputs[1], /* sampleData...= */ (byte) 4, (byte) 5, (byte) 6);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 0, /* size= */ 1, /* offset= */ 2);
      outputSample(outputs[1], /* timeUs= */ 0, /* size= */ 1, /* offset= */ 2);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 100_000, /* size= */ 1, /* offset= */ 1);
      outputSample(outputs[1], /* timeUs= */ 200_000, /* size= */ 1, /* offset= */ 1);
      outputSample(outputs[1], /* timeUs= */ 300_000, /* size= */ 1, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat = createRemoteMediaExtractorCompat();

    mediaExtractorCompat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);

    // First two samples queued but not read; returns default duration for last sample.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(10_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isTrue();

    // All samples queued, first sample read.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(310_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isFalse();

    // Second sample read; remaining samples are from an unselected track and are discarded.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(0);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void
      getCachedDurationAndHasCacheReachedEndOfStream_withMultipleTracksAndAllSelected_returnsExpectedValues()
          throws IOException {
    TrackOutput[] outputs = new TrackOutput[2];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      outputs[1] = extractorOutput.track(/* id= */ 1, C.TRACK_TYPE_AUDIO);
      outputs[1].format(PLACEHOLDER_FORMAT_AUDIO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2);
      outputSampleData(outputs[1], /* sampleData...= */ (byte) 4, (byte) 5, (byte) 6);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 0, /* size= */ 1, /* offset= */ 2);
      outputSample(outputs[1], /* timeUs= */ 0, /* size= */ 1, /* offset= */ 2);
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSample(outputs[0], /* timeUs= */ 100_000, /* size= */ 1, /* offset= */ 1);
      outputSample(outputs[1], /* timeUs= */ 200_000, /* size= */ 1, /* offset= */ 1);
      outputSample(outputs[1], /* timeUs= */ 300_000, /* size= */ 1, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat = createRemoteMediaExtractorCompat();

    mediaExtractorCompat.setDataSource(PLACEHOLDER_HTTP_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);
    mediaExtractorCompat.selectTrack(1);

    // First two samples queued but not read; returns default duration for last sample.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(10_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isTrue();
    assertThat(mediaExtractorCompat.advance()).isTrue();

    // All samples queued, first and second sample read.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(310_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isTrue();

    // Third sample read.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(210_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isTrue();

    // Fourth sample read.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(110_000);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isFalse();

    assertThat(mediaExtractorCompat.advance()).isFalse();

    // Final sample read; no remaining samples, so cached duration is zero and has reached end of
    // stream.
    assertThat(mediaExtractorCompat.getCachedDuration()).isEqualTo(0);
    assertThat(mediaExtractorCompat.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void getMetrics_afterFailedSetDataSource_returnsNull() {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      throw new IOException("Simulated read failure");
    });

    assertThrows(
        IOException.class,
        () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));

    assertThat(mediaExtractorCompat.getMetrics()).isNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void getMetrics_withZeroTracks_returnsBundleWithZeroTracks() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      extractorOutput.endTracks();
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    PersistableBundle bundle = mediaExtractorCompat.getMetrics();

    assertThat(bundle).isNotNull();
    assertThat(bundle.getInt(MediaExtractor.MetricsConstants.TRACKS, /* defaultValue= */ -1))
        .isEqualTo(0);
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void getMetrics_withMp4DataSource_returnsExpectedMetricsBundle() throws IOException {
    Context context = ApplicationProvider.getApplicationContext();
    Uri contentUri = Uri.parse("asset:///media/mp4/sample.mp4");
    MediaExtractorCompat mediaExtractorCompat = new MediaExtractorCompat(context);
    mediaExtractorCompat.setDataSource(context, contentUri, /* headers= */ null);

    PersistableBundle bundle = mediaExtractorCompat.getMetrics();

    assertThat(bundle).isNotNull();
    assertThat(bundle.getString(MediaExtractor.MetricsConstants.FORMAT))
        .isEqualTo(Mp4Extractor.class.getSimpleName());
    assertThat(bundle.getString(MediaExtractor.MetricsConstants.MIME_TYPE))
        .isEqualTo(MimeTypes.VIDEO_MP4);
    assertThat(bundle.getInt(MediaExtractor.MetricsConstants.TRACKS)).isEqualTo(2);
  }

  @Test
  public void getPsshInfo_withMediaWithoutPsshData_returnsNull() throws IOException {
    DrmInitData.SchemeData schemeData =
        new DrmInitData.SchemeData(WIDEVINE_UUID, VIDEO_H264, buildTestData(128, /* seed= */ 1));
    DrmInitData drmInitData = new DrmInitData(schemeData);
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      output.format(PLACEHOLDER_FORMAT_VIDEO.buildUpon().setDrmInitData(drmInitData).build());
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    assertThat(mediaExtractorCompat.getPsshInfo()).isNull();
  }

  @Test
  public void getPsshInfo_withMediaHavingPsshData_returnsCorrectPsshMap() throws IOException {
    byte[] rawSchemeData = new byte[] {0, 1, 2, 3, 4, 5};
    DrmInitData.SchemeData schemeData =
        new DrmInitData.SchemeData(
            WIDEVINE_UUID, VIDEO_MP4, PsshAtomUtil.buildPsshAtom(WIDEVINE_UUID, rawSchemeData));
    DrmInitData drmInitData = new DrmInitData(schemeData);
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      output.format(PLACEHOLDER_FORMAT_VIDEO.buildUpon().setDrmInitData(drmInitData).build());
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    @Nullable Map<UUID, byte[]> psshMap = mediaExtractorCompat.getPsshInfo();

    assertThat(psshMap).isNotNull();
    assertThat(psshMap).isNotEmpty();
    assertThat(psshMap).hasSize(1);
    assertThat(psshMap.get(WIDEVINE_UUID)).isEqualTo(rawSchemeData);
  }

  @Test
  public void
      getSampleCryptoInfo_forEncryptedSample_returnsTrueAndPopulatesPlatformCryptoInfoCorrectly()
          throws IOException {
    TrackOutput.CryptoData cryptoData =
        new TrackOutput.CryptoData(
            /* cryptoMode= */ C.CRYPTO_MODE_AES_CTR,
            /* encryptionKey= */ new byte[] {5, 6, 7, 8},
            /* encryptedBlocks= */ 0,
            /* clearBlocks= */ 0);
    byte[] sampleData = new byte[] {0, 1, 2};
    byte[] encryptedSampleData = buildEncryptedSampleData(sampleData);
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], encryptedSampleData);
      outputs[0].sampleMetadata(
          /* timeUs= */ 0,
          C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_ENCRYPTED,
          /* size= */ encryptedSampleData.length,
          /* offset= */ 0,
          cryptoData);
      return Extractor.RESULT_CONTINUE;
    });

    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);

    MediaCodec.CryptoInfo platformCryptoInfo = new MediaCodec.CryptoInfo();
    assertThat(mediaExtractorCompat.getSampleCryptoInfo(platformCryptoInfo)).isTrue();
    // Verify platform crypto info data.
    assertThat(platformCryptoInfo.numSubSamples).isEqualTo(1);
    assertThat(platformCryptoInfo.numBytesOfClearData).hasLength(1);
    assertThat(platformCryptoInfo.numBytesOfClearData[0]).isEqualTo(0);
    assertThat(platformCryptoInfo.numBytesOfEncryptedData).hasLength(1);
    assertThat(platformCryptoInfo.numBytesOfEncryptedData[0]).isEqualTo(sampleData.length);
    assertThat(platformCryptoInfo.key).isEqualTo(cryptoData.encryptionKey);
    assertThat(platformCryptoInfo.iv).isEqualTo(ENCRYPTED_SAMPLE_INITIALIZATION_VECTOR.toArray());
    assertThat(platformCryptoInfo.mode).isEqualTo(cryptoData.cryptoMode);
    // Verify sample data and flags.
    assertThat(mediaExtractorCompat.getSampleFlags())
        .isEqualTo(MediaExtractor.SAMPLE_FLAG_SYNC | MediaExtractor.SAMPLE_FLAG_ENCRYPTED);
    ByteBuffer buffer = ByteBuffer.allocate(sampleData.length);
    assertThat(mediaExtractorCompat.readSampleData(buffer, /* offset= */ 0))
        .isEqualTo(sampleData.length);
    for (int i = 0; i < buffer.remaining(); i++) {
      assertThat(buffer.get()).isEqualTo(sampleData[i]);
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getSampleCryptoInfo_forSampleWithEncryptionPattern_populatesPattern()
      throws IOException {
    TrackOutput.CryptoData cryptoData =
        new TrackOutput.CryptoData(
            /* cryptoMode= */ C.CRYPTO_MODE_AES_CBC,
            /* encryptionKey= */ new byte[] {5, 6, 7, 8},
            /* encryptedBlocks= */ 1,
            /* clearBlocks= */ 9);
    byte[] encryptedSampleData = buildEncryptedSampleData(new byte[] {0, 1, 2});
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], encryptedSampleData);
      outputs[0].sampleMetadata(
          /* timeUs= */ 0,
          C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_ENCRYPTED,
          /* size= */ encryptedSampleData.length,
          /* offset= */ 0,
          cryptoData);
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);
    MediaCodec.CryptoInfo platformCryptoInfo = new MediaCodec.CryptoInfo();

    assertThat(mediaExtractorCompat.getSampleCryptoInfo(platformCryptoInfo)).isTrue();

    assertThat(platformCryptoInfo.mode).isEqualTo(MediaCodec.CRYPTO_MODE_AES_CBC);
    assertThat(platformCryptoInfo.getPattern().getEncryptBlocks()).isEqualTo(1);
    assertThat(platformCryptoInfo.getPattern().getSkipBlocks()).isEqualTo(9);
  }

  @Test
  public void
      getSampleCryptoInfoAndSampleSize_forSamplesWithSupplementalData_excludesSupplementalBytes()
          throws IOException {
    TrackOutput.CryptoData cryptoData =
        new TrackOutput.CryptoData(
            /* cryptoMode= */ C.CRYPTO_MODE_AES_CTR,
            /* encryptionKey= */ new byte[] {5, 6, 7, 8},
            /* encryptedBlocks= */ 0,
            /* clearBlocks= */ 0);
    byte[] clearPayload = new byte[] {1, 2, 3};
    byte[] clearSampleWithSupplemental =
        Bytes.concat(new byte[] {0, 0, 0, 3}, clearPayload, new byte[] {9, 8, 7, 6});
    byte[] encryptedPayload = new byte[] {4, 5};
    byte[] encryptedSampleWithSupplemental =
        buildEncryptedSampleData(
            Bytes.concat(new byte[] {0, 0, 0, 2}, encryptedPayload, new byte[] {9, 9}));
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], clearSampleWithSupplemental);
      outputs[0].sampleMetadata(
          /* timeUs= */ 0,
          C.BUFFER_FLAG_KEY_FRAME | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
          /* size= */ clearSampleWithSupplemental.length,
          /* offset= */ 0,
          /* cryptoData= */ null);
      outputSampleData(outputs[0], encryptedSampleWithSupplemental);
      outputs[0].sampleMetadata(
          /* timeUs= */ 1000,
          C.BUFFER_FLAG_ENCRYPTED | C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA,
          /* size= */ encryptedSampleWithSupplemental.length,
          /* offset= */ 0,
          cryptoData);
      return Extractor.RESULT_END_OF_INPUT;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);
    ByteBuffer firstBuffer = ByteBuffer.allocate(10);
    ByteBuffer secondBuffer = ByteBuffer.allocate(10);
    MediaCodec.CryptoInfo secondSampleCryptoInfo = new MediaCodec.CryptoInfo();

    long firstSampleSize = mediaExtractorCompat.getSampleSize();
    int firstReadBytes = mediaExtractorCompat.readSampleData(firstBuffer, /* offset= */ 0);
    boolean advanced = mediaExtractorCompat.advance();
    long secondSampleSize = mediaExtractorCompat.getSampleSize();
    boolean secondHasCryptoInfo = mediaExtractorCompat.getSampleCryptoInfo(secondSampleCryptoInfo);
    int secondReadBytes = mediaExtractorCompat.readSampleData(secondBuffer, /* offset= */ 0);

    assertThat(firstSampleSize).isEqualTo(clearPayload.length);
    assertThat(firstReadBytes).isEqualTo(clearPayload.length);
    assertThat(firstBuffer).isEqualTo(ByteBuffer.wrap(clearPayload));
    assertThat(advanced).isTrue();
    assertThat(secondSampleSize).isEqualTo(encryptedPayload.length);
    assertThat(secondHasCryptoInfo).isTrue();
    assertThat(secondSampleCryptoInfo.numSubSamples).isEqualTo(1);
    assertThat(secondSampleCryptoInfo.numBytesOfClearData).asList().containsExactly(0);
    assertThat(secondSampleCryptoInfo.numBytesOfEncryptedData)
        .asList()
        .containsExactly(encryptedPayload.length);
    assertThat(secondReadBytes).isEqualTo(encryptedPayload.length);
    assertThat(secondBuffer).isEqualTo(ByteBuffer.wrap(encryptedPayload));
  }

  @Test
  public void getSampleCryptoInfo_acrossSamples_copiesArraysAndIsolatesInternalState()
      throws IOException {
    byte[] originalKey = TestUtil.buildTestData(16, /* seed= */ 10);
    byte[] expectedKeyCopy = originalKey.clone();
    TrackOutput.CryptoData cryptoData =
        new TrackOutput.CryptoData(
            /* cryptoMode= */ C.CRYPTO_MODE_AES_CTR,
            /* encryptionKey= */ originalKey,
            /* encryptedBlocks= */ 0,
            /* clearBlocks= */ 0);
    byte[] firstIv = TestUtil.buildTestData(16, /* seed= */ 1);
    byte[] firstEncryptedSample =
        Bytes.concat(
            new byte[] {(byte) 0x90}, // subsampleEncryption = true, ivSize = 16
            firstIv,
            new byte[] {0, 2}, // subsampleCount = 2
            new byte[] {0, 4, 0, 0, 0, 16}, // clear = 4, encrypted = 16
            new byte[] {0, 6, 0, 0, 0, 32}, // clear = 6, encrypted = 32
            TestUtil.buildTestData(58, /* seed= */ 2));
    byte[] secondShortIv = new byte[] {9, 8, 7, 6, 5, 4, 3, 2};
    byte[] secondEncryptedSample =
        Bytes.concat(
            new byte[] {(byte) 0x88}, // subsampleEncryption = true, ivSize = 8
            secondShortIv,
            new byte[] {0, 1}, // subsampleCount = 1
            new byte[] {0, 5, 0, 0, 0, 24}, // clear = 5, encrypted = 24
            TestUtil.buildTestData(29, /* seed= */ 3));
    queueEncryptedSamples(cryptoData, firstEncryptedSample, secondEncryptedSample);
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(0);
    MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();
    boolean firstHasCryptoInfo = mediaExtractorCompat.getSampleCryptoInfo(cryptoInfo);
    byte[] firstReturnedKey = cryptoInfo.key;
    byte[] firstReturnedIv = cryptoInfo.iv;
    int[] firstReturnedClearSizes = cryptoInfo.numBytesOfClearData;
    int[] firstReturnedEncryptedSizes = cryptoInfo.numBytesOfEncryptedData;
    // Mutate the caller's key array to verify TrackOutput.CryptoData.encryptionKey is isolated.
    firstReturnedKey[0] ^= (byte) 0xFF;
    boolean advanced = mediaExtractorCompat.advance();

    boolean secondHasCryptoInfo = mediaExtractorCompat.getSampleCryptoInfo(cryptoInfo);
    int unused = mediaExtractorCompat.readSampleData(ByteBuffer.allocate(29), /* offset= */ 0);

    assertThat(firstHasCryptoInfo).isTrue();
    assertThat(firstReturnedKey).isNotSameInstanceAs(originalKey);
    assertThat(firstReturnedIv).isEqualTo(firstIv);
    assertThat(firstReturnedClearSizes).asList().containsExactly(4, 6).inOrder();
    assertThat(firstReturnedEncryptedSizes).asList().containsExactly(16, 32).inOrder();
    assertThat(advanced).isTrue();
    assertThat(secondHasCryptoInfo).isTrue();
    assertThat(originalKey).isEqualTo(expectedKeyCopy);
    assertThat(cryptoInfo.key).isNotSameInstanceAs(originalKey);
    assertThat(cryptoInfo.key).isNotSameInstanceAs(firstReturnedKey);
    assertThat(cryptoInfo.key).isEqualTo(expectedKeyCopy);
    assertThat(cryptoInfo.iv).isNotSameInstanceAs(firstReturnedIv);
    assertThat(cryptoInfo.iv).isEqualTo(Bytes.concat(secondShortIv, new byte[8]));
    assertThat(cryptoInfo.numSubSamples).isEqualTo(1);
    assertThat(cryptoInfo.numBytesOfClearData).isNotSameInstanceAs(firstReturnedClearSizes);
    assertThat(cryptoInfo.numBytesOfClearData).asList().containsExactly(5);
    assertThat(cryptoInfo.numBytesOfEncryptedData).isNotSameInstanceAs(firstReturnedEncryptedSizes);
    assertThat(cryptoInfo.numBytesOfEncryptedData).asList().containsExactly(24);
  }

  @Test
  public void getTrackFormat_withProfileAndLevelInCodecString_returnsExpectedProfileAndLevel()
      throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(
          new Format.Builder()
              .setSampleMimeType(MimeTypes.VIDEO_H264)
              .setCodecs("avc1.122.10")
              .build());
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AVCLevel1);
  }

  @Test
  @SuppressWarnings("InlinedApi") // For MediaCodecInfo.CodecProfileLevel.IAMFProfileSimpleAac
  public void getTrackFormat_withIamfAacCodecString_returnsProfileWithoutLevelOrAacProfile()
      throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_AUDIO);
      extractorOutput.endTracks();
      output.format(
          new Format.Builder()
              .setSampleMimeType(MimeTypes.AUDIO_IAMF)
              .setCodecs("iamf.000.000.mp4a.40.2")
              .build());
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.IAMFProfileSimpleAac);
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_AAC_PROFILE)).isFalse();
  }

  @Test
  public void getTrackFormat_withAacCodecString_returnsProfileAndAacProfileWithoutLevel()
      throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_AUDIO);
      extractorOutput.endTracks();
      output.format(
          new Format.Builder()
              .setSampleMimeType(MimeTypes.AUDIO_AAC)
              .setCodecs("mp4a.40.5")
              .build());
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AACObjectHE);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_AAC_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AACObjectHE);
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For KEY_CODECS_STRING and the AV1 profile and level constants
  public void getTrackFormat_av1CompatibilityTrack_returnsAv1ProfileAndLevel() throws Exception {
    // An AV1CodecConfigurationRecord with seq_profile 0, seq_level_idx_0 8, high_bitdepth 1 and
    // 4:2:0 chroma subsampling.
    byte[] av1Config = TestUtil.createByteArray(0x81, 0x08, 0x4C, 0x00);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dav1.10.04")
            .setInitializationData(ImmutableList.of(av1Config))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat compatibilityFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 1);

    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_AV1);
    assertThat(compatibilityFormat.getString(MediaFormat.KEY_CODECS_STRING))
        .isEqualTo("av01.0.08M.10");
    assertThat(compatibilityFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10);
    assertThat(compatibilityFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AV1Level4);
  }

  @Test
  @SuppressWarnings("InlinedApi") // For KEY_CODECS_STRING
  public void getTrackFormat_compatibilityTrackNoCsd_omitsProfileAndLevel() throws Exception {
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvhe.08.04")
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat compatibilityFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 1);

    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H265);
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_CODECS_STRING)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For KEY_CODECS_STRING
  public void getTrackFormat_compatibilityTrackNoSps_omitsProfileAndLevel() throws Exception {
    byte[] pps = TestUtil.createByteArray(0x00, 0x00, 0x00, 0x01, 0x68, 0xEB, 0xEF, 0x2C);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvav.09.05")
            .setInitializationData(ImmutableList.of(pps))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat compatibilityFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 1);

    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_CODECS_STRING)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For KEY_CODECS_STRING
  public void getTrackFormat_compatibilityTrackPartialSps_omitsProfileAndLevel() throws Exception {
    byte[] spsHeaderOnly = TestUtil.createByteArray(0x00, 0x00, 0x00, 0x01, 0x67);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dvav.09.05")
            .setInitializationData(ImmutableList.of(spsHeaderOnly))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat compatibilityFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 1);

    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_CODECS_STRING)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For KEY_CODECS_STRING
  public void getTrackFormat_av1CompatibilityBadVersion_omitsProfileAndLevel() throws Exception {
    // An AV1CodecConfigurationRecord with unsupported version 2 (0x82 instead of 0x81).
    byte[] av1Config = TestUtil.createByteArray(0x82, 0x08, 0x4C, 0x00);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dav1.10.04")
            .setInitializationData(ImmutableList.of(av1Config))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat compatibilityFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 1);

    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_AV1);
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_CODECS_STRING)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For KEY_CODECS_STRING
  public void getTrackFormat_av1CompatibilityTruncatedCsd_omitsProfileAndLevel() throws Exception {
    byte[] truncatedAv1Config = TestUtil.createByteArray(0x81);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs("dav1.10.04")
            .setInitializationData(ImmutableList.of(truncatedAv1Config))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat compatibilityFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 1);

    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_AV1);
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_CODECS_STRING)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(compatibilityFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  public void getTrackFormat_advancedSimpleMpeg4Video_returnsProfileAndLevel() throws Exception {
    // A visual object sequence start code after a leading zero byte, followed by
    // profile_and_level_indication 0xF5 (Advanced Simple Profile, Level 5).
    byte[] config = TestUtil.createByteArray(0x00, 0x00, 0x00, 0x01, 0xB0, 0xF5);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_MP4V)
            .setInitializationData(ImmutableList.of(config))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.MPEG4ProfileAdvancedSimple);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.MPEG4Level5);
  }

  @Test
  public void getTrackFormat_mpeg4VideoTruncatedConfig_omitsProfileAndLevel() throws Exception {
    // A visual object sequence start code without the profile_and_level_indication after it.
    byte[] truncatedConfig = TestUtil.createByteArray(0x00, 0x00, 0x01, 0xB0);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_MP4V)
            .setInitializationData(ImmutableList.of(truncatedConfig))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  public void getTrackFormat_mpeg4VideoUnknownProfile_omitsProfileAndLevel() throws Exception {
    // A visual object sequence start code followed by an unrecognized profile_and_level_indication.
    byte[] unknownProfileConfig = TestUtil.createByteArray(0x00, 0x00, 0x01, 0xB0, 0xFF);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_MP4V)
            .setInitializationData(ImmutableList.of(unknownProfileConfig))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  public void getTrackFormat_mpeg4VideoNoCsd_omitsProfileAndLevel() throws Exception {
    queueVideoTrack(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_MP4V).build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  public void getTrackFormat_mpeg4VideoNoStartCode_omitsProfileAndLevel() throws Exception {
    // Visual object layer start code (0x20) without a visual object sequence start code (0xB0).
    byte[] volOnlyConfig = TestUtil.createByteArray(0x00, 0x00, 0x01, 0x20, 0x01);
    queueVideoTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_MP4V)
            .setInitializationData(ImmutableList.of(volOnlyConfig))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_PROFILE)).isFalse();
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  @Test
  public void getTrackFormat_withFrameRateRoundingToZero_omitsFrameRate() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      extractorOutput.endTracks();
      output.format(
          new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setFrameRate(0.4f).build());
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_FRAME_RATE)).isFalse();
  }

  @Test
  public void getTrackFormat_withLanguage_returnsIso6392TCode() throws IOException {
    String[][] inputAndExpectedLanguages = {
      {"eng", "eng"},
      {"ger", "deu"},
      {"heb", "heb"},
      {"yid", "yid"},
      {"en-US", "eng"},
      {"ind", "ind"},
      {"sr-Latn", "srp"},
      {"cmn", "cmn"},
      {"und", "und"},
      {"xx", "xx"},
      {"unknown", "unknown"},
      {"", ""},
    };
    fakeExtractor.addReadAction((input, seekPosition) -> {
      for (int i = 0; i < inputAndExpectedLanguages.length; i++) {
        TrackOutput output = extractorOutput.track(/* id= */ i, C.TRACK_TYPE_AUDIO);
        output.format(
            PLACEHOLDER_FORMAT_AUDIO
                .buildUpon()
                .setLanguage(inputAndExpectedLanguages[i][0])
                .build());
      }
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat[] trackFormats = new MediaFormat[inputAndExpectedLanguages.length];
    for (int i = 0; i < trackFormats.length; i++) {
      trackFormats[i] = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ i);
    }

    for (int i = 0; i < inputAndExpectedLanguages.length; i++) {
      expect
          .withMessage("language=%s", inputAndExpectedLanguages[i][0])
          .that(trackFormats[i].getString(MediaFormat.KEY_LANGUAGE))
          .isEqualTo(inputAndExpectedLanguages[i][1]);
    }
  }

  @Test
  public void getTrackFormat_unsetLanguage_omitsLanguageKey() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_AUDIO);
      output.format(PLACEHOLDER_FORMAT_AUDIO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_LANGUAGE)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For MediaFormat.KEY_MPEGH_*
  public void getTrackFormat_mha1CodecsDiffersFromConfig_prefersCodecs() throws IOException {
    // mpegh3daConfig: pli=0x10, sfi=3, coreSbr=1, speakerLayoutType=0, cicp=6.
    byte[] mpeghConfig = TestUtil.createByteArray(0x10, 0x19, 0x01, 0x80);
    queueAudioTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHA1)
            .setCodecs("mha1.0D")
            .setInitializationData(ImmutableList.of(mpeghConfig))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION))
        .isEqualTo(0x0D);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT)).isEqualTo(6);
  }

  @Test
  @SuppressWarnings("InlinedApi") // For MediaFormat.KEY_MPEGH_*
  public void getTrackFormat_mpeghEmptyConfigWithCompatibleSets_omitsCsd() throws IOException {
    byte[] compatibleSets = new byte[] {0x10};
    queueAudioTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHM1)
            .setCodecs("mhm1.0B")
            .setInitializationData(ImmutableList.of(Util.EMPTY_BYTE_ARRAY, compatibleSets))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION))
        .isEqualTo(0x0B);
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT)).isFalse();
    assertThat(mediaFormat.getByteBuffer(MediaFormat.KEY_MPEGH_COMPATIBLE_SETS))
        .isEqualTo(ByteBuffer.wrap(compatibleSets));
    assertThat(mediaFormat.containsKey("csd-0")).isFalse();
    assertThat(mediaFormat.containsKey("csd-1")).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For MediaFormat.KEY_MPEGH_*
  public void getTrackFormat_mpeghCustomSampleRate_returnsMpeghKeys() throws IOException {
    // mpegh3daConfig: pli=0x10, sfi=0x1F (custom 48000 Hz), coreSbr=1, speakerLayoutType=0, cicp=6.
    byte[] mpeghConfig = TestUtil.createByteArray(0x10, 0xF8, 0x05, 0xDC, 0x01, 0x01, 0x80);
    queueAudioTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHA1)
            .setInitializationData(ImmutableList.of(mpeghConfig))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION))
        .isEqualTo(0x10);
    assertThat(mediaFormat.getInteger(MediaFormat.KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT)).isEqualTo(6);
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_MPEGH_COMPATIBLE_SETS)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For MediaFormat.KEY_MPEGH_*
  public void getTrackFormat_mpeghNonCicpLayout_omitsReferenceChannelLayout() throws IOException {
    // mpegh3daConfig: pli=0x0D, sfi=3, coreSbr=1, speakerLayoutType=1 (non-CICP).
    byte[] mpeghConfig = TestUtil.createByteArray(0x0D, 0x19, 0x10, 0x00);
    queueAudioTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHA1)
            .setInitializationData(ImmutableList.of(mpeghConfig))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.getInteger(MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION))
        .isEqualTo(0x0D);
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT)).isFalse();
  }

  @Test
  @SuppressWarnings("InlinedApi") // For MediaFormat.KEY_MPEGH_*
  public void getTrackFormat_mpeghTruncatedConfig_omitsMpeghKeys() throws IOException {
    // Truncated after 16 bits (needs at least 20 bits to reach speakerLayoutType).
    byte[] truncatedMpeghConfig = TestUtil.createByteArray(0x0D, 0x19);
    queueAudioTrack(
        new Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_MPEGH_MHA1)
            .setInitializationData(ImmutableList.of(truncatedMpeghConfig))
            .build());
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);

    MediaFormat mediaFormat = mediaExtractorCompat.getTrackFormat(/* trackIndex= */ 0);

    assertThat(mediaFormat.containsKey(MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION)).isFalse();
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT)).isFalse();
    assertThat(mediaFormat.containsKey(MediaFormat.KEY_MPEGH_COMPATIBLE_SETS)).isFalse();
  }

  @Test
  public void setDataSource_withFileDescriptor_closesDuplicatedFileDescriptorOnRelease()
      throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      extractorOutput.endTracks();
      return Extractor.RESULT_END_OF_INPUT;
    });
    File file = tempFolder.newFile();
    try (FileInputStream inputStream = new FileInputStream(file)) {
      FileDescriptor fd = inputStream.getFD();
      mediaExtractorCompat.setDataSource(fd);
      assertThrows(IOException.class, () -> mediaExtractorCompat.setDataSource(fd));
    }

    assertThat(getOpenFileDescriptorCount(file)).isEqualTo(1);
    mediaExtractorCompat.release();
    assertThat(getOpenFileDescriptorCount(file)).isEqualTo(0);
  }

  @Test
  public void setDataSource_fdPrepareError_closesDuplicatedFd() throws IOException {
    AssertionError expectedError = new AssertionError("Read failed");
    fakeExtractor.addReadAction((input, seekPosition) -> {
      throw expectedError;
    });
    File file = tempFolder.newFile();

    try (FileInputStream inputStream = new FileInputStream(file)) {
      FileDescriptor fd = inputStream.getFD();
      AssertionError thrown =
          assertThrows(AssertionError.class, () -> mediaExtractorCompat.setDataSource(fd));
      assertThat(thrown).isSameInstanceAs(expectedError);
    }

    assertThat(getOpenFileDescriptorCount(file)).isEqualTo(0);
  }

  @Test
  public void release_extractorReleaseThrows_closesDuplicatedFd() throws IOException {
    FakeExtractor throwingExtractor =
        new FakeExtractor() {
          @Override
          public void release() {
            throw new IllegalStateException("Extractor release failed");
          }
        };
    throwingExtractor.addReadAction((input, seekPosition) -> {
      extractorOutput.endTracks();
      return Extractor.RESULT_END_OF_INPUT;
    });
    MediaExtractorCompat extractor =
        createMediaExtractorCompatWithFakeDataSource(
            throwingExtractor, PLACEHOLDER_URI, /* isNetwork= */ false);
    File file = tempFolder.newFile();
    try (FileInputStream inputStream = new FileInputStream(file)) {
      extractor.setDataSource(inputStream.getFD());
    }
    assertThat(getOpenFileDescriptorCount(file)).isEqualTo(1);

    assertThrows(IllegalStateException.class, extractor::release);

    assertThat(getOpenFileDescriptorCount(file)).isEqualTo(0);
    assertThrows(IllegalStateException.class, extractor::getTrackCount);
  }

  @Test
  public void setDataSource_unreleasedFd_closesDuplicatedFdOnGc() throws IOException {
    File file = tempFolder.newFile();
    Files.write(
        TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), "media/mp4/sample.mp4"),
        file);

    WeakReference<MediaExtractorCompat> extractorRef = createUnclosedExtractorForFile(file);
    long deadlineMs = SystemClock.elapsedRealtime() + 10_000;
    while (SystemClock.elapsedRealtime() < deadlineMs) {
      if (extractorRef.get() != null) {
        Runtime.getRuntime().gc();
      }
      if (extractorRef.get() == null && getOpenFileDescriptorCount(file) == 0) {
        break;
      }
      SystemClock.sleep(50);
    }

    assertThat(extractorRef.get()).isNull();
    assertThat(getOpenFileDescriptorCount(file)).isEqualTo(0);
  }

  @Test
  public void getTrackCount_afterSetDataSourceFailsWithTrack_returnsZero() {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      output.format(PLACEHOLDER_FORMAT_VIDEO);
      return Extractor.RESULT_END_OF_INPUT;
    });

    assertThrows(
        ParserException.class,
        () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));

    assertThat(mediaExtractorCompat.getTrackCount()).isEqualTo(0);
  }

  @Test
  public void release_withBufferedSample_releasesAllocatedMemory() throws IOException {
    Allocator allocator = mediaExtractorCompat.getAllocator();
    addSingleSampleReadActions(fakeExtractor);
    mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0);
    mediaExtractorCompat.selectTrack(/* trackIndex= */ 0);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(0);
    assertThat(allocator.getTotalBytesAllocated()).isGreaterThan(0);

    mediaExtractorCompat.release();

    assertThat(allocator.getTotalBytesAllocated()).isEqualTo(0);
  }

  @Test
  public void release_calledTwice_closesMediaDataSourceOnce() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      extractorOutput.endTracks();
      return Extractor.RESULT_END_OF_INPUT;
    });
    CountingMediaDataSource mediaDataSource = new CountingMediaDataSource();
    mediaExtractorCompat.setDataSource(mediaDataSource);

    mediaExtractorCompat.release();
    mediaExtractorCompat.release();

    assertThat(mediaDataSource.getCloseCount()).isEqualTo(1);
  }

  @Test
  public void setDataSource_calledTwice_throwsAndKeepsFirstMediaDataSource() throws IOException {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      extractorOutput.endTracks();
      return Extractor.RESULT_END_OF_INPUT;
    });
    CountingMediaDataSource firstDataSource = new CountingMediaDataSource();
    CountingMediaDataSource secondDataSource = new CountingMediaDataSource();
    mediaExtractorCompat.setDataSource(firstDataSource);

    assertThrows(IOException.class, () -> mediaExtractorCompat.setDataSource(secondDataSource));
    assertThat(firstDataSource.getCloseCount()).isEqualTo(0);
    assertThat(secondDataSource.getCloseCount()).isEqualTo(1);

    mediaExtractorCompat.release();

    assertThat(firstDataSource.getCloseCount()).isEqualTo(1);
    assertThat(secondDataSource.getCloseCount()).isEqualTo(1);
  }

  // Unlike platform MediaExtractor, MediaExtractorCompat doesn't accept a data source after a
  // failed attempt to set one.
  @Test
  public void setDataSource_afterFailedSetDataSource_throwsIOException() {
    fakeExtractor.addReadAction((input, seekPosition) -> Extractor.RESULT_END_OF_INPUT);
    assertThrows(
        ParserException.class,
        () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));

    IOException exception =
        assertThrows(
            IOException.class,
            () -> mediaExtractorCompat.setDataSource(PLACEHOLDER_URI, /* offset= */ 0));

    assertThat(exception).isNotInstanceOf(ParserException.class);
  }

  // Happy-path extraction with the Context-less MediaExtractorCompat() constructor is tested by
  // MediaExtractorContractTest.

  @Test
  public void setDataSource_withoutContextAndAssetUri_throwsIOException() {
    MediaExtractorCompat extractor = new MediaExtractorCompat();
    Uri assetUri = Uri.parse("asset:///media/mp4/sample.mp4");

    assertThrows(IOException.class, () -> extractor.setDataSource(assetUri, /* offset= */ 0));
    extractor.release();
  }

  @Test
  public void setDataSource_withoutContextAndFileAssetUri_throwsIOException() {
    MediaExtractorCompat extractor = new MediaExtractorCompat();
    Uri fileAssetUri = Uri.parse("file:///android_asset/media/mp4/sample.mp4");

    assertThrows(IOException.class, () -> extractor.setDataSource(fileAssetUri, /* offset= */ 0));
    extractor.release();
  }

  @Test
  public void setDataSource_withoutContextAndContentUri_throwsIOException() {
    MediaExtractorCompat extractor = new MediaExtractorCompat();

    assertThrows(
        IOException.class,
        () -> extractor.setDataSource("content://authority/media/mp4/sample.mp4"));
    extractor.release();
  }

  // Internal methods.

  private static WeakReference<MediaExtractorCompat> createUnclosedExtractorForFile(File file)
      throws IOException {
    MediaExtractorCompat extractor = new MediaExtractorCompat();
    try (FileInputStream inputStream = new FileInputStream(file)) {
      extractor.setDataSource(inputStream.getFD());
    }
    assertThat(getOpenFileDescriptorCount(file)).isEqualTo(1);
    // Keep extractor strongly reachable past the open-FD assertion.
    assertThat(extractor.getTrackCount()).isGreaterThan(0);
    return new WeakReference<>(extractor);
  }

  private static int getOpenFileDescriptorCount(File file) {
    int count = 0;
    for (File fdEntry : checkNotNull(new File("/proc/self/fd").listFiles())) {
      try {
        if (Os.readlink(fdEntry.getAbsolutePath()).endsWith(file.getName())) {
          count++;
        }
      } catch (ErrnoException e) {
        // FD may have been closed concurrently; ignore.
      }
    }
    return count;
  }

  private void assertReadSample(int trackIndex, long timeUs, int size, byte... sampleData) {
    assertThat(mediaExtractorCompat.getSampleTrackIndex()).isEqualTo(trackIndex);
    assertThat(mediaExtractorCompat.getSampleTime()).isEqualTo(timeUs);
    assertThat(mediaExtractorCompat.getSampleFlags()).isEqualTo(MediaExtractor.SAMPLE_FLAG_SYNC);
    assertThat(mediaExtractorCompat.getSampleSize()).isEqualTo(size);
    assertThat(mediaExtractorCompat.getSampleCryptoInfo(new MediaCodec.CryptoInfo())).isFalse();
    ByteBuffer buffer = ByteBuffer.allocate(100);
    assertThat(mediaExtractorCompat.readSampleData(buffer, /* offset= */ 0))
        .isEqualTo(sampleData.length);
    for (int i = 0; i < buffer.remaining(); i++) {
      assertThat(buffer.get()).isEqualTo(sampleData[i]);
    }
  }

  private static void outputSampleData(TrackOutput trackOutput, byte... sampleData) {
    trackOutput.sampleData(new ParsableByteArray(sampleData), sampleData.length);
  }

  private static void outputSample(TrackOutput trackOutput, long timeUs, int size, int offset) {
    trackOutput.sampleMetadata(
        timeUs, C.BUFFER_FLAG_KEY_FRAME, size, offset, /* cryptoData= */ null);
  }

  private static byte[] buildEncryptedSampleData(byte[] sampleData) {
    return Bytes.concat(
        new byte[] {
          0x10, // subsampleEncryption = false (1 bit), ivSize = 16 (7 bits).
        },
        ENCRYPTED_SAMPLE_INITIALIZATION_VECTOR.toArray(),
        sampleData);
  }

  private void queueAudioTrack(Format format) {
    queueTrack(C.TRACK_TYPE_AUDIO, format);
  }

  private void queueVideoTrack(Format format) {
    queueTrack(C.TRACK_TYPE_VIDEO, format);
  }

  private void queueTrack(@C.TrackType int trackType, Format format) {
    fakeExtractor.addReadAction((input, seekPosition) -> {
      TrackOutput output = extractorOutput.track(/* id= */ 0, trackType);
      extractorOutput.endTracks();
      output.format(format);
      return Extractor.RESULT_CONTINUE;
    });
  }

  private void queueEncryptedSamples(TrackOutput.CryptoData cryptoData, byte[]... samples) {
    TrackOutput[] outputs = new TrackOutput[1];
    fakeExtractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    fakeExtractor.addReadAction((input, seekPosition) -> {
      for (int i = 0; i < samples.length; i++) {
        outputSampleData(outputs[0], samples[i]);
        outputs[0].sampleMetadata(
            /* timeUs= */ i * 1000L,
            (i == 0 ? C.BUFFER_FLAG_KEY_FRAME : 0) | C.BUFFER_FLAG_ENCRYPTED,
            /* size= */ samples[i].length,
            /* offset= */ 0,
            cryptoData);
      }
      return Extractor.RESULT_END_OF_INPUT;
    });
  }

  /**
   * Read action to verify that {@link MediaExtractorCompat} does not read more data than expected.
   */
  private static int assertionFailureReadAction(ExtractorInput input, PositionHolder holder) {
    throw new AssertionError("MediaExtractorCompat read more data than needed.");
  }

  private MediaExtractorCompat createRemoteMediaExtractorCompat() {
    return createMediaExtractorCompatWithFakeDataSource(
        fakeExtractor, PLACEHOLDER_HTTP_URI, /* isNetwork= */ true);
  }

  private static MediaExtractorCompat createMediaExtractorCompatWithFakeDataSource(
      FakeExtractor extractor, Uri uri, boolean isNetwork) {
    FakeDataSet fakeDataSet = new FakeDataSet().setData(uri, new byte[] {0});
    DataSource.Factory dataSourceFactory =
        new FakeDataSource.Factory().setFakeDataSet(fakeDataSet).setIsNetwork(isNetwork);
    return new MediaExtractorCompat(() -> new Extractor[] {extractor}, dataSourceFactory);
  }

  private MediaExtractorCompat createCompositeNetworkToLocalMediaExtractorCompat() {
    FakeExtractor extractor = new FakeExtractor();
    TrackOutput[] outputs = new TrackOutput[1];
    extractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    extractor.addReadAction((input, seekPosition) -> {
      input.read(new byte[1], /* offset= */ 0, /* length= */ 1);
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2, (byte) 3);
      outputSample(outputs[0], /* timeUs= */ 0, /* size= */ 3, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
    DataSource.Factory dataSourceFactory =
        () ->
            new DataSource() {
              private @Nullable TransferListener transferListener;
              private @Nullable DataSpec openedDataSpec;
              private boolean switchedToLocal;

              @Override
              public void addTransferListener(TransferListener transferListener) {
                this.transferListener = transferListener;
              }

              @Override
              public long open(DataSpec dataSpec) {
                openedDataSpec = dataSpec;
                if (transferListener != null) {
                  transferListener.onTransferStart(
                      /* source= */ this, dataSpec, /* isNetwork= */ true);
                }
                return 1;
              }

              @Override
              public int read(byte[] buffer, int offset, int length) {
                if (!switchedToLocal) {
                  switchedToLocal = true;
                  if (transferListener != null) {
                    transferListener.onTransferStart(
                        /* source= */ this, checkNotNull(openedDataSpec), /* isNetwork= */ false);
                  }
                  buffer[offset] = 0;
                  return 1;
                }
                return C.RESULT_END_OF_INPUT;
              }

              @Override
              public @Nullable Uri getUri() {
                return openedDataSpec == null ? null : openedDataSpec.uri;
              }

              @Override
              public void close() {
                openedDataSpec = null;
              }
            };
    return new MediaExtractorCompat(() -> new Extractor[] {extractor}, dataSourceFactory);
  }

  private void addSingleSampleReadActions(FakeExtractor extractor) {
    TrackOutput[] outputs = new TrackOutput[1];
    extractor.addReadAction((input, seekPosition) -> {
      outputs[0] = extractorOutput.track(/* id= */ 0, C.TRACK_TYPE_VIDEO);
      outputs[0].format(PLACEHOLDER_FORMAT_VIDEO);
      extractorOutput.endTracks();
      return Extractor.RESULT_CONTINUE;
    });
    extractor.addReadAction((input, seekPosition) -> {
      outputSampleData(outputs[0], /* sampleData...= */ (byte) 1, (byte) 2, (byte) 3);
      outputSample(outputs[0], /* timeUs= */ 0, /* size= */ 3, /* offset= */ 0);
      return Extractor.RESULT_CONTINUE;
    });
  }

  private static FakeDataSource createOpenFailingFakeDataSource(
      int failOnOpenIndex, Runnable onFailOpen, AtomicInteger closeCount) {
    FakeDataSource dataSource =
        new FakeDataSource(new FakeDataSet().setData(PLACEHOLDER_URI, new byte[] {0})) {
          @Override
          protected void onClosed() {
            closeCount.incrementAndGet();
          }
        };
    AtomicInteger openCount = new AtomicInteger();
    dataSource.addTransferListener(
        new TransferListener() {
          @Override
          public void onTransferInitializing(
              DataSource source, DataSpec dataSpec, boolean isNetwork) {
            if (openCount.getAndIncrement() == failOnOpenIndex) {
              onFailOpen.run();
            }
          }

          @Override
          public void onTransferStart(DataSource source, DataSpec dataSpec, boolean isNetwork) {}

          @Override
          public void onBytesTransferred(
              DataSource source, DataSpec dataSpec, boolean isNetwork, int bytesTransferred) {}

          @Override
          public void onTransferEnd(DataSource source, DataSpec dataSpec, boolean isNetwork) {}
        });
    return dataSource;
  }

  // Internal classes.

  private static class FakeSeekMap implements SeekMap {

    private final long durationUs;
    private final Function<Long, SeekPoints> seekPointsFunction;

    public FakeSeekMap() {
      this(C.TIME_UNSET, timeUs -> new SeekPoints(SeekPoint.START));
    }

    public FakeSeekMap(long durationUs, Function<Long, SeekPoints> seekPointsFunction) {
      this.durationUs = durationUs;
      this.seekPointsFunction = seekPointsFunction;
    }

    @Override
    public boolean isSeekable() {
      return true;
    }

    @Override
    public long getDurationUs() {
      return durationUs;
    }

    @Override
    public SeekPoints getSeekPoints(long timeUs) {
      return seekPointsFunction.apply(timeUs);
    }
  }

  /**
   * A functional interface for the {@link Extractor#read(ExtractorInput, PositionHolder)} method.
   */
  private interface ExtractorReadAction {
    int read(ExtractorInput input, PositionHolder position) throws IOException;
  }

  /** A functional interface for the {@link Extractor#seek(long, long)} method. */
  private interface ExtractorSeekStrategy {
    void seek(long position, long timeUs);
  }

  private class FakeExtractor implements Extractor {

    private final ArrayList<ExtractorReadAction> readActions;
    private ExtractorSeekStrategy seekStrategy;
    private int nextReadActionIndex;

    public FakeExtractor() {
      readActions = new ArrayList<>();
      nextReadActionIndex = 0;
      seekStrategy = (arg1, arg2) -> {};
    }

    public void addReadAction(ExtractorReadAction readAction) {
      readActions.add(readAction);
    }

    public void setSeekStrategy(ExtractorSeekStrategy seekStrategy) {
      this.seekStrategy = seekStrategy;
    }

    public void rewindReadActions(long position, long timeUs) {
      nextReadActionIndex = 0;
    }

    // Extractor implementation.

    @Override
    public boolean sniff(ExtractorInput input) {
      return true;
    }

    @Override
    public void init(ExtractorOutput extractorOutput) {
      MediaExtractorCompatTest.this.extractorOutput = extractorOutput;
      extractorOutput.seekMap(fakeSeekMap);
    }

    @Override
    public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
      if (nextReadActionIndex >= readActions.size()) {
        return Extractor.RESULT_END_OF_INPUT;
      } else {
        return readActions.get(nextReadActionIndex++).read(input, seekPosition);
      }
    }

    @Override
    public void seek(long position, long timeUs) {
      seekStrategy.seek(position, timeUs);
    }

    @Override
    public void release() {}
  }

  private static final class CountingMediaDataSource extends MediaDataSource {

    private final AtomicInteger closeCount = new AtomicInteger();

    private int getCloseCount() {
      return closeCount.get();
    }

    @Override
    public int readAt(long position, byte[] buffer, int offset, int size) {
      return C.RESULT_END_OF_INPUT;
    }

    @Override
    public long getSize() {
      return C.LENGTH_UNSET;
    }

    @Override
    public void close() {
      closeCount.incrementAndGet();
    }
  }
}
