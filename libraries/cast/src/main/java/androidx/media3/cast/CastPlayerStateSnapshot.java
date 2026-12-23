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
package androidx.media3.cast;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;

import androidx.media3.common.C;
import androidx.media3.common.Player;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import org.jspecify.annotations.Nullable;

/** Immutable snapshot of Cast player state. */
/* package */ final class CastPlayerStateSnapshot {

  public static final CastPlayerStateSnapshot EMPTY = new Builder().build();

  /** Builder for {@link CastPlayerStateSnapshot}. */
  public static final class Builder {
    private CastTimeline timeline;
    private int currentWindowIndex;
    private long maskedPositionMs;
    private boolean playWhenReady;
    private @Player.RepeatMode int repeatMode;

    public Builder() {
      this.timeline = CastTimeline.EMPTY_CAST_TIMELINE;
      this.currentWindowIndex = 0;
      this.maskedPositionMs = C.TIME_UNSET;
      this.playWhenReady = false;
      this.repeatMode = Player.REPEAT_MODE_OFF;
    }

    private Builder(CastPlayerStateSnapshot snapshot) {
      this.timeline = snapshot.timeline;
      this.currentWindowIndex = snapshot.currentWindowIndex;
      this.maskedPositionMs = snapshot.maskedPositionMs;
      this.playWhenReady = snapshot.playWhenReady;
      this.repeatMode = snapshot.repeatMode;
    }

    @CanIgnoreReturnValue
    public Builder setTimeline(CastTimeline timeline) {
      this.timeline = timeline;
      return this;
    }

    /**
     * Sets the current window index.
     *
     * @throws IllegalArgumentException If {@code currentWindowIndex} is negative.
     */
    @CanIgnoreReturnValue
    public Builder setCurrentWindowIndex(int currentWindowIndex) {
      checkArgument(currentWindowIndex >= 0);
      this.currentWindowIndex = currentWindowIndex;
      return this;
    }

    @CanIgnoreReturnValue
    public Builder setMaskedPositionMs(long maskedPositionMs) {
      this.maskedPositionMs = maskedPositionMs;
      return this;
    }

    @CanIgnoreReturnValue
    public Builder setPlayWhenReady(boolean playWhenReady) {
      this.playWhenReady = playWhenReady;
      return this;
    }

    @CanIgnoreReturnValue
    public Builder setRepeatMode(@Player.RepeatMode int repeatMode) {
      this.repeatMode = repeatMode;
      return this;
    }

    /**
     * Builds a {@link CastPlayerStateSnapshot}.
     *
     * @throws IllegalStateException If {@code currentWindowIndex} is not {@code 0} for an empty
     *     timeline or is not less than {@code timeline.getWindowCount()} for a non-empty timeline.
     */
    public CastPlayerStateSnapshot build() {
      return new CastPlayerStateSnapshot(this);
    }
  }

  public final CastTimeline timeline;

  /**
   * The current window index. Guaranteed to be {@code 0} when {@link #timeline} is empty, and in
   * {@code [0, timeline.getWindowCount())} otherwise.
   */
  public final int currentWindowIndex;

  /**
   * The optimistically masked playback position in milliseconds, or {@link C#TIME_UNSET} if no
   * operation involved in the creation of this snapshot affects the playback position (in which
   * case the receiver-reported playback position can be used).
   */
  public final long maskedPositionMs;

  public final boolean playWhenReady;
  public final @Player.RepeatMode int repeatMode;

  private CastPlayerStateSnapshot(Builder builder) {
    checkState(
        builder.timeline.isEmpty()
            ? builder.currentWindowIndex == 0
            : builder.currentWindowIndex < builder.timeline.getWindowCount());
    this.timeline = builder.timeline;
    this.currentWindowIndex = builder.currentWindowIndex;
    this.maskedPositionMs = builder.maskedPositionMs;
    this.playWhenReady = builder.playWhenReady;
    this.repeatMode = builder.repeatMode;
  }

  /** Returns a {@link Builder} pre-populated with the fields of this snapshot. */
  public Builder buildUpon() {
    return new Builder(this);
  }

  @Override
  public boolean equals(@Nullable Object obj) {
    if (this == obj) {
      return true;
    }
    if (!(obj instanceof CastPlayerStateSnapshot)) {
      return false;
    }
    CastPlayerStateSnapshot other = (CastPlayerStateSnapshot) obj;
    return timeline.equals(other.timeline)
        && currentWindowIndex == other.currentWindowIndex
        && maskedPositionMs == other.maskedPositionMs
        && playWhenReady == other.playWhenReady
        && repeatMode == other.repeatMode;
  }

  @Override
  public int hashCode() {
    int result = timeline.hashCode();
    result = 31 * result + currentWindowIndex;
    result = 31 * result + Long.hashCode(maskedPositionMs);
    result = 31 * result + Boolean.hashCode(playWhenReady);
    result = 31 * result + repeatMode;
    return result;
  }
}
