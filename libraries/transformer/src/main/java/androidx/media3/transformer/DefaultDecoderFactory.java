/*
 * Copyright 2022 The Android Open Source Project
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

package androidx.media3.transformer;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.util.MediaFormatUtil.createMediaFormatFromFormat;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.lang.Math.max;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.media.ImageReader;
import android.media.MediaCodec;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;
import android.media.metrics.LogSessionId;
import android.os.Build;
import android.util.Pair;
import android.view.Surface;
import androidx.annotation.IntRange;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.MediaFormatUtil;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import com.google.common.base.Ascii;
import com.google.common.base.Strings;
import com.google.common.collect.ImmutableList;
import com.google.common.primitives.Ints;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;
import org.jspecify.annotations.Nullable;

/**
 * Default implementation of {@link Codec.DecoderFactory} that uses {@link MediaCodec} for decoding.
 */
@UnstableApi
public final class DefaultDecoderFactory implements Codec.DecoderFactory {

  private static final String TAG = "DefaultDecoderFactory";

  /* package */ static final String KEY_EXYNOS_COMPRESSED_COLOR_FORMAT =
      "vendor.sec-ext-dec-compressed-color-format.value";

  /** Listener for decoder factory events. */
  public interface Listener {
    /**
     * Reports that a codec was initialized.
     *
     * <p>Called on the thread that is using the associated factory.
     *
     * @param codecName The {@linkplain MediaCodec#getName() name of the codec} that was
     *     initialized.
     * @param codecInitializationExceptions The list of non-fatal errors that occurred before the
     *     codec was successfully initialized, which is empty if no errors occurred.
     */
    void onCodecInitialized(String codecName, List<ExportException> codecInitializationExceptions);
  }

  /** A builder for {@link DefaultDecoderFactory} instances. */
  public static final class Builder {
    private final Context context;
    private Listener listener;
    private boolean enableDecoderFallback;
    private @C.Priority int codecPriority;
    private boolean shouldConfigureOperatingRate;
    private MediaCodecSelector mediaCodecSelector;

    /** Creates a new {@link Builder}. */
    public Builder(Context context) {
      this.context = context.getApplicationContext();
      listener = (codecName, codecInitializationExceptions) -> {};
      codecPriority = C.PRIORITY_PROCESSING_FOREGROUND;
      shouldConfigureOperatingRate = false;
      mediaCodecSelector = MediaCodecSelector.DEFAULT;
    }

    /** Sets the {@link Listener}. */
    @CanIgnoreReturnValue
    public Builder setListener(Listener listener) {
      this.listener = listener;
      return this;
    }

    /**
     * Sets whether the decoder can fallback.
     *
     * <p>This decides whether to enable fallback to lower-priority decoders if decoder
     * initialization fails. This may result in using a decoder that is less efficient or slower
     * than the primary decoder.
     *
     * <p>The default value is {@code false}.
     */
    @CanIgnoreReturnValue
    public Builder setEnableDecoderFallback(boolean enableDecoderFallback) {
      this.enableDecoderFallback = enableDecoderFallback;
      return this;
    }

    /**
     * Sets the codec priority.
     *
     * <p>Specifying codec priority allows the resource manager in the platform to reclaim less
     * important codecs before more important codecs.
     *
     * <p>It is recommended to use predefined {@linkplain C.Priority priorities} like {@link
     * C#PRIORITY_PROCESSING_FOREGROUND}, {@link C#PRIORITY_PROCESSING_BACKGROUND} or priority
     * values defined relative to those defaults.
     *
     * <p>This method is a no-op on API versions before 35.
     *
     * <p>The default value is {@link C#PRIORITY_PROCESSING_FOREGROUND}.
     *
     * @param codecPriority The {@link C.Priority} for the codec. Should be at most {@link
     *     C#PRIORITY_MAX}.
     */
    @CanIgnoreReturnValue
    public Builder setCodecPriority(@IntRange(to = C.PRIORITY_MAX) @C.Priority int codecPriority) {
      this.codecPriority = codecPriority;
      return this;
    }

    /**
     * Sets whether a device-specific decoder {@linkplain MediaFormat#KEY_OPERATING_RATE operating
     * rate} should be requested.
     *
     * <p>This is a best-effort hint to the codec. Setting this to {@code true} might improve
     * decoding performance.
     *
     * <p>The effect of this field will be most noticeable when no other {@link MediaCodec}
     * instances are in use.
     *
     * <p>Defaults to {@code false}.
     *
     * @param shouldConfigureOperatingRate Whether to apply an {@link
     *     MediaFormat#KEY_OPERATING_RATE} configuration to the decoder.
     */
    @CanIgnoreReturnValue
    public Builder setShouldConfigureOperatingRate(boolean shouldConfigureOperatingRate) {
      this.shouldConfigureOperatingRate = shouldConfigureOperatingRate;
      return this;
    }

    /**
     * Sets the {@link MediaCodecSelector} used when selecting a decoder.
     *
     * <p>The default value is {@link MediaCodecSelector#DEFAULT}
     */
    @CanIgnoreReturnValue
    public Builder setMediaCodecSelector(MediaCodecSelector mediaCodecSelector) {
      this.mediaCodecSelector = mediaCodecSelector;
      return this;
    }

    /** Creates an instance of {@link DefaultDecoderFactory}, using defaults if values are unset. */
    public DefaultDecoderFactory build() {
      return new DefaultDecoderFactory(this);
    }
  }

  private final Context context;
  private final boolean enableDecoderFallback;
  private final Listener listener;
  private final @C.Priority int codecPriority;
  private final boolean shouldConfigureOperatingRate;
  private final MediaCodecSelector mediaCodecSelector;

  private DefaultDecoderFactory(Builder builder) {
    this.context = builder.context;
    this.enableDecoderFallback = builder.enableDecoderFallback;
    this.listener = builder.listener;
    this.codecPriority = builder.codecPriority;
    this.shouldConfigureOperatingRate = builder.shouldConfigureOperatingRate;
    this.mediaCodecSelector = builder.mediaCodecSelector;
  }

  @Override
  public DefaultCodec createForAudioDecoding(Format format, @Nullable LogSessionId logSessionId)
      throws ExportException {
    MediaFormat mediaFormat = createMediaFormatFromFormat(format);
    return createCodecForMediaFormat(
        mediaFormat,
        format,
        /* outputSurface= */ null,
        /* devicePrefersSoftwareDecoder= */ false,
        logSessionId);
  }

  /**
   * {@inheritDoc}
   *
   * <p>{@link Format#pixelFormat} must be one of:
   *
   * <ul>
   *   <li>{@link Format#NO_VALUE}: Default for encoded video.
   *   <li>{@link ImageFormat#PRIVATE}: Used for most video decoding to an {@link ImageReader}
   *       surface. Samsung Bandwidth Compression (SBWC) is disabled on selected Samsung devices.
   *   <li>{@link ImageFormat#YUV_420_888}: Configures {@link
   *       CodecCapabilities#COLOR_FormatYUV420Flexible}.
   * </ul>
   */
  @SuppressLint("InlinedApi")
  @Override
  public DefaultCodec createForVideoDecoding(
      Format format,
      Surface outputSurface,
      boolean requestSdrToneMapping,
      @Nullable LogSessionId logSessionId)
      throws ExportException {
    checkArgument(
        format.pixelFormat == Format.NO_VALUE
            || format.pixelFormat == ImageFormat.PRIVATE
            || format.pixelFormat == ImageFormat.YUV_420_888,
        "Unsupported pixelFormat: %s",
        format.pixelFormat);
    if (ColorInfo.isTransferHdr(format.colorInfo)) {
      if (requestSdrToneMapping
          && (SDK_INT < 31
              || deviceNeedsDisableToneMappingWorkaround(
                  checkNotNull(format.colorInfo).colorTransfer))) {
        throw createExportException(
            format, /* reason= */ "Tone-mapping HDR is not supported on this device.");
      }
      if (SDK_INT < 29) {
        // TODO: b/266837571, b/267171669 - Remove API version restriction after fixing linked bugs.
        throw createExportException(
            format, /* reason= */ "Decoding HDR is not supported on this device.");
      }
    }
    if (deviceNeedsDisable8kWorkaround(format)) {
      throw createExportException(
          format, /* reason= */ "Decoding 8k is not supported on this device.");
    }
    @Nullable Pair<Integer, Integer> codecProfileAndLevel =
        CodecSpecificDataUtil.getCodecProfileAndLevel(format);
    if (codecProfileAndLevel == null
        && Objects.equals(format.sampleMimeType, MimeTypes.VIDEO_DOLBY_VISION)) {
      throw createExportException(
          format, /* reason= */ "Unsupported Dolby Vision profile or level");
    }
    if (deviceNeedsNoFrameRateWorkaround()) {
      format = format.buildUpon().setFrameRate(Format.NO_VALUE).build();
    }

    MediaFormat mediaFormat = createMediaFormatFromFormat(format);
    if (format.pixelFormat == ImageFormat.YUV_420_888) {
      // Default COLOR_FormatSurface should match outputSurface, but some decoders still output
      // tiled layouts to a YUV_420_888 ImageReader and crash Image.getPlanes(). Only set when
      // targeting YUV_420_888, as it slows down decoding to opaque surfaces.
      mediaFormat.setInteger(
          MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible);
    }
    if (decoderSupportsKeyAllowFrameDrop(context)) {
      // This key ensures no frame dropping when the decoder's output surface is full. This allows
      // transformer to decode as many frames as possible in one render cycle.
      mediaFormat.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0);
    }
    if (SDK_INT >= 31 && requestSdrToneMapping) {
      mediaFormat.setInteger(
          MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
    }

    if (codecProfileAndLevel != null) {
      MediaFormatUtil.maybeSetInteger(
          mediaFormat, MediaFormat.KEY_PROFILE, codecProfileAndLevel.first);
      MediaFormatUtil.maybeSetInteger(
          mediaFormat, MediaFormat.KEY_LEVEL, codecProfileAndLevel.second);
    }

    if (SDK_INT >= 35) {
      mediaFormat.setInteger(MediaFormat.KEY_IMPORTANCE, max(0, -codecPriority));
    }

    return createCodecForMediaFormat(
        mediaFormat, format, outputSurface, devicePrefersSoftwareDecoder(format), logSessionId);
  }

  private DefaultCodec createCodecForMediaFormat(
      MediaFormat mediaFormat,
      Format format,
      @Nullable Surface outputSurface,
      boolean devicePrefersSoftwareDecoder,
      @Nullable LogSessionId logSessionId)
      throws ExportException {
    List<MediaCodecInfo> decoderInfos = ImmutableList.of();
    checkNotNull(format.sampleMimeType);
    try {
      decoderInfos = getDecoderInfosSortedByPreference(context, mediaCodecSelector, format);
    } catch (MediaCodecUtil.DecoderQueryException e) {
      Log.e(TAG, "Error querying decoders", e);
      throw createExportException(format, /* reason= */ "Querying codecs failed");
    }
    if (decoderInfos.isEmpty()) {
      throw createExportException(format, /* reason= */ "No decoders for format");
    }
    if (devicePrefersSoftwareDecoder) {
      List<MediaCodecInfo> softwareDecoderInfos = new ArrayList<>();
      for (int i = 0; i < decoderInfos.size(); ++i) {
        MediaCodecInfo mediaCodecInfo = decoderInfos.get(i);
        if (!mediaCodecInfo.hardwareAccelerated) {
          softwareDecoderInfos.add(mediaCodecInfo);
        }
      }
      if (!softwareDecoderInfos.isEmpty()) {
        decoderInfos = softwareDecoderInfos;
      }
    }

    if (SDK_INT >= 35 && logSessionId != null) {
      TransformerUtil.Api35.setLogSessionIdToMediaCodecFormat(mediaFormat, logSessionId);
    }
    List<ExportException> codecInitExceptions = new ArrayList<>();
    DefaultCodec codec =
        createCodecFromDecoderInfos(
            context,
            enableDecoderFallback ? decoderInfos : decoderInfos.subList(0, 1),
            format,
            mediaFormat,
            outputSurface,
            codecInitExceptions);
    listener.onCodecInitialized(codec.getName(), codecInitExceptions);
    return codec;
  }

  private DefaultCodec createCodecFromDecoderInfos(
      Context context,
      List<MediaCodecInfo> decoderInfos,
      Format format,
      MediaFormat mediaFormat,
      @Nullable Surface outputSurface,
      List<ExportException> codecInitExceptions)
      throws ExportException {
    boolean hasColorTransferRequest =
        SDK_INT >= 31 && mediaFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER_REQUEST);
    for (MediaCodecInfo decoderInfo : decoderInfos) {
      String codecMimeType = decoderInfo.codecMimeType;
      // Does not alter format.sampleMimeType to keep the original MimeType.
      // The MIME type of the selected decoder may differ from Format.sampleMimeType, for example,
      // video/hevc is used instead of video/dolby-vision for some specific DolbyVision videos.
      mediaFormat.setString(MediaFormat.KEY_MIME, codecMimeType);
      // MediaFormat#KEY_COLOR_TRANSFER_REQUEST is available from API 31.
      if (SDK_INT >= 31 && !hasColorTransferRequest) {
        if (codecMimeType.equals(MimeTypes.VIDEO_DOLBY_VISION)) {
          // Ignore the dolby vision dynamic metadata, unless SDR tone-mapping was requested.
          mediaFormat.setInteger(
              MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_HLG);
        } else {
          mediaFormat.removeKey(MediaFormat.KEY_COLOR_TRANSFER_REQUEST);
        }
      }
      if (SDK_INT >= 29 && outputSurface != null && format.pixelFormat == ImageFormat.PRIVATE) {
        if (shouldDisableExynosSbwc(decoderInfo.name)) {
          // Disable SBWC (Samsung Bandwidth Compression) so Exynos C2 decoders output uncompressed
          // NV12/P010 HardwareBuffers that the GPU can sample directly without blocking on format
          // conversion.
          mediaFormat.setInteger(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT, 0);
        } else {
          mediaFormat.removeKey(KEY_EXYNOS_COMPRESSED_COLOR_FORMAT);
        }
      }
      if (shouldConfigureOperatingRate) {
        configureOperatingRate(
            mediaFormat, decoderInfo.getMaxSupportedFrameRate(format.width, format.height));
      }
      try {
        return new DefaultCodec(
            context, format, mediaFormat, decoderInfo.name, /* isDecoder= */ true, outputSurface);
      } catch (ExportException e) {
        codecInitExceptions.add(e);
      }
    }

    // All codecs failed to be initialized, throw the first codec init error out.
    throw codecInitExceptions.get(0);
  }

  @RequiresNonNull("#3.sampleMimeType")
  private static List<MediaCodecInfo> getDecoderInfosSortedByPreference(
      Context context, MediaCodecSelector mediaCodecSelector, Format format)
      throws MediaCodecUtil.DecoderQueryException {
    List<MediaCodecInfo> softMatchDecoders =
        MediaCodecUtil.getDecoderInfosSoftMatch(
            mediaCodecSelector,
            format,
            /* requiresSecureDecoder= */ false,
            /* requiresTunnelingDecoder= */ false);
    if (!shouldPreferBaseLayerDecoderForDolbyVision(format)) {
      return MediaCodecUtil.getDecoderInfosSortedByFullFormatSupport(
          context, softMatchDecoders, format);
    }
    // Transformer ignores Dolby Vision dynamic metadata and decodes into an offscreen Surface
    // rather than a Dolby Vision display. Place functionally supported hardware base-layer decoders
    // (HEVC Main10 for Profile 8, AVC High for Profile 9) ahead of video/dolby-vision decoders
    // before sorting by full format support to avoid vendor Dolby decoders applying
    // display-targeted post-processing, while still preferring hardware and resolution-supported
    // decoders and retaining fallback order.
    List<MediaCodecInfo> preferredBaseLayerDecoders = new ArrayList<>();
    List<MediaCodecInfo> remainingDecoders = new ArrayList<>();
    for (int i = 0; i < softMatchDecoders.size(); i++) {
      MediaCodecInfo decoderInfo = softMatchDecoders.get(i);
      if (!decoderInfo.mimeType.equals(MimeTypes.VIDEO_DOLBY_VISION)
          && decoderInfo.hardwareAccelerated
          && decoderInfo.isFormatFunctionallySupported(context, format)) {
        preferredBaseLayerDecoders.add(decoderInfo);
      } else {
        remainingDecoders.add(decoderInfo);
      }
    }
    preferredBaseLayerDecoders.addAll(remainingDecoders);
    return MediaCodecUtil.getDecoderInfosSortedByFullFormatSupport(
        context, preferredBaseLayerDecoders, format);
  }

  @SuppressLint("InlinedApi")
  private static boolean shouldPreferBaseLayerDecoderForDolbyVision(Format format) {
    if (!Flags.isEnabled(Flags.FLAG_PREFER_DOLBY_VISION_BASE_LAYER_DECODER_IN_TRANSFORMER)
        || !Objects.equals(format.sampleMimeType, MimeTypes.VIDEO_DOLBY_VISION)) {
      return false;
    }
    @Nullable Pair<Integer, Integer> codecProfileAndLevel =
        CodecSpecificDataUtil.getCodecProfileAndLevel(format);
    if (codecProfileAndLevel == null) {
      return false;
    }
    int profile = codecProfileAndLevel.first;
    return profile == CodecProfileLevel.DolbyVisionProfileDvheSt
        || profile == CodecProfileLevel.DolbyVisionProfileDvavSe;
  }

  private static void configureOperatingRate(MediaFormat mediaFormat, float maxSupportedFrameRate) {
    if (SDK_INT == 24) {
      // Not setting priority and operating rate achieves better decoding performance.
      return;
    }

    if (deviceNeedsPriorityWorkaround()) {
      // Setting KEY_PRIORITY to non-realtime leads to worse performance on many devices.
      mediaFormat.setInteger(MediaFormat.KEY_PRIORITY, C.MEDIA_CODEC_PRIORITY_NON_REALTIME);
    }

    mediaFormat.setFloat(MediaFormat.KEY_OPERATING_RATE, maxSupportedFrameRate);
  }

  private static boolean deviceNeedsPriorityWorkaround() {
    // On these chipsets, decoder configuration fails if KEY_OPERATING_RATE is set but not
    // KEY_PRIORITY. See b/358519863.
    return SDK_INT >= 31
        && (Build.SOC_MODEL.equals("s5e8835") || Build.SOC_MODEL.equals("SA8155P"));
  }

  /**
   * Returns whether Samsung Bandwidth Compression (SBWC) should be disabled when decoding into an
   * {@link ImageFormat#PRIVATE} {@link ImageReader} surface.
   */
  /* package */ static boolean shouldDisableExynosSbwc(String decoderName) {
    if (SDK_INT < 29 || !decoderName.startsWith("c2.exynos.")) {
      return false;
    }
    // Check ro.vendor.api_level rather than SDK_INT: under vendor freeze, OS upgrades to
    // Android 16 (SDK_INT 36) keep the older SoC's GPU and Codec2 HAL. Android 16 uses vendor API
    // level 202504 (Android 15 uses 202404; earlier releases use their SDK level).
    @Nullable Integer vendorApiLevel =
        Ints.tryParse(Strings.nullToEmpty(Util.getSystemProperty("ro.vendor.api_level")));
    if (vendorApiLevel != null && vendorApiLevel > 0) {
      return vendorApiLevel < 202504;
    }
    return SDK_INT < 36;
  }

  private static boolean deviceNeedsDisable8kWorkaround(Format format) {
    // Fixed on API 31+. See http://b/278234847#comment40 for more information.
    return SDK_INT < 31
        && format.width >= 7680
        && format.height >= 4320
        && format.sampleMimeType != null
        && format.sampleMimeType.equals(MimeTypes.VIDEO_H265)
        && (Build.MODEL.equals("SM-F711U1") || Build.MODEL.equals("SM-F926U1"));
  }

  private static boolean deviceNeedsDisableToneMappingWorkaround(
      @C.ColorTransfer int colorTransfer) {
    if (Build.MANUFACTURER.equals("Google") && Build.ID.startsWith("TP1A")) {
      // Some Pixel 6 builds report support for tone mapping but the feature doesn't work
      // (see b/249297370#comment8).
      return true;
    }
    if (colorTransfer == C.COLOR_TRANSFER_HLG
        && (Build.MODEL.startsWith("SM-F936")
            || Build.MODEL.startsWith("SM-F916")
            || Build.MODEL.startsWith("SM-F721")
            || Build.MODEL.equals("SM-X900"))) {
      // Some Samsung Galaxy Z Fold devices report support for HLG tone mapping but the feature only
      // works on PQ (see b/282791751#comment7).
      return true;
    }
    if (SDK_INT < 34
        && colorTransfer == C.COLOR_TRANSFER_ST2084
        && Build.MODEL.startsWith("SM-F936")) {
      // The Samsung Fold 4 HDR10 codec plugin for tonemapping sets incorrect crop values, so block
      // using it (see b/290725189).
      return true;
    }
    if (SDK_INT == 34 && Ascii.equalsIgnoreCase(Build.MODEL, "xq-dq72")) {
      // The Sony Xperia 1 V drops empty EOS output buffer when tone-mapping HDR to SDR (see
      // b/558024432).
      return true;
    }
    return false;
  }

  private static boolean deviceNeedsNoFrameRateWorkaround() {
    // Redmi Note 9 Pro fails if KEY_FRAME_RATE is set too high (see b/278076311).
    return SDK_INT < 30 && Build.DEVICE.equals("joyeuse");
  }

  private static boolean decoderSupportsKeyAllowFrameDrop(Context context) {
    return SDK_INT >= 29 && context.getApplicationInfo().targetSdkVersion >= 29;
  }

  private static boolean devicePrefersSoftwareDecoder(Format format) {
    // TODO: b/255953153 - Capture this corner case with refactored fallback API.
    // Some devices fail to configure a 1080p hardware encoder when a 1080p hardware decoder
    // was created. Fall back to using a software decoder (see b/283768701).
    // During a 1080p -> 180p export, using the hardware decoder would be faster than software
    // decoder (68 fps vs 45 fps).
    // When transcoding 1080p to 1080p, software decoder + hardware encoder (33 fps) outperforms
    // hardware decoder + software encoder (17 fps).
    // Due to b/267740292 using hardware to software encoder fallback is risky.
    return format.width * format.height >= 1920 * 1080
        && (Ascii.equalsIgnoreCase(Build.MODEL, "vivo 1906")
            || Ascii.equalsIgnoreCase(Build.MODEL, "redmi 7a")
            || Ascii.equalsIgnoreCase(Build.MODEL, "redmi 8"));
  }

  private static ExportException createExportException(Format format, String reason) {
    return ExportException.createForCodec(
        new IllegalArgumentException(reason),
        ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        new ExportException.CodecInfo(
            format.toString(),
            MimeTypes.isVideo(checkNotNull(format.sampleMimeType)),
            /* isDecoder= */ true,
            /* name= */ null));
  }
}
