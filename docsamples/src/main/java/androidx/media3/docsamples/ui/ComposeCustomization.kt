/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
@file:Suppress("unused_parameter", "unused_variable", "unused", "CheckReturnValue")

package androidx.media3.docsamples.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Player.EVENT_AVAILABLE_COMMANDS_CHANGED
import androidx.media3.common.listen
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.Artwork
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import androidx.media3.ui.compose.SurfaceType
import androidx.media3.ui.compose.buttons.PlayPauseButton
import androidx.media3.ui.compose.material3.Player
import androidx.media3.ui.compose.material3.PlayerDefaults
import androidx.media3.ui.compose.material3.buttons.NextButton
import androidx.media3.ui.compose.material3.buttons.PreviousButton
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.TRACK_FILTER_LANGUAGE
import androidx.media3.ui.compose.state.TRACK_SELECTION_OFF
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import androidx.media3.ui.compose.state.rememberPresentationState
import androidx.media3.ui.compose.state.rememberTrackSelectionState
import java.util.Locale

// Code snippets for the Compose customization guide.

fun Player.actionA() {}

var Player.someField
  get() = 0
  set(value) {}
val COMMAND_ACTION_A = 0
val EVENT_B_CHANGED = 0
val EVENT_C_CHANGED = 0
val someFieldDefault = 0

@OptIn(UnstableApi::class)
// [START android_compose_some_button_state]
class SomeButtonState(private val player: Player) {
  var isEnabled by mutableStateOf(player.isCommandAvailable(COMMAND_ACTION_A))
    private set

  var someFieldValue by mutableStateOf(someFieldDefault)
    private set

  fun onClick() {
    player.actionA()
  }

  suspend fun observe(): Nothing = player.listen { events ->
    if (events.containsAny(EVENT_B_CHANGED, EVENT_C_CHANGED, EVENT_AVAILABLE_COMMANDS_CHANGED)) {
      someFieldValue = this.someField
      isEnabled = this.isCommandAvailable(COMMAND_ACTION_A)
    }
  }
}

// [END android_compose_some_button_state]

@OptIn(UnstableApi::class, ExperimentalApi::class)
class ComposeCustomization {

  @Composable
  fun CustomPlayPauseButton(player: Player, modifier: Modifier = Modifier) {
    // [START android_compose_custom_play_pause_button]
    val state = rememberPlayPauseButtonState(player)

    Box(contentAlignment = Alignment.Center) {
      if (state.showBuffering) {
        CircularProgressIndicator()
      }
      IconButton(onClick = state::onClick, modifier = modifier, enabled = state.isEnabled) {
        when {
          state.showRetry -> Icon(Icons.Default.Refresh, contentDescription = "Retry")
          state.showReplay -> Icon(Icons.Default.Replay, contentDescription = "Replay")
          state.showPlay -> Icon(Icons.Default.PlayArrow, contentDescription = "Play")
          else -> Icon(Icons.Default.Pause, contentDescription = "Pause")
        }
      }
    }
    // [END android_compose_custom_play_pause_button]
  }

  // [START android_compose_custom_content_frame]
  @Composable
  fun ContentFrame(
    player: Player?,
    modifier: Modifier = Modifier,
    surfaceType: @SurfaceType Int = SURFACE_TYPE_SURFACE_VIEW,
    contentScale: ContentScale = ContentScale.Fit,
    alignment: Alignment = Alignment.Center,
    keepContentOnReset: Boolean = false,
    artwork: (@Composable () -> Unit)? = {
      Artwork(
        player,
        modifier = Modifier.fillMaxSize(),
        alignment = alignment,
        contentScale = contentScale,
      )
    },
    subtitles: @Composable () -> Unit = {},
    shutter: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Color.Black)) },
  ) {
    val presentationState = rememberPresentationState(player, keepContentOnReset)
    val scaledModifier =
      Modifier.resizeWithContentScale(contentScale, presentationState.videoAspectRatio, alignment)

    Box(modifier.clipToBounds()) {
      Box(scaledModifier) {
        // Always leave PlayerSurface to be part of the Compose tree because it will be initialized
        // in the process. If this composable is guarded by some condition, it might never become
        // visible because the Player won't emit the relevant event, e.g. the first frame being
        // ready.
        PlayerSurface(player, Modifier.fillMaxSize(), surfaceType)
      }

      if (presentationState.coverSurface) {
        // Cover the surface that is being prepared with a shutter
        shutter()
      }

      if (presentationState.showArtwork) {
        artwork?.invoke()
      }

      // Draw subtitles last, so that they aren't hidden by the shutter or artwork
      Box(scaledModifier.fillMaxSize()) { subtitles() }
    }
  }

  // [END android_compose_custom_content_frame]

  @Composable
  fun MixedPlayerControls(player: Player) {
    // [START android_compose_mixed_player_controls]
    Row {
      // Use prebuilt component from the Media3 UI Compose Material3 library
      PreviousButton(player)
      // Use the scaffold component from Media3 UI Compose library
      PlayPauseButton(player) {
        // `this` is PlayPauseButtonState
        FilledTonalButton(
          onClick = {
            Log.d("PlayPauseButton", "Clicking on play-pause button")
            this.onClick()
          },
          enabled = this.isEnabled,
        ) {
          Icon(
            imageVector = if (showPlay) Icons.Default.PlayArrow else Icons.Default.Pause,
            contentDescription = if (showPlay) "Play" else "Pause",
          )
        }
      }
      // Use prebuilt component from the Media3 UI Compose Material3 library
      NextButton(player)
    }
    // [END android_compose_mixed_player_controls]
  }

  // [START android_compose_custom_player_slots]
  @Composable
  fun CustomPlayerSlots(player: Player, showControls: Boolean, modifier: Modifier = Modifier) {
    Player(
      player = player,
      modifier = modifier,
      showControls = showControls,
      topControls = {
        // Fully custom top controls
        Text("My custom title")
      },
      centerControls = {
        // Use default CenterControls but override the central button
        PlayerDefaults.CenterControls(
          player = player,
          central = {
            // A custom play/pause button
            androidx.media3.ui.compose.material3.buttons.PlayPauseButton(
              player,
              modifier = Modifier.size(64.dp),
            )
          },
        )
      },
      // bottomControls are left as default
    )
  }

  // [END android_compose_custom_player_slots]

  // [START android_compose_track_selection_state]
  @Composable
  fun SubtitleMenu(player: Player, modifier: Modifier = Modifier) {
    val state =
      rememberTrackSelectionState(
        player,
        trackType = C.TRACK_TYPE_TEXT,
        trackFilters = TRACK_FILTER_LANGUAGE,
        hasOffOption = true,
      )
    // Hide the menu if the player can't change tracks or has no subtitles to choose from
    if (!state.canSetTrackSelectionParameters || state.selectionOptions.size < 2) return

    Column(modifier.selectableGroup()) {
      for (option in state.selectionOptions) {
        Row(
          Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(
              selected = option.isSelected,
              enabled = option.isSupported,
              role = Role.RadioButton,
              onClick = { state.selectOption(option) },
            )
            .padding(horizontal = 16.dp),
          horizontalArrangement = Arrangement.spacedBy(16.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          RadioButton(selected = option.isSelected, onClick = null, enabled = option.isSupported)
          Text(
            text =
              if (option.onOffState == TRACK_SELECTION_OFF) "Off"
              else option.language?.let { Locale.forLanguageTag(it).displayName } ?: "Unknown",
            color =
              if (option.isSupported) Color.Unspecified
              else LocalContentColor.current.copy(alpha = 0.38f),
          )
        }
      }
    }
  }
  // [END android_compose_track_selection_state]
}
