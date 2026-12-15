/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.extractor.mp3;

import androidx.media3.common.C;
import androidx.media3.extractor.ConstantBitrateSeekMap;
import androidx.media3.extractor.MpegAudioUtil;
import androidx.media3.extractor.SeekMap.SeekPoints;
import androidx.media3.extractor.SeekPoint;

/**
 * MP3 seeker that doesn't rely on metadata and seeks assuming the source has a constant bitrate.
 */
/* package */ final class ConstantBitrateSeeker extends ConstantBitrateSeekMap implements Seeker {

  private final long durationUs;
  private final long dataEndPosition;

  /**
   * Constructs an instance.
   *
   * <p>Uses {@code durationUs} as the duration exposed from {@link #getDurationUs()}, or computes
   * the duration from {@code inputLength} and the bitrate of {@code mpegAudioHeader} if {@code
   * durationUs} is {@link C#TIME_UNSET} (yielding {@link C#TIME_UNSET} if {@code inputLength} is
   * unknown).
   *
   * @param inputLength The length of the stream in bytes, or {@link C#LENGTH_UNSET} if unknown.
   * @param firstFramePosition The position of the first frame in the stream.
   * @param mpegAudioHeader The MPEG audio header associated with the first frame.
   * @param allowSeeksIfLengthUnknown Whether to allow seeking even if the length of the content is
   *     unknown.
   * @param durationUs The duration in microseconds, or {@link C#TIME_UNSET} to compute it from
   *     {@code inputLength} and {@code mpegAudioHeader}.
   */
  public ConstantBitrateSeeker(
      long inputLength,
      long firstFramePosition,
      MpegAudioUtil.Header mpegAudioHeader,
      boolean allowSeeksIfLengthUnknown,
      long durationUs) {
    // Set the seeker frame size to the size of the first frame (even though some constant bitrate
    // streams have variable frame sizes due to padding) to avoid the need to re-synchronize for
    // constant frame size streams.
    this(
        inputLength,
        firstFramePosition,
        mpegAudioHeader.bitrate,
        mpegAudioHeader.frameSize,
        allowSeeksIfLengthUnknown,
        durationUs);
  }

  /**
   * See {@link ConstantBitrateSeekMap#ConstantBitrateSeekMap(long, long, int, int, boolean)}. Uses
   * {@code durationUs} as the duration exposed from {@link #getDurationUs()}, or computes the
   * duration from {@code inputLength} and {@code bitrate} if {@code durationUs} is {@link
   * C#TIME_UNSET}.
   */
  public ConstantBitrateSeeker(
      long inputLength,
      long firstFramePosition,
      int bitrate,
      int frameSize,
      boolean allowSeeksIfLengthUnknown,
      long durationUs) {
    this(
        inputLength,
        firstFramePosition,
        bitrate,
        frameSize,
        allowSeeksIfLengthUnknown,
        /* isEstimated= */ true,
        durationUs);
  }

  private ConstantBitrateSeeker(
      long inputLength,
      long firstFramePosition,
      int bitrate,
      int frameSize,
      boolean allowSeeksIfLengthUnknown,
      boolean isEstimated,
      long durationUs) {
    super(
        inputLength,
        firstFramePosition,
        bitrate,
        frameSize,
        allowSeeksIfLengthUnknown,
        isEstimated);
    this.durationUs = durationUs;
    dataEndPosition = inputLength != C.LENGTH_UNSET ? inputLength : C.INDEX_UNSET;
  }

  @Override
  public long getTimeUs(long position) {
    return getTimeUsAtPosition(position);
  }

  @Override
  public SeekPoints getSeekPoints(long timeUs) {
    if (durationUs != C.TIME_UNSET && timeUs >= durationUs && dataEndPosition != C.INDEX_UNSET) {
      long finalFramePosition = Math.max(getFirstFramePosition(), dataEndPosition - getFrameSize());
      long frameDurationUs = getTimeUsAtPosition(getFirstFramePosition() + getFrameSize());
      return new SeekPoints(
          new SeekPoint(Math.max(0, durationUs - frameDurationUs), finalFramePosition));
    }
    return super.getSeekPoints(timeUs);
  }

  @Override
  public long getDataStartPosition() {
    return getFirstFramePosition();
  }

  @Override
  public long getDataEndPosition() {
    return dataEndPosition;
  }

  @Override
  public long getDurationUs() {
    return durationUs != C.TIME_UNSET ? durationUs : super.getDurationUs();
  }

  @Override
  public int getAverageBitrate() {
    return getBitrate();
  }

  public ConstantBitrateSeeker copyWithNewDataEndPosition(long dataEndPosition) {
    return new ConstantBitrateSeeker(
        /* inputLength= */ dataEndPosition,
        getFirstFramePosition(),
        getAverageBitrate(),
        getFrameSize(),
        shouldAllowSeeksIfLengthUnknown(),
        /* isEstimated= */ false,
        durationUs);
  }
}
