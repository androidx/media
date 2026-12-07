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

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.demo.motionphoto.data.MotionPhotoSamples
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Holds the grid's Motion Photo items (hosted samples and picked photos) and the selected item. */
internal class MotionPhotoViewModel : ViewModel() {

  private val _motionPhotos = MutableStateFlow(MotionPhotoSamples.items)
  val motionPhotos: StateFlow<List<MediaItem>> = _motionPhotos.asStateFlow()

  private val _selectedMediaItem = MutableStateFlow<MediaItem?>(null)
  val selectedMediaItem: StateFlow<MediaItem?> = _selectedMediaItem.asStateFlow()

  fun addPickedPhotos(uris: List<Uri>) {
    if (uris.isEmpty()) {
      return
    }
    _motionPhotos.update { existing ->
      val existingIds = existing.mapTo(mutableSetOf()) { it.mediaId }
      val added =
        uris
          .asSequence()
          .distinct()
          .filter { it.toString() !in existingIds }
          .map { uri ->
            MediaItem.Builder()
              .setMediaId(uri.toString())
              .setUri(uri)
              .setMediaMetadata(
                MediaMetadata.Builder().setTitle(uri.lastPathSegment ?: uri.toString()).build()
              )
              .build()
          }
          .toList()
      if (added.isEmpty()) existing else added + existing
    }
  }

  fun selectMediaItem(mediaItem: MediaItem) {
    _selectedMediaItem.value = mediaItem
  }
}
