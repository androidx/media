/*
 * Copyright 2023 The Android Open Source Project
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
package androidx.media3.exoplayer.source.preload;

import androidx.media3.common.util.UnstableApi;

/** Controls the target preload status. */
@UnstableApi
public interface TargetPreloadStatusControl<T, PreloadStatusT> {

  /**
   * Returns the target preload status for a source with the given {@code rankingData}.
   *
   * <p>Implementations must not call methods on the {@link BasePreloadManager} or its subclasses
   * that modify its state (for example, {@link BasePreloadManager#invalidate()}, {@link
   * BasePreloadManager#reset()}, {@link BasePreloadManager#release()}, {@link
   * DefaultPreloadManager#setCurrentPlayingIndex(int)}, {@link
   * DefaultPreloadManager.SimpleRankingDataComparator#setCurrentPlayingIndex(int)}, or
   * adding/removing sources or listeners) from this method. Doing so throws an {@link
   * IllegalStateException}.
   *
   * @param rankingData The ranking data associated with the source.
   * @return The target preload status for the source.
   */
  PreloadStatusT getTargetPreloadStatus(T rankingData);
}
