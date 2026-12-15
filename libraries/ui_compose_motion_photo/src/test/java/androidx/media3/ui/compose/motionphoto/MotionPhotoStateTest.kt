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

package androidx.media3.ui.compose.motionphoto

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.Tracks
import androidx.media3.test.utils.FakePlayer
import androidx.media3.test.utils.createTestTracks
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.shadows.ShadowLooper

/**
 * Core lifecycle, command, and playback state tests for [MotionPhotoState] and
 * [rememberMotionPhotoState].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MotionPhotoStateTest {

  private val testError: PlaybackException = playbackError("Test error")

  @Test
  fun rememberMotionPhotoState_withMediaItemWithoutUri_throwsIllegalArgumentException() =
    runComposeUiTest {
      assertThrows(IllegalArgumentException::class.java) {
        setContent {
          val unused = rememberMotionPhotoState(player = null, mediaItem = MediaItem.EMPTY)
        }
      }
    }

  @Test
  fun rememberMotionPhotoState_withPlayer_replacesPlaylistAndPreparesAndPauses() =
    runComposeUiTest {
      val secondMediaItem = MediaItem.fromUri("file:///other_video.mp4")
      val player = FakePlayer(bufferingDelayMs = 0, playWhenReady = true)
      player.setMediaItems(listOf(testMediaItem, secondMediaItem))

      setContentWithMotionPhotoState(player = player, mediaItem = testMediaItem)

      assertThat(player.mediaItemCount).isEqualTo(1)
      assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_whenPlaylistAlreadyMatchesMediaItem_doesNotReplacePlaylist() =
    runComposeUiTest {
      val existingItem = testMediaItem.buildUpon().build()
      val player = FakePlayer(bufferingDelayMs = 0)
      player.setMediaItem(existingItem)
      player.prepare()

      setContentWithMotionPhotoState(player = player, mediaItem = testMediaItem)

      assertThat(player.mediaItemCount).isEqualTo(1)
      assertThat(player.currentMediaItem).isSameInstanceAs(existingItem)
    }

  @Test
  fun rememberMotionPhotoState_withoutSetMediaItemAndPlayPauseCommands_keepsPlaylistAndPlayState() =
    runComposeUiTest {
      val existingMediaItem = MediaItem.fromUri("file:///existing_video.mp4")
      val player =
        FakePlayer(bufferingDelayMs = 0, playWhenReady = false, throwWhenCommandUnavailable = true)
      player.setMediaItem(existingMediaItem)
      player.prepare()
      player.removeCommands(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_PLAY_PAUSE)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)

      state.showStillPhoto()
      state.playMotion()

      assertThat(player.currentMediaItem).isSameInstanceAs(existingMediaItem)
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun rememberMotionPhotoState_whenDisposed_doesNotPauseOrStopPlayer() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    var inComposition by mutableStateOf(true)
    setContent {
      if (inComposition) {
        val unused =
          rememberMotionPhotoState(
            player = player,
            mediaItem = testMediaItem,
            initialShowMotion = true,
          )
      }
    }
    assertThat(player.playWhenReady).isTrue()
    assertThat(player.playbackState).isEqualTo(Player.STATE_READY)

    inComposition = false

    runOnIdle {
      assertThat(player.playWhenReady).isTrue()
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
    }
  }

  @Test
  fun rememberMotionPhotoState_whenMediaItemUpdated_resetsMotionAndReplacesItemWithoutStopping() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      var currentItem by mutableStateOf(testMediaItem)
      lateinit var state: MotionPhotoState
      setContent { state = rememberMotionPhotoState(player = player, mediaItem = currentItem) }
      state.playMotion()
      assertThat(player.playWhenReady).isTrue()
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      val secondMediaItem = MediaItem.fromUri("file:///second_motion_photo.jpg")
      currentItem = secondMediaItem

      runOnIdle {
        assertThat(state.mediaItem).isEqualTo(secondMediaItem)
        assertThat(player.currentMediaItem).isEqualTo(secondMediaItem)
        assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
        assertThat(player.playWhenReady).isFalse()
        assertThat(state.visualState.isPhotoVisible).isTrue()
        verify(listener, never()).onPlaybackStateChanged(Player.STATE_IDLE)
      }
    }

  @Test
  fun rememberMotionPhotoState_withDefaultArguments_showsPhotoWithDefaultConfig() =
    runComposeUiTest {
      val state = setContentWithMotionPhotoState(player = null)

      assertThat(state.config).isEqualTo(MotionPhotoConfig.DEFAULT)
      assertThat(state.visualState.isPhotoVisible).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_withPreconfiguredPlayer_resetsRepeatModeAndRewindsToDefaultPosition() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      player.setMediaItem(testMediaItem)
      player.prepare()
      player.repeatMode = Player.REPEAT_MODE_ALL
      player.setPosition(400L)

      setContentWithMotionPhotoState(player = player, mediaItem = testMediaItem)

      assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_OFF)
      assertThat(player.currentPosition).isEqualTo(0L)
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun playMotionAndShowStillPhoto_updatesPlayWhenReadyAndReturnsToPhotoOnEnded() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state = setContentWithMotionPhotoState(player)

      state.playMotion()
      assertThat(player.playWhenReady).isTrue()
      player.renderFirstFrame(true)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isTrue()
      }

      state.showStillPhoto()

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()

      state.playMotion()
      assertThat(state.visualState.isPhotoVisible).isFalse()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
      assertThat(player.playWhenReady).isTrue()

      player.setPlaybackState(Player.STATE_ENDED)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isFalse()
      }
    }

  @Test
  fun toggle_togglesBetweenMotionAndStillPhotoAndReplaysAfterEnded() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithMotionPhotoState(player)

    // Initial toggle starts motion immediately before first frame renders.
    state.toggle()
    assertThat(player.playWhenReady).isTrue()
    player.renderFirstFrame(true)

    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isTrue()
    }

    // Toggling while motion is playing returns to the still photo.
    state.toggle()

    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.playWhenReady).isFalse()

    // Toggling again resumes motion; reaching STATE_ENDED resets the active motion state so the
    // next toggle replays motion from the start.
    state.toggle()
    player.setPlaybackState(Player.STATE_ENDED)

    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

    state.toggle()

    assertThat(state.visualState.isPhotoVisible).isFalse()
    assertThat(player.playWhenReady).isFalse()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
    assertThat(player.playWhenReady).isTrue()
  }

  @Test
  fun toggle_withoutPlayer_togglesMotionAndControlsAutoPlayOnAttach() = runComposeUiTest {
    var currentPlayer by mutableStateOf<Player?>(null)
    lateinit var state: MotionPhotoState
    setContent {
      state = rememberMotionPhotoState(player = currentPlayer, mediaItem = testMediaItem)
    }

    state.toggle()

    assertThat(state.visualState.isPhotoVisible).isTrue()

    // Toggling off before a player attaches cancels the queued motion request.
    state.toggle()

    val player1 = FakePlayer(bufferingDelayMs = 0)
    currentPlayer = player1

    runOnIdle { assertThat(player1.playWhenReady).isFalse() }

    // Toggling on while detached queues motion to start once a player attaches.
    currentPlayer = null
    runOnIdle { state.toggle() }

    val player2 = FakePlayer(bufferingDelayMs = 0)
    currentPlayer = player2

    runOnIdle { assertThat(player2.playWhenReady).isTrue() }
  }

  @Test
  fun showStillPhoto_whenAlreadyShowingStillPhoto_doesNotSyncOrSeek() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithMotionPhotoState(player)
    player.setPosition(300L)
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.showStillPhoto()

    assertThat(player.playWhenReady).isFalse()
    assertThat(player.currentPosition).isEqualTo(300L)
    verify(listener, never())
      .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
  }

  @Test
  fun playMotion_whenAlreadyPlayingMotion_doesNotSeek() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    mainClock.autoAdvance = false
    player.setPosition(300L)
    player.setPositionSupplierDrivenBy(mainClock.scheduler)
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.playMotion()

    assertThat(state.visualState.isPhotoVisible).isFalse()
    assertThat(player.playWhenReady).isTrue()
    assertThat(player.currentPosition).isEqualTo(300L)
    verify(listener, never())
      .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
  }

  @Test
  fun showStillPhoto_duringPhotoCrossfadeAfterEnded_forcesPhotoWithoutRestartingRewind() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state = setContentWithPlayingMotionPhotoState(player)
      mainClock.autoAdvance = false
      player.setPosition(300L)
      player.setPlaybackState(Player.STATE_ENDED)
      runOnIdle { mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2) }

      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
      assertThat(player.currentPosition).isEqualTo(0L)

      // Switching to looping afterward keeps the still photo shown, confirming showStillPhoto()
      // forced the still photo rather than leaving only the ended state.
      state.config = MotionPhotoConfig.LOOP

      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun config_whenLoopEnabledWhileStillPhotoRequested_keepsStillPhoto() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithMotionPhotoState(player)

    state.config = MotionPhotoConfig.LOOP

    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.repeatMode).isEqualTo(Player.REPEAT_MODE_ONE)
    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun showStillPhoto_afterRenderingFirstFrame_pausesImmediatelyAndRewindsAfterTransitionDuration() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state = setContentWithPlayingMotionPhotoState(player)
      mainClock.autoAdvance = false
      player.setPosition(300L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)

      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)

      // During the fade-in, the player is paused on its current frame without jumping to 0ms.
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
      assertThat(player.currentPosition).isEqualTo(300L)

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS / 2)

      // Once transitionDurationMs elapses, the player rewinds underneath the opaque photo.
      assertThat(player.currentPosition).isEqualTo(0L)
      assertThat(player.playWhenReady).isFalse()
    }

  @Test
  fun playMotion_afterPhotoCrossfadeCompletes_doesNotSeekAgainWhenResumingPlayback() =
    runComposeUiTest {
      val player =
        FakePlayer(
          bufferingDelayMs = 0,
          playlist =
            listOf(
              MediaItemData.Builder("motion_photo")
                .setMediaItem(testMediaItem)
                .setDefaultPositionUs(100_000L)
                .build()
            ),
        )
      val state = setContentWithPlayingMotionPhotoState(player)
      player.setPosition(300L)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
      val listener = mock(Player.Listener::class.java)
      player.addListener(listener)

      state.playMotion()

      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    }

  @Test
  fun rememberMotionPhotoState_whenPlaybackFails_fallsBackToPhoto() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    assertThat(state.visualState.isPhotoVisible).isFalse()

    player.setPlayerError(testError)

    runOnIdle { assertThat(state.visualState.isPhotoVisible).isTrue() }
  }

  @Test
  fun rememberMotionPhotoState_withPreloadedAudioOnlyTracks_keepsPhotoVisible() = runComposeUiTest {
    val player =
      FakePlayer(
        bufferingDelayMs = 0,
        playlist =
          listOf(
            MediaItemData.Builder("motion_photo")
              .setMediaItem(testMediaItem)
              .setTracks(createTestTracks(selectedVideoTrackIndex = null))
              .build()
          ),
      )
    val state = setContentWithPlayingMotionPhotoState(player)

    assertThat(state.visualState.isPhotoVisible).isTrue()
  }

  @Test
  fun toggle_withAudioOnlyTracks_showsStillPhotoAndPauses() = runComposeUiTest {
    val player =
      FakePlayer(
        bufferingDelayMs = 0,
        playlist =
          listOf(
            MediaItemData.Builder("motion_photo")
              .setMediaItem(testMediaItem)
              .setTracks(createTestTracks(selectedVideoTrackIndex = null))
              .build()
          ),
      )
    val state = setContentWithPlayingMotionPhotoState(player)

    state.toggle()

    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.playWhenReady).isFalse()

    // Even if video tracks appear later, the cancelled motion request keeps playback paused.
    player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))

    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(player.playWhenReady).isFalse()
    }
  }

  @Test
  fun rememberMotionPhotoState_whenTracksChange_updatesPhotoVisibility() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)

    player.setTracks(createTestTracks(selectedVideoTrackIndex = null))

    runOnIdle { assertThat(state.visualState.isPhotoVisible).isTrue() }

    player.setTracks(createTestTracks(selectedVideoTrackIndex = 0))
    runOnIdle { player.renderFirstFrame(true) }

    runOnIdle { assertThat(state.visualState.isPhotoVisible).isFalse() }

    // Clearing tracks to empty resets the first-frame gate until a new frame is rendered.
    player.setTracks(Tracks.EMPTY)

    runOnIdle { assertThat(state.visualState.isPhotoVisible).isTrue() }
  }

  @Test
  fun rememberMotionPhotoState_whenMediaItemUpdatedAfterPlayerError_clearsErrorAndPreparesNewItem() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      var currentItem by mutableStateOf(testMediaItem)
      lateinit var state: MotionPhotoState
      setContent {
        state =
          rememberMotionPhotoState(
            player = player,
            mediaItem = currentItem,
            initialShowMotion = true,
          )
      }
      player.renderFirstFrame(true)
      runOnIdle { assertThat(state.visualState.isPhotoVisible).isFalse() }

      player.setPlayerError(playbackError("First item error"))
      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playerError).isNotNull()
      }

      val secondMediaItem = MediaItem.fromUri("file:///second_motion_photo.jpg")
      currentItem = secondMediaItem
      runOnIdle { player.renderFirstFrame(true) }

      runOnIdle {
        assertThat(player.currentMediaItem).isEqualTo(secondMediaItem)
        assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
        assertThat(player.playerError).isNull()
        assertThat(state.visualState.isPhotoVisible).isFalse()
      }
    }

  @Test
  fun rememberMotionPhotoState_whenPlayerReplaced_unregistersListenerFromPreviousPlayer() =
    runComposeUiTest {
      val player1 = FakePlayer(bufferingDelayMs = 0)
      val player2 = FakePlayer(bufferingDelayMs = 0)
      var currentPlayer by mutableStateOf<Player?>(player1)
      lateinit var state: MotionPhotoState
      setContent {
        state =
          rememberMotionPhotoState(
            player = currentPlayer,
            mediaItem = testMediaItem,
            initialShowMotion = true,
          )
      }

      currentPlayer = player2
      runOnIdle { player2.renderFirstFrame(true) }

      // Error on detached player1 does not affect state.
      runOnIdle { player1.setPlayerError(playbackError("Detached error")) }

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player2.playWhenReady).isTrue()
      }

      // Error on active player2 falls back to still photo.
      player2.setPlayerError(playbackError("Active error"))

      runOnIdle { assertThat(state.visualState.isPhotoVisible).isTrue() }
    }

  @Test
  fun showStillPhoto_afterPlayerError_doesNotPrepareOrClearError() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    player.setPlayerError(testError)

    runOnIdle { state.showStillPhoto() }

    assertThat(state.visualState.isPhotoVisible).isTrue()
    assertThat(player.playbackState).isEqualTo(Player.STATE_IDLE)
    assertThat(player.playerError).isNotNull()
    assertThat(player.playWhenReady).isFalse()
  }

  @Test
  fun playMotion_afterPlayerError_repreparesPlayerAndRecovers() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    player.setPlayerError(testError)

    runOnIdle { state.playMotion() }
    player.renderFirstFrame(true)

    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      assertThat(player.playerError).isNull()
      assertThat(player.playWhenReady).isTrue()
    }
  }

  @Test
  fun playMotion_afterPlayerErrorOnBufferingPlayer_holdsPlayWhenReadyUntilFirstFrameAndTransition() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 1_000L)
      val state = setContentWithMotionPhotoState(player)
      ShadowLooper.idleMainLooper(1_000L, TimeUnit.MILLISECONDS)
      runOnIdle { player.setPlayerError(testError) }
      val listener = mock(Player.Listener::class.java)
      runOnIdle { player.addListener(listener) }
      mainClock.autoAdvance = false

      state.playMotion()

      assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
      assertThat(player.playWhenReady).isFalse()

      runOnIdle {
        verify(listener, never()).onPlayWhenReadyChanged(eq(true), anyInt())
        assertThat(state.visualState.isPhotoVisible).isTrue()
      }

      player.renderFirstFrame(true)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isFalse()
        assertThat(player.playWhenReady).isFalse()
      }

      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun toggle_afterPlayerError_repreparesPlayerAndRecoversOnFirstToggle() = runComposeUiTest {
    val player = FakePlayer(bufferingDelayMs = 0)
    val state = setContentWithPlayingMotionPhotoState(player)
    player.setPlayerError(testError)

    runOnIdle { state.toggle() }
    player.renderFirstFrame(true)

    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playbackState).isEqualTo(Player.STATE_READY)
      assertThat(player.playerError).isNull()
      assertThat(player.playWhenReady).isTrue()
    }
  }

  @Test
  fun rememberMotionPhotoState_whenPlayerAlreadyHasErrorOnSameMediaItem_keepsErrorAndPhotoVisible() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      player.setMediaItem(testMediaItem)
      player.prepare()
      player.setPlayerError(playbackError("Preexisting error"))

      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)

      assertThat(player.playerError).isNotNull()
      assertThat(player.playbackState).isEqualTo(Player.STATE_IDLE)
      assertThat(state.visualState.isPhotoVisible).isTrue()
    }

  @Test
  fun rememberMotionPhotoState_whenAvailableCommandsChange_updatesPhotoVisibility() =
    runComposeUiTest {
      val player =
        FakePlayer(
          bufferingDelayMs = 0,
          playlist =
            listOf(
              MediaItemData.Builder("motion_photo")
                .setMediaItem(testMediaItem)
                .setTracks(createTestTracks(selectedVideoTrackIndex = null))
                .build()
            ),
        )
      player.removeCommands(Player.COMMAND_GET_TRACKS)
      val state = setContentWithPlayingMotionPhotoState(player)
      assertThat(state.visualState.isPhotoVisible).isFalse()

      player.addCommands(Player.COMMAND_GET_TRACKS)

      runOnIdle { assertThat(state.visualState.isPhotoVisible).isTrue() }
    }

  @Test
  fun rememberMotionPhotoState_whenMotionStarted_keepsPhotoVisibleUntilFirstFrameRendered() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)

      // Still photo overlay is kept visible until onRenderedFirstFrame (anti-flicker).
      assertThat(state.visualState.isPhotoVisible).isTrue()

      player.renderFirstFrame(true)
      runOnIdle { assertThat(state.visualState.isPhotoVisible).isFalse() }

      // Switching back to still photo and replaying on the already-primed surface does not block on
      // a second EVENT_RENDERED_FIRST_FRAME.
      state.showStillPhoto()
      assertThat(state.visualState.isPhotoVisible).isTrue()

      state.playMotion()
      assertThat(state.visualState.isPhotoVisible).isFalse()
    }

  @Test
  fun playMotionAndShowStillPhoto_withResumeVideoFromPreviousPosition_pausesAndResumesWithoutRewindingAndRestartsAfterEnded() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      player.setMediaItem(testMediaItem)
      player.prepare()
      player.setPosition(250L)
      val state =
        setContentWithMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
        )
      // Initial bind with resumeVideoFromPreviousPosition = true preserves existing position.
      assertThat(player.currentPosition).isEqualTo(250L)

      state.playMotion()
      player.renderFirstFrame(true)
      runOnIdle {
        assertThat(player.currentPosition).isEqualTo(250L)
        assertThat(player.playWhenReady).isTrue()
      }

      player.setPosition(400L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      state.showStillPhoto()

      assertThat(player.playWhenReady).isFalse()
      assertThat(player.currentPosition).isEqualTo(400L)

      state.playMotion()
      assertThat(player.playWhenReady).isFalse()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.playWhenReady).isTrue()
      assertThat(player.currentPosition).isEqualTo(400L)

      // Reaching STATE_ENDED returns to photo; subsequent playMotion() rewinds to 0L to restart.
      player.setPlaybackState(Player.STATE_ENDED)
      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(player.playWhenReady).isFalse()
      }

      state.playMotion()
      assertThat(player.currentPosition).isEqualTo(0L)
      assertThat(player.playWhenReady).isFalse()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

      assertThat(player.playWhenReady).isTrue()
    }

  @Test
  fun config_whenResumeVideoFromPreviousPositionDisabledWhileShowingPhoto_rewindsToDefaultPosition() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
        )

      player.setPosition(350L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)
      state.showStillPhoto()
      mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
      assertThat(player.currentPosition).isEqualTo(350L)

      // Disabling resumeVideoFromPreviousPosition while showing the photo rewinds the player.
      state.config = state.config.copy(resumeVideoFromPreviousPosition = false)

      assertThat(player.currentPosition).isEqualTo(0L)
    }

  @Test
  fun config_whenResumeVideoFromPreviousPositionDisabledWhilePlayingMotion_doesNotRewindOrInterruptPlayback() =
    runComposeUiTest {
      val player = FakePlayer(bufferingDelayMs = 0)
      val state =
        setContentWithPlayingMotionPhotoState(
          player,
          initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
        )
      player.setPosition(350L)
      player.setPositionSupplierDrivenBy(mainClock.scheduler)

      state.config = state.config.copy(resumeVideoFromPreviousPosition = false)

      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(player.playWhenReady).isTrue()
      assertThat(player.currentPosition).isEqualTo(350L)
    }

  @Test
  fun observe_nullPlayer_suspendsUntilCancelled() = runTest {
    val state = MotionPhotoState(testMediaItem, coroutineScope = backgroundScope)

    val job = backgroundScope.launch { state.observe() }
    testScheduler.runCurrent()

    assertThat(job.isActive).isTrue()

    job.cancel()
    testScheduler.runCurrent()

    assertThat(job.isCompleted).isTrue()
  }

  @Test
  fun rememberMotionPhotoState_readyPlayerWithAudioOnlyPreviousItem_clearsMotionUnavailable() =
    runComposeUiTest {
      val player =
        createSeekableFakePlayer(
          durationMs = 1_000L,
          mediaItem = MediaItem.fromUri("file:///other_audio.mp3"),
          tracks = createTestTracks(selectedVideoTrackIndex = null),
          bufferingDelayMs = 10_000L,
        )
      player.prepare()
      player.setPlaybackState(Player.STATE_READY)

      val state = setContentWithMotionPhotoState(player, initialShowMotion = true)
      player.renderFirstFrame(true)

      runOnIdle {
        assertThat(player.currentMediaItem).isEqualTo(testMediaItem)
        assertThat(state.visualState.isPhotoVisible).isFalse()
      }
    }

  @Test
  fun config_resumeDisabledAfterMotionShownWithResume_doesNotRewind() = runComposeUiTest {
    val player = createSeekableFakePlayer(durationMs = 1_000L)
    player.prepare()
    player.setPosition(300L)
    val state =
      setContentWithPlayingMotionPhotoState(
        player,
        initialConfig = MotionPhotoConfig(resumeVideoFromPreviousPosition = true),
      )
    val listener = mock(Player.Listener::class.java)
    player.addListener(listener)

    state.config = state.config.copy(resumeVideoFromPreviousPosition = false)
    player.setPlaybackState(Player.STATE_BUFFERING)
    player.setPlaybackState(Player.STATE_READY)

    runOnIdle {
      verify(listener, never())
        .onPositionDiscontinuity(any(), any(), eq(Player.DISCONTINUITY_REASON_SEEK))
    }
  }

  @Test
  fun rememberMotionPhotoState_seekAvailableAfterFirstFrame_doesNotJump() = runComposeUiTest {
    val fakePlayer = createSeekableFakePlayer(durationMs = 1_000L)
    val player = OptionalSeekToDefaultPlayer(fakePlayer, canSeekToDefaultPosition = false)
    fakePlayer.prepare()
    fakePlayer.setPosition(300L)
    val state = setContentWithMotionPhotoState(player = player, initialShowMotion = true)
    val seekPositionsMs = recordSeekPositionsMs(fakePlayer)
    fakePlayer.renderFirstFrame(true)
    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isFalse()
      assertThat(seekPositionsMs).isEmpty()
    }

    player.setCanSeekToDefaultPosition(true)

    runOnIdle {
      assertThat(seekPositionsMs).isEmpty()
      assertThat(fakePlayer.currentPosition).isEqualTo(300L)
    }

    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)

    assertThat(runOnIdle { seekPositionsMs.toList() }).containsExactly(0L)
  }

  @Test
  fun rememberMotionPhotoState_seekAvailableBeforeFirstFrame_rewindsUnderPhoto() =
    runComposeUiTest {
      val fakePlayer = createSeekableFakePlayer(durationMs = 1_000L)
      val player = OptionalSeekToDefaultPlayer(fakePlayer, canSeekToDefaultPosition = false)
      fakePlayer.prepare()
      fakePlayer.setPosition(300L)
      val state = setContentWithMotionPhotoState(player = player, initialShowMotion = true)
      val seekPositionsMs = recordSeekPositionsMs(fakePlayer)
      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(seekPositionsMs).isEmpty()
      }

      player.setCanSeekToDefaultPosition(true)

      runOnIdle {
        assertThat(state.visualState.isPhotoVisible).isTrue()
        assertThat(seekPositionsMs).containsExactly(0L)
      }
    }

  @Test
  fun playMotion_seekAvailableAfterPhotoCrossfade_doesNotJump() = runComposeUiTest {
    val fakePlayer = createSeekableFakePlayer(durationMs = 1_000L)
    val player = OptionalSeekToDefaultPlayer(fakePlayer, canSeekToDefaultPosition = true)
    val state = setContentWithMotionPhotoState(player = player, initialShowMotion = true)
    renderFirstFrameAndCompleteTransition(fakePlayer)
    mainClock.autoAdvance = false
    fakePlayer.setPosition(300L)
    fakePlayer.setPositionSupplierDrivenBy(mainClock.scheduler)
    player.setCanSeekToDefaultPosition(false)
    val seekPositionsMs = recordSeekPositionsMs(fakePlayer)
    state.showStillPhoto()
    mainClock.advanceTimeBy(MotionPhotoConfig.DEFAULT_TRANSITION_DURATION_MS)
    runOnIdle {
      assertThat(state.visualState.isPhotoVisible).isTrue()
      assertThat(seekPositionsMs).isEmpty()
    }

    state.playMotion()
    runOnIdle { assertThat(state.visualState.isPhotoVisible).isFalse() }
    player.setCanSeekToDefaultPosition(true)

    runOnIdle {
      assertThat(seekPositionsMs).isEmpty()
      assertThat(fakePlayer.currentPosition).isEqualTo(300L)
    }
  }

  @Test
  fun config_resumeDisabledWhileAwaitingStartSeekReady_doesNotRewindAgain() = runComposeUiTest {
    val player =
      createSeekableFakePlayer(
        durationMs = 1_000L,
        tracks = createTracksWithMotionPhotoMetadata(photoPresentationTimestampUs = 400_000L),
        bufferingDelayMs = 10_000L,
      )
    val state =
      setContentWithMotionPhotoState(
        player = player,
        initialShowMotion = true,
        initialConfig =
          MotionPhotoConfig(
            loopMode = MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME,
            resumeVideoFromPreviousPosition = true,
          ),
      )
    player.renderFirstFrame(true)
    runOnIdle {
      assertThat(player.playbackState).isEqualTo(Player.STATE_BUFFERING)
      assertThat(state.visualState.isPhotoVisible).isTrue()
    }
    val seekPositionsMs = recordSeekPositionsMs(player)

    state.config = state.config.copy(resumeVideoFromPreviousPosition = false)

    runOnIdle { assertThat(seekPositionsMs).isEmpty() }
  }

  private class OptionalSeekToDefaultPlayer(
    private val fakePlayer: FakePlayer,
    private var canSeekToDefaultPosition: Boolean,
  ) : ForwardingPlayer(fakePlayer) {
    private var toggleVolumeCommand = true

    fun setCanSeekToDefaultPosition(enabled: Boolean) {
      canSeekToDefaultPosition = enabled
      // Emit EVENT_AVAILABLE_COMMANDS_CHANGED via an unrelated command because FakePlayer
      // re-derives seek commands whenever playWhenReady or playlist state updates.
      if (toggleVolumeCommand) {
        fakePlayer.removeCommands(Player.COMMAND_SET_VOLUME)
      } else {
        fakePlayer.addCommands(Player.COMMAND_SET_VOLUME)
      }
      toggleVolumeCommand = !toggleVolumeCommand
    }

    override fun isCommandAvailable(command: @Player.Command Int): Boolean =
      (command != Player.COMMAND_SEEK_TO_DEFAULT_POSITION || canSeekToDefaultPosition) &&
        super.isCommandAvailable(command)

    override fun getAvailableCommands(): Player.Commands =
      if (canSeekToDefaultPosition) {
        super.getAvailableCommands()
      } else {
        super.getAvailableCommands()
          .buildUpon()
          .remove(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
          .build()
      }
  }
}
