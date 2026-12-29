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

package androidx.media3.demo.motionphoto.viewmodel

import android.app.Application
import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.demo.motionphoto.MotionPhotoApplication
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.util.EventLogger
import androidx.media3.inspector.frame.FrameExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await

private const val TAG = "MotionPhotoPlayerVM"

/** A custom still photo frame extracted from a Motion Photo's video track. */
internal class CustomPhotoFrame(val timestampMs: Long, val bitmap: Bitmap)

/**
 * [AndroidViewModel] owning [ExoPlayer] creation/release, one-shot [FrameExtractor] calls, and
 * extracted [CustomPhotoFrame] state for `MotionPhotoScreen`.
 */
@OptIn(UnstableApi::class)
internal class MotionPhotoPlayerViewModel(application: Application) :
  AndroidViewModel(application) {

  private val dataSourceFactory = (application as MotionPhotoApplication).playerDataSourceFactory

  private val _player = MutableStateFlow<Player?>(null)

  /**
   * Main `MotionPhoto` playback [Player], configured with clipping enabled in place for
   * `MotionPhotoState` (which owns `setMediaItem`, `prepare`, and `playWhenReady`).
   */
  val player: StateFlow<Player?> = _player.asStateFlow()

  private val _pickerPlayer = MutableStateFlow<Player?>(null)

  /**
   * Separate unclipped scrubbing [Player] for `CustomPhotoFramePicker` so the user can scrub the
   * full embedded video regardless of `MotionPhotoConfig`'s clipping boundaries.
   */
  val pickerPlayer: StateFlow<Player?> = _pickerPlayer.asStateFlow()

  private val _customPhotoFrame = MutableStateFlow<CustomPhotoFrame?>(null)
  val customPhotoFrame: StateFlow<CustomPhotoFrame?> = _customPhotoFrame.asStateFlow()

  /** Initializes the main Motion Photo [Player] if not already created. */
  @OptIn(ExperimentalApi::class)
  fun initializePlayer() {
    if (_player.value != null) {
      return
    }
    _player.value =
      ExoPlayer.Builder(getApplication())
        .setMediaSourceFactory(
          DefaultMediaSourceFactory(dataSourceFactory)
            .setEnableClippingInMediaPeriod(true)
            .setAlwaysWrapInClippingMediaSource(true)
        )
        .build()
        .apply { addAnalyticsListener(EventLogger()) }
  }

  /** Releases the main Motion Photo [Player] and its codecs. */
  fun releasePlayer() {
    val playerToRelease = _player.value ?: return
    _player.value = null
    playerToRelease.release()
  }

  /**
   * Initializes and prepares the frame picker's [Player] for [mediaItem] at [initialPositionMs] if
   * not already created for [mediaItem].
   *
   * Unlike [initializePlayer] (where `MotionPhotoState` owns loading and clipping the item),
   * [pickerPlayer] loads [mediaItem] directly, so matching by [MediaItem.mediaId] preserves the
   * scrub position across configuration changes while resetting if the photo changes.
   */
  fun initializePickerPlayer(mediaItem: MediaItem, initialPositionMs: Long) {
    if (_pickerPlayer.value?.currentMediaItem?.mediaId == mediaItem.mediaId) {
      return
    }
    releasePickerPlayer()
    _pickerPlayer.value =
      ExoPlayer.Builder(getApplication(), DefaultMediaSourceFactory(dataSourceFactory))
        .build()
        .apply {
          addAnalyticsListener(EventLogger("CustomPhotoFramePicker"))
          setMediaItem(mediaItem, initialPositionMs)
          prepare()
        }
  }

  /** Releases the frame picker's [Player] and its codecs. */
  fun releasePickerPlayer() {
    val playerToRelease = _pickerPlayer.value ?: return
    _pickerPlayer.value = null
    playerToRelease.release()
  }

  /**
   * Extracts a single [CustomPhotoFrame] from [mediaItem] at [positionMs], or returns `null` if
   * extraction fails.
   */
  suspend fun extractFrame(mediaItem: MediaItem, positionMs: Long): CustomPhotoFrame? {
    return try {
      val frame =
        FrameExtractor.Builder(getApplication(), mediaItem)
          .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
          .build()
          .use { extractor -> extractor.getFrame(positionMs).await() }
      CustomPhotoFrame(
        timestampMs = frame.presentationTimeMs.coerceAtLeast(0L),
        bitmap = frame.bitmap,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.e(TAG, "Failed to extract custom photo frame", e)
      null
    }
  }

  /** Sets [customPhotoFrame] to [frame]. */
  fun setCustomPhotoFrame(frame: CustomPhotoFrame) {
    _customPhotoFrame.value = frame
  }

  /** Clears [customPhotoFrame]. */
  fun clearCustomPhotoFrame() {
    _customPhotoFrame.value = null
  }

  override fun onCleared() {
    releasePickerPlayer()
    releasePlayer()
    clearCustomPhotoFrame()
  }
}
