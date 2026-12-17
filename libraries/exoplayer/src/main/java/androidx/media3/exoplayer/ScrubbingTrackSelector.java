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
package androidx.media3.exoplayer;

import static androidx.media3.common.util.Util.castNonNull;

import androidx.media3.common.C;
import androidx.media3.common.Timeline;
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.trackselection.TrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelectorResult;
import com.google.common.collect.ImmutableSet;
import org.jspecify.annotations.Nullable;

/**
 * {@link TrackSelector} wrapper that disables streams and renderers for {@link
 * ScrubbingModeParameters#disabledTrackTypes} while preserving the logical {@link
 * TrackSelectorResult#tracks} returned by the wrapped {@link TrackSelector}.
 *
 * <p>Intended only for {@link MediaPeriodHolder} to call {@link #selectTracks}; lifecycle,
 * parameter, audio-attribute, and capability-listener calls remain directly on the wrapped {@link
 * TrackSelector}.
 */
/* package */ final class ScrubbingTrackSelector extends TrackSelector {

  private final TrackSelector delegate;
  private ImmutableSet<@C.TrackType Integer> disabledTrackTypes;

  /** Creates a new instance wrapping {@code delegate}. */
  public ScrubbingTrackSelector(TrackSelector delegate) {
    this.delegate = delegate;
    this.disabledTrackTypes = ImmutableSet.of();
  }

  /**
   * Sets the track types to disable while scrubbing, or empty when not scrubbing.
   *
   * @return Whether the disabled track types changed.
   */
  public boolean setDisabledTrackTypes(ImmutableSet<@C.TrackType Integer> disabledTrackTypes) {
    if (this.disabledTrackTypes.equals(disabledTrackTypes)) {
      return false;
    }
    this.disabledTrackTypes = disabledTrackTypes;
    return true;
  }

  @Override
  public TrackSelectorResult selectTracks(
      RendererCapabilities[] rendererCapabilities,
      TrackGroupArray trackGroups,
      MediaPeriodId periodId,
      Timeline timeline)
      throws ExoPlaybackException {
    TrackSelectorResult result =
        delegate.selectTracks(rendererCapabilities, trackGroups, periodId, timeline);
    if (disabledTrackTypes.isEmpty()) {
      return result;
    }
    boolean disableTunneling =
        disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)
            || disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO);
    @Nullable RendererConfiguration @Nullable [] rendererConfigurations = null;
    @Nullable ExoTrackSelection @Nullable [] selections = null;
    for (int i = 0; i < result.length; i++) {
      @Nullable RendererConfiguration config = result.rendererConfigurations[i];
      if (config == null) {
        continue;
      }
      boolean disableRenderer = disabledTrackTypes.contains(rendererCapabilities[i].getTrackType());
      boolean clearTunneling = disableTunneling && config.tunneling;
      if (!disableRenderer && !clearTunneling) {
        continue;
      }
      if (rendererConfigurations == null) {
        rendererConfigurations = result.rendererConfigurations.clone();
        selections = result.selections.clone();
      }
      if (disableRenderer) {
        rendererConfigurations[i] = null;
        castNonNull(selections)[i] = null;
      } else {
        rendererConfigurations[i] =
            new RendererConfiguration(config.offloadModePreferred, /* tunneling= */ false);
      }
    }
    return rendererConfigurations == null
        ? result
        : new TrackSelectorResult(
            rendererConfigurations, castNonNull(selections), result.tracks, result.info);
  }

  @Override
  public void onSelectionActivated(@Nullable Object info) {
    delegate.onSelectionActivated(info);
  }
}
