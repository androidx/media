/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.media3.demo.compose.layout

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.media3.cast.MediaRouteButton
import androidx.media3.cast.rememberMediaRouteButtonState
import androidx.media3.common.AdViewProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.demo.compose.R
import androidx.media3.demo.compose.buttons.CcButton
import androidx.media3.demo.compose.buttons.FullscreenButton
import androidx.media3.demo.compose.buttons.SettingsBottomSheet
import androidx.media3.demo.compose.buttons.SettingsButton
import androidx.media3.demo.compose.text.AdInfoCard
import androidx.media3.demo.compose.text.CastingOverlay
import androidx.media3.demo.compose.text.CurrentMediaItemCard
import androidx.media3.demo.compose.text.FastForwardOverlay
import androidx.media3.demo.compose.text.PlaylistInfoBottomSheet
import androidx.media3.demo.compose.text.SeekOverlay
import androidx.media3.demo.compose.text.SeekOverlayState
import androidx.media3.demo.compose.text.ZoomOverlay
import androidx.media3.demo.compose.text.rememberCastState
import androidx.media3.demo.compose.viewmodel.PlayerLifecycleViewModel
import androidx.media3.demo.compose.viewmodel.rememberPlayerWithLifecycle
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.AdOverlay
import androidx.media3.ui.compose.Artwork
import androidx.media3.ui.compose.material3.Player
import androidx.media3.ui.compose.material3.PlayerDefaults
import androidx.media3.ui.compose.material3.buttons.LiveButton
import androidx.media3.ui.compose.material3.buttons.MuteButton
import androidx.media3.ui.compose.material3.indicator.DurationText
import androidx.media3.ui.compose.material3.indicator.ProgressSlider
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import androidx.media3.ui.compose.state.rememberPlaybackSpeedState
import androidx.media3.ui.compose.state.rememberPresentationState
import androidx.media3.ui.compose.state.rememberSeekBackButtonState
import androidx.media3.ui.compose.state.rememberSeekForwardButtonState
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun LongFormPlayerScreen(
  playlistName: String,
  mediaItems: List<MediaItem>,
  playerViewModel: PlayerLifecycleViewModel,
  modifier: Modifier = Modifier,
) {
  val player by
    rememberPlayerWithLifecycle(playerViewModel, mediaItems, playlistName, useCast = true)
  val localPlayer by playerViewModel.localPlayer.collectAsState()
  // TODO(b/517461418): Replace showControls/onShowControlsChange with Player-owned control
  // visibility state once Player gestures are published, and toggle it directly from onAdTapped.
  var showControls by rememberSaveable { mutableStateOf(true) }
  DisposableEffect(playerViewModel) {
    playerViewModel.onAdTapped = { showControls = !showControls }
    onDispose { playerViewModel.onAdTapped = null }
  }
  CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
    LongFormPlayerScreen(
      player,
      localPlayer,
      playerViewModel.adViewProvider,
      showControls,
      onShowControlsChange = { showControls = it },
      modifier = modifier.fillMaxSize(),
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(ExperimentalApi::class)
@Composable
internal fun LongFormPlayerScreen(
  player: Player?,
  localPlayer: ExoPlayer?,
  adViewProvider: AdViewProvider,
  showControls: Boolean,
  onShowControlsChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  val scope = rememberCoroutineScope()
  var currentContentScaleIndex by rememberSaveable { mutableIntStateOf(0) }
  var isFullscreen by rememberSaveable { mutableStateOf(false) }
  var showSettings by rememberSaveable { mutableStateOf(false) }
  val playlistSheetState =
    rememberBottomSheetState(
      initialValue = SheetValue.Hidden,
      enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
  val castState = rememberCastState(player)
  val isRemotePlayback = castState.isRemotePlayback
  val mediaRouteButtonState = rememberMediaRouteButtonState()

  var anyPointerDown by remember { mutableStateOf(false) }
  val playPauseButtonState = rememberPlayPauseButtonState(player)

  val hideJobHolder = remember { JobHolder() }
  fun scheduleHideControls() {
    hideJobHolder.job?.cancel()
    if (!anyPointerDown) {
      hideJobHolder.job = scope.launch {
        delay(CONTROLS_VISIBILITY_TIMEOUT)
        onShowControlsChange(false)
      }
    }
  }

  LaunchedEffect(
    showControls,
    anyPointerDown,
    showSettings,
    mediaRouteButtonState.isPickerVisible,
    isRemotePlayback,
  ) {
    if (
      showControls &&
        !anyPointerDown &&
        !showSettings &&
        !mediaRouteButtonState.isPickerVisible &&
        !isRemotePlayback
    ) {
      scheduleHideControls()
    } else {
      hideJobHolder.job?.cancel()
    }
  }

  FullscreenEffect(isFullscreen)
  BackHandler(enabled = isFullscreen) { isFullscreen = false }
  // There is no local video to watch while casting, so leave fullscreen when casting starts.
  LaunchedEffect(isRemotePlayback) { if (isRemotePlayback) isFullscreen = false }

  var size by remember { mutableStateOf(IntSize.Zero) }
  val seekOverlayState = remember { SeekOverlayState(scope) }
  var showFastForward by remember { mutableStateOf(false) }

  val playbackSpeedState = rememberPlaybackSpeedState(player)
  val presentationState = rememberPresentationState(player)
  val zoomState =
    rememberZoomState(presentationState, CONTENT_SCALES[currentContentScaleIndex].second, size)
  val context = LocalContext.current
  val bitmapLoader = remember(context) { DataSourceBitmapLoader.Builder(context).build() }

  val errorPainter =
    rememberTintedPainter(
      painterResource(R.drawable.media3_icon_broken_image),
      MaterialTheme.colorScheme.primary,
    )
  val fallbackPainter =
    rememberTintedPainter(
      painterResource(R.drawable.media3_icon_default_album_image),
      MaterialTheme.colorScheme.primary,
    )

  // In fullscreen, the player is drawn behind the hidden system bars and the display cutout, so the
  // controls and overlays are kept within the safe drawing area.
  val controlsInsets = if (isFullscreen) WindowInsets.safeDrawing else WindowInsets(0, 0, 0, 0)

  BoxWithConstraints(
    modifier.background(MaterialTheme.colorScheme.background).statusBarsPadding()
  ) {
    val playerContainerModifier =
      if (isFullscreen) {
        Modifier.fillMaxSize()
      } else {
        Modifier.fillMaxWidth()
          .height(playerHeight(maxWidth, maxHeight, presentationState.videoAspectRatio))
      }
    // The player stays the first child in both layouts, so that it isn't recreated when toggling
    // fullscreen.
    Column(Modifier.fillMaxSize()) {
      Box(
        playerContainerModifier.pointerHoverIcon(
          if (showControls) PointerIcon.Default else PointerIcon(0)
        )
      ) {
        Player(
          player = player,
          artwork = {
            Artwork(
              player = player,
              contentDescription = null,
              modifier = Modifier.fillMaxSize(),
              bitmapLoader = bitmapLoader,
              error = errorPainter,
              fallback = fallbackPainter,
            )
          },
          modifier =
            Modifier.fillMaxSize()
              .onGloballyPositioned { coordinates -> size = coordinates.size }
              .playerGestures(
                onPointerDownChange = { anyPointerDown = it },
                onPointerMove = {
                  onShowControlsChange(true)
                  scheduleHideControls()
                },
                onToggleControls = { if (!isRemotePlayback) onShowControlsChange(!showControls) },
                playbackSpeedState = playbackSpeedState,
                seekBackButtonState = rememberSeekBackButtonState(player),
                seekForwardButtonState = rememberSeekForwardButtonState(player),
                seekBackActionArea = { offset -> offset.x < size.width / 2 },
                seekForwardActionArea = { offset -> offset.x >= size.width / 2 },
                onSeek = {
                  onShowControlsChange(false)
                  seekOverlayState.show(it)
                },
                // Only allow fast-forwarding if we are NOT showing the play button (i.e., we are
                // playing)
                // and the press is on the right half of the screen.
                fastForwardActionArea = { offset ->
                  !playPauseButtonState.showPlay && offset.x >= size.width / 2
                },
                onFastForward = {
                  onShowControlsChange(false)
                  showFastForward = it
                },
                onSpacebarRelease = {
                  if (!playPauseButtonState.showPlay) {
                    // Bring up the controls if we are about to pause
                    onShowControlsChange(true)
                  }
                  playPauseButtonState.onClick()
                },
                zoomState = zoomState,
                onZoomStart = { onShowControlsChange(false) },
              ),
          contentScale = zoomState.contentScale,
          alignment = zoomState.alignment,
          shutter = {
            Box(Modifier.fillMaxSize().background(Color.Black))
            CastingOverlay(castState, Modifier.fillMaxSize())
          },
          showControls = isRemotePlayback || showControls,
          topControls = {
            PlayerDefaults.TopControls(
              player,
              Modifier.fillMaxWidth()
                .windowInsetsPadding(
                  controlsInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .padding(horizontal = 15.dp),
            ) {
              Row(Modifier.align(Alignment.CenterEnd)) {
                CcButton(player = player)
                MediaRouteButton(state = mediaRouteButtonState)
                SettingsButton(onSettingsClick = { showSettings = true })
              }
            }
          },
          centerControls = {
            if (!isRemotePlayback) {
              PlayerDefaults.CenterControls(player, Modifier.fillMaxWidth())
            }
          },
          bottomControls = {
            PlayerDefaults.BottomControls(
              player,
              modifier =
                Modifier.fillMaxWidth()
                  .windowInsetsPadding(
                    controlsInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                  ),
              above = {
                if (isRemotePlayback) {
                  PlayerDefaults.CenterControls(player, Modifier.fillMaxWidth())
                } else {
                  LiveButton(player)
                }
              },
              right = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  DurationText(player, Modifier.padding(start = TIME_TEXT_PADDING))
                  if (!isRemotePlayback) {
                    Spacer(Modifier.width(DURATION_TO_BUTTONS_SPACING))
                    MuteButton(player)
                    FullscreenButton(isFullscreen, onClick = { isFullscreen = !isFullscreen })
                  }
                }
              },
              progressSlider = {
                // TODO(b/542712430): Can't use the default progressSlider, because
                // ScrubbingModeUtil doesn't recognize a CastPlayer, so pass the local ExoPlayer
                // during local playback.
                val sliderPlayer = if (isRemotePlayback) player else localPlayer
                ProgressSlider(sliderPlayer)
              },
            )
          },
          ads = {
            if (!isRemotePlayback) {
              AdOverlay(adViewProvider)
            }
          },
        )
        SeekOverlay(
          state = seekOverlayState,
          modifier =
            Modifier.matchParentSize()
              .windowInsetsPadding(controlsInsets.only(WindowInsetsSides.Horizontal)),
        )
        ZoomOverlay(
          state = zoomState,
          modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp),
        )
        if (showFastForward) {
          FastForwardOverlay(
            speed = playbackSpeedState.playbackSpeed,
            Modifier.windowInsetsPadding(controlsInsets.only(WindowInsetsSides.Bottom))
              .align(Alignment.BottomCenter)
              .background(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                shape = RoundedCornerShape(4.dp),
              ),
          )
        }
      }
      if (!isFullscreen) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
          Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
          ) {
            AdInfoCard(player, Modifier.fillMaxWidth())
            CurrentMediaItemCard(player, Modifier.fillMaxWidth())
            PlaylistButton(onClick = { scope.launch { playlistSheetState.show() } })
          }
          PlaylistInfoBottomSheet(
            player = player,
            sheetState = playlistSheetState,
            modifier = Modifier.align(Alignment.TopCenter).fillMaxHeight(),
            bitmapLoader = bitmapLoader,
          )
        }
      }
    }
    if (showSettings) {
      SettingsBottomSheet(
        player = player,
        onDismissRequest = { showSettings = false },
        contentScale = CONTENT_SCALES[currentContentScaleIndex].first,
        onContentScaleChange = {
          currentContentScaleIndex = currentContentScaleIndex.inc() % CONTENT_SCALES.size
        },
        modifier = Modifier.fillMaxWidth(),
      )
    }
  }
}

@Composable
private fun PlaylistButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
  Button(onClick, modifier) { Text("Playlist") }
}

/**
 * Returns the height of the player: the height of the video at the full width of the screen, so
 * that there are no bars above and below the video, but at most three quarters of the screen, to
 * leave room for the content below. Uses 16:9 while there's no video.
 */
private fun playerHeight(screenWidth: Dp, screenHeight: Dp, videoAspectRatio: Float?): Dp =
  min(screenWidth / (videoAspectRatio ?: (16f / 9)), screenHeight * 3 / 4)

/** Returns a [Painter] that draws [painter] tinted with [tint]. */
@Composable
internal fun rememberTintedPainter(painter: Painter, tint: Color): Painter {
  return remember(painter, tint) {
    object : Painter() {
      override val intrinsicSize
        get() = painter.intrinsicSize

      override fun DrawScope.onDraw() {
        with(painter) { draw(size, colorFilter = ColorFilter.tint(tint)) }
      }
    }
  }
}

private val CONTROLS_VISIBILITY_TIMEOUT = 3000.milliseconds

// The padding that PlayerDefaults.BottomControls uses between its default time texts and the
// progress slider.
private val TIME_TEXT_PADDING = 8.dp

// Matches the empty space on one side of a 48.dp IconButton (12.dp around the 24.dp icon plus 3.dp
// of transparent padding inside the icon drawable), so the gap between duration and mute matches
// the gap between mute and fullscreen.
private val DURATION_TO_BUTTONS_SPACING = 15.dp

private class JobHolder(var job: Job? = null)
