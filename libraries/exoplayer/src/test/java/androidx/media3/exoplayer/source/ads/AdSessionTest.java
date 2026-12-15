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
package androidx.media3.exoplayer.source.ads;

import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.ADS_ID;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.AD_MEDIA_ITEM_0;
import static androidx.media3.exoplayer.source.ads.AdPlaybackTrackerTestUtil.AD_MEDIA_ITEM_1;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.AdViewProvider;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Metadata;
import androidx.media3.common.Player;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnit;
import org.mockito.junit.MockitoRule;

/** Unit tests for {@link AdSession}, independent of a {@link Player}. */
@RunWith(AndroidJUnit4.class)
public final class AdSessionTest {

  private static final AdViewProvider AD_VIEW_PROVIDER = () -> null;

  @Rule public final MockitoRule mockito = MockitoJUnit.rule();

  @Mock private AdPlaybackTracker.SdkBridge mockSdkBridge;

  private List<AdPlaybackState> eventListenerStates;
  private List<AdPlaybackState> callbackStates;
  private AdSession.Callback callback;

  @Before
  public void setUp() {
    eventListenerStates = new ArrayList<>();
    callbackStates = new ArrayList<>();
    callback =
        new AdSession.Callback() {
          @Override
          public void onAdPlaybackStateChanged(AdSession session, AdPlaybackState adPlaybackState) {
            callbackStates.add(adPlaybackState);
          }

          @Override
          public void notifyBridge(Consumer<AdPlaybackTracker.SdkBridge> action) {
            action.accept(mockSdkBridge);
          }
        };
  }

  @Test
  public void publishAdPlaybackState_initialState_publishesToEventListenerAndCallback() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);

    session.publishAdPlaybackState();

    assertThat(eventListenerStates).containsExactly(initialState);
    assertThat(callbackStates).containsExactly(initialState);
    assertThat(session.getAdPlaybackState()).isEqualTo(initialState);
  }

  @Test
  public void startAd_firstAdOfSession_notifiesAdGroupStartedAndAdStarted() {
    AdSession session = createSession(createTwoAdState());

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    assertThat(session.isInAdGroup()).isTrue();
    assertThat(session.isPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)).isTrue();
  }

  @Test
  public void startAd_sameAdTwice_notifiesOnce() {
    AdSession session = createSession(createTwoAdState());

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void startAd_nextAdInSameAdGroup_notifiesAdStartedOnly() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    verify(mockSdkBridge, never()).onAdGroupEnded(any(), anyInt());
  }

  @Test
  public void startAd_adInDifferentAdGroup_endsPreviousAdGroupFirst() {
    AdSession session = createSession(createTwoAdGroupState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.startAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 1);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);
  }

  @Test
  public void startAd_unsetIndices_isIgnored() {
    AdSession session = createSession(createTwoAdState());

    session.startAd(C.INDEX_UNSET, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.startAd(/* adGroupIndex= */ 0, C.INDEX_UNSET, /* playWhenReady= */ true);

    verifyNoMoreInteractions(mockSdkBridge);
    assertThat(session.isInAdGroup()).isFalse();
  }

  @Test
  public void setPlayWhenReady_togglesWhilePlayingAd_notifiesPausedAndResumedOnTransitionsOnly() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.setPlayWhenReady(false);
    session.setPlayWhenReady(false);
    session.setPlayWhenReady(true);
    session.setPlayWhenReady(true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdPaused(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdResumed(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder.verifyNoMoreInteractions();
  }

  @Test
  public void setPlayWhenReady_adStartedWhilePaused_notifiesResumedOnly() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ false);

    session.setPlayWhenReady(true);

    verify(mockSdkBridge).onAdResumed(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdPaused(any(), anyInt(), anyInt());
  }

  @Test
  public void setPlayWhenReady_notPlayingAd_isIgnored() {
    AdSession session = createSession(createTwoAdState());

    session.setPlayWhenReady(false);

    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void handleAdEnded_autoTransitionFromAvailableAd_marksPlayedAndNotifiesAdCompleted() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    assertThat(session.getAdPlaybackState())
        .isEqualTo(initialState.withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    assertThat(eventListenerStates).containsExactly(session.getAdPlaybackState());
  }

  @Test
  public void handleAdEnded_autoTransitionFromUnstartedAd_startsAdBeforeCompletingIt() {
    AdSession session = createSession(createTwoAdState());

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
  }

  @Test
  public void handleAdEnded_autoTransitionFromSkippedAd_startsAdAndNotifiesAdSkipped() {
    AdSession session = createSession(createTwoAdState());
    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdSkipped(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdCompleted(any(), anyInt(), anyInt());
  }

  @Test
  public void handleAdEnded_sameAdTwice_notifiesOnce() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
  }

  @Test
  public void handleAdEnded_unstartedAdTwice_notifiesOnce() {
    AdSession session = createSession(createTwoAdState());

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge).onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
  }

  @Test
  public void handleAdEnded_skipFromAvailableAd_marksSkippedAndNotifiesAdSkipped() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_SKIP,
        /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdSkipped(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdCompleted(any(), anyInt(), anyInt());
    assertThat(session.getAdPlaybackState())
        .isEqualTo(initialState.withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
  }

  @Test
  public void handleAdEnded_skipFromPlayedAd_isIgnored() {
    AdSession session =
        createSession(
            createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_SKIP,
        /* playWhenReady= */ true);

    verifyNoMoreInteractions(mockSdkBridge);
    assertThat(eventListenerStates).isEmpty();
  }

  @Test
  public void handleAdEnded_seekReason_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_SEEK,
        /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdCompleted(any(), anyInt(), anyInt());
    verify(mockSdkBridge, never()).onAdSkipped(any(), anyInt(), anyInt());
  }

  @Test
  public void handleAdEnded_activeAdEnded_ignoresSubsequentPauseResumeAndBuffering() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.setPlayWhenReady(false);
    session.setPlayWhenReady(true);
    session.notifyAdBuffering(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    verify(mockSdkBridge, never()).onAdPaused(any(), anyInt(), anyInt());
    verify(mockSdkBridge, never()).onAdResumed(any(), anyInt(), anyInt());
    verify(mockSdkBridge, never()).onAdBuffering(any(), anyInt(), anyInt());
    assertThat(session.isPlayingAd()).isFalse();
  }

  @Test
  public void endAdGroup_inAdGroup_notifiesAdGroupEndedAndResetsState() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.endAdGroup();

    verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    assertThat(session.isInAdGroup()).isFalse();
    assertThat(session.isPlayingAd()).isFalse();
  }

  @Test
  public void endAdGroup_notInAdGroup_doesNotNotifyAdGroupEnded() {
    AdSession session = createSession(createTwoAdState());

    session.endAdGroup();

    verify(mockSdkBridge, never()).onAdGroupEnded(any(), anyInt());
  }

  @Test
  public void endAdGroup_afterLastAdCompleted_notifiesAllAdsCompletedAfterAdGroupEnded() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 1,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());

    session.endAdGroup();

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, session.getAdPlaybackState());
  }

  @Test
  public void skipAd_availableAd_marksSkippedAndPublishes() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);

    boolean skipped = session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    assertThat(skipped).isTrue();
    AdPlaybackState expectedState =
        initialState.withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    assertThat(session.getAdPlaybackState()).isEqualTo(expectedState);
    assertThat(eventListenerStates).containsExactly(expectedState);
    assertThat(callbackStates).containsExactly(expectedState);
  }

  @Test
  public void skipAd_playedAd_isIgnored() {
    AdSession session =
        createSession(
            createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));

    boolean skipped = session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    assertThat(skipped).isFalse();
    assertThat(eventListenerStates).isEmpty();
  }

  @Test
  public void skipAd_indexBeyondLoadedAdsWithUnsetAdCount_marksSkipped() {
    AdPlaybackState initialState = new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L);
    AdSession session = createSession(initialState);

    boolean skipped = session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2);

    assertThat(skipped).isTrue();
    assertThat(session.getAdPlaybackState().getAdGroup(/* adGroupIndex= */ 0).states[2])
        .isEqualTo(AdPlaybackState.AD_STATE_SKIPPED);
  }

  @Test
  public void skipAd_indexBeyondAdCount_isIgnored() {
    AdSession session = createSession(createTwoAdState());

    assertThat(session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2)).isFalse();
    assertThat(session.skipAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0)).isFalse();

    assertThat(eventListenerStates).isEmpty();
  }

  @Test
  public void skipAd_lastUnplayedAdNotInAdGroup_notifiesAllAdsCompleted() {
    AdSession session =
        createSession(
            createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));

    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, session.getAdPlaybackState());
  }

  @Test
  public void skipAd_lastUnplayedAdWhileInAdGroup_doesNotNotifyAllAdsCompleted() {
    AdSession session =
        createSession(
            createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);

    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());
  }

  @Test
  public void skipAdGroup_withPlayedAndUnplayedAds_skipsUnplayedAdsOnly() {
    AdPlaybackState initialState =
        createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);

    boolean skipped = session.skipAdGroup(/* adGroupIndex= */ 0);
    boolean skippedAgain = session.skipAdGroup(/* adGroupIndex= */ 0);

    assertThat(skipped).isTrue();
    assertThat(skippedAgain).isFalse();
    AdPlaybackState.AdGroup adGroup = session.getAdPlaybackState().getAdGroup(0);
    assertThat(adGroup.states)
        .asList()
        .containsExactly(AdPlaybackState.AD_STATE_PLAYED, AdPlaybackState.AD_STATE_SKIPPED)
        .inOrder();
    assertThat(eventListenerStates).hasSize(1);
  }

  @Test
  public void skipAdGroup_invalidAdGroupIndex_isIgnored() {
    AdSession session = createSession(createTwoAdState());

    assertThat(session.skipAdGroup(/* adGroupIndex= */ 1)).isFalse();
    assertThat(session.skipAdGroup(/* adGroupIndex= */ -1)).isFalse();

    assertThat(eventListenerStates).isEmpty();
  }

  @Test
  public void skipAdGroup_livePostrollPlaceholder_isIgnored() {
    AdPlaybackState initialState =
        createTwoAdState().withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ true);
    AdSession session = createSession(initialState);

    boolean skipped = session.skipAdGroup(/* adGroupIndex= */ 1);

    assertThat(skipped).isFalse();
    assertThat(session.getAdPlaybackState()).isEqualTo(initialState);
    assertThat(eventListenerStates).isEmpty();
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void handlePrepareError_livePostrollPlaceholder_isIgnored() {
    AdPlaybackState initialState =
        createTwoAdState().withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ true);
    AdSession session = createSession(initialState);
    IOException error = new IOException("prepare failed");

    session.handlePrepareError(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, error);

    assertThat(session.getAdPlaybackState()).isEqualTo(initialState);
    assertThat(eventListenerStates).isEmpty();
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void setAdPlaybackState_changedState_publishesOnce() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);
    AdPlaybackState updatedState =
        initialState.withAdDurationsUs(/* adGroupIndex= */ 0, 1_000L, 2_000L);

    boolean changed = session.setAdPlaybackState(updatedState);
    boolean changedAgain = session.setAdPlaybackState(updatedState);

    assertThat(changed).isTrue();
    assertThat(changedAgain).isFalse();
    assertThat(eventListenerStates).containsExactly(updatedState);
  }

  @Test
  public void setAdPlaybackState_allAdsPlayedNotInAdGroup_notifiesAllAdsCompleted() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);
    AdPlaybackState allPlayedState =
        initialState
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    session.setAdPlaybackState(allPlayedState);
    session.setAdPlaybackState(allPlayedState.withAdDurationsUs(/* adGroupIndex= */ 0, 1L, 2L));

    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, allPlayedState);
  }

  @Test
  public void setIsDynamic_afterDynamicToStatic_notifiesAllAdsCompleted() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    AdSession session = createSession(initialState);
    session.setAdPlaybackState(initialState.withAdDurationsUs(/* adGroupIndex= */ 0, 1L, 2L));
    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());

    session.setIsDynamic(false);

    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, session.getAdPlaybackState());
  }

  @Test
  public void setIsDynamic_falseWithoutPriorTrueCall_notifiesAllAdsCompleted() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    AdSession session = createSession(initialState);

    session.setIsDynamic(false);

    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, initialState);
  }

  @Test
  public void setIsDynamic_onlyLivePostrollPlaceholder_doesNotNotifyAllAdsCompleted() {
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID)
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false);
    AdSession session = createSession(initialState);

    session.setIsDynamic(false);

    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());
  }

  @Test
  public void setIsDynamic_falseWhileInAdGroup_defersAllAdsCompletedUntilAdGroupEnded() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 1,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    session.setIsDynamic(false);
    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());
    // Only when the ad group is ended, the all ads completed event is notified.
    session.endAdGroup();

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, session.getAdPlaybackState());
  }

  @Test
  public void setIsDynamic_afterStop_doesNotNotifyAllAdsCompleted() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    AdSession session = createSession(initialState);
    session.stop();

    session.setIsDynamic(false);

    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());
  }

  @Test
  public void setIsDynamic_falseCalledTwice_notifiesAllAdsCompletedOnce() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    AdSession session = createSession(initialState);

    session.setIsDynamic(false);
    session.setIsDynamic(false);

    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, initialState);
  }

  @Test
  public void setIsDynamic_revertedToTrueWithNewAdGroup_notifiesAgainWhenStatic() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    AdSession session = createSession(initialState);
    session.setIsDynamic(false);
    AdPlaybackState stateWithNewAdGroup =
        initialState
            .withNewAdGroup(/* adGroupIndex= */ 1, /* adGroupTimeUs= */ 10 * C.MICROS_PER_SECOND)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_1);
    AdPlaybackState stateWithSecondPlayedAdGroup =
        stateWithNewAdGroup.withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);
    session.setIsDynamic(true);
    session.setAdPlaybackState(stateWithNewAdGroup);
    session.setAdPlaybackState(stateWithSecondPlayedAdGroup);
    verify(mockSdkBridge).onAllAdsCompleted(eq(ADS_ID), any());

    session.setIsDynamic(false);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, initialState);
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, stateWithSecondPlayedAdGroup);
  }

  @Test
  public void setIsDynamic_roundTripWithoutNewAds_notifiesAllAdsCompletedOnce() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    AdSession session = createSession(initialState);
    session.setIsDynamic(false);
    session.setIsDynamic(true);
    session.setAdPlaybackState(initialState.withAdDurationsUs(/* adGroupIndex= */ 0, 1L, 2L));

    session.setIsDynamic(false);

    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, initialState);
    verify(mockSdkBridge).onAllAdsCompleted(eq(ADS_ID), any());
  }

  @Test
  public void resetAllAds_staticWithLivePostrollPlaceholder_resetsAllAdsCompletedFlag() {
    AdPlaybackState initialState =
        createTwoAdState()
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ false)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    AdSession session = createSession(initialState);
    session.setIsDynamic(false);

    session.resetAllAds(/* resetErrorAds= */ true);
    session.setAdPlaybackState(initialState);

    verify(mockSdkBridge, times(2)).onAllAdsCompleted(ADS_ID, initialState);
  }

  @Test
  public void setAdPlaybackState_reactivatingEndedAd_removesFromEndedAdsAndResetsCompletionFlags() {
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0);
    AdSession session = createSession(initialState);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.endAdGroup();
    session.notifyContentCompleted();

    session.setAdPlaybackState(
        session.getAdPlaybackState().withResetAdGroup(/* adGroupIndex= */ 0));
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.endAdGroup();
    session.notifyContentCompleted();

    verify(mockSdkBridge, times(2))
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, times(2)).onAllAdsCompleted(eq(ADS_ID), any());
    verify(mockSdkBridge, times(2)).onContentCompleted(ADS_ID);
  }

  @Test
  public void setAdPlaybackState_addingNewAdGroupAfterAllAdsCompleted_resetsAllAdsCompletedFlag() {
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);
    session.endAdGroup();

    AdPlaybackState stateWithNewAdGroup =
        session
            .getAdPlaybackState()
            .withNewAdGroup(/* adGroupIndex= */ 1, /* adGroupTimeUs= */ 10 * C.MICROS_PER_SECOND)
            .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_1);
    session.setAdPlaybackState(stateWithNewAdGroup);
    session.setAdPlaybackState(
        stateWithNewAdGroup.withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0));

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, initialState);
    inOrder
        .verify(mockSdkBridge)
        .onAllAdsCompleted(
            ADS_ID,
            stateWithNewAdGroup.withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0));
  }

  @Test
  public void setAdPlaybackState_unplayedAdMarkedError_notifiesAdErrorAndAllAdsCompleted() {
    AdPlaybackState initialState =
        createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);
    AdPlaybackState updatedState =
        initialState.withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    session.setAdPlaybackState(updatedState);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 1,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdError(
            eq(ADS_ID),
            /* adGroupIndex= */ eq(0),
            /* adIndexInAdGroup= */ eq(1),
            any(IOException.class));
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, updatedState);
    verify(mockSdkBridge, never()).onAdStarted(any(), anyInt(), anyInt());
  }

  @Test
  public void setAdPlaybackState_unplayedAdMarkedPlayed_addsToEndedAdsAndNotifiesAllAdsCompleted() {
    AdPlaybackState initialState =
        createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);
    AdPlaybackState updatedState =
        initialState.withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    session.setAdPlaybackState(updatedState);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 1,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, updatedState);
    verify(mockSdkBridge, never()).onAdStarted(any(), anyInt(), anyInt());
    verify(mockSdkBridge, never()).onAdCompleted(any(), anyInt(), anyInt());
  }

  @Test
  public void setAdPlaybackState_withRemovedAdGroup_syncsNonRemovedAdGroupsOnly() {
    AdPlaybackState initialState = createTwoAdGroupState();
    AdSession session = createSession(initialState);
    AdPlaybackState updatedState =
        initialState
            .withRemovedAdGroupCount(1)
            .withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);

    session.setAdPlaybackState(updatedState);

    assertThat(session.getAdPlaybackState()).isEqualTo(updatedState);
    verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, updatedState);
  }

  @Test
  public void setAdPlaybackState_invalidModification_throwsIllegalStateException() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);
    AdPlaybackState stateWithOtherAdsId =
        new AdPlaybackState("otherAdsId", /* adGroupTimesUs...= */ 0L);
    AdPlaybackState stateWithFewerAdGroups = new AdPlaybackState(ADS_ID);

    assertThrows(
        IllegalStateException.class, () -> session.setAdPlaybackState(stateWithOtherAdsId));
    assertThrows(
        IllegalStateException.class, () -> session.setAdPlaybackState(stateWithFewerAdGroups));

    assertThat(session.getAdPlaybackState()).isEqualTo(initialState);
    assertThat(eventListenerStates).isEmpty();
  }

  @Test
  public void resetAllAds_withResetErrorAdsTrue_resetsPlayedSkippedAndErroredAds() {
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 3)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, AD_MEDIA_ITEM_1)
            .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, AD_MEDIA_ITEM_0)
            .withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2)
            .withAdResumePositionUs(5_000_000L);
    AdSession session = createSession(initialState);
    session.notifyContentCompleted();

    session.resetAllAds(/* resetErrorAds= */ true);
    session.notifyContentCompleted();

    AdPlaybackState resetState = session.getAdPlaybackState();
    assertThat(resetState.adResumePositionUs).isEqualTo(0L);
    assertThat(resetState.getAdGroup(0).states)
        .asList()
        .containsExactly(
            AdPlaybackState.AD_STATE_AVAILABLE,
            AdPlaybackState.AD_STATE_AVAILABLE,
            AdPlaybackState.AD_STATE_AVAILABLE)
        .inOrder();
    verify(mockSdkBridge, times(2)).onContentCompleted(ADS_ID);
  }

  @Test
  public void resetAllAds_withResetErrorAdsFalse_preservesErroredAdsAndResetsPlayedAndSkippedAds() {
    AdPlaybackState initialState =
        new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
            .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 3)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, AD_MEDIA_ITEM_1)
            .withSkippedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1)
            .withAvailableAdMediaItem(
                /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, AD_MEDIA_ITEM_0)
            .withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2);
    AdSession session = createSession(initialState);

    session.resetAllAds(/* resetErrorAds= */ false);

    assertThat(session.getAdPlaybackState().getAdGroup(0).states)
        .asList()
        .containsExactly(
            AdPlaybackState.AD_STATE_AVAILABLE,
            AdPlaybackState.AD_STATE_AVAILABLE,
            AdPlaybackState.AD_STATE_ERROR)
        .inOrder();
    verify(mockSdkBridge, never()).onAdError(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void resetAllAds_withRemovedAdGroup_resetsNonRemovedAdGroupsOnly() {
    AdPlaybackState initialState =
        createTwoAdGroupState()
            .withRemovedAdGroupCount(1)
            .withPlayedAd(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);

    session.resetAllAds(/* resetErrorAds= */ true);

    AdPlaybackState resetState = session.getAdPlaybackState();
    assertThat(resetState.removedAdGroupCount).isEqualTo(1);
    assertThat(resetState.getAdGroup(/* adGroupIndex= */ 1).states)
        .asList()
        .containsExactly(AdPlaybackState.AD_STATE_AVAILABLE);
  }

  @Test
  public void handlePrepareComplete_validAdIndex_notifiesAdPrepareCompleted() {
    AdSession session = createSession(createTwoAdState());

    session.handlePrepareComplete(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    verify(mockSdkBridge)
        .onAdPrepareCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
  }

  @Test
  public void handlePrepareComplete_invalidIndices_isIgnored() {
    AdPlaybackState initialState =
        createTwoAdGroupState()
            .withRemovedAdGroupCount(1)
            .withLivePostrollPlaceholderAppended(/* isServerSideInserted= */ true);
    AdSession session = createSession(initialState);

    session.handlePrepareComplete(C.INDEX_UNSET, /* adIndexInAdGroup= */ 0);
    session.handlePrepareComplete(/* adGroupIndex= */ 1, C.INDEX_UNSET);
    session.handlePrepareComplete(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    session.handlePrepareComplete(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 1);
    session.handlePrepareComplete(/* adGroupIndex= */ 2, /* adIndexInAdGroup= */ 0);
    session.handlePrepareComplete(/* adGroupIndex= */ 3, /* adIndexInAdGroup= */ 0);

    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void handlePrepareError_unplayedAd_marksErrorThenNotifiesAdErrorThenAllAdsCompleted() {
    AdPlaybackState initialState =
        createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);
    IOException error = new IOException("prepare failed");

    session.handlePrepareError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, error);

    AdPlaybackState expectedState =
        initialState.withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    assertThat(eventListenerStates).containsExactly(expectedState);
    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdError(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, error);
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, expectedState);
  }

  @Test
  public void handlePrepareError_playedAd_notifiesAdErrorWithoutStateChange() {
    AdSession session =
        createSession(
            createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    IOException error = new IOException("prepare failed");

    session.handlePrepareError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, error);

    assertThat(eventListenerStates).isEmpty();
    verify(mockSdkBridge)
        .onAdError(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, error);
  }

  @Test
  public void handlePrepareError_invalidIndices_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    IOException error = new IOException("prepare failed");

    session.handlePrepareError(C.INDEX_UNSET, /* adIndexInAdGroup= */ 0, error);
    session.handlePrepareError(/* adGroupIndex= */ 0, C.INDEX_UNSET, error);
    session.handlePrepareError(/* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, error);
    session.handlePrepareError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, error);

    assertThat(eventListenerStates).isEmpty();
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void handlePlaybackError_unplayedAd_marksErrorAndNotifiesAdErrorOnly() {
    AdPlaybackState initialState =
        createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(initialState);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);
    Exception error = new Exception("playback failed");

    session.handlePlaybackError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, error);

    assertThat(eventListenerStates)
        .containsExactly(
            initialState.withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1));
    verify(mockSdkBridge)
        .onAdError(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, error);
    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());
  }

  @Test
  public void reconcileActiveAd_activeAdSkippedAndPlayerLeftAdGroup_notifiesSkippedAndGroupEnded() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    session.reconcileActiveAd(/* isPlayingAdInSession= */ false, C.INDEX_UNSET, C.INDEX_UNSET);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdSkipped(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    assertThat(session.isInAdGroup()).isFalse();
  }

  @Test
  public void reconcileActiveAd_activeAdSkippedAndPlayerMovedToNextAd_staysInAdGroup() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    session.reconcileActiveAd(
        /* isPlayingAdInSession= */ true,
        /* currentAdGroupIndex= */ 0,
        /* currentAdIndexInAdGroup= */ 1);

    verify(mockSdkBridge).onAdSkipped(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdGroupEnded(any(), anyInt());
    assertThat(session.isInAdGroup()).isTrue();
    assertThat(session.isPlayingAd()).isFalse();
  }

  @Test
  public void reconcileActiveAd_stillPlayingSameAd_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    session.reconcileActiveAd(
        /* isPlayingAdInSession= */ true,
        /* currentAdGroupIndex= */ 0,
        /* currentAdIndexInAdGroup= */ 0);

    verify(mockSdkBridge, never()).onAdSkipped(any(), anyInt(), anyInt());
    assertThat(session.isPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)).isTrue();
  }

  @Test
  public void reconcileActiveAd_activeAdStillAvailable_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.reconcileActiveAd(/* isPlayingAdInSession= */ false, C.INDEX_UNSET, C.INDEX_UNSET);

    verify(mockSdkBridge, never()).onAdGroupEnded(any(), anyInt());
    assertThat(session.isPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)).isTrue();
  }

  @Test
  public void
      reconcileActiveAd_lastAdMarkedPlayedAndPlayerLeftAdGroup_notifiesGroupEndedAndAllAdsCompletedWithoutAdCompleted() {
    AdSession session =
        createSession(
            createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);
    session.setAdPlaybackState(
        session
            .getAdPlaybackState()
            .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1));

    session.reconcileActiveAd(/* isPlayingAdInSession= */ false, C.INDEX_UNSET, C.INDEX_UNSET);

    verify(mockSdkBridge, never()).onAdCompleted(any(), anyInt(), anyInt());
    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    inOrder.verify(mockSdkBridge).onAllAdsCompleted(ADS_ID, session.getAdPlaybackState());
    assertThat(session.isInAdGroup()).isFalse();
  }

  @Test
  public void notifyAdBuffering_matchesPlayingAd_notifiesAdBuffering() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.notifyAdBuffering(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    session.notifyAdBuffering(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);

    verify(mockSdkBridge).onAdBuffering(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never())
        .onAdBuffering(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
  }

  @Test
  public void notifyAdMetadata_matchesPlayingAd_notifiesAdMetadata() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 1_000_000L);

    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
  }

  @Test
  public void notifyAdMetadata_differentAdPlaying_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 1_000_000L);

    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, metadata);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_noActiveAdAndUnsetIndices_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    Metadata pendingMetadata = new Metadata(/* presentationTimeUs= */ 0L);
    Metadata ignoredMetadata = new Metadata(/* presentationTimeUs= */ 1_000_000L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, pendingMetadata);

    session.notifyAdMetadata(C.INDEX_UNSET, C.INDEX_UNSET, ignoredMetadata);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, pendingMetadata);
    verify(mockSdkBridge).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_noActiveAdAndOutOfRangeIndex_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 1_000_000L);

    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, metadata);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 2);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_noActiveAdAndPlayedAd_isIgnored() {
    AdSession session =
        createSession(
            createTwoAdState().withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 1_000_000L);

    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_afterStop_isIgnored() {
    AdSession session = createSession(createTwoAdState());
    session.stop();
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 1_000_000L);

    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_beforeStartAd_defersUntilStartAdInOrder() {
    AdSession session = createSession(createTwoAdState());
    Metadata firstMetadata = new Metadata(/* presentationTimeUs= */ 0L);
    Metadata secondMetadata = new Metadata(/* presentationTimeUs= */ 1L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, firstMetadata);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, secondMetadata);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, firstMetadata);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, secondMetadata);
  }

  @Test
  public void notifyAdMetadata_beforeStartAdOfDifferentAd_isDiscarded() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_differentUnplayedAdBeforeStart_replacesPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    Metadata firstAdMetadata = new Metadata(/* presentationTimeUs= */ 0L);
    Metadata secondAdMetadata = new Metadata(/* presentationTimeUs= */ 1L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, firstAdMetadata);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, secondAdMetadata);

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, secondAdMetadata);
    verify(mockSdkBridge).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_beforeStartAdWhenSkippedBeforeReady_isDiscarded() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyAdMetadata_beforeStartAdWhenErrorBeforeReady_isDiscarded() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    session.handlePrepareError(
        /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, new IOException("prepare error"));
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void handleAdPreempted_matchingAd_discardsPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, metadata);

    session.handleAdPreempted(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void handleAdPreempted_differentAd_preservesPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    session.handleAdPreempted(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
  }

  @Test
  public void handleAdPreempted_activeAd_clearsActiveAdAndBuffersPreemptingAdMetadata() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);

    session.handleAdPreempted(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    session.setPlayWhenReady(false);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    assertThat(session.isInAdGroup()).isTrue();
    assertThat(session.isPlayingAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)).isTrue();
    verify(mockSdkBridge, never()).onAdPaused(any(), anyInt(), anyInt());
    verify(mockSdkBridge, never()).onAdGroupEnded(any(), anyInt());
    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
  }

  @Test
  public void handleAdEnded_autoTransitionWithPendingMetadata_flushesMetadata() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
    inOrder
        .verify(mockSdkBridge)
        .onAdCompleted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
  }

  @Test
  public void handleAdEnded_seekReason_discardsPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);

    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_SEEK,
        /* playWhenReady= */ true);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void handlePlayerDetached_inAdGroup_endsAdGroupAndDiscardsPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 1,
        new Metadata(/* presentationTimeUs= */ 0L));

    session.handlePlayerDetached();
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdGroupEnded(ADS_ID, /* adGroupIndex= */ 0);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void handlePlayerDetached_notInAdGroup_discardsPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        new Metadata(/* presentationTimeUs= */ 0L));

    session.handlePlayerDetached();
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdGroupEnded(any(), anyInt());
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void handlePlayerDetached_notInAdGroupWithAllAdsPlayed_doesNotNotifyAllAdsCompleted() {
    AdSession session =
        createSession(
            createTwoAdState()
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1));

    session.handlePlayerDetached();

    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());
  }

  @Test
  public void notifyAdMetadata_beforeStartAdWhenOnAdStartedStopsSession_isNotDelivered() {
    AdSession[] sessionHolder = new AdSession[1];
    doAnswer(invocation -> {
          sessionHolder[0].stop();
          return null;
        })
        .when(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    AdSession session = createSession(createTwoAdState());
    sessionHolder[0] = session;
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        new Metadata(/* presentationTimeUs= */ 0L));

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void startAd_afterSkipAdGroup_doesNotDeliverPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        new Metadata(/* presentationTimeUs= */ 0L));
    session.skipAdGroup(/* adGroupIndex= */ 0);

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void startAd_afterResetAllAds_deliversPendingMetadata() {
    AdSession session =
        createSession(
            createTwoAdState()
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1)
                .withAdResumePositionUs(5_000_000L));
    Metadata metadata = new Metadata(/* presentationTimeUs= */ 0L);
    session.notifyAdMetadata(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
    session.resetAllAds(/* resetErrorAds= */ true);

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdMetadata(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, metadata);
  }

  @Test
  public void startAd_afterSetAdPlaybackStatePlayed_doesNotDeliverPendingMetadata() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        new Metadata(/* presentationTimeUs= */ 0L));
    session.setAdPlaybackState(
        initialState.withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void startAd_afterSetAdPlaybackStateError_doesNotDeliverPendingMetadata() {
    AdPlaybackState initialState = createTwoAdState();
    AdSession session = createSession(initialState);
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        new Metadata(/* presentationTimeUs= */ 0L));
    session.setAdPlaybackState(
        initialState.withAdLoadError(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0));

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void startAd_afterEndAdGroup_doesNotDeliverPendingMetadata() {
    AdSession session = createSession(createTwoAdState());
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 1,
        new Metadata(/* presentationTimeUs= */ 0L));
    session.endAdGroup();

    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);

    verify(mockSdkBridge).onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    verify(mockSdkBridge, never()).onAdMetadata(any(), anyInt(), anyInt(), any());
  }

  @Test
  public void notifyContentCompleted_calledTwice_notifiesOnce() {
    AdSession session = createSession(createTwoAdState());

    session.notifyContentCompleted();
    session.notifyContentCompleted();

    verify(mockSdkBridge).onContentCompleted(ADS_ID);
  }

  @Test
  public void stop_activeSession_notifiesSessionStoppedWithFinalState() {
    AdSession session = createSession(createTwoAdState());
    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);
    session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);

    session.stop();

    verify(mockSdkBridge).onSessionStopped(ADS_ID, session.getAdPlaybackState());
  }

  @Test
  public void stop_beforeStart_doesNotNotifySessionStopped() {
    AdSession session = createSession(createTwoAdState());

    session.stop();

    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void stop_whilePlayingAd_resetsActiveAd() {
    AdSession session = createSession(createTwoAdState());
    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, /* playWhenReady= */ true);

    session.stop();
    session.setPlayWhenReady(false);
    session.setPlayWhenReady(true);
    session.notifyAdBuffering(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    session.notifyAdMetadata(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        new Metadata(/* presentationTimeUs= */ 0L));
    session.handleAdEnded(
        /* adGroupIndex= */ 0,
        /* adIndexInAdGroup= */ 0,
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
        /* playWhenReady= */ true);
    session.endAdGroup();
    session.startAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, /* playWhenReady= */ true);
    session.handlePlaybackError(
        /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, new IOException("playback error"));
    session.handlePrepareComplete(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1);
    session.handlePrepareError(
        /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, new IOException("prepare error"));
    session.notifyContentCompleted();

    assertThat(session.skipAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1)).isFalse();
    assertThat(session.skipAdGroup(/* adGroupIndex= */ 0)).isFalse();
    assertThat(eventListenerStates).isEmpty();
    assertThat(session.isInAdGroup()).isFalse();
    assertThat(session.isPlayingAd()).isFalse();
    InOrder inOrder = inOrder(mockSdkBridge);
    inOrder
        .verify(mockSdkBridge)
        .onSessionStarted(ADS_ID, MediaItem.EMPTY, AD_VIEW_PROVIDER, /* volume= */ 1f);
    inOrder.verify(mockSdkBridge).onAdGroupStarted(ADS_ID, /* adGroupIndex= */ 0);
    inOrder
        .verify(mockSdkBridge)
        .onAdStarted(ADS_ID, /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0);
    inOrder.verify(mockSdkBridge).onSessionStopped(ADS_ID, session.getAdPlaybackState());
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void endAdGroup_afterStop_doesNotNotifyAllAdsCompleted() {
    AdSession session =
        createSession(
            createTwoAdState()
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0)
                .withPlayedAd(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1));
    session.stop();

    session.endAdGroup();

    verify(mockSdkBridge, never()).onAllAdsCompleted(any(), any());
  }

  @Test
  public void start_afterSetVolume_passesLatestVolumeToOnSessionStarted() {
    AdSession session = createSession(createTwoAdState(), /* initialVolume= */ 1f);
    session.setVolume(0.5f);

    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);

    verify(mockSdkBridge)
        .onSessionStarted(ADS_ID, MediaItem.EMPTY, AD_VIEW_PROVIDER, /* volume= */ 0.5f);
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void start_calledTwice_notifiesOnSessionStartedOnce() {
    AdSession session = createSession(createTwoAdState(), /* initialVolume= */ 1f);
    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);

    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);

    verify(mockSdkBridge)
        .onSessionStarted(ADS_ID, MediaItem.EMPTY, AD_VIEW_PROVIDER, /* volume= */ 1f);
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void start_afterStop_doesNotNotifyOnSessionStarted() {
    AdSession session = createSession(createTwoAdState(), /* initialVolume= */ 1f);
    session.stop();

    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);

    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void setVolume_beforeStart_doesNotNotifyOnVolumeChanged() {
    AdSession session = createSession(createTwoAdState(), /* initialVolume= */ 1f);

    session.setVolume(0.5f);

    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void setVolume_whenVolumeChanges_notifiesOnVolumeChanged() {
    AdSession session = createSession(createTwoAdState(), /* initialVolume= */ 1f);
    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);

    session.setVolume(0.5f);

    verify(mockSdkBridge)
        .onSessionStarted(ADS_ID, MediaItem.EMPTY, AD_VIEW_PROVIDER, /* volume= */ 1f);
    verify(mockSdkBridge).onVolumeChanged(ADS_ID, /* volume= */ 0.5f);
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void setVolume_whenVolumeMatchesLastReported_doesNotNotifyAgain() {
    AdSession session = createSession(createTwoAdState(), /* initialVolume= */ 0.5f);
    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);
    session.setVolume(0.5f);
    session.setVolume(0.25f);

    session.setVolume(0.25f);

    verify(mockSdkBridge)
        .onSessionStarted(ADS_ID, MediaItem.EMPTY, AD_VIEW_PROVIDER, /* volume= */ 0.5f);
    verify(mockSdkBridge).onVolumeChanged(ADS_ID, /* volume= */ 0.25f);
    verifyNoMoreInteractions(mockSdkBridge);
  }

  @Test
  public void setVolume_afterStop_doesNotNotifyOnVolumeChanged() {
    AdSession session = createSession(createTwoAdState(), /* initialVolume= */ 1f);
    session.start(MediaItem.EMPTY, AD_VIEW_PROVIDER);
    session.stop();

    session.setVolume(0.25f);

    verify(mockSdkBridge)
        .onSessionStarted(ADS_ID, MediaItem.EMPTY, AD_VIEW_PROVIDER, /* volume= */ 1f);
    verify(mockSdkBridge).onSessionStopped(ADS_ID, session.getAdPlaybackState());
    verifyNoMoreInteractions(mockSdkBridge);
  }

  private AdSession createSession(AdPlaybackState initialAdPlaybackState) {
    return createSession(initialAdPlaybackState, /* initialVolume= */ 1f);
  }

  private AdSession createSession(AdPlaybackState initialAdPlaybackState, float initialVolume) {
    AdsLoader.EventListener eventListener =
        new AdsLoader.EventListener() {
          @Override
          public void onAdPlaybackState(AdPlaybackState adPlaybackState) {
            eventListenerStates.add(adPlaybackState);
          }
        };
    return new AdSession(eventListener, initialAdPlaybackState, callback, initialVolume);
  }

  /** Returns a state with a single preroll ad group containing two available ads. */
  private static AdPlaybackState createTwoAdState() {
    return new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 2)
        .withAvailableAdMediaItem(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
        .withAvailableAdMediaItem(
            /* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 1, AD_MEDIA_ITEM_1);
  }

  /** Returns a state with a preroll and a midroll ad group, each containing one available ad. */
  private static AdPlaybackState createTwoAdGroupState() {
    return new AdPlaybackState(ADS_ID, /* adGroupTimesUs...= */ 0L, 10 * C.MICROS_PER_SECOND)
        .withAdCount(/* adGroupIndex= */ 0, /* adCount= */ 1)
        .withAvailableAdMediaItem(/* adGroupIndex= */ 0, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_0)
        .withAdCount(/* adGroupIndex= */ 1, /* adCount= */ 1)
        .withAvailableAdMediaItem(
            /* adGroupIndex= */ 1, /* adIndexInAdGroup= */ 0, AD_MEDIA_ITEM_1);
  }
}
