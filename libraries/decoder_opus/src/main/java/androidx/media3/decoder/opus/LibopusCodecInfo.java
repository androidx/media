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
package androidx.media3.decoder.opus;

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;

import androidx.annotation.RestrictTo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.mediacodec.ExtensionCodecInfo;
import org.jspecify.annotations.Nullable;

/** Information about capabilities for the {@link OpusDecoder}. */
@UnstableApi
public final class LibopusCodecInfo extends ExtensionCodecInfo {

  // LINT.IfChange(codec_name)
  /** The codec name for the Libopus decoder. */
  public static final String NAME = "c2.media3.opus.libopus.decoder";

  // LINT.ThenChange(../../../../../../../../exoplayer/src/main/java/androidx/media3/exoplayer/mediacodec/DefaultMediaCodecAdapterFactory.java:libopus_adapter_factory)

  private static final int MAX_CHANNEL_COUNT = 255;

  // LINT.IfChange(constructor)
  /** Creates an instance. */
  @RestrictTo(LIBRARY_GROUP)
  public LibopusCodecInfo() {
    super(NAME, MimeTypes.AUDIO_OPUS);
  }

  // LINT.ThenChange(
  //     ../../../../../../../../exoplayer/proguard-rules.txt,
  //
  // ../../../../../../../../exoplayer/src/main/java/androidx/media3/exoplayer/mediacodec/MediaCodecUtil.java:libopus_extension_discovery)

  @Override
  public boolean isAudioSampleRateSupported(int sampleRate) {
    // Opus always decodes at 48 kHz regardless of the container's reported input sample rate.
    return sampleRate > 0;
  }

  @Override
  public boolean isAudioChannelCountSupported(int channelCount) {
    return channelCount >= 1 && channelCount <= MAX_CHANNEL_COUNT;
  }

  @Override
  public boolean needsVorbisToAndroidChannelMappingWorkaround() {
    return true;
  }

  @Override
  protected boolean isFormatSupported(Format format) {
    if (!super.isFormatSupported(format)) {
      return false;
    }
    @Nullable String codecMimeType = MimeTypes.getAudioMediaMimeType(format.codecs);
    if (codecMimeType != null && !codecMimeType.equals(MimeTypes.AUDIO_OPUS)) {
      return false;
    }
    int channelCount = format.channelCount;
    if (!format.initializationData.isEmpty() && format.initializationData.get(0).length >= 19) {
      channelCount = OpusDecoder.getChannelCount(format.initializationData.get(0));
    }
    return (format.sampleRate == Format.NO_VALUE || isAudioSampleRateSupported(format.sampleRate))
        && (channelCount == Format.NO_VALUE || isAudioChannelCountSupported(channelCount));
  }
}
