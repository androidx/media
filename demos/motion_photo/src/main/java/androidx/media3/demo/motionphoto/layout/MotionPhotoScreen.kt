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

package androidx.media3.demo.motionphoto.layout

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.demo.motionphoto.R
import androidx.media3.demo.motionphoto.viewmodel.MotionPhotoPlayerViewModel
import androidx.media3.ui.compose.motionphoto.MotionPhoto
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig
import androidx.media3.ui.compose.motionphoto.rememberMotionPhotoState
import coil.compose.AsyncImage

/**
 * Screen for displaying and interacting with a Motion Photo.
 *
 * @param mediaItem The [MediaItem] representing the Motion Photo.
 * @param playerViewModel The [MotionPhotoPlayerViewModel] managing player lifecycles.
 * @param modifier The [Modifier] to be applied to the layout.
 * @param onBackClick Optional callback invoked when the top-left back button is pressed.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun MotionPhotoScreen(
  mediaItem: MediaItem,
  playerViewModel: MotionPhotoPlayerViewModel,
  modifier: Modifier = Modifier,
  onBackClick: (() -> Unit)? = null,
) {
  val context = LocalContext.current
  val activity = remember(context) { context.findActivity() }
  // Use collectAsState() instead of collectAsStateWithLifecycle() so the null emitted on ON_STOP
  // is collected immediately, matching demos/compose's rememberPlayerWithLifecycle.kt.
  val player by playerViewModel.player.collectAsState()
  val customPhotoFrame by playerViewModel.customPhotoFrame.collectAsStateWithLifecycle()
  val photoUri = mediaItem.localConfiguration?.uri
  var isStillPhotoSettled by remember(photoUri) { mutableStateOf(false) }
  // Defer binding the player until Coil settles so Coil acquires the shared SimpleCache lock ahead
  // of ExoPlayer instead of blocking the still photo behind video loading.
  val boundPlayer = if (isStillPhotoSettled) player else null
  val motionPhotoState =
    rememberMotionPhotoState(
      player = boundPlayer,
      mediaItem = mediaItem,
      initialConfig =
        MotionPhotoConfig.DEFAULT.copy(
          photoFrameTimestampMs = customPhotoFrame?.timestampMs ?: C.TIME_UNSET
        ),
    )

  var isPickingCustomFrame by rememberSaveable(mediaItem.mediaId) { mutableStateOf(false) }

  val currentMotionPhotoState by rememberUpdatedState(motionPhotoState)
  LifecycleStartEffect(playerViewModel) {
    playerViewModel.initializePlayer()
    onStopOrDispose {
      if (activity?.isChangingConfigurations != true) {
        currentMotionPhotoState.showStillPhoto()
        // TODO(b/544627271): Detach player synchronously on MotionPhotoState before releasing once
        // supported, so deferred rewinds cancel immediately when WindowRecomposer pauses on
        // ON_STOP.
        playerViewModel.releasePlayer()
      }
    }
  }

  val placeholderPainter = remember { ColorPainter(Color.Black) }
  val contentDescription = mediaItem.mediaMetadata.title?.toString()
  val toggleClickLabel =
    stringResource(
      if (motionPhotoState.visualState.isPhotoVisible) {
        R.string.play_motion
      } else {
        R.string.pause_motion
      }
    )

  Box(
    modifier =
      modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
  ) {
    MotionPhoto(
      state = motionPhotoState,
      modifier =
        Modifier.fillMaxSize()
          .noRippleClickable(
            enabled = !isPickingCustomFrame,
            onClickLabel = toggleClickLabel,
            onClick = motionPhotoState::toggle,
          ),
    ) {
      AsyncImage(
        model = customPhotoFrame?.bitmap ?: photoUri,
        contentDescription = contentDescription,
        placeholder = placeholderPainter,
        error = placeholderPainter,
        onSuccess = { isStillPhotoSettled = true },
        onError = { isStillPhotoSettled = true },
        modifier = Modifier.fillMaxSize(),
      )
    }

    if (isPickingCustomFrame) {
      // Use collectAsState() instead of collectAsStateWithLifecycle() so the null emitted on
      // ON_STOP is collected immediately, matching demos/compose's rememberPlayerWithLifecycle.kt.
      val pickerPlayer by playerViewModel.pickerPlayer.collectAsState()
      val initialPositionMs = customPhotoFrame?.timestampMs ?: 0L
      val currentInitialPositionMs by rememberUpdatedState(initialPositionMs)

      LifecycleStartEffect(playerViewModel, mediaItem) {
        playerViewModel.initializePickerPlayer(mediaItem, currentInitialPositionMs)
        onStopOrDispose {
          if (activity?.isChangingConfigurations != true) {
            playerViewModel.releasePickerPlayer()
          }
        }
      }

      CustomPhotoFramePicker(
        player = pickerPlayer,
        customPhotoFrameTimestampMs = customPhotoFrame?.timestampMs ?: C.TIME_UNSET,
        onUseFrame = { positionMs ->
          val frame = playerViewModel.extractFrame(mediaItem, positionMs)
          if (frame != null) {
            playerViewModel.setCustomPhotoFrame(frame)
            motionPhotoState.config =
              motionPhotoState.config.copy(photoFrameTimestampMs = frame.timestampMs)
            isPickingCustomFrame = false
          }
        },
        onDismiss = { isPickingCustomFrame = false },
        modifier = Modifier.fillMaxSize(),
        onResetFrame =
          if (customPhotoFrame != null) {
            {
              playerViewModel.clearCustomPhotoFrame()
              motionPhotoState.config =
                motionPhotoState.config.copy(photoFrameTimestampMs = C.TIME_UNSET)
              isPickingCustomFrame = false
            }
          } else {
            null
          },
      )
    } else {

      if (onBackClick != null) {
        Row(
          modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          FilledTonalIconButton(onClick = onBackClick) {
            Icon(
              painter = painterResource(R.drawable.ic_arrow_back),
              contentDescription = stringResource(R.string.back),
            )
          }
          if (!contentDescription.isNullOrEmpty()) {
            Text(
              text = contentDescription,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier =
                Modifier.background(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
                    shape = MaterialTheme.shapes.large,
                  )
                  .padding(horizontal = 12.dp, vertical = 6.dp),
            )
          }
        }
      }

      FilledTonalIconButton(
        onClick = {
          motionPhotoState.showStillPhoto()
          isPickingCustomFrame = true
        },
        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
        colors =
          if (customPhotoFrame != null) {
            IconButtonDefaults.filledTonalIconButtonColors(
              containerColor = MaterialTheme.colorScheme.primary,
              contentColor = MaterialTheme.colorScheme.onPrimary,
            )
          } else {
            IconButtonDefaults.filledTonalIconButtonColors()
          },
      ) {
        Icon(
          painter = painterResource(R.drawable.ic_edit),
          contentDescription =
            stringResource(
              if (customPhotoFrame != null) {
                R.string.change_custom_photo_frame
              } else {
                R.string.pick_custom_photo_frame
              }
            ),
        )
      }

      MotionPhotoConfigControls(
        player = boundPlayer,
        motionPhotoState = motionPhotoState,
        modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
      )
    }
  }
}

private fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }
