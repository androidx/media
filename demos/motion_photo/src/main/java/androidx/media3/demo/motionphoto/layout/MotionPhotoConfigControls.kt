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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.demo.motionphoto.R
import androidx.media3.ui.compose.material3.R as Material3R
import androidx.media3.ui.compose.motionphoto.MotionPhotoConfig
import androidx.media3.ui.compose.motionphoto.MotionPhotoState
import java.util.Locale

private const val OFFSET_STEP_MS = 500L
private const val MAX_OFFSET_MS = 2_000L

private class Preset(val label: String, val supportingText: String, val config: MotionPhotoConfig)

private val PRESETS =
  listOf(
    Preset("Default", "Plays full video once", MotionPhotoConfig.DEFAULT),
    Preset(
      "Play to photo",
      "Plays from video start to photo frame",
      MotionPhotoConfig.PLAY_TO_PHOTO,
    ),
    Preset("Loop", "Loops full video from start", MotionPhotoConfig.LOOP),
  )

private enum class ConfigSheet {
  PRESETS,
  CUSTOM,
}

private val BOUNDARIES =
  listOf(
    MotionPhotoConfig.Boundary.START_OF_VIDEO,
    MotionPhotoConfig.Boundary.PHOTO_FRAME,
    MotionPhotoConfig.Boundary.END_OF_VIDEO,
  )

private class LoopModeOption(val mode: @MotionPhotoConfig.LoopMode Int, val label: String)

private val LOOP_MODES =
  listOf(
    LoopModeOption(MotionPhotoConfig.LOOP_MODE_OFF, "Off"),
    LoopModeOption(MotionPhotoConfig.LOOP_MODE_FROM_RANGE_START, "From start"),
    LoopModeOption(MotionPhotoConfig.LOOP_MODE_FROM_PHOTO_FRAME, "From photo"),
  )

/**
 * Displays `Presets` and `Custom…` [FilterChip]s that each open a bottom sheet for editing
 * [MotionPhotoState.config] with a live [PlaybackRangeIndicator].
 *
 * @param player The [Player] providing video duration, photo frame metadata, and error state for
 *   the indicator, or `null` while detached.
 * @param motionPhotoState The [MotionPhotoState] whose [MotionPhotoState.config] is controlled.
 * @param modifier The [Modifier] to be applied to the chip row.
 */
@Composable
internal fun MotionPhotoConfigControls(
  player: Player?,
  motionPhotoState: MotionPhotoState,
  modifier: Modifier = Modifier,
) {
  var activeSheet by remember(motionPhotoState) { mutableStateOf<ConfigSheet?>(null) }
  val config = motionPhotoState.config
  val photoFrameTimestampMs = config.photoFrameTimestampMs
  val activePreset = PRESETS.firstOrNull {
    it.config.copy(photoFrameTimestampMs = photoFrameTimestampMs) == config
  }

  val chipColors = motionPhotoChipColors()

  FlowRow(
    modifier = modifier,
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    FilterChip(
      selected = activePreset != null,
      onClick = { activeSheet = ConfigSheet.PRESETS },
      label = { Text(if (activePreset != null) "Presets: ${activePreset.label}" else "Presets") },
      trailingIcon = {
        Icon(
          painterResource(R.drawable.ic_arrow_drop_down),
          contentDescription = null,
          modifier = Modifier.size(FilterChipDefaults.IconSize),
        )
      },
      colors = chipColors,
    )
    FilterChip(
      selected = activePreset == null,
      onClick = { activeSheet = ConfigSheet.CUSTOM },
      label = { Text("Custom…") },
      trailingIcon = {
        Icon(
          painterResource(Material3R.drawable.media3_icon_settings),
          contentDescription = null,
          modifier = Modifier.size(FilterChipDefaults.IconSize),
        )
      },
      colors = chipColors,
    )
  }

  when (activeSheet) {
    ConfigSheet.PRESETS -> {
      ConfigBottomSheet(
        player = player,
        config = config,
        onDismissRequest = { activeSheet = null },
      ) {
        Text("Presets", style = MaterialTheme.typography.labelLarge)
        Column(
          modifier = Modifier.selectableGroup(),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          for (preset in PRESETS) {
            PresetOptionRow(
              label = preset.label,
              supportingText = preset.supportingText,
              selected = preset == activePreset,
              onClick = {
                motionPhotoState.config =
                  preset.config.copy(
                    photoFrameTimestampMs = motionPhotoState.config.photoFrameTimestampMs
                  )
              },
            )
          }
        }
      }
    }
    ConfigSheet.CUSTOM -> {
      ConfigBottomSheet(
        player = player,
        config = config,
        onDismissRequest = { activeSheet = null },
      ) {
        BoundaryControl(
          title = "Start",
          boundary = config.rangeStart,
          onChange = { rangeStart ->
            motionPhotoState.config = motionPhotoState.config.copy(rangeStart = rangeStart)
          },
        )
        BoundaryControl(
          title = "End",
          boundary = config.rangeEnd,
          onChange = { rangeEnd ->
            motionPhotoState.config = motionPhotoState.config.copy(rangeEnd = rangeEnd)
          },
        )
        HorizontalDivider()
        LoopModeControl(
          loopMode = config.loopMode,
          onChange = { loopMode ->
            motionPhotoState.config = motionPhotoState.config.copy(loopMode = loopMode)
          },
        )
        ConfigSwitchRow(
          label = "Resume from paused motion",
          supportingText = "Rewinds when off",
          checked = config.resumeVideoFromPreviousPosition,
          onCheckedChange = { resume ->
            motionPhotoState.config =
              motionPhotoState.config.copy(resumeVideoFromPreviousPosition = resume)
          },
        )
      }
    }
    null -> Unit
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfigBottomSheet(
  player: Player?,
  config: MotionPhotoConfig,
  onDismissRequest: () -> Unit,
  content: @Composable ColumnScope.() -> Unit,
) {
  ModalBottomSheet(
    onDismissRequest = onDismissRequest,
    sheetState =
      rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
      ),
  ) {
    PlaybackRangeIndicator(
      player = player,
      config = config,
      modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
    )
    HorizontalDivider(modifier = Modifier.padding(horizontal = 24.dp))
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .weight(1f, fill = false)
          .verticalScroll(rememberScrollState())
          .padding(start = 24.dp, top = 12.dp, end = 24.dp, bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      content = content,
    )
  }
}

@Composable
private fun PresetOptionRow(
  label: String,
  supportingText: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
        .minimumInteractiveComponentSize(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
      Text(label, style = MaterialTheme.typography.bodyLarge)
      Text(
        supportingText,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    RadioButton(selected = selected, onClick = null)
  }
}

@Composable
internal fun motionPhotoChipColors() =
  FilterChipDefaults.filterChipColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    labelColor = MaterialTheme.colorScheme.onSurface,
    iconColor = MaterialTheme.colorScheme.onSurface,
    selectedContainerColor = MaterialTheme.colorScheme.primary,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
    selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary,
  )

@Composable
private fun BoundaryControl(
  title: String,
  boundary: MotionPhotoConfig.Boundary,
  onChange: (MotionPhotoConfig.Boundary) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(title, style = MaterialTheme.typography.labelLarge)
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
      BOUNDARIES.forEachIndexed { index, option ->
        SegmentedButton(
          selected = option == boundary.origin,
          onClick = { onChange(option.plusMs(boundary.offsetMs)) },
          shape = SegmentedButtonDefaults.itemShape(index = index, count = BOUNDARIES.size),
          icon = {},
          label = { Text(boundaryLabel(option), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
      }
    }
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      FilledTonalIconButton(
        onClick = { onChange(boundary.minusMs(OFFSET_STEP_MS)) },
        enabled = boundary.offsetMs - OFFSET_STEP_MS >= -MAX_OFFSET_MS,
      ) {
        Icon(
          painterResource(Material3R.drawable.media3_icon_minus),
          contentDescription = "Decrease ${title.lowercase(Locale.ROOT)} offset",
        )
      }
      Text(
        text = formatOffsetMs(boundary.offsetMs),
        modifier = Modifier.width(72.dp),
        textAlign = TextAlign.Center,
      )
      FilledTonalIconButton(
        onClick = { onChange(boundary.plusMs(OFFSET_STEP_MS)) },
        enabled = boundary.offsetMs + OFFSET_STEP_MS <= MAX_OFFSET_MS,
      ) {
        Icon(
          painterResource(Material3R.drawable.media3_icon_plus),
          contentDescription = "Increase ${title.lowercase(Locale.ROOT)} offset",
        )
      }
      Text(offsetDescription(boundary), style = MaterialTheme.typography.bodySmall)
    }
  }
}

@Composable
private fun LoopModeControl(
  loopMode: @MotionPhotoConfig.LoopMode Int,
  onChange: (@MotionPhotoConfig.LoopMode Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("Loop mode", style = MaterialTheme.typography.labelLarge)
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
      LOOP_MODES.forEachIndexed { index, option ->
        SegmentedButton(
          selected = option.mode == loopMode,
          onClick = { onChange(option.mode) },
          shape = SegmentedButtonDefaults.itemShape(index = index, count = LOOP_MODES.size),
          icon = {},
          label = { Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
      }
    }
  }
}

@Composable
private fun ConfigSwitchRow(
  label: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
  supportingText: String? = null,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
        .minimumInteractiveComponentSize(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
      Text(label, style = MaterialTheme.typography.bodyLarge)
      if (supportingText != null) {
        Text(
          supportingText,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    Switch(checked = checked, onCheckedChange = null)
  }
}

private fun offsetDescription(boundary: MotionPhotoConfig.Boundary): String {
  val boundaryName = boundaryLabel(boundary.origin).lowercase(Locale.ROOT)
  return when {
    boundary.offsetMs > 0L -> "${boundary.offsetMs}ms after $boundaryName"
    boundary.offsetMs < 0L -> "${-boundary.offsetMs}ms before $boundaryName"
    else -> "at $boundaryName"
  }
}

private fun boundaryLabel(origin: MotionPhotoConfig.Boundary): String =
  when (origin) {
    MotionPhotoConfig.Boundary.PHOTO_FRAME -> "Photo frame"
    MotionPhotoConfig.Boundary.START_OF_VIDEO -> "Video start"
    else -> "Video end"
  }

private fun formatOffsetMs(offsetMs: Long): String =
  if (offsetMs > 0L) "+${offsetMs}ms" else "${offsetMs}ms"
