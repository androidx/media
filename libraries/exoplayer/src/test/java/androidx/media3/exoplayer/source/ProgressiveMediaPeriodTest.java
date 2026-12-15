/*
 * Copyright (C) 2020 The Android Open Source Project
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
package androidx.media3.exoplayer.source;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.util.Util.createHandlerForCurrentLooper;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.net.Uri;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.container.Mp4Box;
import androidx.media3.container.Mp4TrackReferenceData;
import androidx.media3.datasource.AssetDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.LoadingInfo;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.Loader;
import androidx.media3.exoplayer.util.ReleasableExecutor;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.IndexSeekMap;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.TrackAwareSeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.mp4.Mp4Extractor;
import androidx.media3.extractor.png.PngExtractor;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.BindFlag;
import androidx.media3.test.utils.FakeTrackSelection;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.annotation.Config;

/** Unit test for {@link ProgressiveMediaPeriod}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class ProgressiveMediaPeriodTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @TestParameter
  @BindFlag(Flags.FLAG_PAUSE_PROGRESSIVE_LOADER_ON_PREPARATION_READY)
  private boolean pauseLoaderOnPreparationReady;

  @Test
  public void prepareUsingBundledExtractors_updatesSourceInfoBeforeOnPreparedCallback()
      throws TimeoutException {
    testExtractorsUpdatesSourceInfoBeforeOnPreparedCallback(
        new BundledExtractorsAdapter(Mp4Extractor.newFactory(SubtitleParser.Factory.UNSUPPORTED)),
        C.TIME_UNSET);
  }

  @Test
  public void
      prepareUsingBundledExtractor_withImageExtractor_updatesSourceInfoBeforeOnPreparedCallback()
          throws TimeoutException {
    ExtractorsFactory pngExtractorFactory = () -> new Extractor[] {new PngExtractor()};
    testExtractorsUpdatesSourceInfoBeforeOnPreparedCallback(
        new BundledExtractorsAdapter(pngExtractorFactory), 5 * C.MICROS_PER_SECOND);
  }

  @Test
  @Config(minSdk = 30) // MediaParser is only available on API 30+.
  public void prepareUsingMediaParser_updatesSourceInfoBeforeOnPreparedCallback()
      throws TimeoutException {
    MediaParserExtractorAdapter extractor =
        new MediaParserExtractorAdapter.Factory().createProgressiveMediaExtractor(PlayerId.UNSET);
    testExtractorsUpdatesSourceInfoBeforeOnPreparedCallback(extractor, C.TIME_UNSET);
  }

  @Test
  public void supplyingCustomDownloadExecutor_downloadsOnCustomThread() throws TimeoutException {
    AtomicBoolean hasThreadRun = new AtomicBoolean(false);
    AtomicBoolean hasReleaseCallbackRun = new AtomicBoolean(false);
    Executor executor =
        Executors.newSingleThreadExecutor(r -> new ExecutionTrackingThread(r, hasThreadRun));

    testExtractorsUpdatesSourceInfoBeforeOnPreparedCallback(
        new BundledExtractorsAdapter(Mp4Extractor.newFactory(SubtitleParser.Factory.UNSUPPORTED)),
        C.TIME_UNSET,
        executor,
        e -> hasReleaseCallbackRun.set(true));

    assertThat(hasThreadRun.get()).isTrue();
    assertThat(hasReleaseCallbackRun.get()).isTrue();
  }

  @Test
  public void readData_forUnselectedTrack_returnsFormatAndNothingElse() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            new BundledExtractorsAdapter(
                Mp4Extractor.newFactory(SubtitleParser.Factory.UNSUPPORTED)),
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    // media/mp4/sample.mp4 has 2 tracks.
    assertThat(mediaPeriod.getTrackGroups().length).isAtLeast(2);

    // Select only track 1 (audio). Track 0 (video) is left unselected.
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 1);
    // Run loader until source has finished loading.
    boolean unusedResult =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);

    // Read from stream 1 (selected audio) to check we successfully read the format and samples.
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
    // Read from stream 0 (unselected video) to check we get no samples (or at most in-flight
    // samples from before track selection).
    assertThat(readProgressiveStreamUntilEndOfStream(mediaPeriod, /* trackIndex= */ 0, buffer))
        .isAtMost(1);
    mediaPeriod.release();
  }

  @Test
  public void readData_unselectedTextTrack_returnsSamples() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_with_vobsub.mp4"));
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    assertThat(trackGroups.length).isEqualTo(3);
    assertThat(trackGroups.get(0).type).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(trackGroups.get(1).type).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(trackGroups.get(2).type).isEqualTo(C.TRACK_TYPE_TEXT);
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[1] =
        new FakeTrackSelection(trackGroups.get(1), new int[] {0}, /* selectedIndex= */ 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    assertThat(streams[0]).isNull();
    assertThat(streams[1]).isNotNull();
    assertThat(streams[2]).isNull();
    boolean unusedResult =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);

    // Audio track (selected) returns samples.
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
    // Text track (unselected) returns samples because audio, text, and metadata tracks are always
    // loaded.
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 2, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 2, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
    // Video track (unselected) returns no samples (or at most in-flight samples from before track
    // selection).
    assertThat(readProgressiveStreamUntilEndOfStream(mediaPeriod, /* trackIndex= */ 0, buffer))
        .isAtMost(1);
    mediaPeriod.release();
  }

  @Test
  public void readData_unselectedAudioAndTextTracks_returnsSamples() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_with_vobsub.mp4"));
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    assertThat(trackGroups.length).isEqualTo(3);
    assertThat(trackGroups.get(0).type).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(trackGroups.get(1).type).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(trackGroups.get(2).type).isEqualTo(C.TRACK_TYPE_TEXT);
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    assertThat(streams[0]).isNotNull();
    assertThat(streams[1]).isNull();
    assertThat(streams[2]).isNull();
    boolean unusedResult =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);

    // Video track (selected) returns samples.
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 0, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 0, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
    // Audio track (unselected) returns samples because audio tracks are always loaded.
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
    // Text track (unselected) returns samples because text tracks are always loaded.
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 2, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 2, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_disablingAllTracksAfterFatalError_clearsFatalError() throws Exception {
    FatalErrorDataSource dataSource =
        new FatalErrorDataSource(new AssetDataSource(ApplicationProvider.getApplicationContext()));
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy());

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);

    // Select a track so continueLoading starts sample loading.
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    // Wait until initial loading is complete before testing fatal error behavior.
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    // Reset track selection when idle so continueLoading can start a fresh load.
    Arrays.fill(selections, null);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    dataSource.setThrowErrorAfterPrepare(true);
    unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      try {
        mediaPeriod.maybeThrowPrepareError();
        return false;
      } catch (IOException e) {
        return true;
      }
    });
    assertThrows(ParserException.class, mediaPeriod::maybeThrowPrepareError);
    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isFalse();

    // Disabling all tracks clears the fatal error state on the loader.
    Arrays.fill(selections, null);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    mediaPeriod.maybeThrowPrepareError();
    dataSource.setThrowErrorAfterPrepare(false);
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isTrue();
    mediaPeriod.release();
  }

  @Test
  public void seekToUs_afterFatalError_clearsFatalError() throws Exception {
    FatalErrorDataSource dataSource =
        new FatalErrorDataSource(new AssetDataSource(ApplicationProvider.getApplicationContext()));
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy());

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);

    // Select a track so continueLoading starts sample loading.
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    // Wait until initial loading is complete before testing fatal error behavior.
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    // Reset track selection when idle so continueLoading can start a fresh load.
    Arrays.fill(selections, null);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    dataSource.setThrowErrorAfterPrepare(true);
    unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      try {
        mediaPeriod.maybeThrowPrepareError();
        return false;
      } catch (IOException e) {
        return true;
      }
    });
    assertThrows(ParserException.class, mediaPeriod::maybeThrowPrepareError);
    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isFalse();

    // Seeking outside the buffer clears the fatal error state on the loader.
    long unusedSeek = mediaPeriod.seekToUs(1000);
    mediaPeriod.maybeThrowPrepareError();
    dataSource.setThrowErrorAfterPrepare(false);

    assertThat(
            mediaPeriod.continueLoading(
                new LoadingInfo.Builder().setPlaybackPositionUs(1000).build()))
        .isTrue();
    mediaPeriod.release();
  }

  @Test
  public void seekToUs_outsideBufferAndFirstOpenFails_retriesLoadFromSeekPosition()
      throws Exception {
    List<Long> openPositions = new CopyOnWriteArrayList<>();
    AtomicBoolean failNextOpen = new AtomicBoolean();
    DataSource dataSource =
        new ResolvingDataSource(
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            dataSpec -> {
              openPositions.add(dataSpec.position);
              if (failNextOpen.compareAndSet(true, false)) {
                throw new IOException("Test open failure");
              }
              return dataSpec;
            });
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy() {
              @Override
              public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
                return 0; // Retry immediately
              }
            });
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 0);
    // Load the whole stream, then read and discard all samples so that the seek below can't be
    // handled within the buffer and requires a new load.
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int unusedSampleCount =
        readProgressiveStreamUntilEndOfStream(mediaPeriod, /* trackIndex= */ 0, buffer);
    mediaPeriod.discardBuffer(/* positionUs= */ Long.MAX_VALUE, /* toKeyframe= */ false);

    // Fail the first open after the seek.
    failNextOpen.set(true);
    long unusedSeekPosition = mediaPeriod.seekToUs(/* positionUs= */ 500_000);
    unusedLoad =
        mediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(500_000).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    // The initial load starts at the beginning of the stream and the load after the seek starts at
    // the seek point. The retry after the failed open must start from the same seek point, rather
    // than from the position at which the initial load stopped.
    assertThat(openPositions).hasSize(3);
    long seekPointPosition = openPositions.get(1);
    assertThat(seekPointPosition).isGreaterThan(0);
    assertThat(openPositions).containsExactly(0L, seekPointPosition, seekPointPosition).inOrder();
    mediaPeriod.release();
  }

  @Test
  public void
      continueLoading_openFailsAfterExtractorRequestedSeek_retriesLoadFromRequestedPosition()
          throws Exception {
    List<Long> openPositions = new CopyOnWriteArrayList<>();
    AtomicBoolean failNextOpen = new AtomicBoolean();
    DataSource dataSource =
        new ResolvingDataSource(
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            dataSpec -> {
              openPositions.add(dataSpec.position);
              if (failNextOpen.compareAndSet(true, false)) {
                throw new IOException("Test open failure");
              }
              return dataSpec;
            });
    long seekPosition = 5000;
    AtomicInteger initCount = new AtomicInteger();
    AtomicInteger readCount = new AtomicInteger();
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            currentInputPosition = position;
            if (initCount.incrementAndGet() == 1) {
              output
                  .track(0, C.TRACK_TYPE_VIDEO)
                  .format(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
              output.endTracks();
              output.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
            }
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1) {
              // Request a seek after reading some data, and fail the open at the seek position.
              currentInputPosition = 100;
              positionHolder.position = seekPosition;
              failNextOpen.set(true);
              return Extractor.RESULT_SEEK;
            }
            return Extractor.RESULT_END_OF_INPUT;
          }
        };

    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy() {
              @Override
              public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
                return 0; // Retry immediately
              }
            },
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 0);

    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> readCount.get() == 2 && !mediaPeriod.isLoading());

    // The retry after the failed open must start from the position requested by the extractor,
    // rather than from the extractor's input position before the seek.
    assertThat(openPositions).containsExactly(0L, seekPosition, seekPosition).inOrder();
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_disablingAllTracksWhenIdle_resetsLoadingFinished() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);

    // Select a track so continueLoading starts sample loading.
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    // When idle (loading finished), continueLoading returns false.
    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isFalse();

    // Disabling all tracks when idle resets loadingFinished.
    Arrays.fill(selections, null);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isTrue();
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_disablingAllTracksWhenLoading_cancelsLoading() throws Exception {
    ConditionVariable blockLoadingCondition = new ConditionVariable();
    ConditionVariable loadingStartedCondition = new ConditionVariable();
    blockLoadingCondition.open();
    AssetDataSource assetDataSource =
        new AssetDataSource(ApplicationProvider.getApplicationContext());
    DataSource dataSource =
        new DataSource() {
          @Override
          public void addTransferListener(TransferListener transferListener) {
            assetDataSource.addTransferListener(transferListener);
          }

          @Override
          public long open(DataSpec dataSpec) throws IOException {
            return assetDataSource.open(dataSpec);
          }

          @Override
          public int read(byte[] buffer, int offset, int length) throws IOException {
            loadingStartedCondition.open();
            blockLoadingCondition.blockUninterruptible();
            return assetDataSource.read(buffer, offset, length);
          }

          @Override
          public @Nullable Uri getUri() {
            return assetDataSource.getUri();
          }

          @Override
          public Map<String, List<String>> getResponseHeaders() {
            return assetDataSource.getResponseHeaders();
          }

          @Override
          public void close() throws IOException {
            assetDataSource.close();
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy());
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[1] =
        new FakeTrackSelection(trackGroups.get(1), new int[] {0}, /* selectedIndex= */ 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    blockLoadingCondition.close();
    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isTrue();
    loadingStartedCondition.block();
    assertThat(mediaPeriod.isLoading()).isTrue();

    // Disabling all tracks while loading starts canceling.
    Arrays.fill(selections, null);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isFalse();

    blockLoadingCondition.open();
    runMainLooperUntil(() -> !mediaPeriod.isLoading());
    selections[1] =
        new FakeTrackSelection(trackGroups.get(1), new int[] {0}, /* selectedIndex= */ 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isTrue();
    mediaPeriod.release();
  }

  @Test
  public void getTrackGroups_multipleTracks_setsExpectedPrimaryTrackGroupId() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();

    assertThat(trackGroups.length).isEqualTo(2);
    assertThat(trackGroups.get(0).type).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(trackGroups.get(1).type).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(trackGroups.get(0).getFormat(0).primaryTrackGroupId).isNull();
    assertThat(trackGroups.get(1).getFormat(0).primaryTrackGroupId)
        .isEqualTo(trackGroups.get(0).id);

    mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/h265_with_metadata_track.mp4"));
    trackGroups = mediaPeriod.getTrackGroups();

    assertThat(trackGroups.length).isEqualTo(3);
    assertThat(trackGroups.get(0).type).isEqualTo(C.TRACK_TYPE_METADATA);
    assertThat(trackGroups.get(1).type).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(trackGroups.get(2).type).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(trackGroups.get(0).getFormat(0).primaryTrackGroupId)
        .isEqualTo(trackGroups.get(2).id);
    assertThat(trackGroups.get(1).getFormat(0).primaryTrackGroupId)
        .isEqualTo(trackGroups.get(2).id);
    assertThat(trackGroups.get(2).getFormat(0).primaryTrackGroupId).isNull();

    mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_with_vobsub.mp4"));
    trackGroups = mediaPeriod.getTrackGroups();

    assertThat(trackGroups.length).isEqualTo(3);
    assertThat(trackGroups.get(0).type).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(trackGroups.get(1).type).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(trackGroups.get(2).type).isEqualTo(C.TRACK_TYPE_TEXT);
    assertThat(trackGroups.get(0).getFormat(0).primaryTrackGroupId).isNull();
    assertThat(trackGroups.get(1).getFormat(0).primaryTrackGroupId)
        .isEqualTo(trackGroups.get(0).id);
    assertThat(trackGroups.get(2).getFormat(0).primaryTrackGroupId)
        .isEqualTo(trackGroups.get(0).id);

    mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/ts/sample_with_id3.adts"));
    trackGroups = mediaPeriod.getTrackGroups();

    assertThat(trackGroups.length).isEqualTo(2);
    assertThat(trackGroups.get(0).type).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(trackGroups.get(1).type).isEqualTo(C.TRACK_TYPE_METADATA);
    assertThat(trackGroups.get(0).getFormat(0).primaryTrackGroupId).isNull();
    assertThat(trackGroups.get(1).getFormat(0).primaryTrackGroupId)
        .isEqualTo(trackGroups.get(0).id);
  }

  @Test
  public void selectTracks_joiningStreamWithPrerollSamples_doesNotIncurExtraDiscontinuity()
      throws Exception {
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            // Provide custom non-sync formats and a SeekMap whose first seek point precedes 0 to
            // indicate pre-roll samples.
            output
                .track(0, C.TRACK_TYPE_AUDIO)
                .format(
                    new Format.Builder()
                        .setSampleMimeType(MimeTypes.AUDIO_AAC)
                        .setCodecs("mp4a.40.42")
                        .build());
            output
                .track(1, C.TRACK_TYPE_VIDEO)
                .format(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
            output.endTracks();
            output.seekMap(
                new SeekMap() {
                  @Override
                  public boolean isSeekable() {
                    return true;
                  }

                  @Override
                  public long getDurationUs() {
                    return C.TIME_UNSET;
                  }

                  @Override
                  public SeekPoints getSeekPoints(long timeUs) {
                    return new SeekPoints(new SeekPoint(/* timeUs= */ -100_000, /* position= */ 0));
                  }
                });
          }
        };

    // Create the period using the custom extractor.
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];

    // 1. Initially select only the audio track (track 0).
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            /* mayRetainStreamFlags= */ new boolean[2],
            streams,
            /* streamResetFlags= */ new boolean[2],
            /* positionUs= */ 0);

    // Verify initial discontinuity and stream preroll flag for first track selection.
    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
    assertThat(mediaPeriod.readDiscontinuity()).isEqualTo(0);

    // 2. Simulate seeking to a non-zero position.
    long seekPositionUs = 5 * C.MICROS_PER_SECOND;
    unused = mediaPeriod.seekToUs(seekPositionUs);

    // 3. Join the video stream (track 1) at the non-zero position.
    selections[1] = new FakeTrackSelection(trackGroups.get(1), 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            /* mayRetainStreamFlags= */ new boolean[2],
            streams,
            /* streamResetFlags= */ new boolean[2],
            /* positionUs= */ seekPositionUs);

    // Verify no extra discontinuity when selecting the second stream, while the joined stream
    // reports its own preroll flag.
    assertThat(streams[1].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
    assertThat(mediaPeriod.readDiscontinuity()).isEqualTo(C.TIME_UNSET);

    mediaPeriod.release();
  }

  @Test
  public void selectTracks_mp4WithEditListPreroll_reportsPrerollForVideoAndZeroForSyncAudio()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_edit_list.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);
    selections[1] = new FakeTrackSelection(trackGroups.get(1), 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 0);

    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
    assertThat(streams[1].getFlags()).isEqualTo(0);
    assertThat(mediaPeriod.readDiscontinuity()).isEqualTo(0);
    mediaPeriod.release();
  }

  @Test
  public void setUsesStreamPrerollFlags_afterSelectTracks_clearsInitialDiscontinuity()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_edit_list.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);
    selections[1] = new FakeTrackSelection(trackGroups.get(1), 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 0);

    mediaPeriod.setUsesStreamPrerollFlags();

    assertThat(mediaPeriod.supportsStreamPrerollFlags()).isTrue();
    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
    assertThat(streams[1].getFlags()).isEqualTo(0);
    assertThat(mediaPeriod.readDiscontinuity()).isEqualTo(C.TIME_UNSET);
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_withHagcTrack_createsMergingMetadataSampleStream() throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_with_it35_track.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    SampleStream[] streams = new SampleStream[trackGroups.length];
    // Select the video track (which is track 0 in sample_with_it35_track.mp4)
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 0);

    assertThat(streams[0]).isInstanceOf(MergingMetadataSampleStream.class);
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_withHagcTrackWithoutTrackReference_doesNotCreateMergingSampleStream()
      throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    byte[] hagcCsd = new byte[] {(byte) 0xB5, 0x00, (byte) 0x90, 0x00, 0x01};
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            output
                .track(1, C.TRACK_TYPE_VIDEO)
                .format(
                    new Format.Builder().setId(1).setSampleMimeType(MimeTypes.VIDEO_H265).build());
            output
                .track(2, C.TRACK_TYPE_METADATA)
                .format(
                    new Format.Builder()
                        .setId(2)
                        .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
                        .setInitializationData(ImmutableList.of(hagcCsd))
                        .build());
            output.endTracks();
            output.seekMap(new SeekMap.Unseekable(C.TIME_UNSET));
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 0);

    assertThat(streams[0]).isNotInstanceOf(MergingMetadataSampleStream.class);
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_withMultipleVideoAndHagcTracks_pairsMatchingTrackReference()
      throws Exception {
    assumeTrue("Skipping HAGC test on SDK < 37", SDK_INT >= 37);
    byte[] hagcCsd = new byte[] {(byte) 0xB5, 0x00, (byte) 0x90, 0x00, 0x01};
    byte[] video2Sample = new byte[] {0x01, 0x02};
    byte[] hagcForVideo1Sample = new byte[] {0x11};
    byte[] hagcForVideo2Sample = new byte[] {0x22};
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            output
                .track(1, C.TRACK_TYPE_VIDEO)
                .format(
                    new Format.Builder().setId(1).setSampleMimeType(MimeTypes.VIDEO_H265).build());
            TrackOutput video2Output = output.track(2, C.TRACK_TYPE_VIDEO);
            video2Output.format(
                new Format.Builder().setId(2).setSampleMimeType(MimeTypes.VIDEO_H265).build());
            TrackOutput hagc1Output = output.track(3, C.TRACK_TYPE_METADATA);
            hagc1Output.format(
                new Format.Builder()
                    .setId(3)
                    .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
                    .setInitializationData(ImmutableList.of(hagcCsd))
                    .setMetadata(
                        new Metadata(
                            new Mp4TrackReferenceData(Mp4Box.TYPE_rndr, ImmutableList.of(1))))
                    .build());
            TrackOutput hagc2Output = output.track(4, C.TRACK_TYPE_METADATA);
            hagc2Output.format(
                new Format.Builder()
                    .setId(4)
                    .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
                    .setInitializationData(ImmutableList.of(hagcCsd))
                    .setMetadata(
                        new Metadata(
                            new Mp4TrackReferenceData(Mp4Box.TYPE_cdsc, ImmutableList.of(2))))
                    .build());
            output.endTracks();
            output.seekMap(new SeekMap.Unseekable(C.TIME_UNSET));

            video2Output.sampleData(new ParsableByteArray(video2Sample), video2Sample.length);
            video2Output.sampleMetadata(
                /* timeUs= */ 0,
                C.BUFFER_FLAG_KEY_FRAME,
                video2Sample.length,
                /* offset= */ 0,
                null);
            hagc1Output.sampleData(
                new ParsableByteArray(hagcForVideo1Sample), hagcForVideo1Sample.length);
            hagc1Output.sampleMetadata(
                /* timeUs= */ 0,
                C.BUFFER_FLAG_KEY_FRAME,
                hagcForVideo1Sample.length,
                /* offset= */ 0,
                null);
            hagc2Output.sampleData(
                new ParsableByteArray(hagcForVideo2Sample), hagcForVideo2Sample.length);
            hagc2Output.sampleMetadata(
                /* timeUs= */ 0,
                C.BUFFER_FLAG_KEY_FRAME,
                hagcForVideo2Sample.length,
                /* offset= */ 0,
                null);
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    // Select the second video track (track index 1, MP4 track ID 2).
    selections[1] = new FakeTrackSelection(trackGroups.get(1), 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 0);
    boolean unusedResult =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);

    assertThat(streams[1]).isInstanceOf(MergingMetadataSampleStream.class);
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    assertThat(streams[1].readData(formatHolder, buffer, /* readFlags= */ 0))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(streams[1].readData(formatHolder, buffer, /* readFlags= */ 0))
        .isEqualTo(C.RESULT_BUFFER_READ);
    buffer.flip();
    assertThat(buffer.hasSupplementalData()).isTrue();
    byte[] supplementalBytes = new byte[buffer.supplementalData.remaining()];
    buffer.supplementalData.get(supplementalBytes);
    assertThat(supplementalBytes)
        .isEqualTo(new byte[] {(byte) 0xB5, 0x00, (byte) 0x90, 0x00, 0x01, 0x22});
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_midGopPositionOnVideoTrack_returnsFlagHasPreroll() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    // Select video track (track 0).
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 500_000);

    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);
    mediaPeriod.release();
  }

  @Test
  public void selectTracks_onSyncAudioTrack_returnsZero() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    // Select audio track (track 1), which has AAC sync samples.
    selections[1] = new FakeTrackSelection(trackGroups.get(1), 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 500_000);

    // Sync audio discards samples before start time and never delivers preroll.
    assertThat(streams[1].getFlags()).isEqualTo(0);
    mediaPeriod.release();
  }

  @Test
  public void requestSampleAvailableNotification_emptyQueue_notifiesOnWrite() throws Exception {
    AtomicReference<TrackOutput> trackOutputRef = new AtomicReference<>();
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            createMetadataTrackExtractor(trackOutputRef),
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);
    SampleStream stream = selectFirstTrackAndReadFormat(mediaPeriod);
    SampleStream.Listener listener = mock(SampleStream.Listener.class);

    boolean registered = stream.requestSampleAvailableNotification(listener);
    trackOutputRef.get().sampleData(new ParsableByteArray(new byte[] {1}), /* length= */ 1);
    trackOutputRef
        .get()
        .sampleMetadata(
            /* timeUs= */ 100_000L,
            C.BUFFER_FLAG_KEY_FRAME,
            /* size= */ 1,
            /* offset= */ 0,
            /* cryptoData= */ null);

    assertThat(registered).isTrue();
    verify(listener).onSampleAvailable();
    mediaPeriod.release();
  }

  @Test
  public void requestSampleAvailableNotification_loadingFinished_returnsFalse() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            createMetadataTrackExtractor(/* trackOutputRef= */ null),
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);
    SampleStream stream = selectFirstTrackAndReadFormat(mediaPeriod);
    boolean unusedContinue =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);

    boolean registered = stream.requestSampleAvailableNotification(() -> {});

    assertThat(registered).isFalse();
    mediaPeriod.release();
  }

  private static ProgressiveMediaExtractor createMetadataTrackExtractor(
      @Nullable AtomicReference<TrackOutput> trackOutputRef) {
    Format format = new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_ID3).build();
    return new FakeProgressiveMediaExtractor() {
      @Override
      public void init(
          DataReader dataReader,
          Uri uri,
          Map<String, List<String>> responseHeaders,
          long position,
          long length,
          ExtractorOutput output) {
        TrackOutput trackOutput = output.track(/* id= */ 0, C.TRACK_TYPE_METADATA);
        trackOutput.format(format);
        if (trackOutputRef != null) {
          trackOutputRef.set(trackOutput);
        }
        output.endTracks();
        output.seekMap(new SeekMap.Unseekable(C.TIME_UNSET));
      }
    };
  }

  private static SampleStream selectFirstTrackAndReadFormat(ProgressiveMediaPeriod mediaPeriod) {
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections =
        new ExoTrackSelection[] {
          new FakeTrackSelection(trackGroups.get(0), /* selectedIndex= */ 0)
        };
    @Nullable SampleStream[] streams = new SampleStream[1];
    long unused =
        mediaPeriod.selectTracks(
            selections, new boolean[1], streams, new boolean[1], /* positionUs= */ 0);
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int unusedFormatResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    return streams[0];
  }

  @Test
  public void selectTracks_withSeekMap_keyframeMatchesSeekPosition_returnsZero() throws Exception {
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            output
                .track(0, C.TRACK_TYPE_VIDEO)
                .format(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
            output.endTracks();
            // SeekMap with keyframes at 0 and 1_000_000 Us.
            output.seekMap(
                new SeekMap() {
                  @Override
                  public boolean isSeekable() {
                    return true;
                  }

                  @Override
                  public long getDurationUs() {
                    return 2_000_000;
                  }

                  @Override
                  public SeekPoints getSeekPoints(long timeUs) {
                    SeekPoint seekPoint =
                        timeUs >= 1_000_000 ? new SeekPoint(1_000_000, 100) : new SeekPoint(0, 0);
                    return new SeekPoints(seekPoint);
                  }
                });
          }
        };

    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 1_000_000);

    // Exact keyframe (1_000_000) results in seek point at 1_000_000 == 1_000_000 -> no preroll.
    assertThat(streams[0].getFlags()).isEqualTo(0);

    mediaPeriod.release();
  }

  @Test
  public void selectTracks_withTrackAwareSeekMap_reportsPrerollForTrack() throws Exception {
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            output
                .track(0, C.TRACK_TYPE_VIDEO)
                .format(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
            output.endTracks();
            output.seekMap(
                new TrackAwareSeekMap() {
                  @Override
                  public boolean isSeekable() {
                    return true;
                  }

                  @Override
                  public boolean isSeekable(int trackId) {
                    return trackId == 0;
                  }

                  @Override
                  public long getDurationUs() {
                    return 2_000_000;
                  }

                  @Override
                  public SeekPoints getSeekPoints(long timeUs) {
                    return new SeekPoints(new SeekPoint(0, 0));
                  }

                  @Override
                  public SeekPoints getSeekPoints(long timeUs, int trackId) {
                    SeekPoint seekPoint =
                        timeUs >= 1_000_000 ? new SeekPoint(1_000_000, 100) : new SeekPoint(0, 0);
                    return new SeekPoints(seekPoint);
                  }
                });
          }
        };

    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 500_000);

    // Mid-GOP (500_000) results in seek point at 0 < 500_000 -> preroll.
    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);

    mediaPeriod.release();
  }

  @Test
  public void selectTracks_toNegativePosition_evaluatesPrerollFromSeekMap() throws Exception {
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            output
                .track(0, C.TRACK_TYPE_VIDEO)
                .format(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
            output.endTracks();
            // SeekMap with keyframes at -1_000_000 and -500_000 Us.
            output.seekMap(
                new SeekMap() {
                  @Override
                  public boolean isSeekable() {
                    return true;
                  }

                  @Override
                  public long getDurationUs() {
                    return 2_000_000;
                  }

                  @Override
                  public SeekPoints getSeekPoints(long timeUs) {
                    SeekPoint seekPoint =
                        timeUs >= -500_000
                            ? new SeekPoint(-500_000, 100)
                            : new SeekPoint(-1_000_000, 0);
                    return new SeekPoints(seekPoint);
                  }
                });
          }
        };

    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    selections[0] = new FakeTrackSelection(trackGroups.get(0), 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ -250_000);

    // Position -250_000 results in seek point at -500_000 < -250_000 -> preroll.
    assertThat(streams[0].getFlags()).isEqualTo(SampleStream.FLAG_HAS_PREROLL);

    mediaPeriod.release();
  }

  @Test
  public void selectTracks_switchingToTrackOfSameType_retainsBuffer() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_ac3_aac.mp4"));
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    assertThat(trackGroups.length).isEqualTo(2);
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedResult =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);

    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 0, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 0, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();

    selections[0] = null;
    selections[1] =
        new FakeTrackSelection(trackGroups.get(1), new int[] {0}, /* selectedIndex= */ 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[] {true, false},
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_FORMAT_READ);
    assertThat(readProgressiveStream(mediaPeriod, /* trackIndex= */ 1, buffer))
        .isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isFalse();
    mediaPeriod.release();
  }

  private static @SampleStream.ReadDataResult int readProgressiveStream(
      ProgressiveMediaPeriod mediaPeriod, int trackIndex, DecoderInputBuffer buffer) {
    return mediaPeriod.readData(trackIndex, new FormatHolder(), buffer, /* readFlags= */ 0);
  }

  private static int readProgressiveStreamUntilEndOfStream(
      ProgressiveMediaPeriod mediaPeriod, int trackIndex, DecoderInputBuffer buffer) {
    int readResult;
    int sampleCount = 0;
    do {
      readResult = readProgressiveStream(mediaPeriod, trackIndex, buffer);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        sampleCount++;
      }
    } while (readResult != C.RESULT_BUFFER_READ || !buffer.isEndOfStream());
    return sampleCount;
  }

  /** Selects only the track at {@code trackIndex} from position zero, discarding the streams. */
  private static void selectOnlyTrack(ProgressiveMediaPeriod mediaPeriod, int trackIndex) {
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    selections[trackIndex] =
        new FakeTrackSelection(trackGroups.get(trackIndex), /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            new boolean[trackGroups.length],
            /* positionUs= */ 0);
  }

  private static ProgressiveMediaPeriod createMediaPeriod(
      ProgressiveMediaExtractor extractor,
      long imageDurationUs,
      @Nullable Executor executor,
      @Nullable Consumer<Executor> executorReleased)
      throws TimeoutException {
    return createMediaPeriod(
        Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
        extractor,
        imageDurationUs,
        executor,
        executorReleased);
  }

  private static ProgressiveMediaPeriod createMediaPeriod(Uri uri) throws TimeoutException {
    return createMediaPeriod(
        uri,
        new AssetDataSource(ApplicationProvider.getApplicationContext()),
        new DefaultLoadErrorHandlingPolicy());
  }

  private static ProgressiveMediaPeriod createMediaPeriod(
      Uri uri,
      ProgressiveMediaExtractor extractor,
      long imageDurationUs,
      @Nullable Executor executor,
      @Nullable Consumer<Executor> executorReleased)
      throws TimeoutException {
    return createMediaPeriod(
        uri,
        new AssetDataSource(ApplicationProvider.getApplicationContext()),
        new DefaultLoadErrorHandlingPolicy(),
        extractor,
        imageDurationUs,
        executor,
        executorReleased);
  }

  private static ProgressiveMediaPeriod createMediaPeriod(
      Uri uri, DataSource dataSource, LoadErrorHandlingPolicy loadErrorHandlingPolicy)
      throws TimeoutException {
    return createMediaPeriod(
        uri,
        dataSource,
        loadErrorHandlingPolicy,
        new BundledExtractorsAdapter(new DefaultExtractorsFactory()),
        /* imageDurationUs= */ C.TIME_UNSET,
        /* executor= */ null,
        /* executorReleased= */ null);
  }

  private static ProgressiveMediaPeriod createMediaPeriod(Uri uri, MediaPeriod.Callback callback)
      throws TimeoutException {
    return createMediaPeriod(
        uri,
        new AssetDataSource(ApplicationProvider.getApplicationContext()),
        new DefaultLoadErrorHandlingPolicy(),
        new BundledExtractorsAdapter(new DefaultExtractorsFactory()),
        /* imageDurationUs= */ C.TIME_UNSET,
        /* executor= */ null,
        /* executorReleased= */ null,
        callback);
  }

  private static ProgressiveMediaPeriod createMediaPeriod(
      Uri uri,
      DataSource dataSource,
      LoadErrorHandlingPolicy loadErrorHandlingPolicy,
      ProgressiveMediaExtractor extractor,
      long imageDurationUs,
      @Nullable Executor executor,
      @Nullable Consumer<Executor> executorReleased)
      throws TimeoutException {
    return createMediaPeriod(
        uri,
        dataSource,
        loadErrorHandlingPolicy,
        extractor,
        imageDurationUs,
        executor,
        executorReleased,
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {}

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            source.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
          }
        });
  }

  private static ProgressiveMediaPeriod createMediaPeriod(
      Uri uri,
      DataSource dataSource,
      LoadErrorHandlingPolicy loadErrorHandlingPolicy,
      ProgressiveMediaExtractor extractor,
      long imageDurationUs,
      @Nullable Executor executor,
      @Nullable Consumer<Executor> executorReleased,
      MediaPeriod.Callback callback)
      throws TimeoutException {
    AtomicBoolean sourceInfoRefreshCalled = new AtomicBoolean(false);
    ProgressiveMediaPeriod.Listener sourceInfoRefreshListener =
        (durationUs, seekMap, isLive) -> sourceInfoRefreshCalled.set(true);
    MediaPeriodId mediaPeriodId = new MediaPeriodId(/* periodUid= */ new Object());
    ProgressiveMediaPeriod mediaPeriod =
        new ProgressiveMediaPeriod(
            uri,
            dataSource,
            extractor,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher()
                .withParameters(/* windowIndex= */ 0, mediaPeriodId),
            loadErrorHandlingPolicy,
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(/* windowIndex= */ 0, mediaPeriodId),
            sourceInfoRefreshListener,
            new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            /* customCacheKey= */ null,
            ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES,
            /* loadOnlySelectedTracks= */ true,
            /* singleTrackId= */ 0,
            /* singleTrackFormat= */ null,
            imageDurationUs,
            executor != null ? ReleasableExecutor.from(executor, executorReleased) : null);

    AtomicBoolean prepareCallbackCalled = new AtomicBoolean(false);
    AtomicBoolean sourceInfoRefreshCalledBeforeOnPrepared = new AtomicBoolean(false);
    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod mediaPeriod) {
            sourceInfoRefreshCalledBeforeOnPrepared.set(sourceInfoRefreshCalled.get());
            prepareCallbackCalled.set(true);
            callback.onPrepared(mediaPeriod);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            callback.onContinueLoadingRequested(source);
          }
        },
        /* positionUs= */ 0);
    runMainLooperUntil(prepareCallbackCalled::get);

    assertThat(sourceInfoRefreshCalledBeforeOnPrepared.get()).isTrue();
    return mediaPeriod;
  }

  private static void testExtractorsUpdatesSourceInfoBeforeOnPreparedCallback(
      ProgressiveMediaExtractor extractor, long imageDurationUs) throws TimeoutException {
    testExtractorsUpdatesSourceInfoBeforeOnPreparedCallback(
        extractor, imageDurationUs, /* executor= */ null, /* executorReleased= */ null);
  }

  private static void testExtractorsUpdatesSourceInfoBeforeOnPreparedCallback(
      ProgressiveMediaExtractor extractor,
      long imageDurationUs,
      @Nullable Executor executor,
      @Nullable Consumer<Executor> executorReleased)
      throws TimeoutException {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(extractor, imageDurationUs, executor, executorReleased);
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_beforePreparation_setsEndPositionAndReturnsEarly() throws Exception {
    MediaPeriodId mediaPeriodId = new MediaPeriodId(/* periodUid= */ new Object());
    ProgressiveMediaPeriod mediaPeriod =
        new ProgressiveMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            new BundledExtractorsAdapter(new DefaultExtractorsFactory()),
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher()
                .withParameters(/* windowIndex= */ 0, mediaPeriodId),
            new DefaultLoadErrorHandlingPolicy(),
            new MediaSourceEventListener.EventDispatcher()
                .withParameters(/* windowIndex= */ 0, mediaPeriodId),
            /* listener= */ null,
            new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            /* customCacheKey= */ null,
            ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES,
            /* loadOnlySelectedTracks= */ true,
            /* singleTrackId= */ 0,
            /* singleTrackFormat= */ null,
            /* singleSampleDurationUs= */ C.TIME_UNSET,
            /* downloadExecutor= */ null);

    long resultEndPositionUs = mediaPeriod.setEndPositionUs(500_000);

    assertThat(resultEndPositionUs).isEqualTo(500_000);
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_loweredMidPlayback_discardsUpstreamBuffers() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    long unusedEndPosition = mediaPeriod.setEndPositionUs(300_000);

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isAtMost(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_loweredWhileLoading_defersUpstreamDiscardUntilLoadCanceled()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    assertThat(mediaPeriod.isLoading()).isTrue();

    long unusedEndPosition = mediaPeriod.setEndPositionUs(300_000);
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    assertThat(mediaPeriod.isLoading()).isFalse();
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isAtMost(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_beforeTrackSelection_doesNotPreventLoadingWhenTracksSelectedLater()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];

    // Set end position when prepared but enabledTrackCount == 0.
    long unusedEndPosition = mediaPeriod.setEndPositionUs(300_000);

    // Later select a track and start loading.
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isTrue();
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isAtMost(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_afterFatalError_doesNotClearFatalError() throws Exception {
    FatalErrorDataSource dataSource =
        new FatalErrorDataSource(new AssetDataSource(ApplicationProvider.getApplicationContext()));
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy());

    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    // Reset track selection when idle so continueLoading can start a fresh load.
    Arrays.fill(selections, null);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    dataSource.setThrowErrorAfterPrepare(true);
    unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      try {
        mediaPeriod.maybeThrowPrepareError();
        return false;
      } catch (IOException e) {
        return true;
      }
    });
    assertThrows(ParserException.class, mediaPeriod::maybeThrowPrepareError);
    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isFalse();

    // Setting end position while in fatal error should NOT transition to CLIPPED_FINISHED.
    long unusedEnd = mediaPeriod.setEndPositionUs(300_000);
    assertThat(
            mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build()))
        .isFalse();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_onlyNonAvTrackSelected_loadsUntilEndPosition() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample_with_vobsub.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    // Verify sample_with_vobsub.mp4 has Video, Audio, and Text tracks.
    assertThat(trackGroups.get(0).type).isEqualTo(C.TRACK_TYPE_VIDEO);
    assertThat(trackGroups.get(1).type).isEqualTo(C.TRACK_TYPE_AUDIO);
    assertThat(trackGroups.get(2).type).isEqualTo(C.TRACK_TYPE_TEXT);

    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    // Select ONLY the text track (index 2).
    selections[2] =
        new FakeTrackSelection(trackGroups.get(2), new int[] {0}, /* selectedIndex= */ 0);

    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    assertThat(streams[2]).isNotNull();

    // Clip at 300ms. Since only a non-AV track is selected, it must NOT immediately assume the
    // end position is reached, and should load until 300ms.
    long unusedEnd = mediaPeriod.setEndPositionUs(300_000);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return !mediaPeriod.isLoading();
    });

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[2].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[2].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isAtMost(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_reducedTwice_discardsUpstreamBuffersToLatestEndPosition()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    // Reduce end position first to 600ms, then further to 300ms.
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(600_000);
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(300_000);

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isAtMost(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_extendedAfterFinished_calculatesMinAvResumePositionAndResumes()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    // Extend end position after loading finished at 300_000us.
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(600_000);
    boolean unusedLoad2 =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isGreaterThan(300_000);
    assertThat(lastReadTimeUs).isAtMost(600_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_extendedWhileCancelingForClipping_resumesLoadingToNewEnd()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    assertThat(mediaPeriod.isLoading()).isTrue();

    // Lower end position while loading to trigger cancellation for clipping.
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);
    // Extend end position before cancellation completes.
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(600_000);

    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isGreaterThan(300_000);
    assertThat(lastReadTimeUs).isAtMost(600_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void
      setEndPositionUs_extendedAfterFinished_loadErrorDuringResumption_retriesFromFailurePosition()
          throws Exception {
    AtomicInteger openCount = new AtomicInteger();
    DataSource underlyingDataSource =
        new AssetDataSource(ApplicationProvider.getApplicationContext());
    DataSource dataSource =
        new DataSource() {
          @Override
          public void addTransferListener(TransferListener transferListener) {
            underlyingDataSource.addTransferListener(transferListener);
          }

          @Override
          public long open(DataSpec dataSpec) throws IOException {
            if (openCount.incrementAndGet() == 2) {
              throw new IOException("Simulated transient network error on resumption");
            }
            return underlyingDataSource.open(dataSpec);
          }

          @Override
          public int read(byte[] buffer, int offset, int length) throws IOException {
            return underlyingDataSource.read(buffer, offset, length);
          }

          @Override
          public Uri getUri() {
            return underlyingDataSource.getUri();
          }

          @Override
          public void close() throws IOException {
            underlyingDataSource.close();
          }
        };

    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount= */ 3) {
              @Override
              public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
                return 0; // Retry immediately
              }
            });
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(openCount.get()).isEqualTo(1);

    // Extend end position after loading finished at 300_000us.
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(600_000);
    boolean unusedLoad2 =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return openCount.get() >= 3 && mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    // Verified that openCount reached at least 3 (1 initial, 2 simulated failure, 3 retry success).
    assertThat(openCount.get()).isAtLeast(3);

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isGreaterThan(300_000);
    assertThat(lastReadTimeUs).isAtMost(600_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_extendedToEndOfSourceAfterFinished_resumesLoadingToEnd()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    // Extend end position to C.TIME_END_OF_SOURCE after loading finished at 300_000us.
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(C.TIME_END_OF_SOURCE);
    boolean unusedLoad2 =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE
          && !mediaPeriod.isLoading();
    });
    shadowOf(Looper.getMainLooper()).idle();

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isGreaterThan(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_extendedToEndOfSourceWhileCancelingForClipping_resumesLoadingToEnd()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    assertThat(mediaPeriod.isLoading()).isTrue();

    // Lower end position while loading to trigger cancellation for clipping.
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);
    // Extend end position to C.TIME_END_OF_SOURCE before cancellation completes.
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(C.TIME_END_OF_SOURCE);

    runMainLooperUntil(() -> !mediaPeriod.isLoading());

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isGreaterThan(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void seekToUs_beyondEndPositionUs_signalsEndOfStream() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    // Initial load up to 300ms.
    long unusedEndPosition = mediaPeriod.setEndPositionUs(300_000);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    // Seek to 500ms (beyond clip end of 300ms).
    long seekTimeUs = mediaPeriod.seekToUs(500_000);
    assertThat(seekTimeUs).isEqualTo(500_000);
    runMainLooperUntil(() -> {
      boolean unused2 =
          mediaPeriod.continueLoading(
              new LoadingInfo.Builder().setPlaybackPositionUs(500_000).build());
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 500_000);
      return !mediaPeriod.isLoading();
    });
    shadowOf(Looper.getMainLooper()).idle();
    assertThat(mediaPeriod.isLoading()).isFalse();

    // Verify stream signals EOS without stalling.
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    if (readResult == C.RESULT_FORMAT_READ) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    }
    while (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    }
    assertThat(readResult).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_reducedThenExtendedThenReduced_discardsToFinalEndPosition()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    assertThat(mediaPeriod.isLoading()).isTrue();

    // 1. Lower end position to 300ms while loading.
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);
    // 2. Extend end position to 600ms before cancellation finishes.
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(600_000);
    // 3. Reduce end position again to 450ms.
    long unusedEndPosition3 = mediaPeriod.setEndPositionUs(450_000);

    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return !mediaPeriod.isLoading();
    });
    shadowOf(Looper.getMainLooper()).idle();

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isAtMost(450_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void setEndPositionUs_extendedAfterNaturalEofReached_resumesLoading() throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    // Initial load until entire file reaches natural EOF (STATE_FINISHED).
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);
    shadowOf(Looper.getMainLooper()).idle();

    // Clip the stream at 300ms. State transitions FINISHED -> CLIPPED_FINISHED and discards
    // upstream buffers.
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);

    // Later extend the clip to 600ms. State transitions CLIPPED_FINISHED -> IDLE and loading
    // resumes.
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(600_000);
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return !mediaPeriod.isLoading();
    });
    shadowOf(Looper.getMainLooper()).idle();

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isGreaterThan(300_000);
    assertThat(lastReadTimeUs).isAtMost(600_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void seekToUs_toStreamStartWithPositiveFirstSampleTimestamp_seeksInsideBuffer()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[1] =
        new FakeTrackSelection(trackGroups.get(1), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);
    // Initial load until buffered.
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();
    // Read first sample to advance read index past 0.
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[1].readData(formatHolder, buffer, /* readFlags= */ 0);
    if (readResult == C.RESULT_FORMAT_READ) {
      buffer.clear();
      readResult = streams[1].readData(formatHolder, buffer, /* readFlags= */ 0);
    }
    assertThat(readResult).isEqualTo(C.RESULT_BUFFER_READ);
    long firstSampleTimeUs = buffer.timeUs;
    assertThat(firstSampleTimeUs).isGreaterThan(0);

    long seekTimeUs = mediaPeriod.seekToUs(0);

    assertThat(seekTimeUs).isEqualTo(0);
    // Verify in-buffer seek was successful and loading is not restarted.
    assertThat(mediaPeriod.isLoading()).isFalse();
    // Verify reading starts again from the first sample.
    buffer.clear();
    readResult = streams[1].readData(formatHolder, buffer, /* readFlags= */ 0);
    if (readResult == C.RESULT_FORMAT_READ) {
      buffer.clear();
      readResult = streams[1].readData(formatHolder, buffer, /* readFlags= */ 0);
    }
    assertThat(readResult).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.timeUs).isEqualTo(firstSampleTimeUs);
    mediaPeriod.release();
  }

  @Test
  public void onLoadCompleted_withEndPositionSet_immediatelyTransitionsToClippedFinished()
      throws Exception {
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(Uri.parse("asset://android_asset/media/mp4/sample.mp4"));
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    // Configure clip end at 300ms before load finishes.
    long unusedEndPosition = mediaPeriod.setEndPositionUs(300_000);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());

    // Run until the load completes without explicitly calling reevaluateBuffer.
    runMainLooperUntil(() -> !mediaPeriod.isLoading());
    shadowOf(Looper.getMainLooper()).idle();

    // Verify upstream buffers beyond 300ms were immediately discarded on load completion.
    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isAtMost(300_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void seekToUs_inIdleStateAfterClipExtension_seeksInsideBuffer() throws Exception {
    AtomicBoolean allowContinueLoading = new AtomicBoolean(true);
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            new MediaPeriod.Callback() {
              @Override
              public void onPrepared(MediaPeriod mediaPeriod) {}

              @Override
              public void onContinueLoadingRequested(MediaPeriod source) {
                if (allowContinueLoading.get()) {
                  source.continueLoading(
                      new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
                }
              }
            });
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections = new ExoTrackSelection[trackGroups.length];
    @Nullable SampleStream[] streams = new SampleStream[trackGroups.length];
    boolean[] streamResetFlags = new boolean[trackGroups.length];
    selections[0] =
        new FakeTrackSelection(trackGroups.get(0), new int[] {0}, /* selectedIndex= */ 0);
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[trackGroups.length],
            streams,
            streamResetFlags,
            /* positionUs= */ 0);

    // Initial load clipped at 300ms until loading finishes.
    long unusedEndPosition1 = mediaPeriod.setEndPositionUs(300_000);
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    // Extend end position to 600ms (transitions state to STATE_IDLE).
    allowContinueLoading.set(false);
    long unusedEndPosition2 = mediaPeriod.setEndPositionUs(600_000);
    assertThat(mediaPeriod.isLoading()).isFalse();

    // Seek to 0 while in STATE_IDLE.
    long seekTimeUs = mediaPeriod.seekToUs(0);
    assertThat(seekTimeUs).isEqualTo(0);
    // Verify in-buffer seek was successful and buffered samples were not discarded.
    assertThat(mediaPeriod.getBufferedPositionUs()).isAtLeast(300_000);
    assertThat(mediaPeriod.isLoading()).isFalse();

    // Continue loading to new end position and verify stream plays up to 600ms without losing
    // samples.
    allowContinueLoading.set(true);
    boolean unusedLoad2 =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> {
      mediaPeriod.reevaluateBuffer(/* positionUs= */ 0);
      return mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE;
    });
    shadowOf(Looper.getMainLooper()).idle();

    FormatHolder formatHolder = new FormatHolder();
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
    assertThat(readResult).isEqualTo(C.RESULT_FORMAT_READ);
    long lastReadTimeUs = C.TIME_UNSET;
    while (true) {
      buffer.clear();
      readResult = streams[0].readData(formatHolder, buffer, /* readFlags= */ 0);
      if (readResult == C.RESULT_BUFFER_READ && !buffer.isEndOfStream()) {
        lastReadTimeUs = buffer.timeUs;
      } else {
        break;
      }
    }
    assertThat(lastReadTimeUs).isGreaterThan(300_000);
    assertThat(lastReadTimeUs).isAtMost(600_000);
    assertThat(buffer.isEndOfStream()).isTrue();
    mediaPeriod.release();
  }

  @Test
  public void onLoadError_vod_returnsDontRetryFatalAndReportsCanceledWhenRetriesExhausted()
      throws Exception {
    MediaSourceEventListener.EventDispatcher eventDispatcher =
        new MediaSourceEventListener.EventDispatcher();
    List<Integer> dataTypes = new ArrayList<>();
    List<Boolean> wasCanceledEvents = new ArrayList<>();
    eventDispatcher.addEventListener(
        createHandlerForCurrentLooper(),
        new MediaSourceEventListener() {
          @Override
          public void onLoadError(
              int windowIndex,
              @Nullable MediaPeriodId mediaPeriodId,
              LoadEventInfo loadEventInfo,
              MediaLoadData mediaLoadData,
              IOException error,
              boolean wasCanceled) {
            dataTypes.add(mediaLoadData.dataType);
            wasCanceledEvents.add(wasCanceled);
          }
        });
    DataSource dataSource = new AssetDataSource(ApplicationProvider.getApplicationContext());
    ProgressiveMediaExtractor extractor =
        new BundledExtractorsAdapter(Mp4Extractor.newFactory(SubtitleParser.Factory.UNSUPPORTED));
    ProgressiveMediaPeriod mediaPeriod =
        new ProgressiveMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            extractor,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            new DefaultLoadErrorHandlingPolicy(),
            eventDispatcher,
            (durationUs, seekMap, isLive) -> {},
            new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            /* customCacheKey= */ null,
            ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES,
            /* loadOnlySelectedTracks= */ true,
            /* singleTrackId= */ 0,
            /* singleTrackFormat= */ null,
            /* singleSampleDurationUs= */ C.TIME_UNSET,
            /* downloadExecutor= */ null);
    mediaPeriod.seekMap(new SeekMap.Unseekable(/* durationUs= */ 10_000_000));
    shadowOf(Looper.getMainLooper()).idle();
    ProgressiveMediaPeriod.ExtractingLoadable loadable =
        mediaPeriod
        .new ExtractingLoadable(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            extractor,
            mediaPeriod,
            new ConditionVariable());

    Loader.LoadErrorAction actionWithinLimit =
        mediaPeriod.onLoadError(
            loadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 3);
    Loader.LoadErrorAction actionExhausted =
        mediaPeriod.onLoadError(
            loadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 4);
    boolean continueLoadingAfterFatalError =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    mediaPeriod.release();

    assertThat(actionWithinLimit.isRetry()).isTrue();
    assertThat(actionExhausted).isEqualTo(Loader.DONT_RETRY_FATAL);
    assertThat(dataTypes).containsExactly(C.DATA_TYPE_MEDIA, C.DATA_TYPE_MEDIA);
    assertThat(wasCanceledEvents).containsExactly(false, true).inOrder();
    assertThat(continueLoadingAfterFatalError).isFalse();
  }

  @Test
  public void onLoadError_live_usesLiveDataTypeAndMinimumRetryCount() throws Exception {
    MediaSourceEventListener.EventDispatcher eventDispatcher =
        new MediaSourceEventListener.EventDispatcher();
    List<Integer> dataTypes = new ArrayList<>();
    List<Boolean> wasCanceledEvents = new ArrayList<>();
    eventDispatcher.addEventListener(
        createHandlerForCurrentLooper(),
        new MediaSourceEventListener() {
          @Override
          public void onLoadError(
              int windowIndex,
              @Nullable MediaPeriodId mediaPeriodId,
              LoadEventInfo loadEventInfo,
              MediaLoadData mediaLoadData,
              IOException error,
              boolean wasCanceled) {
            dataTypes.add(mediaLoadData.dataType);
            wasCanceledEvents.add(wasCanceled);
          }
        });
    DataSource dataSource = new AssetDataSource(ApplicationProvider.getApplicationContext());
    ProgressiveMediaExtractor extractor =
        new BundledExtractorsAdapter(Mp4Extractor.newFactory(SubtitleParser.Factory.UNSUPPORTED));
    ProgressiveMediaPeriod mediaPeriod =
        new ProgressiveMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            extractor,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            new DefaultLoadErrorHandlingPolicy(),
            eventDispatcher,
            (durationUs, seekMap, isLive) -> {},
            new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            /* customCacheKey= */ null,
            ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES,
            /* loadOnlySelectedTracks= */ true,
            /* singleTrackId= */ 0,
            /* singleTrackFormat= */ null,
            /* singleSampleDurationUs= */ C.TIME_UNSET,
            /* downloadExecutor= */ null);
    mediaPeriod.seekMap(new SeekMap.Unseekable(/* durationUs= */ C.TIME_UNSET));
    shadowOf(Looper.getMainLooper()).idle();
    ProgressiveMediaPeriod.ExtractingLoadable loadable =
        mediaPeriod
        .new ExtractingLoadable(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            extractor,
            mediaPeriod,
            new ConditionVariable());

    Loader.LoadErrorAction actionWithinLimit =
        mediaPeriod.onLoadError(
            loadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 6);
    Loader.LoadErrorAction actionExhausted =
        mediaPeriod.onLoadError(
            loadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error"),
            /* errorCount= */ 7);
    boolean continueLoadingAfterFatalError =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    mediaPeriod.release();

    assertThat(actionWithinLimit.isRetry()).isTrue();
    assertThat(actionExhausted).isEqualTo(Loader.DONT_RETRY_FATAL);
    assertThat(dataTypes)
        .containsExactly(C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE, C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE);
    assertThat(wasCanceledEvents).containsExactly(false, true).inOrder();
    assertThat(continueLoadingAfterFatalError).isFalse();
  }

  @Test
  public void onLoadError_whenMadeProgress_resetsEffectiveErrorCountAndRetries() throws Exception {
    MediaSourceEventListener.EventDispatcher eventDispatcher =
        new MediaSourceEventListener.EventDispatcher();
    List<Integer> dataTypes = new ArrayList<>();
    List<Boolean> wasCanceledEvents = new ArrayList<>();
    eventDispatcher.addEventListener(
        createHandlerForCurrentLooper(),
        new MediaSourceEventListener() {
          @Override
          public void onLoadError(
              int windowIndex,
              @Nullable MediaPeriodId mediaPeriodId,
              LoadEventInfo loadEventInfo,
              MediaLoadData mediaLoadData,
              IOException error,
              boolean wasCanceled) {
            dataTypes.add(mediaLoadData.dataType);
            wasCanceledEvents.add(wasCanceled);
          }
        });
    DataSource dataSource = new AssetDataSource(ApplicationProvider.getApplicationContext());
    ProgressiveMediaExtractor extractor =
        new BundledExtractorsAdapter(Mp4Extractor.newFactory(SubtitleParser.Factory.UNSUPPORTED));
    ProgressiveMediaPeriod mediaPeriod =
        new ProgressiveMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            extractor,
            DrmSessionManager.DRM_UNSUPPORTED,
            new DrmSessionEventListener.EventDispatcher(),
            new DefaultLoadErrorHandlingPolicy(),
            eventDispatcher,
            (durationUs, seekMap, isLive) -> {},
            new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            /* customCacheKey= */ null,
            ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES,
            /* loadOnlySelectedTracks= */ true,
            /* singleTrackId= */ 0,
            /* singleTrackFormat= */ null,
            /* singleSampleDurationUs= */ C.TIME_UNSET,
            /* downloadExecutor= */ null);
    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {}

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0);
    runMainLooperUntil(() -> !mediaPeriod.isLoading());
    // Select track 0 so continueLoading triggers startLoading() with initial sample count recorded.
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 0);
    // Extract samples by running until loading finishes, so extractedSamplesCount > initial count.
    boolean unusedLoad =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());
    ProgressiveMediaPeriod.ExtractingLoadable loadable =
        mediaPeriod
        .new ExtractingLoadable(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            extractor,
            mediaPeriod,
            new ConditionVariable());

    // Even with errorCount=4 (exceeding default minRetryCount=3), because madeProgress is true,
    // effectiveErrorCount becomes 1 and the load should be retried.
    Loader.LoadErrorAction action =
        mediaPeriod.onLoadError(
            loadable,
            /* elapsedRealtimeMs= */ 0,
            /* loadDurationMs= */ 0,
            new IOException("Transient error after progress"),
            /* errorCount= */ 4);
    mediaPeriod.release();

    assertThat(action.isRetry()).isTrue();
    assertThat(dataTypes).containsExactly(C.DATA_TYPE_MEDIA);
    assertThat(wasCanceledEvents).containsExactly(false);
  }

  @Test
  public void
      continueLoading_beforeContinueLoadingRequestedRunnableRuns_returnsFalseAndDoesNotUnblockLoader()
          throws Exception {
    ConditionVariable allowFirstReadCondition = new ConditionVariable();
    ConditionVariable chunkPausedCondition = new ConditionVariable();
    AtomicInteger initCount = new AtomicInteger();
    AtomicInteger readCount = new AtomicInteger();
    TrackingDataSource dataSource =
        new TrackingDataSource(
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            /* onClose= */ () -> {
              if (readCount.get() == 1) {
                chunkPausedCondition.open();
              }
            });
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            if (initCount.incrementAndGet() == 1) {
              output
                  .track(0, C.TRACK_TYPE_VIDEO)
                  .format(new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
              output.endTracks();
              output.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
            }
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1) {
              allowFirstReadCondition.blockUninterruptible();
              currentInputPosition =
                  ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES + 1;
              positionHolder.position = 0;
              return Extractor.RESULT_SEEK;
            }
            return Extractor.RESULT_END_OF_INPUT;
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createMediaPeriod(
            Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
            dataSource,
            new DefaultLoadErrorHandlingPolicy(),
            extractor,
            /* imageDurationUs= */ C.TIME_UNSET,
            /* executor= */ null,
            /* executorReleased= */ null);
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 0);
    boolean initialContinueLoading =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    allowFirstReadCondition.open();
    chunkPausedCondition.block();

    boolean continuedBeforeRunnable =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    boolean isLoadingBeforeRunnable = mediaPeriod.isLoading();
    runMainLooperUntil(() -> readCount.get() == 2 && !mediaPeriod.isLoading());
    mediaPeriod.release();

    assertThat(initialContinueLoading).isTrue();
    assertThat(continuedBeforeRunnable).isFalse();
    assertThat(isLoadingBeforeRunnable).isFalse();
    assertThat(readCount.get()).isEqualTo(2);
  }

  private enum PreparationCompletionStep {
    INIT,
    UPSTREAM_FORMAT,
    SEEK_MAP,
    END_TRACKS
  }

  @Test
  public void prepare_whenMetadataCompletes_pausesLoadingImmediately(
      @TestParameter PreparationCompletionStep completionStep) throws Exception {
    assumeTrue(pauseLoaderOnPreparationReady);
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE);
    ConditionVariable metadataReadyCondition = new ConditionVariable();
    AtomicInteger readCount = new AtomicInteger();
    AtomicBoolean prepared = new AtomicBoolean();
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          private @Nullable ExtractorOutput extractorOutput;
          private @Nullable TrackOutput videoTrackOutput;
          private @Nullable TrackOutput audioTrackOutput;

          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            extractorOutput = output;
            videoTrackOutput = output.track(0, C.TRACK_TYPE_VIDEO);
            audioTrackOutput = output.track(1, C.TRACK_TYPE_AUDIO);
            videoTrackOutput.format(
                new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
            if (completionStep != PreparationCompletionStep.UPSTREAM_FORMAT) {
              audioTrackOutput.format(
                  new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build());
            }
            if (completionStep != PreparationCompletionStep.SEEK_MAP) {
              output.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
            }
            if (completionStep != PreparationCompletionStep.END_TRACKS) {
              output.endTracks();
            }
            if (completionStep == PreparationCompletionStep.INIT) {
              metadataReadyCondition.open();
            }
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1
                && completionStep != PreparationCompletionStep.INIT) {
              switch (completionStep) {
                case UPSTREAM_FORMAT:
                  audioTrackOutput.format(
                      new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build());
                  break;
                case SEEK_MAP:
                  extractorOutput.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
                  break;
                case END_TRACKS:
                  extractorOutput.endTracks();
                  break;
                case INIT:
                  break;
              }
              currentInputPosition = 100;
              metadataReadyCondition.open();
              return Extractor.RESULT_CONTINUE;
            }
            byte[] sampleBytes = new byte[1024];
            videoTrackOutput.sampleData(new ParsableByteArray(sampleBytes), sampleBytes.length);
            videoTrackOutput.sampleMetadata(
                /* timeUs= */ 0,
                C.BUFFER_FLAG_KEY_FRAME,
                sampleBytes.length,
                /* offset= */ 0,
                /* cryptoData= */ null);
            return Extractor.RESULT_END_OF_INPUT;
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createUnpreparedMediaPeriod(
            new AssetDataSource(ApplicationProvider.getApplicationContext()), extractor, allocator);

    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {
            prepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0);
    metadataReadyCondition.block();
    boolean isLoadingBeforeOnPrepared = mediaPeriod.isLoading();
    boolean continuedBeforeOnPrepared =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(prepared::get);
    int readCountAfterPrepare = readCount.get();
    int allocatedBytesAfterPrepare = allocator.getTotalBytesAllocated();
    boolean isLoadingAfterOnPrepared = mediaPeriod.isLoading();
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 0);
    boolean continuedAfterOnPrepared =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());
    int allocatedBytesAfterContinueLoading = allocator.getTotalBytesAllocated();
    mediaPeriod.release();

    int expectedReadCountAfterPrepare = completionStep == PreparationCompletionStep.INIT ? 0 : 1;
    assertThat(isLoadingBeforeOnPrepared).isTrue();
    assertThat(continuedBeforeOnPrepared).isFalse();
    assertThat(readCountAfterPrepare).isEqualTo(expectedReadCountAfterPrepare);
    assertThat(allocatedBytesAfterPrepare).isEqualTo(0);
    assertThat(isLoadingAfterOnPrepared).isFalse();
    assertThat(continuedAfterOnPrepared).isTrue();
    assertThat(readCount.get()).isEqualTo(expectedReadCountAfterPrepare + 1);
    assertThat(allocatedBytesAfterContinueLoading).isGreaterThan(0);
  }

  @Test
  public void prepare_whenReadCompletingMetadataReturnsSeek_pausesBeforeReopeningDataSource()
      throws Exception {
    assumeTrue(pauseLoaderOnPreparationReady);
    ConditionVariable firstCloseCondition = new ConditionVariable();
    AtomicInteger initCount = new AtomicInteger();
    AtomicInteger readCount = new AtomicInteger();
    AtomicBoolean prepared = new AtomicBoolean();
    TrackingDataSource dataSource =
        new TrackingDataSource(
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            /* onClose= */ () -> {
              if (readCount.get() == 1) {
                firstCloseCondition.open();
              }
            });
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          private @Nullable ExtractorOutput extractorOutput;
          private @Nullable TrackOutput videoTrackOutput;

          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            extractorOutput = output;
            if (initCount.incrementAndGet() == 1) {
              videoTrackOutput = output.track(0, C.TRACK_TYPE_VIDEO);
              output.endTracks();
            }
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1) {
              videoTrackOutput.format(
                  new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
              extractorOutput.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
              positionHolder.position = 100;
              return Extractor.RESULT_SEEK;
            }
            return Extractor.RESULT_END_OF_INPUT;
          }
        };
    ProgressiveMediaPeriod mediaPeriod = createUnpreparedMediaPeriod(dataSource, extractor);

    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {
            prepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0);
    firstCloseCondition.block();
    runMainLooperUntil(prepared::get);
    int openCountBeforeContinueLoading = dataSource.openCount.get();
    int initCountBeforeContinueLoading = initCount.get();
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 0);
    boolean continuedLoading =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> !mediaPeriod.isLoading());
    int openCountAfterContinueLoading = dataSource.openCount.get();
    int initCountAfterContinueLoading = initCount.get();
    mediaPeriod.release();

    assertThat(openCountBeforeContinueLoading).isEqualTo(1);
    assertThat(initCountBeforeContinueLoading).isEqualTo(1);
    assertThat(continuedLoading).isTrue();
    assertThat(openCountAfterContinueLoading).isEqualTo(2);
    assertThat(initCountAfterContinueLoading).isEqualTo(2);
    assertThat(dataSource.openedPositions).containsExactly(0L, 100L).inOrder();
    assertThat(readCount.get()).isEqualTo(2);
  }

  @Test
  public void prepare_exceedingCheckIntervalBeforePrepared_reportsNotLoadingUntilResumed()
      throws Exception {
    assumeTrue(pauseLoaderOnPreparationReady);
    ConditionVariable secondReadFinishedCondition = new ConditionVariable();
    AtomicInteger readCount = new AtomicInteger();
    AtomicBoolean prepared = new AtomicBoolean();
    AtomicBoolean continueLoadingRequested = new AtomicBoolean();
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          private @Nullable TrackOutput audioTrackOutput;

          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            TrackOutput videoTrackOutput = output.track(0, C.TRACK_TYPE_VIDEO);
            audioTrackOutput = output.track(1, C.TRACK_TYPE_AUDIO);
            output.endTracks();
            output.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
            videoTrackOutput.format(
                new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
          }

          @Override
          public int read(PositionHolder positionHolder) {
            int count = readCount.incrementAndGet();
            if (count == 1) {
              currentInputPosition =
                  ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES + 1;
              return Extractor.RESULT_CONTINUE;
            }
            if (count == 2) {
              audioTrackOutput.format(
                  new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build());
              currentInputPosition =
                  ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES + 100;
              secondReadFinishedCondition.open();
              return Extractor.RESULT_CONTINUE;
            }
            return Extractor.RESULT_END_OF_INPUT;
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createUnpreparedMediaPeriod(
            new AssetDataSource(ApplicationProvider.getApplicationContext()), extractor);

    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {
            prepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            continueLoadingRequested.set(true);
          }
        },
        /* positionUs= */ 0);
    runMainLooperUntil(continueLoadingRequested::get);
    boolean preparedAtIntervalPause = prepared.get();
    boolean isLoadingAtIntervalPause = mediaPeriod.isLoading();
    boolean resumedAfterIntervalPause =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    secondReadFinishedCondition.block();
    boolean isLoadingAtPreparationPauseBeforeOnPrepared = mediaPeriod.isLoading();
    runMainLooperUntil(prepared::get);
    boolean isLoadingAfterOnPrepared = mediaPeriod.isLoading();
    int readCountAfterOnPrepared = readCount.get();
    mediaPeriod.release();

    assertThat(preparedAtIntervalPause).isFalse();
    assertThat(isLoadingAtIntervalPause).isFalse();
    assertThat(resumedAfterIntervalPause).isTrue();
    assertThat(isLoadingAtPreparationPauseBeforeOnPrepared).isTrue();
    assertThat(isLoadingAfterOnPrepared).isFalse();
    assertThat(readCountAfterOnPrepared).isEqualTo(2);
  }

  @Test
  public void prepare_withPauseLoaderOnPreparationReadyDisabled_continuesReadingUntilPrepared()
      throws Exception {
    assumeFalse(pauseLoaderOnPreparationReady);
    DefaultAllocator allocator =
        new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE);
    ConditionVariable secondReadFinishedCondition = new ConditionVariable();
    AtomicInteger readCount = new AtomicInteger();
    AtomicBoolean prepared = new AtomicBoolean();
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          private @Nullable TrackOutput videoTrackOutput;

          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            videoTrackOutput = output.track(0, C.TRACK_TYPE_VIDEO);
            output.endTracks();
            output.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
            videoTrackOutput.format(
                new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1) {
              currentInputPosition = 100;
              return Extractor.RESULT_CONTINUE;
            }
            byte[] sampleBytes = new byte[1024];
            videoTrackOutput.sampleData(new ParsableByteArray(sampleBytes), sampleBytes.length);
            videoTrackOutput.sampleMetadata(
                /* timeUs= */ 0,
                C.BUFFER_FLAG_KEY_FRAME,
                sampleBytes.length,
                /* offset= */ 0,
                /* cryptoData= */ null);
            secondReadFinishedCondition.open();
            return Extractor.RESULT_END_OF_INPUT;
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createUnpreparedMediaPeriod(
            new AssetDataSource(ApplicationProvider.getApplicationContext()), extractor, allocator);

    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {
            prepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0);
    secondReadFinishedCondition.block();
    runMainLooperUntil(prepared::get);
    int allocatedBytesAfterPrepare = allocator.getTotalBytesAllocated();
    mediaPeriod.release();

    assertThat(readCount.get()).isEqualTo(2);
    assertThat(allocatedBytesAfterPrepare).isGreaterThan(0);
  }

  @Test
  public void prepare_withSingleTrackFormat_doesNotPauseExtractionAfterPrepare() throws Exception {
    AtomicBoolean prepared = new AtomicBoolean();
    AtomicInteger readCount = new AtomicInteger();
    TrackingDataSource dataSource =
        new TrackingDataSource(
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            /* onClose= */ () -> {});
    Format singleTrackFormat =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build();
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          private @Nullable TrackOutput trackOutput;

          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            trackOutput = output.track(/* id= */ 42, C.TRACK_TYPE_TEXT);
            trackOutput.format(singleTrackFormat.buildUpon().setLanguage("en").build());
            output.endTracks();
            output.seekMap(
                new IndexSeekMap(
                    /* positions= */ new long[] {0},
                    /* timesUs= */ new long[] {0},
                    /* durationUs= */ C.TIME_UNSET));
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1) {
              return Extractor.RESULT_CONTINUE;
            }
            byte[] sampleBytes = new byte[] {1, 2, 3, 4};
            trackOutput.sampleData(new ParsableByteArray(sampleBytes), sampleBytes.length);
            trackOutput.sampleMetadata(
                /* timeUs= */ 0,
                C.BUFFER_FLAG_KEY_FRAME,
                sampleBytes.length,
                /* offset= */ 0,
                /* cryptoData= */ null);
            return Extractor.RESULT_END_OF_INPUT;
          }
        };
    ProgressiveMediaPeriod mediaPeriod =
        createUnpreparedMediaPeriod(
            dataSource,
            extractor,
            new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            /* singleTrackId= */ 42,
            singleTrackFormat);

    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {
            prepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0);
    boolean isLoadingBeforeOnPrepared = mediaPeriod.isLoading();
    runMainLooperUntil(prepared::get);
    int openCountAfterPrepare = dataSource.openCount.get();
    selectOnlyTrack(mediaPeriod, /* trackIndex= */ 0);
    boolean continuedLoading =
        mediaPeriod.continueLoading(new LoadingInfo.Builder().setPlaybackPositionUs(0).build());
    runMainLooperUntil(() -> mediaPeriod.getBufferedPositionUs() == C.TIME_END_OF_SOURCE);
    mediaPeriod.release();

    assertThat(isLoadingBeforeOnPrepared).isFalse();
    assertThat(openCountAfterPrepare).isEqualTo(0);
    assertThat(continuedLoading).isTrue();
    assertThat(readCount.get()).isEqualTo(2);
  }

  @Test
  public void release_whenPausedAfterReadCompletingMetadataReturnsSeek_doesNotReopenDataSource()
      throws Exception {
    assumeTrue(pauseLoaderOnPreparationReady);
    ConditionVariable firstCloseCondition = new ConditionVariable();
    ConditionVariable extractorReleasedCondition = new ConditionVariable();
    AtomicInteger readCount = new AtomicInteger();
    AtomicBoolean prepared = new AtomicBoolean();
    TrackingDataSource dataSource =
        new TrackingDataSource(
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            /* onClose= */ () -> {
              if (readCount.get() == 1) {
                firstCloseCondition.open();
              }
            });
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          private @Nullable ExtractorOutput extractorOutput;
          private @Nullable TrackOutput videoTrackOutput;

          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            extractorOutput = output;
            videoTrackOutput = output.track(0, C.TRACK_TYPE_VIDEO);
            output.endTracks();
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1) {
              videoTrackOutput.format(
                  new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
              extractorOutput.seekMap(new SeekMap.Unseekable(/* durationUs= */ 2_000_000));
              positionHolder.position = 100;
              return Extractor.RESULT_SEEK;
            }
            return Extractor.RESULT_END_OF_INPUT;
          }

          @Override
          public void release() {
            extractorReleasedCondition.open();
          }
        };
    ProgressiveMediaPeriod mediaPeriod = createUnpreparedMediaPeriod(dataSource, extractor);

    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {
            prepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {}
        },
        /* positionUs= */ 0);
    firstCloseCondition.block();
    runMainLooperUntil(prepared::get);
    mediaPeriod.release();
    extractorReleasedCondition.block();

    assertThat(dataSource.openCount.get()).isEqualTo(1);
    assertThat(readCount.get()).isEqualTo(1);
  }

  @Test
  public void
      selectTracks_atNonZeroPositionWhenPausedAfterReadCompletingMetadataReturnsSeek_skipsIntermediateOpen()
          throws Exception {
    assumeTrue(pauseLoaderOnPreparationReady);
    ConditionVariable firstCloseCondition = new ConditionVariable();
    AtomicInteger readCount = new AtomicInteger();
    AtomicBoolean prepared = new AtomicBoolean();
    AtomicBoolean continueLoadingRequested = new AtomicBoolean();
    TrackingDataSource dataSource =
        new TrackingDataSource(
            new AssetDataSource(ApplicationProvider.getApplicationContext()),
            /* onClose= */ () -> {
              if (readCount.get() == 1) {
                firstCloseCondition.open();
              }
            });
    ProgressiveMediaExtractor extractor =
        new FakeProgressiveMediaExtractor() {
          private @Nullable ExtractorOutput extractorOutput;
          private @Nullable TrackOutput videoTrackOutput;

          @Override
          public void init(
              DataReader dataReader,
              Uri uri,
              Map<String, List<String>> responseHeaders,
              long position,
              long length,
              ExtractorOutput output) {
            extractorOutput = output;
            if (dataSource.openCount.get() == 1) {
              videoTrackOutput = output.track(0, C.TRACK_TYPE_VIDEO);
              output.endTracks();
            }
          }

          @Override
          public int read(PositionHolder positionHolder) {
            if (readCount.incrementAndGet() == 1) {
              videoTrackOutput.format(
                  new Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build());
              extractorOutput.seekMap(
                  new IndexSeekMap(
                      /* positions= */ new long[] {100, 500},
                      /* timesUs= */ new long[] {0, 1_000_000},
                      /* durationUs= */ 2_000_000));
              positionHolder.position = 100;
              return Extractor.RESULT_SEEK;
            }
            return Extractor.RESULT_END_OF_INPUT;
          }
        };
    ProgressiveMediaPeriod mediaPeriod = createUnpreparedMediaPeriod(dataSource, extractor);

    mediaPeriod.prepare(
        new MediaPeriod.Callback() {
          @Override
          public void onPrepared(MediaPeriod period) {
            prepared.set(true);
          }

          @Override
          public void onContinueLoadingRequested(MediaPeriod source) {
            continueLoadingRequested.set(true);
          }
        },
        /* positionUs= */ 0);
    firstCloseCondition.block();
    runMainLooperUntil(prepared::get);
    TrackGroupArray trackGroups = mediaPeriod.getTrackGroups();
    @Nullable ExoTrackSelection[] selections =
        new ExoTrackSelection[] {
          new FakeTrackSelection(trackGroups.get(0), /* selectedIndex= */ 0)
        };
    long unused =
        mediaPeriod.selectTracks(
            selections,
            new boolean[1],
            new SampleStream[1],
            new boolean[1],
            /* positionUs= */ 1_000_000);
    runMainLooperUntil(continueLoadingRequested::get);
    boolean continuedLoading =
        mediaPeriod.continueLoading(
            new LoadingInfo.Builder().setPlaybackPositionUs(1_000_000).build());
    runMainLooperUntil(() -> readCount.get() == 2 && !mediaPeriod.isLoading());
    mediaPeriod.release();

    assertThat(continuedLoading).isTrue();
    assertThat(dataSource.openedPositions).containsExactly(0L, 500L).inOrder();
  }

  private static ProgressiveMediaPeriod createUnpreparedMediaPeriod(
      DataSource dataSource, ProgressiveMediaExtractor extractor) {
    return createUnpreparedMediaPeriod(
        dataSource,
        extractor,
        new DefaultAllocator(/* trimOnReset= */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
        /* singleTrackId= */ 0,
        /* singleTrackFormat= */ null);
  }

  private static ProgressiveMediaPeriod createUnpreparedMediaPeriod(
      DataSource dataSource, ProgressiveMediaExtractor extractor, Allocator allocator) {
    return createUnpreparedMediaPeriod(
        dataSource, extractor, allocator, /* singleTrackId= */ 0, /* singleTrackFormat= */ null);
  }

  private static ProgressiveMediaPeriod createUnpreparedMediaPeriod(
      DataSource dataSource,
      ProgressiveMediaExtractor extractor,
      Allocator allocator,
      int singleTrackId,
      @Nullable Format singleTrackFormat) {
    MediaPeriodId mediaPeriodId = new MediaPeriodId(/* periodUid= */ new Object());
    return new ProgressiveMediaPeriod(
        Uri.parse("asset://android_asset/media/mp4/sample.mp4"),
        dataSource,
        extractor,
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher()
            .withParameters(/* windowIndex= */ 0, mediaPeriodId),
        new DefaultLoadErrorHandlingPolicy(),
        new MediaSourceEventListener.EventDispatcher()
            .withParameters(/* windowIndex= */ 0, mediaPeriodId),
        (durationUs, seekMap, isLive) -> {},
        allocator,
        /* customCacheKey= */ null,
        ProgressiveMediaSource.DEFAULT_LOADING_CHECK_INTERVAL_BYTES,
        /* loadOnlySelectedTracks= */ true,
        singleTrackId,
        singleTrackFormat,
        /* singleSampleDurationUs= */ C.TIME_UNSET,
        /* downloadExecutor= */ null);
  }

  private static final class TrackingDataSource implements DataSource {
    private final DataSource delegate;
    private final Runnable onClose;
    private final AtomicInteger openCount;
    private final List<Long> openedPositions;

    private TrackingDataSource(DataSource delegate, Runnable onClose) {
      this.delegate = delegate;
      this.onClose = onClose;
      this.openCount = new AtomicInteger();
      this.openedPositions = new CopyOnWriteArrayList<>();
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
      delegate.addTransferListener(transferListener);
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
      openCount.incrementAndGet();
      openedPositions.add(dataSpec.position);
      return delegate.open(dataSpec);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      return delegate.read(buffer, offset, length);
    }

    @Override
    public @Nullable Uri getUri() {
      return delegate.getUri();
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
      return delegate.getResponseHeaders();
    }

    @Override
    public void close() throws IOException {
      try {
        delegate.close();
      } finally {
        onClose.run();
      }
    }
  }

  private static final class ExecutionTrackingThread extends Thread {
    private final AtomicBoolean hasRun;

    public ExecutionTrackingThread(Runnable runnable, AtomicBoolean hasRun) {
      super(runnable, "TestExecutionTrackingThread");
      this.hasRun = hasRun;
    }

    @Override
    public void run() {
      hasRun.set(true);
      super.run();
    }
  }

  private static final class FatalErrorDataSource implements DataSource {
    private final DataSource delegate;
    private boolean throwErrorAfterPrepare;

    public FatalErrorDataSource(DataSource delegate) {
      this.delegate = delegate;
    }

    public void setThrowErrorAfterPrepare(boolean throwErrorAfterPrepare) {
      this.throwErrorAfterPrepare = throwErrorAfterPrepare;
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
      delegate.addTransferListener(transferListener);
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
      if (throwErrorAfterPrepare) {
        throw ParserException.createForMalformedContainer("Fatal error", /* cause= */ null);
      }
      return delegate.open(dataSpec);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      if (throwErrorAfterPrepare) {
        throw ParserException.createForMalformedContainer("Fatal error", /* cause= */ null);
      }
      return delegate.read(buffer, offset, length);
    }

    @Override
    public @Nullable Uri getUri() {
      return delegate.getUri();
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
      return delegate.getResponseHeaders();
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }
  }

  /**
   * A {@link ProgressiveMediaExtractor} with no-op defaults, so that tests only need to override
   * the methods they care about. {@link #read} returns {@link Extractor#RESULT_END_OF_INPUT}, and
   * subclasses can set {@link #currentInputPosition} to control {@link #getCurrentInputPosition()}.
   */
  private abstract static class FakeProgressiveMediaExtractor implements ProgressiveMediaExtractor {

    long currentInputPosition;

    @Override
    public void release() {}

    @Override
    public void disableSeekingOnMp3Streams() {}

    @Override
    public long getCurrentInputPosition() {
      return currentInputPosition;
    }

    @Override
    public void seek(long position, long timeUs) {}

    @Override
    public int read(PositionHolder positionHolder) {
      return Extractor.RESULT_END_OF_INPUT;
    }
  }
}
