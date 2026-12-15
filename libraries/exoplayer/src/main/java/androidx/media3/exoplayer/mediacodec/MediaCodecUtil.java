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
package androidx.media3.exoplayer.mediacodec;

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.util.CodecSpecificDataUtil.getHevcProfileAndLevel;
import static java.lang.Math.max;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaCodecList;
import android.os.Build;
import android.text.TextUtils;
import android.util.Pair;
import androidx.annotation.CheckResult;
import androidx.annotation.GuardedBy;
import androidx.annotation.RequiresApi;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.CodecSpecificDataUtil.MediaCodecProfileAndLevel;
import androidx.media3.common.util.ExperimentalApi;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.container.NalUnitUtil;
import com.google.common.base.Ascii;
import com.google.common.collect.ImmutableList;
import com.google.errorprone.annotations.InlineMe;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;
import org.jspecify.annotations.Nullable;

/** A utility class for querying the available codecs. */
@SuppressLint("InlinedApi")
@UnstableApi
public final class MediaCodecUtil {

  /**
   * Thrown when an error occurs querying the device for its underlying media capabilities.
   *
   * <p>Such failures are not expected in normal operation and are normally temporary (e.g. if the
   * mediaserver process has crashed and is yet to restart).
   */
  public static class DecoderQueryException extends Exception {

    private DecoderQueryException(Throwable cause) {
      super("Failed to query underlying media codecs", cause);
    }
  }

  private static final String TAG = "MediaCodecUtil";

  @GuardedBy("MediaCodecUtil.class")
  private static final HashMap<CodecKey, List<MediaCodecInfo>> decoderInfosCache = new HashMap<>();

  private static final ExtensionDecoderLoader DAV1D_EXTENSION_LOADER =
      new ExtensionDecoderLoader(MimeTypes.VIDEO_AV1);

  private static final ExtensionDecoderLoader LIBOPUS_EXTENSION_LOADER =
      new ExtensionDecoderLoader(MimeTypes.AUDIO_OPUS);

  // Lazily initialized.
  private static int maxH264DecodableFrameSize = -1;

  private MediaCodecUtil() {}

  /**
   * Optional call to warm the codec cache for a given MIME type.
   *
   * <p>Calling this method may speed up subsequent calls to {@link #getDecoderInfo(String, boolean,
   * boolean)} and {@link #getDecoderInfos(String, boolean, boolean)}.
   *
   * @param mimeType The MIME type.
   * @param secure Whether the decoder is required to support secure decryption. Always pass false
   *     unless secure decryption really is required.
   * @param tunneling Whether the decoder is required to support tunneling. Always pass false unless
   *     tunneling really is required.
   */
  public static void warmDecoderInfoCache(String mimeType, boolean secure, boolean tunneling) {
    try {
      getDecoderInfos(mimeType, secure, tunneling);
    } catch (DecoderQueryException e) {
      // Codec warming is best effort, so we can swallow the exception.
      Log.e(TAG, "Codec warming failed", e);
    }
  }

  /* Clears the codec cache.*/
  @VisibleForTesting
  public static synchronized void clearDecoderInfoCache() {
    decoderInfosCache.clear();
  }

  /**
   * Returns information about a decoder that will only decrypt data, without decoding it.
   *
   * @return A {@link MediaCodecInfo} describing the decoder, or null if no suitable decoder exists.
   * @throws DecoderQueryException If there was an error querying the available decoders.
   */
  public static @Nullable MediaCodecInfo getDecryptOnlyDecoderInfo() throws DecoderQueryException {
    return getDecoderInfo(MimeTypes.AUDIO_RAW, /* secure= */ false, /* tunneling= */ false);
  }

  /**
   * Returns information about the preferred decoder for a given MIME type.
   *
   * @param mimeType The MIME type.
   * @param secure Whether the decoder is required to support secure decryption. Always pass false
   *     unless secure decryption really is required.
   * @param tunneling Whether the decoder is required to support tunneling. Always pass false unless
   *     tunneling really is required.
   * @return A {@link MediaCodecInfo} describing the decoder, or null if no suitable decoder exists.
   * @throws DecoderQueryException If there was an error querying the available decoders.
   */
  public static @Nullable MediaCodecInfo getDecoderInfo(
      String mimeType, boolean secure, boolean tunneling) throws DecoderQueryException {
    List<MediaCodecInfo> decoderInfos = getDecoderInfos(mimeType, secure, tunneling);
    return decoderInfos.isEmpty() ? null : decoderInfos.get(0);
  }

  /**
   * Returns all {@link MediaCodecInfo}s for the given MIME type, in the order given by {@link
   * MediaCodecList}.
   *
   * @param mimeType The MIME type.
   * @param secure Whether the decoder is required to support secure decryption. Always pass false
   *     unless secure decryption really is required.
   * @param tunneling Whether the decoder is required to support tunneling. Always pass false unless
   *     tunneling really is required.
   * @return An unmodifiable list of all {@link MediaCodecInfo}s for the given MIME type, in the
   *     order given by {@link MediaCodecList}.
   * @throws DecoderQueryException If there was an error querying the available decoders.
   */
  public static synchronized List<MediaCodecInfo> getDecoderInfos(
      String mimeType, boolean secure, boolean tunneling) throws DecoderQueryException {
    CodecKey key = new CodecKey(mimeType, secure, tunneling);
    @Nullable List<MediaCodecInfo> cachedDecoderInfos = decoderInfosCache.get(key);
    if (cachedDecoderInfos != null) {
      return cachedDecoderInfos;
    }

    List<MediaCodecInfo> decoderInfos = getDecoderInfosInternal(key);
    applyWorkarounds(mimeType, decoderInfos);
    ImmutableList<MediaCodecInfo> immutableDecoderInfos = ImmutableList.copyOf(decoderInfos);
    decoderInfosCache.put(key, immutableDecoderInfos);
    return immutableDecoderInfos;
  }

  /**
   * Returns a list of available extension decoders for the specified MIME type when {@link
   * Flags#FLAG_UNIFIED_DECODER_RENDERER} is enabled.
   *
   * <p>This method is experimental and may be renamed or removed in a future release.
   *
   * @param mimeType The MIME type, or {@code null} if unknown.
   * @param requiresSecureDecoder Whether a secure decoder is required.
   * @param requiresTunnelingDecoder Whether a tunneling decoder is required.
   * @return An unmodifiable list of {@link MediaCodecInfo} instances for extension decoders, or an
   *     empty list if {@link Flags#FLAG_UNIFIED_DECODER_RENDERER} is disabled, {@code mimeType} is
   *     {@code null}, secure or tunneling decoding is required, or no matching extension decoder is
   *     available.
   */
  @ExperimentalApi // TODO(b/594633404): Remove or make non-experimental.
  public static List<MediaCodecInfo> getExtensionDecoderInfos(
      @Nullable String mimeType, boolean requiresSecureDecoder, boolean requiresTunnelingDecoder) {
    if (!Flags.isEnabled(Flags.FLAG_UNIFIED_DECODER_RENDERER)
        || mimeType == null
        || requiresSecureDecoder
        || requiresTunnelingDecoder) {
      return ImmutableList.of();
    }

    String normalizedMimeType = MimeTypes.normalizeMimeType(mimeType);
    if (normalizedMimeType.equals(MimeTypes.VIDEO_AV1)) {
      return DAV1D_EXTENSION_LOADER.getCodecInfos();
    } else if (normalizedMimeType.equals(MimeTypes.AUDIO_OPUS)) {
      return LIBOPUS_EXTENSION_LOADER.getCodecInfos();
    }
    return ImmutableList.of();
  }

  /**
   * Returns a list of decoders that can decode media in the specified format, in the priority order
   * specified by the {@link MediaCodecSelector}.
   *
   * <p>Since the {@link MediaCodecSelector} only has access to {@link Format#sampleMimeType}, the
   * list is not ordered to account for whether each decoder supports the details of the format
   * (e.g., taking into account the format's profile, level, resolution and so on). {@link
   * #getDecoderInfosSortedByFormatSupport} can be used to further sort the list into an order where
   * decoders that fully support the format come first.
   *
   * <p>This list is more complete than {@link #getDecoderInfos}, as it also considers alternative
   * MIME types that are a close match using {@link #getAlternativeCodecMimeType}.
   *
   * @param mediaCodecSelector The decoder selector.
   * @param format The {@link Format} for which a decoder is required.
   * @param requiresSecureDecoder Whether a secure decoder is required.
   * @param requiresTunnelingDecoder Whether a tunneling decoder is required.
   * @return A list of {@link MediaCodecInfo}s corresponding to decoders. May be empty.
   * @throws DecoderQueryException Thrown if there was an error querying decoders.
   */
  @RequiresNonNull("#2.sampleMimeType")
  public static List<MediaCodecInfo> getDecoderInfosSoftMatch(
      MediaCodecSelector mediaCodecSelector,
      Format format,
      boolean requiresSecureDecoder,
      boolean requiresTunnelingDecoder)
      throws DecoderQueryException {
    List<MediaCodecInfo> decoderInfos =
        filterOutExtensionDecodersIfEncrypted(
            mediaCodecSelector.getDecoderInfos(
                format.sampleMimeType, requiresSecureDecoder, requiresTunnelingDecoder),
            format);
    List<MediaCodecInfo> alternativeDecoderInfos =
        getAlternativeDecoderInfos(
            mediaCodecSelector, format, requiresSecureDecoder, requiresTunnelingDecoder);
    return ImmutableList.<MediaCodecInfo>builder()
        .addAll(decoderInfos)
        .addAll(alternativeDecoderInfos)
        .build();
  }

  /**
   * Returns a list of decoders that can decode media in the specified format, in the priority order
   * specified by the {@link MediaCodecSelector}. Unlike {@link #getDecoderInfosSoftMatch}, this
   * method may exclude decoders that match the sample MIME type but do not support relevant format
   * details.
   *
   * <p>This list is more complete than {@link #getDecoderInfos}, as it also considers alternative
   * MIME types that are a close match using {@link #getAlternativeCodecMimeType}.
   *
   * @param context The application context.
   * @param mediaCodecSelector The decoder selector.
   * @param format The {@link Format} for which a decoder is required.
   * @param requiresSecureDecoder Whether a secure decoder is required.
   * @param requiresTunnelingDecoder Whether a tunneling decoder is required.
   * @return A list of {@link MediaCodecInfo}s corresponding to decoders. May be empty.
   * @throws DecoderQueryException Thrown if there was an error querying decoders.
   */
  @RequiresNonNull("#3.sampleMimeType")
  public static List<MediaCodecInfo> getDecoderInfosSoftMatchFilteredByFormatSupport(
      Context context,
      MediaCodecSelector mediaCodecSelector,
      Format format,
      boolean requiresSecureDecoder,
      boolean requiresTunnelingDecoder)
      throws DecoderQueryException {

    List<MediaCodecInfo> decoderInfos =
        mediaCodecSelector.getDecoderInfos(
            format.sampleMimeType, requiresSecureDecoder, requiresTunnelingDecoder);
    List<MediaCodecInfo> alternativeDecoderInfos =
        getAlternativeDecoderInfos(
            mediaCodecSelector, format, requiresSecureDecoder, requiresTunnelingDecoder);

    List<MediaCodecInfo> filteredDecoderInfos =
        ImmutableList.<MediaCodecInfo>builder()
            .addAll(filterDecoderInfosByFormatSupport(context, decoderInfos, format))
            .addAll(filterDecoderInfosByFormatSupport(context, alternativeDecoderInfos, format))
            .build();

    if (!filteredDecoderInfos.isEmpty()) {
      return filteredDecoderInfos;
    }

    return ImmutableList.<MediaCodecInfo>builder()
        .addAll(filterDecoderInfosByFunctionalFormatSupport(context, decoderInfos, format))
        .addAll(alternativeDecoderInfos)
        .build();
  }

  /**
   * Returns a list of decoders for {@linkplain #getAlternativeCodecMimeType alternative MIME types}
   * that can decode samples of the provided {@link Format}, in the priority order specified by the
   * {@link MediaCodecSelector}.
   *
   * <p>Since the {@link MediaCodecSelector} only has access to {@link Format#sampleMimeType}, the
   * list is not ordered to account for whether each decoder supports the details of the format
   * (e.g., taking into account the format's profile, level, resolution and so on). {@link
   * #getDecoderInfosSortedByFormatSupport} can be used to further sort the list into an order where
   * decoders that fully support the format come first.
   *
   * @param mediaCodecSelector The decoder selector.
   * @param format The {@link Format} for which an alternative decoder is required.
   * @param requiresSecureDecoder Whether a secure decoder is required.
   * @param requiresTunnelingDecoder Whether a tunneling decoder is required.
   * @return A list of {@link MediaCodecInfo}s corresponding to alternative decoders. May be empty.
   * @throws DecoderQueryException Thrown if there was an error querying decoders.
   */
  public static List<MediaCodecInfo> getAlternativeDecoderInfos(
      MediaCodecSelector mediaCodecSelector,
      Format format,
      boolean requiresSecureDecoder,
      boolean requiresTunnelingDecoder)
      throws DecoderQueryException {
    @Nullable String alternativeMimeType = getAlternativeCodecMimeType(format);
    if (alternativeMimeType == null) {
      return ImmutableList.of();
    }
    return filterOutUnsupportedAlternativeExtensionDecoders(
        mediaCodecSelector.getDecoderInfos(
            alternativeMimeType, requiresSecureDecoder, requiresTunnelingDecoder),
        format);
  }

  /**
   * Returns a list of decoders for {@linkplain #getAlternativeCodecMimeType alternative MIME types}
   * that can decode samples of the provided {@link Format}, in the priority order specified by the
   * {@link MediaCodecSelector}. Unlike {@link #getAlternativeDecoderInfos}, this method excludes
   * decoders that do not support relevant format details.
   *
   * @param context The application context.
   * @param mediaCodecSelector The decoder selector.
   * @param format The {@link Format} for which an alternative decoder is required.
   * @param requiresSecureDecoder Whether a secure decoder is required.
   * @param requiresTunnelingDecoder Whether a tunneling decoder is required.
   * @return A list of {@link MediaCodecInfo}s corresponding to alternative decoders. May be empty.
   * @throws DecoderQueryException Thrown if there was an error querying decoders.
   */
  public static List<MediaCodecInfo> getAlternativeDecoderInfosFilteredByFormatSupport(
      Context context,
      MediaCodecSelector mediaCodecSelector,
      Format format,
      boolean requiresSecureDecoder,
      boolean requiresTunnelingDecoder)
      throws DecoderQueryException {
    @Nullable String alternativeMimeType = getAlternativeCodecMimeType(format);
    if (alternativeMimeType == null) {
      return ImmutableList.of();
    }
    List<MediaCodecInfo> alternativeDecoderInfos =
        mediaCodecSelector.getDecoderInfos(
            alternativeMimeType, requiresSecureDecoder, requiresTunnelingDecoder);
    return filterDecoderInfosByFormatSupport(context, alternativeDecoderInfos, format);
  }

  private static ImmutableList<MediaCodecInfo> filterDecoderInfosByFormatSupport(
      Context context, List<MediaCodecInfo> decoderInfos, Format format) {
    ImmutableList.Builder<MediaCodecInfo> result = ImmutableList.builder();
    for (MediaCodecInfo decoderInfo : decoderInfos) {
      if (decoderInfo.isFormatSupported(context, format)) {
        result.add(decoderInfo);
      }
    }
    return result.build();
  }

  private static ImmutableList<MediaCodecInfo> filterDecoderInfosByFunctionalFormatSupport(
      Context context, List<MediaCodecInfo> decoderInfos, Format format) {
    ImmutableList.Builder<MediaCodecInfo> result = ImmutableList.builder();
    for (MediaCodecInfo decoderInfo : decoderInfos) {
      if (decoderInfo.isFormatFunctionallySupported(context, format)) {
        result.add(decoderInfo);
      }
    }
    return result.build();
  }

  /**
   * Returns a copy of the provided decoder list sorted such that decoders with functional format
   * support are listed first. When an extension decoder fully supports {@code format} and no
   * higher-priority non-extension decoder fully supports {@code format} (or has unknown {@code
   * null} {@link MediaCodecInfo#capabilities} while functionally supporting {@code format}), that
   * extension decoder is listed ahead of decoders with only functional support. Ties preserve the
   * order of {@code decoderInfos}. The returned list is modifiable for convenience.
   */
  @CheckResult
  public static List<MediaCodecInfo> getDecoderInfosSortedByFormatSupport(
      Context context, List<MediaCodecInfo> decoderInfos, Format format) {
    decoderInfos = new ArrayList<>(decoderInfos);
    Set<MediaCodecInfo> promotableExtensionDecoders = new HashSet<>();
    for (int i = 0; i < decoderInfos.size(); i++) {
      MediaCodecInfo decoderInfo = decoderInfos.get(i);
      if (decoderInfo instanceof ExtensionCodecInfo) {
        if (decoderInfo.isFormatSupported(context, format)) {
          promotableExtensionDecoders.add(decoderInfo);
        }
      } else if (decoderInfo.isFormatSupported(context, format)
          || (decoderInfo.capabilities == null
              && decoderInfo.isFormatFunctionallySupported(context, format))) {
        break;
      }
    }
    sortByScore(
        decoderInfos,
        decoderInfo -> {
          if (promotableExtensionDecoders.contains(decoderInfo)) {
            return 2;
          }
          return decoderInfo.isFormatFunctionallySupported(context, format) ? 1 : 0;
        });
    return decoderInfos;
  }

  /**
   * Returns a copy of the provided decoder list sorted such that decoders with complete format
   * support are listed first. The returned list is modifiable for convenience.
   */
  @CheckResult
  public static List<MediaCodecInfo> getDecoderInfosSortedByFullFormatSupport(
      Context context, List<MediaCodecInfo> decoderInfos, Format format) {
    decoderInfos = new ArrayList<>(decoderInfos);
    sortByScore(
        decoderInfos,
        decoderInfo -> {
          return decoderInfo.isFormatSupported(context, format) ? 1 : 0;
        });
    return decoderInfos;
  }

  /**
   * Returns a copy of the provided decoder list sorted such that software decoders are listed
   * first. Break ties by listing non-{@link MediaCodecInfo#vendor} decoders first, due to issues
   * with decoder reuse with some software vendor codecs. See b/382447848.
   *
   * <p>The returned list is not modifiable.
   */
  @CheckResult
  public static List<MediaCodecInfo> getDecoderInfosSortedBySoftwareOnly(
      List<MediaCodecInfo> decoderInfos) {
    decoderInfos = new ArrayList<>(decoderInfos);
    sortByScore(
        decoderInfos,
        decoderInfo -> (decoderInfo.softwareOnly ? 2 : 0) + (decoderInfo.vendor ? 0 : 1));
    return ImmutableList.copyOf(decoderInfos);
  }

  /**
   * Returns the maximum frame size supported by the default H264 decoder.
   *
   * @return The maximum frame size for an H264 stream that can be decoded on the device.
   */
  public static int maxH264DecodableFrameSize() throws DecoderQueryException {
    if (maxH264DecodableFrameSize == -1) {
      int result = 0;
      @Nullable MediaCodecInfo decoderInfo =
          getDecoderInfo(MimeTypes.VIDEO_H264, /* secure= */ false, /* tunneling= */ false);
      if (decoderInfo != null) {
        for (CodecProfileLevel profileLevel : decoderInfo.getProfileLevels()) {
          result = max(avcLevelToMaxFrameSize(profileLevel.level), result);
        }
        // We assume support for at least 480p, which is the level mandated by the Android CDD.
        result = max(result, 720 * 480);
      }
      maxH264DecodableFrameSize = result;
    }
    return maxH264DecodableFrameSize;
  }

  /**
   * Returns a {@link CodecProfileLevel} configured with the provided {@code profile} and {@code
   * level}.
   */
  @UnstableApi
  public static CodecProfileLevel createCodecProfileLevel(int profile, int level) {
    CodecProfileLevel profileLevel = new CodecProfileLevel();
    profileLevel.profile = profile;
    profileLevel.level = level;
    return profileLevel;
  }

  /**
   * @deprecated Use {@link CodecSpecificDataUtil#getCodecProfileAndLevel(Format)}.
   */
  @InlineMe(
      replacement = "CodecSpecificDataUtil.getCodecProfileAndLevel(format)",
      imports = {"androidx.media3.common.util.CodecSpecificDataUtil"})
  @Deprecated
  public static @Nullable Pair<Integer, Integer> getCodecProfileAndLevel(Format format) {
    return CodecSpecificDataUtil.getCodecProfileAndLevel(format);
  }

  /**
   * Returns profile and level (as defined by {@link CodecProfileLevel}) corresponding to the base
   * layer (for the case of falling back to single-layer HEVC from L-HEVC).
   *
   * @param format Media format with codec specific initialization data.
   * @return A pair (profile constant, level constant) if the initializationData of the {@code
   *     format} is well-formed and recognized, or null otherwise.
   */
  public static @Nullable MediaCodecProfileAndLevel getHevcBaseLayerCodecProfileAndLevel(
      Format format) {
    String codecs = NalUnitUtil.getH265BaseLayerCodecsString(format.initializationData);
    if (codecs == null) {
      return null;
    }
    String[] parts = Util.split(codecs.trim(), "\\.");
    return getHevcProfileAndLevel(codecs, parts, format.colorInfo);
  }

  /**
   * Returns an alternative codec MIME type (besides the default {@link Format#sampleMimeType}) that
   * can be used to decode samples of the provided {@link Format}.
   *
   * @param format The media format.
   * @return An alternative MIME type of a codec that be used decode samples of the provided {@code
   *     Format} (besides the default {@link Format#sampleMimeType}), or null if no such alternative
   *     exists.
   */
  public static @Nullable String getAlternativeCodecMimeType(Format format) {
    if (MimeTypes.AUDIO_E_AC3_JOC.equals(format.sampleMimeType)) {
      // E-AC3 decoders can decode JOC streams, but in 2-D rather than 3-D.
      // Some devices (e.g. Pixel) integrate an EAC3 decoder that does not support EAC3-JOC
      // stream decoding.
      return supportsEac3JocFallbackDecoding() ? MimeTypes.AUDIO_E_AC3 : null;
    }
    if (MimeTypes.AUDIO_DTS_HD.equals(format.sampleMimeType)
        || MimeTypes.AUDIO_DTS_UHD_P2.equals(format.sampleMimeType)) {
      // DTS decoders support DTS-HD streams (but decode only the core layer).
      return MimeTypes.AUDIO_DTS;
    }
    if (MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) {
      // H.264/AVC, H.265/HEVC or AV1 decoders can decode the base layer of some DV profiles.
      // This can't be done for profile CodecProfileLevel.DolbyVisionProfileDvheStn because it is
      // not backward compatible, and can only be done for profiles
      // CodecProfileLevel.DolbyVisionProfileDvheDtb and CodecProfileLevel.DolbyVisionProfileDvav110
      // when they are not using the non-backward-compatible IPTPQc2 color format (indicated by full
      // range ST2084 or unspecified transfer).
      @Nullable MediaCodecProfileAndLevel codecProfileAndLevel =
          CodecSpecificDataUtil.getMediaCodecProfileAndLevel(format);
      if (codecProfileAndLevel != null && codecProfileAndLevel.isSupportableByMediaCodec()) {
        int profile = codecProfileAndLevel.getProfile();
        if (profile == CodecProfileLevel.DolbyVisionProfileDvheDtr
            || profile == CodecProfileLevel.DolbyVisionProfileDvheSt) {
          return MimeTypes.VIDEO_H265;
        } else if (profile == CodecProfileLevel.DolbyVisionProfileDvavSe) {
          return MimeTypes.VIDEO_H264;
        } else if (profile == CodecProfileLevel.DolbyVisionProfileDvheDtb
            || profile == CodecProfileLevel.DolbyVisionProfileDvav110) {
          if (format.colorInfo != null
              && (format.colorInfo.colorTransfer == C.COLOR_TRANSFER_ST2084
                  || format.colorInfo.colorTransfer == Format.NO_VALUE)
              && format.colorInfo.colorRange == C.COLOR_RANGE_FULL) {
            return null;
          }
          return profile == CodecProfileLevel.DolbyVisionProfileDvheDtb
              ? MimeTypes.VIDEO_H265
              : MimeTypes.VIDEO_AV1;
        }
      }
    }
    if (MimeTypes.VIDEO_MV_HEVC.equals(format.sampleMimeType)) {
      // Single-layer HEVC decoders can decode the base layer of MV-HEVC streams.
      return MimeTypes.VIDEO_H265;
    }
    return null;
  }

  // Internal methods.

  private static List<MediaCodecInfo> filterOutExtensionDecodersIfEncrypted(
      List<MediaCodecInfo> decoderInfos, Format format) {
    if (decoderInfos.isEmpty()
        || (format.cryptoType == C.CRYPTO_TYPE_NONE && format.drmInitData == null)) {
      return decoderInfos;
    }
    ImmutableList.Builder<MediaCodecInfo> result = ImmutableList.builder();
    for (int i = 0; i < decoderInfos.size(); i++) {
      MediaCodecInfo decoderInfo = decoderInfos.get(i);
      if (!(decoderInfo instanceof ExtensionCodecInfo)
          || ((ExtensionCodecInfo) decoderInfo).isFormatDrmSupported(format)) {
        result.add(decoderInfo);
      }
    }
    return result.build();
  }

  private static List<MediaCodecInfo> filterOutUnsupportedAlternativeExtensionDecoders(
      List<MediaCodecInfo> decoderInfos, Format format) {
    boolean hasExtensionDecoder = false;
    for (int i = 0; i < decoderInfos.size(); i++) {
      if (decoderInfos.get(i) instanceof ExtensionCodecInfo) {
        hasExtensionDecoder = true;
        break;
      }
    }
    if (!hasExtensionDecoder) {
      return decoderInfos;
    }
    ImmutableList.Builder<MediaCodecInfo> result = ImmutableList.builder();
    for (int i = 0; i < decoderInfos.size(); i++) {
      MediaCodecInfo decoderInfo = decoderInfos.get(i);
      if (!(decoderInfo instanceof ExtensionCodecInfo)) {
        result.add(decoderInfo);
      } else {
        ExtensionCodecInfo extensionInfo = (ExtensionCodecInfo) decoderInfo;
        if (extensionInfo.isFormatDrmSupported(format) && extensionInfo.isFormatSupported(format)) {
          result.add(decoderInfo);
        }
      }
    }
    return result.build();
  }

  /**
   * Returns whether the device supports decoding E-AC3 JOC streams using a standard E-AC3 decoder
   * (in 2-D rather than 3-D).
   *
   * <p>Some devices (e.g. Pixel) have an E-AC3 decoder that cannot handle E-AC3 JOC streams at all,
   * even in degraded 2-D. See <a href="https://github.com/androidx/media/pull/3257">Issue 3257</a>.
   */
  private static boolean supportsEac3JocFallbackDecoding() {
    return !Objects.equals(Build.MANUFACTURER, "Google");
  }

  /**
   * Returns {@link MediaCodecInfo}s for the given codec {@link CodecKey} in the order given by
   * {@link MediaCodecList}.
   *
   * @param key The codec key.
   * @return The codec information for usable codecs matching the specified key.
   * @throws DecoderQueryException If there was an error querying the available decoders.
   */
  private static List<MediaCodecInfo> getDecoderInfosInternal(CodecKey key)
      throws DecoderQueryException {
    try {
      ArrayList<MediaCodecInfo> decoderInfos = new ArrayList<>();
      String mimeType = key.mimeType;
      // MV-HEVC is handled by a special codec in the media_codecs.xml file. We need to get
      // ALL_CODECS list to include the special codec.
      boolean includeSpecialCodec = mimeType.equals(MimeTypes.VIDEO_MV_HEVC);
      int codecKind =
          key.secure || key.tunneling || includeSpecialCodec
              ? MediaCodecList.ALL_CODECS
              : MediaCodecList.REGULAR_CODECS;
      // Note: MediaCodecList is sorted by the framework such that the best decoders come first.
      for (android.media.MediaCodecInfo codecInfo : new MediaCodecList(codecKind).getCodecInfos()) {
        if (isAlias(codecInfo)) {
          // Skip aliases of other codecs, since they will also be listed under their canonical
          // names.
          continue;
        }
        String name = codecInfo.getName();
        if (codecInfo.isEncoder()) {
          continue;
        }
        @Nullable String codecMimeType = getCodecMimeType(codecInfo, name, mimeType);
        if (codecMimeType == null) {
          continue;
        }
        try {
          CodecCapabilities capabilities = codecInfo.getCapabilitiesForType(codecMimeType);
          boolean tunnelingSupported =
              capabilities.isFeatureSupported(CodecCapabilities.FEATURE_TunneledPlayback);
          boolean tunnelingRequired =
              capabilities.isFeatureRequired(CodecCapabilities.FEATURE_TunneledPlayback);
          if ((!key.tunneling && tunnelingRequired) || (key.tunneling && !tunnelingSupported)) {
            continue;
          }
          boolean secureSupported =
              capabilities.isFeatureSupported(CodecCapabilities.FEATURE_SecurePlayback);
          boolean secureRequired =
              capabilities.isFeatureRequired(CodecCapabilities.FEATURE_SecurePlayback);
          if ((!key.secure && secureRequired) || (key.secure && !secureSupported)) {
            continue;
          }
          boolean hardwareAccelerated = isHardwareAccelerated(codecInfo, mimeType);
          boolean softwareOnly = isSoftwareOnly(codecInfo, mimeType);
          boolean vendor = isVendor(codecInfo);
          if (key.secure == secureSupported) {
            decoderInfos.add(
                MediaCodecInfo.newInstance(
                    name,
                    mimeType,
                    codecMimeType,
                    capabilities,
                    hardwareAccelerated,
                    softwareOnly,
                    vendor));
          }
        } catch (Exception e) {
          Log.e(TAG, "Failed to query codec " + name + " (" + codecMimeType + ")");
          throw e;
        }
      }
      return decoderInfos;
    } catch (Exception e) {
      // If the underlying mediaserver is in a bad state, we may catch an IllegalStateException
      // or an IllegalArgumentException here.
      throw new DecoderQueryException(e);
    }
  }

  /**
   * Returns the codec's supported MIME type for media of type {@code mimeType}, or {@code null} if
   * the codec can't be used.
   *
   * @param info The codec information.
   * @param name The name of the codec
   * @param mimeType The MIME type.
   * @return The codec's supported MIME type for media of type {@code mimeType}, or {@code null} if
   *     the codec can't be used. If non-null, the returned type will be equal to {@code mimeType}
   *     except in cases where the codec is known to use a non-standard MIME type alias.
   */
  private static @Nullable String getCodecMimeType(
      android.media.MediaCodecInfo info, String name, String mimeType) {
    String[] supportedTypes = info.getSupportedTypes();
    for (String supportedType : supportedTypes) {
      if (supportedType.equalsIgnoreCase(mimeType)) {
        return supportedType;
      }
    }

    if (mimeType.equals(MimeTypes.VIDEO_DOLBY_VISION)) {
      // Handle decoders that declare support for DV via MIME types that aren't
      // video/dolby-vision.
      if ("OMX.MS.HEVCDV.Decoder".equals(name)) {
        return "video/hevcdv";
      } else if ("OMX.RTK.video.decoder".equals(name)
          || "OMX.realtek.video.decoder.tunneled".equals(name)) {
        return "video/dv_hevc";
      }
    } else if (mimeType.equals(MimeTypes.VIDEO_MV_HEVC)) {
      // Handle decoders that declare support for MV-HEVC via MIME types that aren't video/mv-hevc.
      if ("c2.qti.mvhevc.decoder".equals(name) || "c2.qti.mvhevc.decoder.secure".equals(name)) {
        return "video/x-mvhevc";
      }
    } else if (mimeType.equals(MimeTypes.AUDIO_ALAC) && "OMX.lge.alac.decoder".equals(name)) {
      return "audio/x-lg-alac";
    } else if (mimeType.equals(MimeTypes.AUDIO_FLAC) && "OMX.lge.flac.decoder".equals(name)) {
      return "audio/x-lg-flac";
    } else if (mimeType.equals(MimeTypes.AUDIO_AC3) && "OMX.lge.ac3.decoder".equals(name)) {
      return "audio/lg-ac3";
    }

    return null;
  }

  /**
   * Modifies a list of {@link MediaCodecInfo}s to apply workarounds where we know better than the
   * platform.
   *
   * @param mimeType The MIME type of input media.
   * @param decoderInfos The list to modify.
   */
  private static void applyWorkarounds(String mimeType, List<MediaCodecInfo> decoderInfos) {
    if (MimeTypes.AUDIO_RAW.equals(mimeType)) {
      if (SDK_INT < 26
          && Build.DEVICE.equals("R9")
          && decoderInfos.size() == 1
          && decoderInfos.get(0).name.equals("OMX.MTK.AUDIO.DECODER.RAW")) {
        // This device does not list a generic raw audio decoder, yet it can be instantiated by
        // name. See <a href="https://github.com/google/ExoPlayer/issues/5782">Issue #5782</a>.
        decoderInfos.add(
            MediaCodecInfo.newInstance(
                /* name= */ "OMX.google.raw.decoder",
                /* mimeType= */ MimeTypes.AUDIO_RAW,
                /* codecMimeType= */ MimeTypes.AUDIO_RAW,
                /* capabilities= */ null,
                /* hardwareAccelerated= */ false,
                /* softwareOnly= */ true,
                /* vendor= */ false));
      }
      // Work around inconsistent raw audio decoding behavior across different devices.
      sortByScore(
          decoderInfos,
          decoderInfo -> {
            String name = decoderInfo.name;
            if (name.startsWith("OMX.google") || name.startsWith("c2.android")) {
              // Prefer generic decoders over ones provided by the device.
              return 1;
            }
            if (SDK_INT < 26 && name.equals("OMX.MTK.AUDIO.DECODER.RAW")) {
              // This decoder may modify the audio, so any other compatible decoders take
              // precedence. See [Internal: b/62337687].
              return -1;
            }
            return 0;
          });
    }

    if (SDK_INT < 32 && decoderInfos.size() > 1) {
      String firstCodecName = decoderInfos.get(0).name;
      // Prefer anything other than OMX.qti.audio.decoder.flac on older devices. See [Internal
      // ref: b/199124812].
      if ("OMX.qti.audio.decoder.flac".equals(firstCodecName)) {
        decoderInfos.add(decoderInfos.remove(0));
      }
    }
  }

  private static boolean isAlias(android.media.MediaCodecInfo info) {
    return SDK_INT >= 29 && isAliasV29(info);
  }

  @RequiresApi(29)
  private static boolean isAliasV29(android.media.MediaCodecInfo info) {
    return info.isAlias();
  }

  /**
   * The result of {@link android.media.MediaCodecInfo#isHardwareAccelerated()} for API levels 29+,
   * or a best-effort approximation for lower levels.
   */
  private static boolean isHardwareAccelerated(
      android.media.MediaCodecInfo codecInfo, String mimeType) {
    if (SDK_INT >= 29) {
      return isHardwareAcceleratedV29(codecInfo);
    }
    // codecInfo.isHardwareAccelerated() != codecInfo.isSoftwareOnly() is not necessarily true.
    // However, we assume this to be true as an approximation.
    return !isSoftwareOnly(codecInfo, mimeType);
  }

  @RequiresApi(29)
  private static boolean isHardwareAcceleratedV29(android.media.MediaCodecInfo codecInfo) {
    return codecInfo.isHardwareAccelerated();
  }

  /**
   * The result of {@link android.media.MediaCodecInfo#isSoftwareOnly()} for API levels 29+, or a
   * best-effort approximation for lower levels.
   */
  private static boolean isSoftwareOnly(android.media.MediaCodecInfo codecInfo, String mimeType) {
    if (SDK_INT >= 29) {
      return isSoftwareOnlyV29(codecInfo);
    }
    if (MimeTypes.isAudio(mimeType)) {
      // Assume audio decoders are software only.
      return true;
    }
    String codecName = Ascii.toLowerCase(codecInfo.getName());
    if (codecName.startsWith("arc.")) {
      // App Runtime for Chrome (ARC) codecs
      return false;
    }
    return codecName.startsWith("omx.google.")
        || codecName.startsWith("omx.ffmpeg.")
        || (codecName.startsWith("omx.sec.") && codecName.contains(".sw."))
        || codecName.equals("omx.qcom.video.decoder.hevcswvdec")
        || codecName.startsWith("c2.android.")
        || codecName.startsWith("c2.google.")
        || (!codecName.startsWith("omx.") && !codecName.startsWith("c2."));
  }

  @RequiresApi(29)
  private static boolean isSoftwareOnlyV29(android.media.MediaCodecInfo codecInfo) {
    return codecInfo.isSoftwareOnly();
  }

  /**
   * The result of {@link android.media.MediaCodecInfo#isVendor()} for API levels 29+, or a
   * best-effort approximation for lower levels.
   */
  private static boolean isVendor(android.media.MediaCodecInfo codecInfo) {
    if (SDK_INT >= 29) {
      return isVendorV29(codecInfo);
    }
    String codecName = Ascii.toLowerCase(codecInfo.getName());
    return !codecName.startsWith("omx.google.")
        && !codecName.startsWith("c2.android.")
        && !codecName.startsWith("c2.google.");
  }

  @RequiresApi(29)
  private static boolean isVendorV29(android.media.MediaCodecInfo codecInfo) {
    return codecInfo.isVendor();
  }

  /**
   * Conversion values taken from ISO 14496-10 Table A-1.
   *
   * @param avcLevel One of the {@link CodecProfileLevel} {@code AVCLevel*} constants.
   * @return The maximum frame size that can be decoded by a decoder with the specified AVC level,
   *     or {@code -1} if the level is not recognized.
   */
  private static int avcLevelToMaxFrameSize(int avcLevel) {
    switch (avcLevel) {
      case CodecProfileLevel.AVCLevel1:
      case CodecProfileLevel.AVCLevel1b:
        return 99 * 16 * 16;
      case CodecProfileLevel.AVCLevel12:
      case CodecProfileLevel.AVCLevel13:
      case CodecProfileLevel.AVCLevel2:
        return 396 * 16 * 16;
      case CodecProfileLevel.AVCLevel21:
        return 792 * 16 * 16;
      case CodecProfileLevel.AVCLevel22:
      case CodecProfileLevel.AVCLevel3:
        return 1620 * 16 * 16;
      case CodecProfileLevel.AVCLevel31:
        return 3600 * 16 * 16;
      case CodecProfileLevel.AVCLevel32:
        return 5120 * 16 * 16;
      case CodecProfileLevel.AVCLevel4:
      case CodecProfileLevel.AVCLevel41:
        return 8192 * 16 * 16;
      case CodecProfileLevel.AVCLevel42:
        return 8704 * 16 * 16;
      case CodecProfileLevel.AVCLevel5:
        return 22080 * 16 * 16;
      case CodecProfileLevel.AVCLevel51:
      case CodecProfileLevel.AVCLevel52:
        return 36864 * 16 * 16;
      case CodecProfileLevel.AVCLevel6:
      case CodecProfileLevel.AVCLevel61:
      case CodecProfileLevel.AVCLevel62:
        return 139264 * 16 * 16;
      default:
        return -1;
    }
  }

  /** Stably sorts the provided {@code list} in-place, in order of decreasing score. */
  private static <T> void sortByScore(List<T> list, ScoreProvider<T> scoreProvider) {
    list.sort((a, b) -> scoreProvider.getScore(b) - scoreProvider.getScore(a));
  }

  private static final class ExtensionDecoderLoader {

    private final String mimeType;

    @GuardedBy("this")
    private boolean extensionLoaded;

    @GuardedBy("this")
    private @Nullable Method isAvailableMethod;

    @GuardedBy("this")
    private ImmutableList<MediaCodecInfo> codecInfos;

    ExtensionDecoderLoader(String mimeType) {
      this.mimeType = mimeType;
      this.codecInfos = ImmutableList.of();
    }

    List<MediaCodecInfo> getCodecInfos() {
      @Nullable Method isAvailableMethod;
      ImmutableList<MediaCodecInfo> codecInfos;
      synchronized (this) {
        if (!extensionLoaded) {
          if (mimeType.equals(MimeTypes.VIDEO_AV1)) {
            // LINT.IfChange(dav1d_extension_discovery)
            loadExtension(
                "androidx.media3.decoder.av1.Dav1dLibrary",
                "androidx.media3.decoder.av1.Dav1dCodecInfo");
            // LINT.ThenChange(
            //     ../../../../../../../proguard-rules.txt,
            //
            // ../../../../../../../../decoder_av1/src/main/java/androidx/media3/decoder/av1/Dav1dLibrary.java:is_available,
            //
            // ../../../../../../../../decoder_av1/src/main/java/androidx/media3/decoder/av1/Dav1dCodecInfo.java:constructor)
          } else if (mimeType.equals(MimeTypes.AUDIO_OPUS)) {
            // LINT.IfChange(libopus_extension_discovery)
            loadExtension(
                "androidx.media3.decoder.opus.OpusLibrary",
                "androidx.media3.decoder.opus.LibopusCodecInfo");
            // LINT.ThenChange(
            //     ../../../../../../../proguard-rules.txt,
            //
            // ../../../../../../../../decoder_opus/src/main/java/androidx/media3/decoder/opus/OpusLibrary.java:is_available,
            //
            // ../../../../../../../../decoder_opus/src/main/java/androidx/media3/decoder/opus/LibopusCodecInfo.java:constructor)
          } else {
            throw new IllegalArgumentException("Unsupported extension MIME type: " + mimeType);
          }
          extensionLoaded = true;
        }
        isAvailableMethod = this.isAvailableMethod;
        codecInfos = this.codecInfos;
      }
      if (isAvailableMethod == null) {
        return ImmutableList.of();
      }
      try {
        // isAvailable() is a static method, so passing a null receiver to Method.invoke is safe.
        @SuppressWarnings("nullness:argument")
        boolean isLibraryAvailable =
            Objects.equals(isAvailableMethod.invoke(/* obj= */ null), true);
        return isLibraryAvailable ? codecInfos : ImmutableList.of();
      } catch (Exception e) {
        throw new IllegalStateException("Error querying extension for " + mimeType, e);
      }
    }

    @GuardedBy("this")
    private void loadExtension(String libraryClassName, String codecInfoClassName) {
      @Nullable Class<?> libraryClass = null;
      try {
        libraryClass = Class.forName(libraryClassName);
      } catch (ClassNotFoundException e) {
        // Expected if extension artifact is not bundled.
      }
      if (libraryClass == null) {
        return;
      }
      try {
        // LINT.IfChange(load_extension)
        Method loadedIsAvailableMethod = libraryClass.getMethod("isAvailable");
        MediaCodecInfo codecInfo =
            Class.forName(codecInfoClassName)
                .asSubclass(MediaCodecInfo.class)
                .getConstructor()
                .newInstance();
        // LINT.ThenChange(
        // ../../../../../../../proguard-rules.txt,
        // ../../../../../../../../decoder_av1/src/main/java/androidx/media3/decoder/av1/Dav1dLibrary.java:is_available,
        // ../../../../../../../../decoder_av1/src/main/java/androidx/media3/decoder/av1/Dav1dCodecInfo.java:constructor,
        // ../../../../../../../../decoder_opus/src/main/java/androidx/media3/decoder/opus/OpusLibrary.java:is_available,
        // ../../../../../../../../decoder_opus/src/main/java/androidx/media3/decoder/opus/LibopusCodecInfo.java:constructor)
        this.isAvailableMethod = loadedIsAvailableMethod;
        this.codecInfos = ImmutableList.of(codecInfo);
      } catch (Exception e) {
        // The extension is present, but reflective lookup or instantiation failed.
        throw new IllegalStateException("Error loading extension for " + mimeType, e);
      }
    }
  }

  /** Interface for providers of item scores. */
  private interface ScoreProvider<T> {
    /** Returns the score of the provided item. */
    int getScore(T t);
  }

  private static final class CodecKey {

    public final String mimeType;
    public final boolean secure;
    public final boolean tunneling;

    public CodecKey(String mimeType, boolean secure, boolean tunneling) {
      this.mimeType = mimeType;
      this.secure = secure;
      this.tunneling = tunneling;
    }

    @Override
    public int hashCode() {
      final int prime = 31;
      int result = 1;
      result = prime * result + mimeType.hashCode();
      result = prime * result + (secure ? 1231 : 1237);
      result = prime * result + (tunneling ? 1231 : 1237);
      return result;
    }

    @Override
    public boolean equals(@Nullable Object obj) {
      if (this == obj) {
        return true;
      }
      if (obj == null || obj.getClass() != CodecKey.class) {
        return false;
      }
      CodecKey other = (CodecKey) obj;
      return TextUtils.equals(mimeType, other.mimeType)
          && secure == other.secure
          && tunneling == other.tunneling;
    }
  }
}
