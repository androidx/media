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

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.PlayerPool
import androidx.media3.common.Tracks
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.demo.motionphoto.MotionPhotoApplication
import androidx.media3.demo.motionphoto.R
import androidx.media3.demo.motionphoto.viewmodel.MotionPhotoViewModel
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.material3.R as Material3R
import androidx.media3.ui.compose.motionphoto.MotionPhoto
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig
import androidx.media3.ui.compose.motionphoto.MotionPhotoState
import androidx.media3.ui.compose.motionphoto.rememberMotionPhotoState
import coil.compose.AsyncImage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val GRID_PLAYER_POOL_CAPACITY = 4
private const val EMPTY_RANGE_POLL_INTERVAL_MS = 350L
private const val MAX_TILE_PREVIEW_DURATION_MS = 8_000L
private const val UNBIND_TIMEOUT_MS = 100L

// Keep resumeVideoFromPreviousPosition = true so MotionPhotoState does not schedule a deferred
// rewind seek right before the pooled player is stopped and yielded.
private val PREVIEW_CONFIG =
  MotionPhotoConfig.PLAY_TO_PHOTO.copy(resumeVideoFromPreviousPosition = true)

private enum class PreviewOutcome {
  REVEALED_VIDEO,
  NO_MOTION_VIDEO,
  INCOMPLETE,
}

/** Displays hosted and user-picked Motion Photos in a scrollable grid with pooled previews. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun MotionPhotoGridScreen(
  viewModel: MotionPhotoViewModel,
  onMotionPhotoClick: (MediaItem) -> Unit,
  modifier: Modifier = Modifier,
) {
  val appContext = LocalContext.current.applicationContext
  val motionPhotos by viewModel.motionPhotos.collectAsStateWithLifecycle()
  var previewReplayCount by remember { mutableIntStateOf(0) }
  val photoPickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
      viewModel.addPickedPhotos(uris)
    }

  val nonMotionMediaIds = remember { mutableStateMapOf<String, Unit>() }
  val playerPoolState = remember { mutableStateOf<PlayerPool<ExoPlayer>?>(null) }
  LifecycleStartEffect(appContext) {
    val pool = PlayerPool(GRID_PLAYER_POOL_CAPACITY) { createGridExoPlayer(appContext) }
    playerPoolState.value = pool
    onStopOrDispose {
      playerPoolState.value = null
      pool.release()
    }
  }

  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      @OptIn(ExperimentalMaterial3Api::class)
      TopAppBar(
        title = {
          Column {
            Text(stringResource(R.string.motion_photos_title))
            Text(
              text =
                pluralStringResource(
                  R.plurals.grid_item_count,
                  motionPhotos.size,
                  motionPhotos.size,
                ),
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        },
        actions = {
          if (motionPhotos.isNotEmpty()) {
            IconButton(onClick = { previewReplayCount++ }) {
              Icon(
                painter = painterResource(Material3R.drawable.media3_icon_replay),
                contentDescription = stringResource(R.string.replay_grid_motion),
              )
            }
          }
          IconButton(
            onClick = {
              photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
              )
            }
          ) {
            Icon(
              painter = painterResource(R.drawable.ic_add_photo),
              contentDescription = stringResource(R.string.pick_photos),
            )
          }
        },
      )
    },
  ) { innerPadding ->
    val layoutDirection = LocalLayoutDirection.current
    LazyVerticalGrid(
      columns = GridCells.Fixed(count = 3),
      modifier = Modifier.fillMaxSize(),
      contentPadding =
        PaddingValues(
          start = innerPadding.calculateStartPadding(layoutDirection) + 2.dp,
          top = innerPadding.calculateTopPadding() + 2.dp,
          end = innerPadding.calculateEndPadding(layoutDirection) + 2.dp,
          bottom = innerPadding.calculateBottomPadding() + 2.dp,
        ),
      horizontalArrangement = Arrangement.spacedBy(2.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      items(items = motionPhotos, key = { item -> item.mediaId }) { item ->
        MotionPhotoGridTile(
          mediaItem = item,
          playerPoolState = playerPoolState,
          previewReplayCount = previewReplayCount,
          hasNoMotionVideo = item.mediaId in nonMotionMediaIds,
          onMotionUnavailable = { nonMotionMediaIds[item.mediaId] = Unit },
          onClick = { onMotionPhotoClick(item) },
        )
      }
    }
  }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun MotionPhotoGridTile(
  mediaItem: MediaItem,
  playerPoolState: State<PlayerPool<ExoPlayer>?>,
  previewReplayCount: Int,
  hasNoMotionVideo: Boolean,
  onMotionUnavailable: () -> Unit,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var attachedPlayer by remember(mediaItem.mediaId) { mutableStateOf<ExoPlayer?>(null) }
  var boundPlayerInComposition by remember(mediaItem.mediaId) { mutableStateOf<ExoPlayer?>(null) }
  var isStillPhotoSettled by remember(mediaItem.mediaId) { mutableStateOf(false) }
  var isInComposition by remember(mediaItem.mediaId) { mutableStateOf(true) }
  DisposableEffect(mediaItem.mediaId) { onDispose { isInComposition = false } }

  val motionPhotoState =
    rememberMotionPhotoState(
      player = attachedPlayer,
      mediaItem = mediaItem,
      initialConfig = PREVIEW_CONFIG,
    )
  SideEffect { boundPlayerInComposition = attachedPlayer }

  val currentPreviewReplayCount by rememberUpdatedState(previewReplayCount)
  val currentHasNoMotionVideo by rememberUpdatedState(hasNoMotionVideo)
  val currentOnMotionUnavailable by rememberUpdatedState(onMotionUnavailable)
  val lifecycleOwner = LocalLifecycleOwner.current
  LaunchedEffect(lifecycleOwner, mediaItem.mediaId) {
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      snapshotFlow { playerPoolState.value to currentPreviewReplayCount }
        .collectLatest { (pool, _) ->
          if (pool == null || currentHasNoMotionVideo) {
            return@collectLatest
          }
          // Wait for Coil to settle first so it acquires the shared SimpleCache lock ahead of
          // ExoPlayer instead of delaying the tile's still thumbnail.
          snapshotFlow { isStillPhotoSettled }.first { it }
          val player = pool.acquire()
          var didShowStillPhoto = false
          try {
            // Request motion before attaching the player so rememberMotionPhotoState's
            // bindAndInitialize() and observe() run in order without racing playMotion().
            motionPhotoState.playMotion()
            attachedPlayer = player
            val outcome = awaitMotionPreviewCompletion(player, motionPhotoState)
            if (outcome == PreviewOutcome.NO_MOTION_VIDEO) {
              currentOnMotionUnavailable()
            }
            if (isInComposition && !player.isReleased && attachedPlayer === player) {
              motionPhotoState.showStillPhoto()
              didShowStillPhoto = true
            }
            val crossfadeMs = motionPhotoState.visualState.transitionDurationMs
            if (outcome == PreviewOutcome.REVEALED_VIDEO && crossfadeMs > 0L) {
              delay(crossfadeMs)
            }
          } finally {
            withContext(NonCancellable) {
              if (
                !didShowStillPhoto &&
                  isInComposition &&
                  !player.isReleased &&
                  attachedPlayer === player
              ) {
                motionPhotoState.showStillPhoto()
              }
              if (attachedPlayer === player) {
                attachedPlayer = null
              }
              while (isInComposition && boundPlayerInComposition === player && !player.isReleased) {
                // Wait for recomposition to unbind MotionPhotoState's listener before yielding;
                // loop with a bounded wait so ON_STOP releasing the pool exits cleanly without
                // yielding an actively observed player during foreground frame jank.
                withTimeoutOrNull(UNBIND_TIMEOUT_MS) {
                  snapshotFlow { !isInComposition || boundPlayerInComposition !== player }
                    .first { it }
                }
              }
              if (!player.isReleased) {
                player.clearVideoSurface()
                pool.yield(player)
              }
            }
          }
        }
    }
  }

  val isPlayingMotion = !motionPhotoState.visualState.isPhotoVisible
  val placeholderColor = MaterialTheme.colorScheme.surfaceContainerHighest
  val placeholderPainter = remember(placeholderColor) { ColorPainter(placeholderColor) }
  val tileTitle = mediaItem.mediaMetadata.title?.toString()

  Box(
    modifier =
      modifier
        .fillMaxWidth()
        .aspectRatio(3f / 4f)
        .clipToBounds()
        .background(placeholderColor)
        .semantics {
          if (!tileTitle.isNullOrEmpty()) {
            contentDescription = tileTitle
          }
        }
        .clickable(onClick = onClick)
  ) {
    MotionPhoto(
      state = motionPhotoState,
      modifier = Modifier.fillMaxSize(),
      surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
      contentScale = ContentScale.Crop,
    ) {
      AsyncImage(
        model = mediaItem.localConfiguration?.uri,
        contentDescription = null,
        placeholder = placeholderPainter,
        error = placeholderPainter,
        onSuccess = { isStillPhotoSettled = true },
        onError = { isStillPhotoSettled = true },
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize(),
      )
    }

    if (!hasNoMotionVideo) {
      Box(
        modifier =
          Modifier.align(Alignment.TopEnd)
            .padding(6.dp)
            .size(22.dp)
            .background(
              color =
                if (isPlayingMotion) {
                  MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                } else {
                  Color.Black.copy(alpha = 0.45f)
                },
              shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          painter = painterResource(Material3R.drawable.media3_icon_play),
          contentDescription = null,
          tint = if (isPlayingMotion) MaterialTheme.colorScheme.onPrimary else Color.White,
          modifier = Modifier.size(14.dp),
        )
      }
    }
  }
}

private suspend fun awaitMotionPreviewCompletion(
  player: ExoPlayer,
  motionPhotoState: MotionPhotoState,
): PreviewOutcome = coroutineScope {
  var didRevealVideo = false
  val terminalEvent = CompletableDeferred<PreviewOutcome>()

  fun hasNoVideoTrack(tracks: Tracks): Boolean =
    !tracks.isEmpty && !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)

  val listener =
    object : Player.Listener {
      override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) {
          terminalEvent.complete(PreviewOutcome.INCOMPLETE)
        }
      }

      override fun onTracksChanged(tracks: Tracks) {
        if (hasNoVideoTrack(tracks)) {
          terminalEvent.complete(PreviewOutcome.NO_MOTION_VIDEO)
        }
      }

      override fun onPlayerError(error: PlaybackException) {
        terminalEvent.complete(PreviewOutcome.INCOMPLETE)
      }
    }
  player.addListener(listener)

  try {
    val visualCompletion = launch {
      // Wait until the video surface is revealed, then wait for it to transition back to the photo.
      snapshotFlow { motionPhotoState.visualState.isPhotoVisible }.first { !it }
      didRevealVideo = true
      snapshotFlow { motionPhotoState.visualState.isPhotoVisible }.first { it }
    }
    val emptyRangeCompletion = launch {
      // Catch Motion Photos whose PLAY_TO_PHOTO range is empty (e.g., photo frame at 0ms), where
      // the player stays STATE_READY with playWhenReady = false and never reaches STATE_ENDED.
      while (true) {
        delay(EMPTY_RANGE_POLL_INTERVAL_MS)
        if (
          player.playbackState == Player.STATE_READY &&
            !player.playWhenReady &&
            motionPhotoState.visualState.isPhotoVisible
        ) {
          return@launch
        }
      }
    }

    val terminalOutcome =
      withTimeoutOrNull(MAX_TILE_PREVIEW_DURATION_MS) {
        select<PreviewOutcome> {
          visualCompletion.onJoin { PreviewOutcome.REVEALED_VIDEO }
          terminalEvent.onAwait { it }
          emptyRangeCompletion.onJoin { PreviewOutcome.INCOMPLETE }
        }
      }
    visualCompletion.cancel()
    emptyRangeCompletion.cancel()
    when {
      didRevealVideo || !motionPhotoState.visualState.isPhotoVisible ->
        PreviewOutcome.REVEALED_VIDEO
      terminalOutcome == PreviewOutcome.NO_MOTION_VIDEO -> PreviewOutcome.NO_MOTION_VIDEO
      else -> PreviewOutcome.INCOMPLETE
    }
  } finally {
    player.removeListener(listener)
  }
}

@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)
private fun createGridExoPlayer(appContext: Context): ExoPlayer {
  val loadControl =
    DefaultLoadControl.Builder()
      .setBufferDurationsMs(
        /* minBufferMs= */ 1_500,
        /* maxBufferMs= */ 2_500,
        /* bufferForPlaybackMs= */ 250,
        /* bufferForPlaybackAfterRebufferMs= */ 500,
      )
      .setTargetBufferBytes(2 * 1024 * 1024)
      .setPrioritizeTimeOverSizeThresholds(false)
      .build()

  val application = appContext as MotionPhotoApplication
  val mediaSourceFactory =
    DefaultMediaSourceFactory(application.playerDataSourceFactory)
      .setEnableClippingInMediaPeriod(true)
      .setAlwaysWrapInClippingMediaSource(true)

  return ExoPlayer.Builder(appContext)
    .setLoadControl(loadControl)
    .setMediaSourceFactory(mediaSourceFactory)
    .build()
    .apply {
      trackSelectionParameters =
        trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
    }
}
