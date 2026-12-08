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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.demo.motionphoto.R
import androidx.media3.demo.motionphoto.viewmodel.MotionPhotoViewModel
import coil.compose.AsyncImage

/** Displays hosted and user-picked Motion Photos in a scrollable grid. */
@Composable
internal fun MotionPhotoGridScreen(
  viewModel: MotionPhotoViewModel,
  onMotionPhotoClick: (MediaItem) -> Unit,
  modifier: Modifier = Modifier,
) {
  val motionPhotos by viewModel.motionPhotos.collectAsStateWithLifecycle()
  val photoPickerLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
      viewModel.addPickedPhotos(uris)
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
        MotionPhotoGridTile(mediaItem = item, onClick = { onMotionPhotoClick(item) })
      }
    }
  }
}

@Composable
private fun MotionPhotoGridTile(
  mediaItem: MediaItem,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier =
      modifier
        .fillMaxWidth()
        .aspectRatio(3f / 4f)
        .clipToBounds()
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        .clickable(onClick = onClick)
  ) {
    AsyncImage(
      model = mediaItem.localConfiguration?.uri,
      contentDescription = mediaItem.mediaMetadata.title?.toString(),
      contentScale = ContentScale.Crop,
      modifier = Modifier.fillMaxSize(),
    )
  }
}
