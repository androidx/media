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

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.demo.compose.R
import androidx.media3.demo.compose.data.PlaylistGroup
import androidx.media3.demo.compose.data.loadDurationsForMediaItems
import androidx.media3.demo.compose.data.loadPlaylistHolderGroups
import kotlinx.coroutines.launch

@Composable
fun SampleChooserScreen(
  onPlaylistClick: suspend (String, List<MediaItem>) -> Unit,
  modifier: Modifier = Modifier,
  context: Context = LocalContext.current,
) {
  var playlistGroups by remember { mutableStateOf<List<PlaylistGroup>>(emptyList()) }
  var isLoading by remember { mutableStateOf(true) }
  var expandedGroups by rememberSaveable { mutableStateOf(emptySet<String>()) }
  val coroutineScope = rememberCoroutineScope()

  LaunchedEffect(context) {
    playlistGroups = context.loadPlaylistHolderGroups()
    isLoading = false
  }

  Box(modifier = modifier.background(MaterialTheme.colorScheme.background).fillMaxSize()) {
    if (isLoading) {
      Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        Text(
          "Loading samples...",
          modifier = Modifier.padding(top = 16.dp),
          color = MaterialTheme.colorScheme.primary,
        )
      }
    } else {
      LazyColumn(modifier = Modifier.fillMaxSize()) {
        playlistGroups.forEach { group ->
          val isExpanded = group.title in expandedGroups
          item(key = "header_${group.title}") {
            PlaylistGroupHeader(
              title = group.title,
              isExpanded = isExpanded,
              onClick = {
                expandedGroups =
                  if (isExpanded) expandedGroups - group.title else expandedGroups + group.title
              },
              modifier = Modifier.animateItem(),
            )
          }
          if (isExpanded) {
            itemsIndexed(
              items = group.playlists,
              key = { index, _ -> "item_${group.title}_$index" },
            ) { _, playlist ->
              ListItem(
                modifier =
                  Modifier.animateItem().clickable(enabled = !isLoading) {
                    coroutineScope.launch {
                      isLoading = true
                      onPlaylistClick(
                        playlist.name,
                        loadDurationsForMediaItems(context, playlist.mediaItems),
                      )
                    }
                  },
                colors =
                  ListItemDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    headlineColor = MaterialTheme.colorScheme.onSurfaceVariant,
                  ),
              ) {
                Text(playlist.name)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PlaylistGroupHeader(
  title: String,
  isExpanded: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val rotationAngle by
    animateFloatAsState(targetValue = if (isExpanded) 180f else 0f, label = "ExpandCollapseIcon")
  Column(modifier = modifier.fillMaxWidth()) {
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .background(MaterialTheme.colorScheme.primaryContainer)
          .semantics { stateDescription = if (isExpanded) "Expanded" else "Collapsed" }
          .clickable(onClickLabel = if (isExpanded) "Collapse" else "Expand", onClick = onClick)
          .padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = title,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.weight(1f),
      )
      Icon(
        painter = painterResource(R.drawable.media3_icon_keyboard_arrow_down),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.rotate(rotationAngle),
      )
    }
    HorizontalDivider()
  }
}
