/*
 * Copyright 2023 The Android Open Source Project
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
package androidx.media3.exoplayer.audio;

import static android.os.Build.VERSION.SDK_INT;
import static com.google.common.base.Preconditions.checkNotNull;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioManager;
import androidx.annotation.RequiresApi;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioManagerCompat;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import java.util.Objects;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jspecify.annotations.Nullable;

/**
 * Provides the {@link AudioOffloadSupport} capabilities for a {@link Format} and {@link
 * AudioAttributes}.
 */
@UnstableApi
public final class DefaultAudioOffloadSupportProvider
    implements DefaultAudioSink.AudioOffloadSupportProvider {

  /** AudioManager parameters key for retrieving support of variable speeds during offload. */
  private static final String OFFLOAD_VARIABLE_RATE_SUPPORTED_KEY = "offloadVariableRateSupported";

  private final @Nullable Context context;

  /**
   * Whether variable speeds are supported during offload. If {@code null} then it has not been
   * attempted to retrieve value from {@link AudioManager}.
   */
  private @MonotonicNonNull Boolean isOffloadVariableRateSupported;

  /** Creates an instance. */
  public DefaultAudioOffloadSupportProvider() {
    this(/* context= */ null);
  }

  /**
   * Creates an instance.
   *
   * @param context The context used to retrieve the {@link AudioManager} parameters for checking
   *     offload variable rate support.
   */
  public DefaultAudioOffloadSupportProvider(@Nullable Context context) {
    this.context = context == null ? null : context.getApplicationContext();
  }

  @Override
  public AudioOffloadSupport getAudioOffloadSupport(
      Format format, AudioAttributes audioAttributes) {
    checkNotNull(format);
    checkNotNull(audioAttributes);

    if (SDK_INT < 29 || format.sampleRate == Format.NO_VALUE) {
      return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }

    // isOffloadVariableRateSupported is lazily-loaded instead of being initialized in
    // the constructor so that the platform will be queried from the playback thread.
    boolean isOffloadVariableRateSupported = isOffloadVariableRateSupported(context);

    @C.Encoding int encoding;
    if (Flags.isEnabled(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)
        && Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_RAW)) {
      encoding = format.pcmEncoding;
    } else {
      encoding = MimeTypes.getEncoding(checkNotNull(format.sampleMimeType), format.codecs);
    }
    if (encoding == C.ENCODING_INVALID
        || SDK_INT < Util.getApiLevelThatAudioFormatIntroducedAudioEncoding(encoding)) {
      // Example: AudioFormat.ENCODING_OPUS is supported only from API 30.
      return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }

    int channelConfig = Util.getAudioTrackChannelConfig(format);
    if (channelConfig == AudioFormat.CHANNEL_INVALID) {
      return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }

    AudioFormat audioFormat;
    try {
      audioFormat = Util.getAudioFormat(format.sampleRate, channelConfig, encoding);
    } catch (IllegalArgumentException e) {
      return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }

    if (SDK_INT >= 33) {
      return getOffloadedPlaybackSupportV33(
          audioFormat,
          audioAttributes.getPlatformAudioAttributes(),
          isOffloadVariableRateSupported);
    }
    if (SDK_INT >= 31) {
      return getOffloadedPlaybackSupportV31(
          audioFormat,
          audioAttributes.getPlatformAudioAttributes(),
          isOffloadVariableRateSupported);
    }
    return getOffloadedPlaybackSupportV29(
        audioFormat, audioAttributes.getPlatformAudioAttributes(), isOffloadVariableRateSupported);
  }

  private boolean isOffloadVariableRateSupported(@Nullable Context context) {
    if (isOffloadVariableRateSupported != null) {
      return isOffloadVariableRateSupported;
    }

    if (context != null) {
      AudioManager audioManager = AudioManagerCompat.getAudioManager(context);
      String offloadVariableRateSupportedKeyValue =
          audioManager.getParameters(/* keys= */ OFFLOAD_VARIABLE_RATE_SUPPORTED_KEY);
      isOffloadVariableRateSupported =
          offloadVariableRateSupportedKeyValue != null
              && offloadVariableRateSupportedKeyValue.equals(
                  OFFLOAD_VARIABLE_RATE_SUPPORTED_KEY + "=1");
    } else {
      isOffloadVariableRateSupported = false;
    }
    return isOffloadVariableRateSupported;
  }

  @RequiresApi(29)
  private static AudioOffloadSupport getOffloadedPlaybackSupportV29(
      AudioFormat audioFormat,
      android.media.AudioAttributes audioAttributes,
      boolean isOffloadVariableRateSupported) {
    if (!AudioManager.isOffloadedPlaybackSupported(audioFormat, audioAttributes)) {
      return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }
    return new AudioOffloadSupport.Builder()
        .setIsFormatSupported(true)
        .setIsSpeedChangeSupported(isOffloadVariableRateSupported)
        .build();
  }

  @RequiresApi(31)
  @SuppressWarnings("deprecation") // Only called before API 33, when there's no replacement.
  private static AudioOffloadSupport getOffloadedPlaybackSupportV31(
      AudioFormat audioFormat,
      android.media.AudioAttributes audioAttributes,
      boolean isOffloadVariableRateSupported) {
    int playbackOffloadSupport =
        AudioManager.getPlaybackOffloadSupport(audioFormat, audioAttributes);
    if (playbackOffloadSupport == AudioManager.PLAYBACK_OFFLOAD_NOT_SUPPORTED) {
      return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }
    AudioOffloadSupport.Builder audioOffloadSupport = new AudioOffloadSupport.Builder();
    // (b/191950723) Gapless is not supported pre-API 33 due to playback position
    // issue upon transition of gapless tracks
    boolean isGaplessSupported =
        SDK_INT > 32 && playbackOffloadSupport == AudioManager.PLAYBACK_OFFLOAD_GAPLESS_SUPPORTED;
    return audioOffloadSupport
        .setIsFormatSupported(true)
        .setIsGaplessSupported(isGaplessSupported)
        .setIsSpeedChangeSupported(isOffloadVariableRateSupported)
        .build();
  }

  @RequiresApi(33)
  private static AudioOffloadSupport getOffloadedPlaybackSupportV33(
      AudioFormat audioFormat,
      android.media.AudioAttributes audioAttributes,
      boolean isOffloadVariableRateSupported) {
    int directSupport = AudioManager.getDirectPlaybackSupport(audioFormat, audioAttributes);
    if ((directSupport & AudioManager.DIRECT_PLAYBACK_OFFLOAD_SUPPORTED) == 0) {
      return AudioOffloadSupport.DEFAULT_UNSUPPORTED;
    }
    boolean isGaplessSupported =
        (directSupport & AudioManager.DIRECT_PLAYBACK_OFFLOAD_GAPLESS_SUPPORTED)
            == AudioManager.DIRECT_PLAYBACK_OFFLOAD_GAPLESS_SUPPORTED;
    return new AudioOffloadSupport.Builder()
        .setIsFormatSupported(true)
        .setIsGaplessSupported(isGaplessSupported)
        .setIsSpeedChangeSupported(isOffloadVariableRateSupported)
        .build();
  }
}
