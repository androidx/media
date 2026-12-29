/*
 * Copyright 2025 The Android Open Source Project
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

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.C.CENC_TYPE_cenc;
import static androidx.media3.common.C.WIDEVINE_UUID;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static java.lang.Math.min;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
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
import androidx.annotation.RequiresApi;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.MimeTypes;
import androidx.media3.extractor.mp4.PsshAtomUtil;
import androidx.media3.test.utils.AssetContentProvider;
import androidx.media3.test.utils.ImmutableByteArray;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.filters.SdkSuppress;
import com.google.common.base.Supplier;
import com.google.common.collect.ImmutableList;
import com.google.common.io.Files;
import com.google.common.primitives.Bytes;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okio.Buffer;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

/**
 * Contract tests for verifying consistent behavior across {@link MediaExtractor} implementations.
 *
 * <p>This tests both platform {@link MediaExtractor} and its compat implementation {@link
 * MediaExtractorCompat}.
 */
@RunWith(Parameterized.class)
public class MediaExtractorContractTest {

  private static final String AUTHORITY = "androidx.media3.inspector.test.AssetContentProvider";

  /** The default key ID for the "media/drm/sample_fragmented_widevine.mp4" test asset. */
  private static final ImmutableByteArray WIDEVINE_KEY_ID_FOR_SAMPLE_FRAGMENTED_MP4 =
      ImmutableByteArray.ofUnsigned(
          0x10, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
          0x01);

  /** The PSSH data payload for the "media/drm/sample_fragmented_widevine.mp4" test asset. */
  private static final ImmutableByteArray WIDEVINE_PSSH_DATA_FOR_SAMPLE_FRAGMENTED_MP4 =
      ImmutableByteArray.ofUnsigned(
          0x08, 0x01, 0x12, 0x01, 0x35, 0x1A, 0x0D, 0x77, 0x69, 0x64, 0x65, 0x76, 0x69, 0x6E, 0x65,
          0x5F, 0x74, 0x65, 0x73, 0x74, 0x22, 0x0A, 0x32, 0x30, 0x31, 0x35, 0x5F, 0x74, 0x65, 0x61,
          0x72, 0x73, 0x2A, 0x02, 0x53, 0x44);

  @Parameters(name = "{0}")
  public static ImmutableList<Supplier<MediaExtractorProxy>> mediaExtractorProxyFactories() {
    return ImmutableList.of(
        new Supplier<MediaExtractorProxy>() {
          @Override
          public MediaExtractorProxy get() {
            return new FrameworkMediaExtractorProxy();
          }

          @Override
          public String toString() {
            return FrameworkMediaExtractorProxy.class.getSimpleName();
          }
        },
        new Supplier<MediaExtractorProxy>() {
          @Override
          public MediaExtractorProxy get() {
            return new CompatMediaExtractorProxy();
          }

          @Override
          public String toString() {
            return CompatMediaExtractorProxy.class.getSimpleName();
          }
        });
  }

  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();
  @Parameter public Supplier<MediaExtractorProxy> mediaExtractorProxyFactory;

  private MediaExtractorProxy mediaExtractorProxy;
  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    mediaExtractorProxy = mediaExtractorProxyFactory.get();
  }

  @After
  public void tearDown() {
    mediaExtractorProxy.release();
  }

  @Test
  public void setDataSource_withAssetFileDescriptor_extractsSamplesAfterClosingFd()
      throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
    mediaExtractorProxy.selectTrack(0);
    mediaExtractorProxy.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(mediaExtractorProxy.advance()).isTrue();
  }

  @Test
  public void setDataSource_withAdtsStream_exposesSingleAudioTrack() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/aac/sine.aac")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(1);
    MediaFormat trackFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);
    assertThat(trackFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_AAC);
    // Compat estimates duration via CBR assumptions, whereas platform scans the full file.
    assertThat(trackFormat.getLong(MediaFormat.KEY_DURATION)).isWithin(50_000L).of(1_044_897L);
    mediaExtractorProxy.selectTrack(0);
    assertThat(mediaExtractorProxy.getSampleTrackIndex()).isEqualTo(0);
    assertThat(mediaExtractorProxy.getSampleTime()).isEqualTo(0);
  }

  @Test
  public void seekTo_adtsStream_seeksToApproximatePosition() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/aac/sine.aac")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    mediaExtractorProxy.selectTrack(/* trackIndex= */ 0);

    mediaExtractorProxy.seekTo(/* timeUs= */ 500_000L, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);

    // Compat estimates seek positions via CBR assumptions, whereas platform scans the full file.
    assertThat(mediaExtractorProxy.getSampleTime()).isWithin(50_000L).of(500_000L);
    assertThat(mediaExtractorProxy.readSampleData(ByteBuffer.allocate(4096), /* offset= */ 0))
        .isGreaterThan(0);
  }

  @Test
  @SdkSuppress(minSdkVersion = 30)
  public void setDataSource_withMebxTracks_extractsSamples() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample_edit_list.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(5);
    mediaExtractorProxy.selectTrack(3);
    ByteBuffer sampleBuffer = ByteBuffer.allocate(100);
    int sampleSize = mediaExtractorProxy.readSampleData(sampleBuffer, /* offset= */ 0);
    assertThat(sampleSize).isEqualTo(10);
    assertThat(mediaExtractorProxy.advance()).isFalse();
  }

  @Test
  public void setDataSource_withFileDescriptor_extractsSamplesAfterClosingFd() throws IOException {
    File file = tempFolder.newFile();
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);
    try (FileInputStream inputStream = new FileInputStream(file)) {
      mediaExtractorProxy.setDataSource(inputStream.getFD());
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
    mediaExtractorProxy.selectTrack(0);
    mediaExtractorProxy.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(mediaExtractorProxy.advance()).isTrue();
  }

  @Test
  public void setDataSource_closedFileDescriptor_throwsIOException() throws IOException {
    File file = tempFolder.newFile();
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);
    FileDescriptor fileDescriptor;
    try (FileInputStream inputStream = new FileInputStream(file)) {
      fileDescriptor = inputStream.getFD();
    }

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(fileDescriptor));
  }

  @Test
  public void setDataSource_withFileDescriptorOffsetAndLength_extractsSamplesAfterClosingFd()
      throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(
          afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
    mediaExtractorProxy.selectTrack(0);
    mediaExtractorProxy.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(mediaExtractorProxy.advance()).isTrue();
  }

  @Test
  public void setDataSource_fileDescriptorOversizedLength_reportsDuration() throws Exception {
    File file = tempFolder.newFile();
    Files.write(
        TestUtil.getByteArray(
            context, /* fileName= */ "media/mp3/bear-cbr-constant-frame-size-no-seek-table.mp3"),
        file);

    try (FileInputStream inputStream = new FileInputStream(file)) {
      mediaExtractorProxy.setDataSource(
          inputStream.getFD(), /* offset= */ 0, /* length= */ Long.MAX_VALUE);
    }

    assertThat(mediaExtractorProxy.getTrackFormat(0).getLong(MediaFormat.KEY_DURATION))
        .isEqualTo(2_784_000L);
  }

  @Test
  public void setDataSource_withMediaDataSource_returnsCorrectTrackCount() throws IOException {
    MediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(
            TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"));

    mediaExtractorProxy.setDataSource(mediaDataSource);

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_mediaDataSourceReadAtThrowsRuntimeException_throwsIOException() {
    AtomicBoolean readAtCalled = new AtomicBoolean(false);
    MediaDataSource mediaDataSource =
        new MediaDataSource() {
          @Override
          public int readAt(long position, byte[] buffer, int offset, int size) {
            readAtCalled.set(true);
            throw new IllegalStateException();
          }

          @Override
          public long getSize() {
            // Report a non-empty source so that reads are attempted.
            return 1024;
          }

          @Override
          public void close() {}
        };

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));
    assertThat(readAtCalled.get()).isTrue();
  }

  @Test
  public void setDataSource_mediaDataSourceGetSizeThrowsRuntimeException_throwsIOException() {
    AtomicBoolean getSizeCalled = new AtomicBoolean(false);
    MediaDataSource mediaDataSource =
        new MediaDataSource() {
          @Override
          public int readAt(long position, byte[] buffer, int offset, int size) {
            return -1;
          }

          @Override
          public long getSize() {
            getSizeCalled.set(true);
            throw new IllegalStateException();
          }

          @Override
          public void close() {}
        };

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));
    assertThat(getSizeCalled.get()).isTrue();
  }

  @Test
  public void release_withMediaDataSource_closesMediaDataSource() throws IOException {
    ByteArrayMediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(
            TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"));
    mediaExtractorProxy.setDataSource(mediaDataSource);
    mediaExtractorProxy.selectTrack(0);
    mediaExtractorProxy.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(mediaExtractorProxy.advance()).isTrue();
    assertThat(mediaDataSource.isClosed()).isFalse();

    mediaExtractorProxy.release();

    assertThat(mediaDataSource.isClosed()).isTrue();
  }

  @Test
  public void setDataSource_invalidMediaDataSource_closesMediaDataSource() {
    ByteArrayMediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(new byte[] {1, 2, 3, 4});

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));

    assertThat(mediaDataSource.isClosed()).isTrue();
  }

  @Test
  public void setDataSource_mediaDataSourceReturnsError_throwsIOException() {
    FaultyMediaDataSource mediaDataSource = new FaultyMediaDataSource(size -> -2);

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));

    assertThat(mediaDataSource.wasReadAtCalled()).isTrue();
  }

  @Test
  public void setDataSource_mediaDataSourceReturnsTooManyBytes_throwsIOException() {
    FaultyMediaDataSource mediaDataSource = new FaultyMediaDataSource(size -> size + 1);

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));

    assertThat(mediaDataSource.wasReadAtCalled()).isTrue();
  }

  @Test
  public void setDataSource_mediaDataSourceReturnsZeroBytes_treatedAsEmptyAndThrowsIOException() {
    // Zero is treated as the end of the stream, so the source appears to be empty.
    FaultyMediaDataSource mediaDataSource = new FaultyMediaDataSource(size -> 0);

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));

    assertThat(mediaDataSource.wasReadAtCalled()).isTrue();
  }

  @Test
  public void setDataSource_mediaDataSourceNegativeSize_returnsTrackCount() throws IOException {
    MediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(
            TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"),
            /* sizeSupplier= */ () -> -5);

    mediaExtractorProxy.setDataSource(mediaDataSource);

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_mediaDataSourceChangingSize_returnsTrackCount() throws IOException {
    AtomicBoolean isFirstGetSizeCall = new AtomicBoolean(true);
    MediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(
            TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"),
            /* sizeSupplier= */ () -> isFirstGetSizeCall.getAndSet(false) ? -1 : 0);

    mediaExtractorProxy.setDataSource(mediaDataSource);

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_withFilePath_returnsCorrectTrackCount() throws IOException {
    File file = tempFolder.newFile();
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);

    mediaExtractorProxy.setDataSource(file.getAbsolutePath());

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_filePathWithSpecialChars_returnsTrackCount() throws Exception {
    File file = tempFolder.newFile("sample#1?query=a%20b:c.mp4");
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);

    mediaExtractorProxy.setDataSource(file.getAbsolutePath());

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_fileUriWithSpecialChars_returnsTrackCount() throws Exception {
    File file = tempFolder.newFile("sample#1?query=a%20b:c.mp4");
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);

    mediaExtractorProxy.setDataSource(context, Uri.fromFile(file), /* headers= */ null);

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_withHttpUrlAsString_returnsCorrectTrackCount() throws IOException {
    try (MockWebServer mockWebServer = new MockWebServer()) {
      byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
      mockWebServer.enqueue(new MockResponse().setBody(new Buffer().write(fileData)));

      mediaExtractorProxy.setDataSource(mockWebServer.url("/test-path").toString());

      assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
    }
  }

  @Test
  public void setDataSource_withHttpUrlAsStringAndHeaders_returnsCorrectTrackCountAndHeaders()
      throws Exception {
    try (MockWebServer mockWebServer = new MockWebServer()) {
      byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
      mockWebServer.enqueue(new MockResponse().setBody(new Buffer().write(fileData)));
      Map<String, String> headers = new HashMap<>();
      headers.put("k", "v");

      mediaExtractorProxy.setDataSource(mockWebServer.url("/test-path").toString(), headers);

      assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
      assertThat(mockWebServer.takeRequest().getHeaders().get("k")).isEqualTo("v");
    }
  }

  @Test
  public void setDataSource_withContentUri_extractsSamples() throws IOException {
    Uri contentUri =
        AssetContentProvider.buildUri(AUTHORITY, "media/mp4/sample.mp4", /* pipeMode= */ false);

    mediaExtractorProxy.setDataSource(context, contentUri, /* headers= */ null);

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
    mediaExtractorProxy.selectTrack(0);
    mediaExtractorProxy.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);
    assertThat(mediaExtractorProxy.advance()).isTrue();
  }

  @Test
  public void setDataSource_withHttpUrlAsContentUriAndHeaders_returnsCorrectTrackCountAndHeaders()
      throws Exception {
    try (MockWebServer mockWebServer = new MockWebServer()) {
      byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
      mockWebServer.enqueue(new MockResponse().setBody(new Buffer().write(fileData)));
      Map<String, String> headers = new HashMap<>();
      headers.put("k", "v");

      mediaExtractorProxy.setDataSource(
          context, Uri.parse(mockWebServer.url("/test-path").toString()), headers);

      assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
      assertThat(mockWebServer.takeRequest().getHeaders().get("k")).isEqualTo("v");
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getLogSessionId_withUnsetSessionId_returnsNone() {
    assertThat(mediaExtractorProxy.getLogSessionId()).isEqualTo(LogSessionId.LOG_SESSION_ID_NONE);
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getLogSessionId_withSetSessionId_returnsSetSessionId() {
    MediaMetricsManager mediaMetricsManager = context.getSystemService(MediaMetricsManager.class);
    PlaybackSession playbackSession = mediaMetricsManager.createPlaybackSession();
    LogSessionId logSessionId = playbackSession.getSessionId();

    mediaExtractorProxy.setLogSessionId(logSessionId);

    assertThat(mediaExtractorProxy.getLogSessionId()).isEqualTo(logSessionId);
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void setLogSessionId_none_clearsPreviouslySetSessionId() {
    MediaMetricsManager mediaMetricsManager = context.getSystemService(MediaMetricsManager.class);
    PlaybackSession playbackSession = mediaMetricsManager.createPlaybackSession();
    mediaExtractorProxy.setLogSessionId(playbackSession.getSessionId());

    mediaExtractorProxy.setLogSessionId(LogSessionId.LOG_SESSION_ID_NONE);

    assertThat(mediaExtractorProxy.getLogSessionId()).isEqualTo(LogSessionId.LOG_SESSION_ID_NONE);
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getLogSessionId_afterRelease_returnsSetSessionId() {
    MediaMetricsManager mediaMetricsManager = context.getSystemService(MediaMetricsManager.class);
    PlaybackSession playbackSession = mediaMetricsManager.createPlaybackSession();
    LogSessionId logSessionId = playbackSession.getSessionId();
    mediaExtractorProxy.setLogSessionId(logSessionId);

    mediaExtractorProxy.release();

    assertThat(mediaExtractorProxy.getLogSessionId()).isEqualTo(logSessionId);
  }

  @Test
  @SdkSuppress(minSdkVersion = 30)
  public void getDrmInitData_forPsshV0EncryptedFile_returnsCorrectWidevineSchemeData()
      throws IOException {
    AssetFileDescriptor afd =
        context.getAssets().openFd("media/drm/sample_fragmented_widevine.mp4");
    mediaExtractorProxy.setDataSource(afd);

    TestDrmInitData testDrmInitData = mediaExtractorProxy.getDrmInitData();

    assertThat(testDrmInitData.schemeDataCount).isEqualTo(1);
    assertThat(testDrmInitData.schemeType).isEqualTo(CENC_TYPE_cenc);
    assertThat(testDrmInitData.uuid).isEqualTo(WIDEVINE_UUID);
    assertThat(testDrmInitData.data)
        .isEqualTo(WIDEVINE_PSSH_DATA_FOR_SAMPLE_FRAGMENTED_MP4.toArray());
  }

  @Test
  public void getPsshInfo_forPsshV0EncryptedFile_returnsCorrectWidevinePsshData()
      throws IOException {
    AssetFileDescriptor afd =
        context.getAssets().openFd("media/drm/sample_fragmented_widevine.mp4");
    mediaExtractorProxy.setDataSource(
        afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());

    Map<UUID, byte[]> psshInfo = mediaExtractorProxy.getPsshInfo();

    assertThat(psshInfo).containsKey(WIDEVINE_UUID);
    assertThat(psshInfo.get(WIDEVINE_UUID))
        .isEqualTo(WIDEVINE_PSSH_DATA_FOR_SAMPLE_FRAGMENTED_MP4.toArray());
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void getSampleCryptoInfoAndSampleSize_forEncryptedSamples_returnExpectedValues()
      throws IOException {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/drm/sample_fragmented_widevine.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    mediaExtractorProxy.selectTrack(0);
    int[] expectedFlags = {
      MediaExtractor.SAMPLE_FLAG_SYNC | MediaExtractor.SAMPLE_FLAG_ENCRYPTED,
      MediaExtractor.SAMPLE_FLAG_ENCRYPTED,
      MediaExtractor.SAMPLE_FLAG_ENCRYPTED,
      MediaExtractor.SAMPLE_FLAG_ENCRYPTED
    };
    int[] expectedClearBytes = {790, 100, 111, 101};
    int[] expectedEncryptedBytes = {37280, 8240, 1184, 368};
    int[] expectedInitializationVectorSuffixes = {0x0000, 0x091A, 0x0B1D, 0x0B67};

    for (int i = 0; i < expectedFlags.length; i++) {
      MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();
      assertThat(mediaExtractorProxy.getSampleCryptoInfo(cryptoInfo)).isTrue();
      assertThat(mediaExtractorProxy.getSampleFlags()).isEqualTo(expectedFlags[i]);
      assertThat(cryptoInfo.mode).isEqualTo(MediaCodec.CRYPTO_MODE_AES_CTR);
      assertThat(cryptoInfo.numSubSamples).isEqualTo(1);
      assertThat(cryptoInfo.numBytesOfClearData).asList().containsExactly(expectedClearBytes[i]);
      assertThat(cryptoInfo.numBytesOfEncryptedData)
          .asList()
          .containsExactly(expectedEncryptedBytes[i]);
      assertThat(cryptoInfo.key).isEqualTo(WIDEVINE_KEY_ID_FOR_SAMPLE_FRAGMENTED_MP4.toArray());
      assertThat(cryptoInfo.iv)
          .isEqualTo(buildInitializationVector(expectedInitializationVectorSuffixes[i]));
      // CryptoInfo.getPattern() was added in API 31.
      if (SDK_INT >= 31) {
        assertThat(cryptoInfo.getPattern().getEncryptBlocks()).isEqualTo(0);
        assertThat(cryptoInfo.getPattern().getSkipBlocks()).isEqualTo(0);
      }
      long sampleSize = mediaExtractorProxy.getSampleSize();
      assertThat(sampleSize).isEqualTo(expectedClearBytes[i] + expectedEncryptedBytes[i]);
      assertThat(
              mediaExtractorProxy.readSampleData(
                  ByteBuffer.allocate((int) sampleSize), /* offset= */ 0))
          .isEqualTo(sampleSize);
      assertThat(mediaExtractorProxy.advance()).isTrue();
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void getMetrics_withMp4DataSource_returnsExpectedMetricsBundle() throws IOException {
    AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4");
    mediaExtractorProxy.setDataSource(
        afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());

    PersistableBundle bundle = mediaExtractorProxy.getMetrics();

    assertThat(bundle).isNotNull();
    // MetricsConstants.FORMAT is the name of the extractor used in metrics, which is expected to be
    // different for the framework and compat implementations, hence not asserted.
    assertThat(bundle.getString(MediaExtractor.MetricsConstants.MIME_TYPE))
        .isEqualTo(MimeTypes.VIDEO_MP4);
    assertThat(bundle.getInt(MediaExtractor.MetricsConstants.TRACKS)).isEqualTo(2);
  }

  @Test
  public void readSampleData_withTooSmallBuffer_throwsAndLeavesBufferUnchanged() throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    mediaExtractorProxy.selectTrack(0);
    int firstVideoSampleSize = 36_692;
    ByteBuffer smallBuffer = ByteBuffer.allocate(16);
    smallBuffer.position(3);
    smallBuffer.limit(9);
    ByteBuffer exactBuffer = ByteBuffer.allocate(firstVideoSampleSize);
    exactBuffer.position(3);
    exactBuffer.limit(9);

    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.readSampleData(smallBuffer, /* offset= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.readSampleData(smallBuffer, /* offset= */ 16));
    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.readSampleData(exactBuffer, /* offset= */ 10));

    assertThat(smallBuffer.position()).isEqualTo(3);
    assertThat(smallBuffer.limit()).isEqualTo(9);
    assertThat(exactBuffer.position()).isEqualTo(3);
    assertThat(exactBuffer.limit()).isEqualTo(9);
    assertThat(mediaExtractorProxy.readSampleData(exactBuffer, /* offset= */ 0))
        .isEqualTo(firstVideoSampleSize);
  }

  @Test
  public void readSampleData_withInvalidOffset_throwsAndLeavesBufferUnchanged() throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    mediaExtractorProxy.selectTrack(0);
    ByteBuffer buffer = ByteBuffer.allocate(16);
    buffer.position(3);
    buffer.limit(9);

    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.readSampleData(buffer, /* offset= */ 17));
    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.readSampleData(buffer, /* offset= */ -1));

    assertThat(buffer.position()).isEqualTo(3);
    assertThat(buffer.limit()).isEqualTo(9);
  }

  @Test
  public void readSampleData_invalidOffsetWithNoTrack_throws() throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    ByteBuffer buffer = ByteBuffer.allocate(16);
    buffer.position(3);
    buffer.limit(9);

    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.readSampleData(buffer, /* offset= */ 17));
    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.readSampleData(buffer, /* offset= */ -1));

    assertThat(buffer.position()).isEqualTo(3);
    assertThat(buffer.limit()).isEqualTo(9);
  }

  @Test
  public void readSampleData_offsetAtCapacityWithNoTrack_returnsMinusOne() throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    ByteBuffer buffer = ByteBuffer.allocate(16);
    buffer.position(3);
    buffer.limit(9);

    int sampleSize = mediaExtractorProxy.readSampleData(buffer, /* offset= */ 16);

    assertThat(sampleSize).isEqualTo(-1);
    assertThat(buffer.position()).isEqualTo(3);
    assertThat(buffer.limit()).isEqualTo(9);
  }

  @Test
  public void readSampleData_withOffsetBeyondBufferLimit_ignoresBufferPositionAndLimit()
      throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    mediaExtractorProxy.selectTrack(0);
    int firstVideoSampleSize = 36_692;
    ByteBuffer buffer = ByteBuffer.allocate(firstVideoSampleSize + 8);
    buffer.position(3);
    buffer.limit(5);

    int sampleSize = mediaExtractorProxy.readSampleData(buffer, /* offset= */ 8);

    assertThat(sampleSize).isEqualTo(firstVideoSampleSize);
    assertThat(buffer.position()).isEqualTo(8);
    assertThat(buffer.limit()).isEqualTo(8 + firstVideoSampleSize);
  }

  @Test
  public void getTrackFormat_forVideoTrack_returnsIntegerFrameRate() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat videoFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);
    MediaFormat audioFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 1);

    assertThat(videoFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_FRAME_RATE)).isEqualTo(30);
    assertThat(audioFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_AAC);
    assertThat(audioFormat.containsKey(MediaFormat.KEY_FRAME_RATE)).isFalse();
  }

  @Test
  public void getTrackFormat_forAacTrack_returnsProfileAndAacProfileWithoutLevel()
      throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat audioFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 1);

    assertThat(audioFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_AAC);
    assertThat(audioFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AACObjectLC);
    assertThat(audioFormat.getInteger(MediaFormat.KEY_AAC_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AACObjectLC);
    assertThat(audioFormat.containsKey(MediaFormat.KEY_LEVEL)).isFalse();
  }

  // Platform MediaExtractor reports the constrained AVC profiles from API 27.
  @Test
  @SdkSuppress(minSdkVersion = 27)
  public void getTrackFormat_constrainedBaselineAvc_returnsConstrainedProfile() throws Exception {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/mp4/checkerboard_854x356_avc_baseline.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat videoFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);

    assertThat(videoFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline);
  }

  @Test
  @SdkSuppress(maxSdkVersion = 26)
  public void getTrackFormat_constrainedBaselineAvcBelowApi27_returnsBaseline() throws Exception {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/mp4/checkerboard_854x356_avc_baseline.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat videoFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);

    assertThat(videoFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
  }

  @Test
  @SdkSuppress(minSdkVersion = 27)
  public void getTrackFormat_constrainedHighAvc_returnsConstrainedProfile() throws Exception {
    byte[] data = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
    // Set constraint_set4_flag and constraint_set5_flag in avcC and its SPS.
    int avcCOffset = Bytes.indexOf(data, new byte[] {'a', 'v', 'c', 'C'});
    data[avcCOffset + 6] |= 0x0C;
    data[avcCOffset + 14] |= 0x0C;
    mediaExtractorProxy.setDataSource(new ByteArrayMediaDataSource(data));

    MediaFormat videoFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);

    assertThat(videoFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedHigh);
  }

  // Before API 30, platform MediaExtractor exposes a single track for a Dolby Vision stream.
  @Test
  @SdkSuppress(minSdkVersion = 30)
  public void getTrackFormat_avcCompatibilityTrack_returnsAvcProfileAndLevel() throws Exception {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/mp4/video_dovi_1920x1080_60fps_dvav_09.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat dolbyVisionFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);
    MediaFormat compatibilityFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 1);

    assertThat(dolbyVisionFormat.getString(MediaFormat.KEY_MIME))
        .isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H264);
    assertThat(compatibilityFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AVCProfileHigh);
    assertThat(compatibilityFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.AVCLevel42);
  }

  // Before API 33, platform MediaExtractor reports HEVCProfileMain10HDR10 for this HLG stream.
  @Test
  @SdkSuppress(minSdkVersion = 33)
  public void getTrackFormat_hevcCompatibilityTrack_returnsHevcProfileAndLevel() throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample_edit_list.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat dolbyVisionFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);
    MediaFormat compatibilityFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 1);

    assertThat(dolbyVisionFormat.getString(MediaFormat.KEY_MIME))
        .isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(compatibilityFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H265);
    assertThat(compatibilityFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10);
    assertThat(compatibilityFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel4);
  }

  // This profile 10 asset uses full range with unspecified transfer (no AV1 fallback). Before
  // API 30, platform MediaExtractor reports application/octet-stream for dav1 streams.
  @Test
  @SdkSuppress(minSdkVersion = 30)
  public void setDataSource_dolbyVisionProfile10_exposesSingleTrack() throws IOException {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/mp4/video_dovi_3840x2160_30fps_dav1_10.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(1);
    MediaFormat format = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);
    assertThat(format.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_DOLBY_VISION);
    assertThat(format.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvav110);
    assertThat(format.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.DolbyVisionLevelUhd30);
  }

  @Test
  public void getTrackFormat_mvHevcStream_returnsHevcProfileAndLevel() throws Exception {
    // Uses a MediaDataSource because openFd() only works for assets that are stored uncompressed.
    mediaExtractorProxy.setDataSource(
        new ByteArrayMediaDataSource(
            TestUtil.getByteArray(
                context, /* fileName= */ "media/mp4/water_180_mvhevc_5frames.mov")));
    // Unlike the platform, MediaExtractorCompat exposes an MV-HEVC track before the HEVC track.
    int hevcTrackIndex = mediaExtractorProxy.getTrackCount() - 1;

    MediaFormat hevcFormat = mediaExtractorProxy.getTrackFormat(hevcTrackIndex);

    assertThat(hevcFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H265);
    assertThat(hevcFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain);
    assertThat(hevcFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel52);
  }

  @Test
  public void getTrackFormat_mpeg4VideoTrack_returnsProfileAndLevel() throws IOException {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/mp4/bbb_176x144_192kbps_15fps_mpeg4.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat videoFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);

    assertThat(videoFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_MP4V);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.MPEG4ProfileSimple);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.MPEG4Level1);
  }

  @Test
  public void getTrackFormat_h263VideoTrack_returnsProfileAndLevel() throws IOException {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/3gp/bbb_176x144_128kbps_15fps_h263.3gp")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat videoFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);

    assertThat(videoFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.VIDEO_H263);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_PROFILE))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.H263ProfileBaseline);
    assertThat(videoFormat.getInteger(MediaFormat.KEY_LEVEL))
        .isEqualTo(MediaCodecInfo.CodecProfileLevel.H263Level10);
  }

  @Test
  // Platform MediaExtractor did not expose KEY_LANGUAGE for MP4 tracks prior to API 26.
  @SdkSuppress(minSdkVersion = 26)
  public void getTrackFormat_forMp4Tracks_returnsIso6392Language() throws IOException {
    try (AssetFileDescriptor afd =
        context.getAssets().openFd("media/mp4/sample_shorter_audio.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat videoFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);
    MediaFormat audioFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 1);

    assertThat(videoFormat.getString(MediaFormat.KEY_LANGUAGE)).isEqualTo("eng");
    assertThat(audioFormat.getString(MediaFormat.KEY_LANGUAGE)).isEqualTo("und");
  }

  // Platform MediaExtractor added MPEG-H support and KEY_MPEGH_* keys in API 31.
  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getTrackFormat_forMpeghMha1Track_returnsMpeghKeys() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample_mpegh_mha1.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat audioFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);

    assertThat(audioFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_MPEGH_MHA1);
    assertThat(audioFormat.getInteger(MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION))
        .isEqualTo(0x0D);
    assertThat(audioFormat.getInteger(MediaFormat.KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT))
        .isEqualTo(0x13);
    assertThat(audioFormat.containsKey(MediaFormat.KEY_MPEGH_COMPATIBLE_SETS)).isFalse();
    assertThat(audioFormat.containsKey("csd-0")).isTrue();
    assertThat(audioFormat.containsKey("csd-1")).isFalse();
  }

  // Platform MediaExtractor added MPEG-H support and KEY_MPEGH_* keys in API 31.
  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void getTrackFormat_forMpeghMhm1Track_returnsMpeghKeys() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample_mpegh_mhm1.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    MediaFormat audioFormat = mediaExtractorProxy.getTrackFormat(/* trackIndex= */ 0);

    assertThat(audioFormat.getString(MediaFormat.KEY_MIME)).isEqualTo(MimeTypes.AUDIO_MPEGH_MHM1);
    assertThat(audioFormat.getInteger(MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION))
        .isEqualTo(0x0D);
    assertThat(audioFormat.getInteger(MediaFormat.KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT))
        .isEqualTo(0x13);
    assertThat(audioFormat.getByteBuffer(MediaFormat.KEY_MPEGH_COMPATIBLE_SETS))
        .isEqualTo(ByteBuffer.wrap(new byte[] {0x12}));
    assertThat(audioFormat.containsKey("csd-0")).isTrue();
    assertThat(audioFormat.containsKey("csd-1")).isFalse();
  }

  @Test
  public void trackMethods_withInvalidTrackIndex_throwIllegalArgumentException()
      throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    int trackCount = mediaExtractorProxy.getTrackCount();

    assertThrows(IllegalArgumentException.class, () -> mediaExtractorProxy.selectTrack(-1));
    assertThrows(IllegalArgumentException.class, () -> mediaExtractorProxy.selectTrack(trackCount));
    assertThrows(IllegalArgumentException.class, () -> mediaExtractorProxy.unselectTrack(-1));
    assertThrows(
        IllegalArgumentException.class, () -> mediaExtractorProxy.unselectTrack(trackCount));
    assertThrows(IllegalArgumentException.class, () -> mediaExtractorProxy.getTrackFormat(-1));
    assertThrows(
        IllegalArgumentException.class, () -> mediaExtractorProxy.getTrackFormat(trackCount));
  }

  @Test
  public void setDataSource_afterRelease_throwsIllegalStateException() throws Exception {
    File file = tempFolder.newFile();
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);
    String path = file.getAbsolutePath();
    Uri uri = Uri.fromFile(file);
    long length = file.length();
    ByteArrayMediaDataSource mediaDataSource = new ByteArrayMediaDataSource(new byte[0]);

    mediaExtractorProxy.release();

    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.setDataSource(path));
    assertThrows(
        IllegalStateException.class,
        () -> mediaExtractorProxy.setDataSource(path, /* headers= */ null));
    assertThrows(
        IllegalStateException.class,
        () -> mediaExtractorProxy.setDataSource(context, uri, /* headers= */ null));
    assertThrows(
        IllegalStateException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));
    try (FileInputStream inputStream = new FileInputStream(file)) {
      FileDescriptor fileDescriptor = inputStream.getFD();
      assertThrows(
          IllegalStateException.class, () -> mediaExtractorProxy.setDataSource(fileDescriptor));
      assertThrows(
          IllegalStateException.class,
          () -> mediaExtractorProxy.setDataSource(fileDescriptor, /* offset= */ 0, length));
    }
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.setDataSource(afd));
    }
  }

  @Test
  public void methods_afterRelease_throwIllegalStateException() throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    mediaExtractorProxy.selectTrack(0);
    ByteBuffer buffer = ByteBuffer.allocate(16);
    MediaCodec.CryptoInfo cryptoInfo = new MediaCodec.CryptoInfo();

    mediaExtractorProxy.release();

    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getTrackCount());
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getTrackFormat(0));
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.selectTrack(0));
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.unselectTrack(0));
    assertThrows(
        IllegalStateException.class,
        () ->
            mediaExtractorProxy.seekTo(/* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC));
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.advance());
    assertThrows(
        IllegalStateException.class,
        () -> mediaExtractorProxy.readSampleData(buffer, /* offset= */ 0));
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getSampleTrackIndex());
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getSampleTime());
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getSampleFlags());
    assertThrows(
        IllegalStateException.class, () -> mediaExtractorProxy.getSampleCryptoInfo(cryptoInfo));
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getPsshInfo());
    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getCachedDuration());
    assertThrows(
        IllegalStateException.class, () -> mediaExtractorProxy.hasCacheReachedEndOfStream());
  }

  // Before API 29, platform MediaExtractor.getMetrics() crashes when no data source is set.
  @Test
  @SdkSuppress(minSdkVersion = 29)
  public void getMetrics_beforeSetDataSource_returnsNull() {
    assertThat(mediaExtractorProxy.getMetrics()).isNull();
  }

  // Before API 29, platform MediaExtractor.getMetrics() crashes when no data source is set.
  @Test
  @SdkSuppress(minSdkVersion = 29)
  public void getMetrics_afterFailedSetDataSource_returnsNull() {
    ByteArrayMediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(new byte[] {1, 2, 3, 4});

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));

    assertThat(mediaExtractorProxy.getMetrics()).isNull();
  }

  @Test
  @SdkSuppress(minSdkVersion = 26)
  public void getMetrics_afterRelease_throwsIllegalStateException() {
    mediaExtractorProxy.release();

    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getMetrics());
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  public void getSampleSize_afterRelease_throwsIllegalStateException() {
    mediaExtractorProxy.release();

    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getSampleSize());
  }

  @Test
  @SdkSuppress(minSdkVersion = 30)
  public void getDrmInitData_afterRelease_throwsIllegalStateException() {
    mediaExtractorProxy.release();

    assertThrows(IllegalStateException.class, () -> mediaExtractorProxy.getDrmInitData());
  }

  @Test
  public void getTrackCount_afterFailedSetDataSource_returnsZero() {
    ByteArrayMediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(new byte[] {1, 2, 3, 4});

    // A failed setDataSource() doesn't release the instance.
    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(mediaDataSource));

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(0);
  }

  @Test
  public void setDataSource_calledTwice_throwsIOException() throws Exception {
    File file = tempFolder.newFile();
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);
    String path = file.getAbsolutePath();
    mediaExtractorProxy.setDataSource(path);

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(path));
    try (FileInputStream inputStream = new FileInputStream(file)) {
      FileDescriptor fileDescriptor = inputStream.getFD();
      assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(fileDescriptor));
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_calledTwice_closesSecondMediaDataSource() throws Exception {
    byte[] data = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
    ByteArrayMediaDataSource firstMediaDataSource = new ByteArrayMediaDataSource(data);
    ByteArrayMediaDataSource secondMediaDataSource = new ByteArrayMediaDataSource(data);
    mediaExtractorProxy.setDataSource(firstMediaDataSource);

    assertThrows(IOException.class, () -> mediaExtractorProxy.setDataSource(secondMediaDataSource));

    assertThat(secondMediaDataSource.isClosed()).isTrue();
    assertThat(firstMediaDataSource.isClosed()).isFalse();
  }

  @Test
  public void setDataSource_nullFileDescriptor_throwsIllegalArgumentException() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.setDataSource((FileDescriptor) null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            mediaExtractorProxy.setDataSource(
                (FileDescriptor) null, /* offset= */ 0, /* length= */ 0));

    // Verify the rejected null call left the extractor unprepared and reusable.
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_nullMediaDataSource_throwsIllegalArgumentException() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.setDataSource((MediaDataSource) null));

    // Verify the rejected null call left the extractor unprepared and reusable.
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void setDataSource_nullAfterSet_throwsIllegalArgumentException() throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.setDataSource((FileDescriptor) null));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            mediaExtractorProxy.setDataSource(
                (FileDescriptor) null, /* offset= */ 0, /* length= */ 0));
    assertThrows(
        IllegalArgumentException.class,
        () -> mediaExtractorProxy.setDataSource((MediaDataSource) null));

    // Verify the rejected null calls left the prepared extractor intact.
    assertThat(mediaExtractorProxy.getTrackCount()).isEqualTo(2);
  }

  @Test
  public void seekTo_withNoTrackSelected_isNoOp() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample_ac3.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    mediaExtractorProxy.seekTo(/* timeUs= */ 128_000, MediaExtractorCompat.SEEK_TO_PREVIOUS_SYNC);
    mediaExtractorProxy.selectTrack(0);

    assertThat(mediaExtractorProxy.getSampleTime()).isEqualTo(0);
  }

  @Test
  public void seekTo_withInvalidModeAndNoTrackSelected_throwsIllegalArgumentException()
      throws Exception {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThrows(
        IllegalArgumentException.class,
        () ->
            mediaExtractorProxy.seekTo(
                /* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC + 1));
  }

  @Test
  public void seekTo_withInvalidModeAndNoDataSource_throwsIllegalArgumentException() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            mediaExtractorProxy.seekTo(
                /* timeUs= */ 0, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC + 1));
  }

  @Test
  public void seekTo_withClosestSyncAtMidpoint_seeksToLaterSyncSample() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample_ac3.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }
    mediaExtractorProxy.selectTrack(0);

    // Sync samples in track 0 are at 0, 32_000, 64_000, ... us.
    mediaExtractorProxy.seekTo(/* timeUs= */ 16_000, MediaExtractorCompat.SEEK_TO_CLOSEST_SYNC);

    assertThat(mediaExtractorProxy.getSampleTime()).isEqualTo(32_000);
  }

  @Test
  public void sampleGetters_withNoTrackSelected_returnNoSampleAndKeepSamples() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getSampleTrackIndex()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.getSampleTime()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.getSampleFlags()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.readSampleData(ByteBuffer.allocate(1), /* offset= */ 0))
        .isEqualTo(-1);
    assertThat(mediaExtractorProxy.advance()).isFalse();

    mediaExtractorProxy.selectTrack(0);

    assertThat(mediaExtractorProxy.getSampleTrackIndex()).isEqualTo(0);
    assertThat(mediaExtractorProxy.getSampleFlags()).isEqualTo(MediaExtractor.SAMPLE_FLAG_SYNC);
  }

  @Test
  public void readSampleData_interleavedExtractorsSameFd_readsIndependently() throws IOException {
    byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
    File file = tempFolder.newFile();
    Files.write(fileData, file);
    mediaExtractorProxy.setDataSource(file.getAbsolutePath());
    mediaExtractorProxy.selectTrack(0);
    mediaExtractorProxy.selectTrack(1);
    List<Long> expectedTrack0Times = new ArrayList<>();
    List<ImmutableByteArray> expectedTrack0Data = new ArrayList<>();
    List<Long> expectedTrack1Times = new ArrayList<>();
    List<ImmutableByteArray> expectedTrack1Data = new ArrayList<>();
    ByteBuffer sampleBuffer = ByteBuffer.allocate(fileData.length);
    if (mediaExtractorProxy.getSampleTrackIndex() != -1) {
      do {
        int trackIndex = mediaExtractorProxy.getSampleTrackIndex();
        long sampleTime = mediaExtractorProxy.getSampleTime();
        ImmutableByteArray sampleData = readSampleBytes(mediaExtractorProxy, sampleBuffer);
        if (trackIndex == 0) {
          expectedTrack0Times.add(sampleTime);
          expectedTrack0Data.add(sampleData);
        } else {
          expectedTrack1Times.add(sampleTime);
          expectedTrack1Data.add(sampleData);
        }
      } while (mediaExtractorProxy.advance() && mediaExtractorProxy.getSampleTrackIndex() != -1);
    }
    List<Long> actualTrack0Times = new ArrayList<>();
    List<ImmutableByteArray> actualTrack0Data = new ArrayList<>();
    List<Long> actualTrack1Times = new ArrayList<>();
    List<ImmutableByteArray> actualTrack1Data = new ArrayList<>();
    MediaExtractorProxy track0Extractor = mediaExtractorProxyFactory.get();
    MediaExtractorProxy track1Extractor = mediaExtractorProxyFactory.get();

    try {
      try (FileInputStream inputStream = new FileInputStream(file)) {
        FileDescriptor sharedFd = inputStream.getFD();
        track0Extractor.setDataSource(sharedFd);
        track1Extractor.setDataSource(sharedFd);
      }
      track0Extractor.selectTrack(0);
      track1Extractor.selectTrack(1);
      boolean hasTrack0Sample = track0Extractor.getSampleTrackIndex() != -1;
      boolean hasTrack1Sample = track1Extractor.getSampleTrackIndex() != -1;
      while (hasTrack0Sample || hasTrack1Sample) {
        if (hasTrack0Sample) {
          actualTrack0Times.add(track0Extractor.getSampleTime());
          actualTrack0Data.add(readSampleBytes(track0Extractor, sampleBuffer));
          hasTrack0Sample =
              track0Extractor.advance() && track0Extractor.getSampleTrackIndex() != -1;
        }
        if (hasTrack1Sample) {
          actualTrack1Times.add(track1Extractor.getSampleTime());
          actualTrack1Data.add(readSampleBytes(track1Extractor, sampleBuffer));
          hasTrack1Sample =
              track1Extractor.advance() && track1Extractor.getSampleTrackIndex() != -1;
        }
      }
    } finally {
      track0Extractor.release();
      track1Extractor.release();
    }

    assertThat(actualTrack0Times).isNotEmpty();
    assertThat(actualTrack0Times).containsExactlyElementsIn(expectedTrack0Times).inOrder();
    assertThat(actualTrack0Data).containsExactlyElementsIn(expectedTrack0Data).inOrder();
    assertThat(actualTrack1Times).isNotEmpty();
    assertThat(actualTrack1Times).containsExactlyElementsIn(expectedTrack1Times).inOrder();
    assertThat(actualTrack1Data).containsExactlyElementsIn(expectedTrack1Data).inOrder();
  }

  @Test
  public void getCachedDuration_assetFileDescriptor_returnsMinusOne() throws IOException {
    try (AssetFileDescriptor afd = context.getAssets().openFd("media/mp4/sample.mp4")) {
      mediaExtractorProxy.setDataSource(afd);
    }

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();

    mediaExtractorProxy.selectTrack(0);

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();

    assertThat(mediaExtractorProxy.advance()).isTrue();

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void getCachedDuration_filePath_returnsMinusOne() throws IOException {
    File file = tempFolder.newFile();
    Files.write(TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"), file);

    mediaExtractorProxy.setDataSource(file.getAbsolutePath());

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();

    mediaExtractorProxy.selectTrack(0);

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void getCachedDuration_mediaDataSource_returnsMinusOne() throws IOException {
    MediaDataSource mediaDataSource =
        new ByteArrayMediaDataSource(
            TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4"));

    mediaExtractorProxy.setDataSource(mediaDataSource);

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();

    mediaExtractorProxy.selectTrack(0);

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void getCachedDuration_contentUri_returnsMinusOne() throws IOException {
    Uri contentUri =
        AssetContentProvider.buildUri(AUTHORITY, "media/mp4/sample.mp4", /* pipeMode= */ false);

    mediaExtractorProxy.setDataSource(context, contentUri, /* headers= */ null);

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();

    mediaExtractorProxy.selectTrack(0);

    assertThat(mediaExtractorProxy.getCachedDuration()).isEqualTo(-1);
    assertThat(mediaExtractorProxy.hasCacheReachedEndOfStream()).isTrue();
  }

  @Test
  public void getCachedDuration_httpUrl_returnsNonNegative() throws IOException {
    try (MockWebServer mockWebServer = new MockWebServer()) {
      byte[] fileData = TestUtil.getByteArray(context, /* fileName= */ "media/mp4/sample.mp4");
      mockWebServer.enqueue(new MockResponse().setBody(new Buffer().write(fileData)));

      mediaExtractorProxy.setDataSource(mockWebServer.url("/test-path").toString());
      mediaExtractorProxy.selectTrack(0);

      assertThat(mediaExtractorProxy.getCachedDuration()).isAtLeast(0);
      while (mediaExtractorProxy.advance()) {
        assertWithMessage("sampleTimeUs=%s", mediaExtractorProxy.getSampleTime())
            .that(mediaExtractorProxy.getCachedDuration())
            .isAtLeast(0);
      }
    }
  }

  private static ImmutableByteArray readSampleBytes(
      MediaExtractorProxy extractor, ByteBuffer sampleBuffer) {
    int sampleSize = extractor.readSampleData(sampleBuffer, /* offset= */ 0);
    assertThat(sampleSize).isAtLeast(0);
    byte[] bytes = new byte[sampleSize];
    sampleBuffer.get(bytes);
    return ImmutableByteArray.copyOf(bytes);
  }

  private static byte[] buildInitializationVector(int suffix) {
    byte[] initializationVector = new byte[16];
    initializationVector[0] = 0x20;
    initializationVector[14] = (byte) (suffix >> 8);
    initializationVector[15] = (byte) suffix;
    return initializationVector;
  }

  private static class FrameworkMediaExtractorProxy implements MediaExtractorProxy {

    private final MediaExtractor mediaExtractor;

    public FrameworkMediaExtractorProxy() {
      this.mediaExtractor = new MediaExtractor();
    }

    @Override
    public boolean advance() {
      return mediaExtractor.advance();
    }

    @Override
    public long getCachedDuration() {
      return mediaExtractor.getCachedDuration();
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(30)
    public TestDrmInitData getDrmInitData() {
      android.media.DrmInitData frameworkDrmInitData = mediaExtractor.getDrmInitData();
      if (frameworkDrmInitData == null || frameworkDrmInitData.getSchemeInitDataCount() == 0) {
        return null;
      }
      // Fully-qualified name used for clarity, avoids ambiguity with imported Media3 DrmInitData.
      @SuppressWarnings("UnnecessarilyFullyQualified")
      android.media.DrmInitData.SchemeInitData firstSchemeData =
          frameworkDrmInitData.getSchemeInitDataAt(0);
      return new TestDrmInitData(
          frameworkDrmInitData.getSchemeInitDataCount(),
          firstSchemeData.mimeType,
          firstSchemeData.uuid,
          firstSchemeData.data);
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(31)
    public LogSessionId getLogSessionId() {
      return mediaExtractor.getLogSessionId();
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(26)
    public @Nullable PersistableBundle getMetrics() {
      return mediaExtractor.getMetrics();
    }

    @Override
    public Map<UUID, byte[]> getPsshInfo() {
      return mediaExtractor.getPsshInfo();
    }

    @Override
    public boolean getSampleCryptoInfo(MediaCodec.CryptoInfo info) {
      return mediaExtractor.getSampleCryptoInfo(info);
    }

    @Override
    public int getSampleFlags() {
      return mediaExtractor.getSampleFlags();
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(28)
    public long getSampleSize() {
      return mediaExtractor.getSampleSize();
    }

    @Override
    public long getSampleTime() {
      return mediaExtractor.getSampleTime();
    }

    @Override
    public int getSampleTrackIndex() {
      return mediaExtractor.getSampleTrackIndex();
    }

    @Override
    public int getTrackCount() {
      return mediaExtractor.getTrackCount();
    }

    @Override
    public MediaFormat getTrackFormat(int trackIndex) {
      return mediaExtractor.getTrackFormat(trackIndex);
    }

    @Override
    public boolean hasCacheReachedEndOfStream() {
      return mediaExtractor.hasCacheReachedEndOfStream();
    }

    @Override
    public int readSampleData(ByteBuffer buffer, int offset) {
      return mediaExtractor.readSampleData(buffer, offset);
    }

    @Override
    public void release() {
      mediaExtractor.release();
    }

    @Override
    public void seekTo(long timeUs, int mode) {
      mediaExtractor.seekTo(timeUs, mode);
    }

    @Override
    public void selectTrack(int trackIndex) {
      mediaExtractor.selectTrack(trackIndex);
    }

    @Override
    public void setDataSource(AssetFileDescriptor assetFileDescriptor) throws IOException {
      mediaExtractor.setDataSource(assetFileDescriptor);
    }

    @Override
    public void setDataSource(FileDescriptor fileDescriptor) throws IOException {
      mediaExtractor.setDataSource(fileDescriptor);
    }

    @Override
    public void setDataSource(MediaDataSource mediaDataSource) throws IOException {
      mediaExtractor.setDataSource(mediaDataSource);
    }

    @Override
    public void setDataSource(Context context, Uri uri, @Nullable Map<String, String> headers)
        throws IOException {
      mediaExtractor.setDataSource(context, uri, headers);
    }

    @Override
    public void setDataSource(FileDescriptor fileDescriptor, long offset, long length)
        throws IOException {
      mediaExtractor.setDataSource(fileDescriptor, offset, length);
    }

    @Override
    public void setDataSource(String path) throws IOException {
      mediaExtractor.setDataSource(path);
    }

    @Override
    public void setDataSource(String path, @Nullable Map<String, String> headers)
        throws IOException {
      mediaExtractor.setDataSource(path, headers);
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(31)
    public void setLogSessionId(LogSessionId logSessionId) {
      mediaExtractor.setLogSessionId(logSessionId);
    }

    @Override
    public void unselectTrack(int trackIndex) {
      mediaExtractor.unselectTrack(trackIndex);
    }
  }

  private static class CompatMediaExtractorProxy implements MediaExtractorProxy {

    private final MediaExtractorCompat mediaExtractorCompat;

    private CompatMediaExtractorProxy() {
      this.mediaExtractorCompat = new MediaExtractorCompat();
    }

    @Override
    public boolean advance() {
      return mediaExtractorCompat.advance();
    }

    @Override
    public long getCachedDuration() {
      return mediaExtractorCompat.getCachedDuration();
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(30)
    public TestDrmInitData getDrmInitData() {
      DrmInitData drmInitData = mediaExtractorCompat.getDrmInitData();
      if (drmInitData == null || drmInitData.schemeDataCount == 0) {
        return null;
      }

      DrmInitData.SchemeData firstScheme = drmInitData.get(0);
      PsshAtomUtil.PsshAtom psshAtom = PsshAtomUtil.parsePsshAtom(firstScheme.data);
      byte[] data = psshAtom != null ? psshAtom.schemeData : firstScheme.data;
      return new TestDrmInitData(
          drmInitData.schemeDataCount, drmInitData.schemeType, firstScheme.uuid, data);
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(31)
    public LogSessionId getLogSessionId() {
      return mediaExtractorCompat.getLogSessionId();
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(26)
    public @Nullable PersistableBundle getMetrics() {
      return mediaExtractorCompat.getMetrics();
    }

    @Override
    public Map<UUID, byte[]> getPsshInfo() {
      return mediaExtractorCompat.getPsshInfo();
    }

    @Override
    public boolean getSampleCryptoInfo(MediaCodec.CryptoInfo info) {
      return mediaExtractorCompat.getSampleCryptoInfo(info);
    }

    @Override
    public int getSampleFlags() {
      return mediaExtractorCompat.getSampleFlags();
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(28)
    public long getSampleSize() {
      return mediaExtractorCompat.getSampleSize();
    }

    @Override
    public long getSampleTime() {
      return mediaExtractorCompat.getSampleTime();
    }

    @Override
    public int getSampleTrackIndex() {
      return mediaExtractorCompat.getSampleTrackIndex();
    }

    @Override
    public int getTrackCount() {
      return mediaExtractorCompat.getTrackCount();
    }

    @Override
    public MediaFormat getTrackFormat(int trackIndex) {
      return mediaExtractorCompat.getTrackFormat(trackIndex);
    }

    @Override
    public boolean hasCacheReachedEndOfStream() {
      return mediaExtractorCompat.hasCacheReachedEndOfStream();
    }

    @Override
    public int readSampleData(ByteBuffer buffer, int offset) {
      return mediaExtractorCompat.readSampleData(buffer, offset);
    }

    @Override
    public void release() {
      mediaExtractorCompat.release();
    }

    @Override
    public void seekTo(long timeUs, int mode) {
      mediaExtractorCompat.seekTo(timeUs, mode);
    }

    @Override
    public void selectTrack(int trackIndex) {
      mediaExtractorCompat.selectTrack(trackIndex);
    }

    @Override
    public void setDataSource(AssetFileDescriptor assetFileDescriptor) throws IOException {
      mediaExtractorCompat.setDataSource(assetFileDescriptor);
    }

    @Override
    public void setDataSource(FileDescriptor fileDescriptor) throws IOException {
      mediaExtractorCompat.setDataSource(fileDescriptor);
    }

    @Override
    public void setDataSource(MediaDataSource mediaDataSource) throws IOException {
      mediaExtractorCompat.setDataSource(mediaDataSource);
    }

    @Override
    public void setDataSource(Context context, Uri uri, @Nullable Map<String, String> headers)
        throws IOException {
      mediaExtractorCompat.setDataSource(context, uri, headers);
    }

    @Override
    public void setDataSource(FileDescriptor fileDescriptor, long offset, long length)
        throws IOException {
      mediaExtractorCompat.setDataSource(fileDescriptor, offset, length);
    }

    @Override
    public void setDataSource(String path) throws IOException {
      mediaExtractorCompat.setDataSource(path);
    }

    @Override
    public void setDataSource(String path, @Nullable Map<String, String> headers)
        throws IOException {
      mediaExtractorCompat.setDataSource(path, headers);
    }

    @Override
    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(31)
    public void setLogSessionId(LogSessionId logSessionId) {
      mediaExtractorCompat.setLogSessionId(logSessionId);
    }

    @Override
    public void unselectTrack(int trackIndex) {
      mediaExtractorCompat.unselectTrack(trackIndex);
    }
  }

  private interface MediaExtractorProxy {

    boolean advance();

    long getCachedDuration();

    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(30)
    TestDrmInitData getDrmInitData();

    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(31)
    LogSessionId getLogSessionId();

    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(26)
    @Nullable PersistableBundle getMetrics();

    Map<UUID, byte[]> getPsshInfo();

    boolean getSampleCryptoInfo(MediaCodec.CryptoInfo info);

    int getSampleFlags();

    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(28)
    long getSampleSize();

    long getSampleTime();

    int getSampleTrackIndex();

    int getTrackCount();

    MediaFormat getTrackFormat(int trackIndex);

    boolean hasCacheReachedEndOfStream();

    int readSampleData(ByteBuffer buffer, int offset);

    void release();

    void seekTo(long timeUs, @MediaExtractorCompat.SeekMode int mode);

    void selectTrack(int trackIndex);

    void setDataSource(AssetFileDescriptor assetFileDescriptor) throws IOException;

    void setDataSource(FileDescriptor fileDescriptor) throws IOException;

    void setDataSource(MediaDataSource mediaDataSource) throws IOException;

    void setDataSource(Context context, Uri uri, @Nullable Map<String, String> headers)
        throws IOException;

    void setDataSource(FileDescriptor fileDescriptor, long offset, long length) throws IOException;

    void setDataSource(String path) throws IOException;

    void setDataSource(String path, @Nullable Map<String, String> headers) throws IOException;

    @SuppressWarnings("UseSdkSuppress") // https://issuetracker.google.com/382253664
    @RequiresApi(31)
    void setLogSessionId(LogSessionId logSessionId);

    void unselectTrack(int trackIndex);
  }

  /**
   * A test-only representation of DRM initialization data.
   *
   * <p>This class is necessary because the platform {@link android.media.DrmInitData} and Media3
   * {@link DrmInitData} are not easily convertible between each other, so this class provides a
   * common object for comparison in tests.
   *
   * <p>The platform {@code DrmInitData} cannot be constructed from the Media3 object due to
   * visibility restrictions, and the Media3 object is too rich to be synthesized from the limited
   * information provided by the platform object.
   */
  private static final class TestDrmInitData {
    private final int schemeDataCount;
    private final String schemeType;
    private final UUID uuid;
    private final byte[] data;

    private TestDrmInitData(int schemeDataCount, String schemeType, UUID uuid, byte[] data) {
      this.schemeDataCount = schemeDataCount;
      this.schemeType = schemeType;
      this.uuid = uuid;
      this.data = data;
    }
  }

  private static final class ByteArrayMediaDataSource extends MediaDataSource {
    private final byte[] data;
    private final LongSupplier sizeSupplier;
    private final AtomicBoolean closed;

    private ByteArrayMediaDataSource(byte[] data) {
      this(data, /* sizeSupplier= */ () -> data.length);
    }

    private ByteArrayMediaDataSource(byte[] data, LongSupplier sizeSupplier) {
      this.data = data;
      this.sizeSupplier = sizeSupplier;
      this.closed = new AtomicBoolean();
    }

    private boolean isClosed() {
      return closed.get();
    }

    @Override
    public int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
      if (closed.get()) {
        throw new IOException("MediaDataSource is closed.");
      }
      if (size == 0) {
        return 0;
      }
      if (position >= data.length) {
        return C.RESULT_END_OF_INPUT;
      }
      int bytesToRead = min(size, (int) (data.length - position));
      System.arraycopy(data, (int) position, buffer, offset, bytesToRead);
      return bytesToRead;
    }

    @Override
    public long getSize() {
      return sizeSupplier.getAsLong();
    }

    @Override
    public void close() {
      closed.set(true);
    }
  }

  private static final class FaultyMediaDataSource extends MediaDataSource {
    private final IntUnaryOperator readAtResultForSize;
    private final AtomicBoolean readAtCalled;

    private FaultyMediaDataSource(IntUnaryOperator readAtResultForSize) {
      this.readAtResultForSize = readAtResultForSize;
      this.readAtCalled = new AtomicBoolean();
    }

    private boolean wasReadAtCalled() {
      return readAtCalled.get();
    }

    @Override
    public int readAt(long position, byte[] buffer, int offset, int size) {
      readAtCalled.set(true);
      return readAtResultForSize.applyAsInt(size);
    }

    @Override
    public long getSize() {
      return 100;
    }

    @Override
    public void close() {}
  }
}
