/*
 * Copyright 2022 The Android Open Source Project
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
package androidx.media3.exoplayer.ima;

import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.widget.LinearLayout;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.ima.ImaServerSideAdInsertionMediaSource.AdsLoader.State;
import androidx.media3.exoplayer.source.ForwardingTimeline;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ads.ServerSideAdInsertionUtil;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeMediaSourceFactory;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.FakeTimeline.TimelineWindowDefinition;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.ads.interactivemedia.v3.api.AdsLoader;
import com.google.ads.interactivemedia.v3.api.AdsLoader.AdsLoadedListener;
import com.google.ads.interactivemedia.v3.api.AdsManagerLoadedEvent;
import com.google.ads.interactivemedia.v3.api.AdsRenderingSettings;
import com.google.ads.interactivemedia.v3.api.ImaSdkFactory;
import com.google.ads.interactivemedia.v3.api.StreamDisplayContainer;
import com.google.ads.interactivemedia.v3.api.StreamManager;
import com.google.ads.interactivemedia.v3.api.player.VideoProgressUpdate;
import com.google.ads.interactivemedia.v3.api.player.VideoStreamPlayer;
import com.google.ads.interactivemedia.v3.api.player.VideoStreamPlayer.VideoStreamPlayerCallback;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;
import org.mockito.stubbing.Answer;

/** Unit tests for {@link ImaServerSideAdInsertionMediaSource}. */
@RunWith(AndroidJUnit4.class)
public class ImaServerSideAdInsertionMediaSourceTest {
  @Rule public final MockitoRule mockito = MockitoJUnit.rule();

  private static final Context context = ApplicationProvider.getApplicationContext();

  @Mock private AdsLoader mockAdsLoader;
  @Mock private ImaSdkFactory mockImaFactory;
  @Mock private AdsRenderingSettings mockAdsRenderingSettings;
  @Mock private AdsManagerLoadedEvent mockAdsManagerLoadedEvent;
  @Mock private StreamManager mockStreamManager;
  @Mock private VideoStreamPlayerCallback mockStreamPlayerCallback;

  private ExoPlayer player;
  private ImaServerSideAdInsertionMediaSource.AdsLoader adsLoader;
  private ImaServerSideAdInsertionMediaSource.Factory factory;
  private MediaSource mediaSource;

  @Before
  public void setUp() {
    setupMocks();
    player = new TestExoPlayerBuilder(context).build();
    adsLoader =
        new ImaServerSideAdInsertionMediaSource.AdsLoader.Builder(
                context, /* adViewProvider= */ () -> new LinearLayout(context))
            .build();
    adsLoader.setPlayer(player);
    factory =
        new ImaServerSideAdInsertionMediaSource.Factory(adsLoader, new FakeMediaSourceFactory());
    factory.setImaSdkFactory(mockImaFactory);
    mediaSource =
        factory.createMediaSource(
            MediaItem.fromUri("ssai://dai.google.com/?assetKey=ABC&format=0&adsId=2"));
  }

  @After
  public void teardown() {
    adsLoader.release();
    player.release();
  }

  @Test
  public void adsLoaderStateToBundle_marshallAndUnmarshalling_resultIsEqual() {
    AdPlaybackState firstAdPlaybackState =
        ServerSideAdInsertionUtil.addAdGroupToAdPlaybackState(
            new AdPlaybackState("adsId1"),
            /* fromPositionUs= */ 0,
            /* contentResumeOffsetUs= */ 10,
            /* adDurationsUs...= */ 5_000_000,
            10_000_000,
            20_000_000);
    AdPlaybackState secondAdPlaybackState =
        ServerSideAdInsertionUtil.addAdGroupToAdPlaybackState(
                new AdPlaybackState("adsId2"),
                /* fromPositionUs= */ 0,
                /* contentResumeOffsetUs= */ 10,
                /* adDurationsUs...= */ 10_000_000)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdPlaybackState thirdAdPlaybackState =
        ServerSideAdInsertionUtil.addAdGroupToAdPlaybackState(
            new AdPlaybackState("adsId3"),
            /* fromPositionUs= */ C.TIME_END_OF_SOURCE,
            /* contentResumeOffsetUs= */ 10,
            /* adDurationsUs...= */ 10_000_000);
    thirdAdPlaybackState =
        ServerSideAdInsertionUtil.addAdGroupToAdPlaybackState(
                thirdAdPlaybackState,
                /* fromPositionUs= */ 0,
                /* contentResumeOffsetUs= */ 10,
                /* adDurationsUs...= */ 10_000_000)
            .withRemovedAdGroupCount(1);
    State state =
        new State(
            ImmutableMap.<String, AdPlaybackState>builder()
                .put("adsId1", firstAdPlaybackState)
                .put("adsId2", secondAdPlaybackState)
                .put("adsId3", thirdAdPlaybackState)
                .buildOrThrow());

    assertThat(State.fromBundle(state.toBundle())).isEqualTo(state);
  }

  @Test
  public void clearPlaylist_withAdsSource_handlesCleanupWithoutThrowing() throws Exception {
    player.setMediaSource(mediaSource);

    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();

    // Clearing the playlist will cause internal state of the ads source to be invalid and
    // potentially accessing empty timelines. See b/354026260. The test simply ensures that clearing
    // the playlist will not throw any exceptions.
    player.clearMediaItems();
    advance(player).untilPendingCommandsAreFullyHandled();
  }

  @Test
  public void
      prepare_withoutEnableCustomTabsInAdsLoader_doesNotEnablesCustomTabsInAdsRenderingSettings()
          throws Exception {
    player.setMediaSource(mediaSource);

    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    Thread.sleep(100);

    verify(mockAdsRenderingSettings).setEnableCustomTabs(false);
  }

  @Test
  public void prepare_withEnableCustomTabsInAdsLoader_enablesCustomTabsInAdsRenderingSettings()
      throws Exception {
    ImaServerSideAdInsertionMediaSource.AdsLoader adsLoader =
        new ImaServerSideAdInsertionMediaSource.AdsLoader.Builder(
                context, /* adViewProvider= */ () -> new LinearLayout(context))
            .setEnableCustomTabs(true)
            .build();
    adsLoader.setPlayer(player);
    ImaServerSideAdInsertionMediaSource.Factory factory =
        new ImaServerSideAdInsertionMediaSource.Factory(adsLoader, new FakeMediaSourceFactory());
    factory.setImaSdkFactory(mockImaFactory);
    MediaSource mediaSource =
        factory.createMediaSource(
            MediaItem.fromUri("ssai://dai.google.com/?assetKey=ABC&format=0&adsId=2"));
    player.setMediaSource(mediaSource);

    player.prepare();
    advance(player).untilPendingCommandsAreFullyHandled();
    Thread.sleep(100);

    verify(mockAdsRenderingSettings).setEnableCustomTabs(true);
  }

  @Test
  public void
      getContentProgress_multiPeriodVodWithWindowStartTime_returnsPositionWithoutWindowStartTime()
          throws Exception {
    AtomicReference<VideoStreamPlayer> videoStreamPlayerRef = new AtomicReference<>();
    when(mockImaFactory.createAdsLoader(any(), any(), any(StreamDisplayContainer.class)))
        .thenAnswer(invocation -> {
          StreamDisplayContainer container = invocation.getArgument(2);
          videoStreamPlayerRef.set(container.getVideoStreamPlayer());
          return mockAdsLoader;
        });
    when(mockAdsLoader.requestStream(any()))
        .thenAnswer(invocation -> {
          videoStreamPlayerRef
              .get()
              .loadUrl("https://example.com/manifest.mpd", ImmutableList.of());
          return null;
        });
    AdPlaybackState adPlaybackState =
        ServerSideAdInsertionUtil.addAdGroupToAdPlaybackState(
                new AdPlaybackState("2"),
                /* fromPositionUs= */ 0,
                /* contentResumeOffsetUs= */ 0,
                /* adDurationsUs...= */ 10_000_000L)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    ImaServerSideAdInsertionMediaSource.AdsLoader adsLoader =
        new ImaServerSideAdInsertionMediaSource.AdsLoader.Builder(
                context, /* adViewProvider= */ () -> new LinearLayout(context))
            .setAdsLoaderState(new State(ImmutableMap.of("2", adPlaybackState)))
            .build();
    adsLoader.setPlayer(player);
    Timeline contentTimeline =
        new ForwardingTimeline(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder()
                    .setPeriodCount(2)
                    .setDurationUs(20_000_000L)
                    .setWindowPositionInFirstPeriodUs(0)
                    .build())) {
          @Override
          public Window getWindow(
              int windowIndex, Window window, long defaultPositionProjectionUs) {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs);
            window.presentationStartTimeMs = 1_000_000L;
            window.windowStartTimeMs = 1_000_000L;
            return window;
          }
        };
    MediaSource.Factory contentMediaSourceFactory =
        new MediaSource.Factory() {
          @Override
          public MediaSource.Factory setDrmSessionManagerProvider(
              DrmSessionManagerProvider drmSessionManagerProvider) {
            return this;
          }

          @Override
          public MediaSource.Factory setLoadErrorHandlingPolicy(
              LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
            return this;
          }

          @Override
          public @C.ContentType int[] getSupportedTypes() {
            return new int[] {C.CONTENT_TYPE_DASH};
          }

          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            return new FakeMediaSource(contentTimeline);
          }
        };
    ImaServerSideAdInsertionMediaSource.Factory factory =
        new ImaServerSideAdInsertionMediaSource.Factory(adsLoader, contentMediaSourceFactory);
    factory.setImaSdkFactory(mockImaFactory);
    MediaSource mediaSource =
        factory.createMediaSource(
            MediaItem.fromUri(
                new ImaServerSideAdInsertionUriBuilder()
                    .setContentSourceId("123")
                    .setVideoId("456")
                    .setFormat(C.CONTENT_TYPE_DASH)
                    .setAdsId("2")
                    .build()));
    player.setMediaSource(mediaSource);
    player.seekTo(/* positionMs= */ 2_000);
    player.prepare();
    runMainLooperUntil(() -> !player.getCurrentTimeline().isEmpty());
    advance(player).untilState(Player.STATE_READY);

    VideoProgressUpdate contentProgress = videoStreamPlayerRef.get().getContentProgress();

    assertThat(contentProgress).isEqualTo(new VideoProgressUpdate(12_000, 20_000));
  }

  @Test
  public void play_withMediaSource_notifiesStreamPlayerCallbackOnResume() throws Exception {
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    verify(mockStreamPlayerCallback).onResume();
  }

  @Test
  public void pause_whilePlaying_notifiesStreamPlayerCallbackOnPause() throws Exception {
    player.setMediaSource(mediaSource);
    player.prepare();
    advance(player).untilState(Player.STATE_READY);
    player.play();
    advance(player).untilPendingCommandsAreFullyHandled();

    player.pause();
    advance(player).untilPendingCommandsAreFullyHandled();

    verify(mockStreamPlayerCallback).onPause();
  }

  @SuppressWarnings("deprecation") // Verifying deprecated Window.tag backward compatibility.
  @Test
  public void replaceMediaItem_childRefreshes_preservesMediaItemAndTag() throws Exception {
    FakeMediaSourceFactory contentMediaSourceFactory = new FakeMediaSourceFactory();
    ImaServerSideAdInsertionMediaSource.Factory imaFactory =
        new ImaServerSideAdInsertionMediaSource.Factory(adsLoader, contentMediaSourceFactory);
    imaFactory.setImaSdkFactory(mockImaFactory);
    MediaItem initialItem =
        new MediaItem.Builder()
            .setUri("ssai://dai.google.com/?assetKey=ABC&format=0&adsId=2")
            .setTag("initialTag")
            .build();
    MediaItem updatedItem =
        initialItem.buildUpon().setMediaId("updated").setTag("updatedTag").build();
    player.setMediaSource(imaFactory.createMediaSource(initialItem));
    player.prepare();
    advance(player).untilState(Player.STATE_READY);

    player.replaceMediaItem(/* index= */ 0, updatedItem);
    advance(player).untilPendingCommandsAreFullyHandled();
    contentMediaSourceFactory
        .getLastCreatedSource()
        .setNewSourceInfo(
            new FakeTimeline(
                new TimelineWindowDefinition.Builder().setDurationUs(20_000_000L).build()));
    Timeline refreshedTimeline = advance(player).untilTimelineChanges();

    Timeline.Window window =
        refreshedTimeline.getWindow(/* windowIndex= */ 0, new Timeline.Window());
    assertThat(window.durationUs).isEqualTo(20_000_000L);
    assertThat(window.mediaItem).isEqualTo(updatedItem);
    assertThat(window.tag).isEqualTo("updatedTag");
  }

  @Test
  public void replaceMediaItem_beforeStreamLoaded_streamPlayerReportsProgress() throws Exception {
    FakeMediaSource contentMediaSource = new FakeMediaSource();
    contentMediaSource.setAllowPreparation(false);
    AtomicBoolean contentSourceCreated = new AtomicBoolean();
    MediaSource.Factory contentMediaSourceFactory =
        new MediaSource.Factory() {
          @Override
          public MediaSource.Factory setDrmSessionManagerProvider(
              DrmSessionManagerProvider drmSessionManagerProvider) {
            return this;
          }

          @Override
          public MediaSource.Factory setLoadErrorHandlingPolicy(
              LoadErrorHandlingPolicy loadErrorHandlingPolicy) {
            return this;
          }

          @Override
          public @C.ContentType int[] getSupportedTypes() {
            return new int[] {C.CONTENT_TYPE_DASH};
          }

          @Override
          public MediaSource createMediaSource(MediaItem mediaItem) {
            contentSourceCreated.set(true);
            return contentMediaSource;
          }
        };
    ImaServerSideAdInsertionMediaSource.Factory imaFactory =
        new ImaServerSideAdInsertionMediaSource.Factory(adsLoader, contentMediaSourceFactory);
    imaFactory.setImaSdkFactory(mockImaFactory);
    AtomicReference<VideoStreamPlayer> streamPlayerRef = new AtomicReference<>();
    when(mockImaFactory.createAdsLoader(any(), any(), any(StreamDisplayContainer.class)))
        .thenAnswer(invocation -> {
          StreamDisplayContainer container = invocation.getArgument(2);
          streamPlayerRef.set(container.getVideoStreamPlayer());
          return mockAdsLoader;
        });
    when(mockAdsLoader.requestStream(any()))
        .thenAnswer(unused -> {
          streamPlayerRef.get().loadUrl(SAMPLE_URI, ImmutableList.of());
          return null;
        });
    MediaItem initialItem =
        new MediaItem.Builder()
            .setUri("ssai://dai.google.com/?assetKey=ABC&format=0&adsId=2")
            .setTag("initialTag")
            .build();
    MediaItem updatedItem =
        initialItem.buildUpon().setMediaId("updated").setTag("updatedTag").build();
    player.setMediaSource(imaFactory.createMediaSource(initialItem));
    player.prepare();
    runMainLooperUntil(contentSourceCreated::get);

    player.replaceMediaItem(/* index= */ 0, updatedItem);
    advance(player).untilPendingCommandsAreFullyHandled();
    VideoProgressUpdate progress = streamPlayerRef.get().getContentProgress();

    assertThat(progress)
        .isEqualTo(new VideoProgressUpdate(/* currentTimeMs= */ 0, /* durationMs= */ C.TIME_UNSET));
  }

  private static final String SAMPLE_URI = "http://google.com/video.mpd";

  private void setupMocks() {
    AtomicReference<StreamDisplayContainer> displayContainer = new AtomicReference<>();
    when(mockImaFactory.createAdsLoader(any(), any(), any(StreamDisplayContainer.class)))
        .thenAnswer(invocation -> {
          StreamDisplayContainer container = invocation.getArgument(2);
          displayContainer.set(container);
          container.getVideoStreamPlayer().addCallback(mockStreamPlayerCallback);
          return mockAdsLoader;
        });
    List<AdsLoadedListener> adsLoadedListeners = new ArrayList<>();
    doAnswer(
            invocation -> {
              adsLoadedListeners.add(invocation.getArgument(0));
              return null;
            })
        .when(mockAdsLoader)
        .addAdsLoadedListener(any());
    when(mockAdsLoader.requestStream(any()))
        .thenAnswer(
            (Answer<Object>)
                unused -> {
                  for (AdsLoadedListener listener : adsLoadedListeners) {
                    listener.onAdsManagerLoaded(mockAdsManagerLoadedEvent);
                  }
                  if (displayContainer.get() != null) {
                    displayContainer
                        .get()
                        .getVideoStreamPlayer()
                        .loadUrl(SAMPLE_URI, new ArrayList<>());
                  }
                  return null;
                });
    when(mockAdsManagerLoadedEvent.getStreamManager()).thenReturn(mockStreamManager);
    when(mockImaFactory.createAdsRenderingSettings()).thenReturn(mockAdsRenderingSettings);
  }
}
