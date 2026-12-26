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
package androidx.media3.muxer;

import static androidx.media3.common.MimeTypes.allSamplesAreSyncSamples;
import static androidx.media3.common.util.Util.getPcmFrameSize;
import static androidx.media3.common.util.Util.isEncodingLinearPcm;
import static androidx.media3.common.util.Util.isFloatPcmEncoding;
import static androidx.media3.common.util.Util.isPcmEncodingBigEndian;
import static androidx.media3.muxer.MuxerUtil.UNSIGNED_INT_MAX_VALUE;
import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.abs;
import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.nio.charset.StandardCharsets.UTF_8;

import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Util;
import androidx.media3.container.BoxUtils;
import androidx.media3.container.MdtaMetadataEntry;
import androidx.media3.container.Mp4CoverArtData;
import androidx.media3.container.Mp4LocationData;
import androidx.media3.container.NalUnitUtil;
import androidx.media3.container.XmpData;
import androidx.media3.muxer.FragmentedMp4Writer.SampleMetadata;
import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.primitives.Ints;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Writes out various types of boxes as per MP4 (ISO/IEC 14496-12) standards. */
/* package */ final class Boxes {
  /** Box size (4 bytes) + Box name (4 bytes) */
  public static final int BOX_HEADER_SIZE = 8;

  /**
   * Box size = 1 to indicate 64-bit box size (4 bytes) + Box name (4 bytes) + actual box size (8
   * bytes)
   */
  public static final int LARGE_SIZE_BOX_HEADER_SIZE = 16;

  /** The size (in bytes) of the mfhd box content. */
  public static final int MFHD_BOX_CONTENT_SIZE = 2 * Integer.BYTES;

  /** The size (in bytes) of the tfhd box content. */
  public static final int TFHD_BOX_CONTENT_SIZE = 4 * Integer.BYTES;

  /** The size (in bytes) of the tfdt box content. */
  public static final int TFDT_BOX_CONTENT_SIZE = Integer.BYTES + Long.BYTES;

  /** The maximum size (in bytes) of boxes that have fixed sizes. */
  private static final int MAX_FIXED_LEAF_BOX_SIZE = 200;

  /**
   * The per-video timebase, used for durations in MVHD and TKHD even if the per-track timebase is
   * different (e.g. typically the sample rate for audio).
   */
  private static final long MVHD_TIMEBASE = 10_000L;

  /** unsigned int(2) sample_depends_on = 2 (bit index 25 and 24) */
  private static final int TRUN_BOX_SYNC_SAMPLE_FLAGS = 0b00000010_00000000_00000000_00000000;

  /**
   * unsigned int(2) sample_depends_on = 1 (bit index 25 and 24), bit(1) sample_is_non_sync_sample =
   * 1 (bit index 16)
   */
  private static final int TRUN_BOX_NON_SYNC_SAMPLE_FLAGS = 0b00000001_00000001_00000000_00000000;

  private static final Pair<Integer, Integer> DEFAULT_H263_PROFILE_AND_LEVEL = new Pair<>(0, 10);

  private static final String TAG = "Boxes";

  private Boxes() {}

  /** Returns the moov box. */
  public static ByteBuffer moov(
      List<Track> tracks,
      MetadataCollector metadataCollector,
      boolean isFragmentedMp4,
      @Mp4Muxer.LastSampleDurationBehavior int lastSampleDurationBehavior) {
    // The timestamp will always fit into a 32-bit integer. This is already validated in the
    // Mp4Muxer.setTimestampData() API. The value after type casting might be negative, but it is
    // still valid because it is meant to be read as an unsigned integer.
    int creationTimestampSeconds = (int) metadataCollector.timestampData.creationTimestampSeconds;
    int modificationTimestampSeconds =
        (int) metadataCollector.timestampData.modificationTimestampSeconds;
    long minInputPtsUs = findMinimumPresentationTimestampUsAcrossTracks(tracks);

    // For a non fragmented MP4 file, avoid writing an empty moov box.
    // For a fragmented MP4 file, the minInputPtsUs gets ignored as the moov box is written without
    // any sample info.
    if (!isFragmentedMp4 && minInputPtsUs == C.TIME_UNSET) {
      return ByteBuffer.allocate(0);
    }

    // The final track id depends on the order of tracks in List<Track>.
    Map<Integer, Integer> trackIdToFinalTrackIdMap = new HashMap<>();
    int nextTrackId = 1;
    for (int i = 0; i < tracks.size(); i++) {
      Track track = tracks.get(i);
      // For a non fragmented MP4 file, empty track is skipped.
      if (!isFragmentedMp4 && track.writtenSamples.isEmpty()) {
        continue;
      }
      trackIdToFinalTrackIdMap.put(track.id, nextTrackId++);
    }

    List<ByteBuffer> trakBoxes = new ArrayList<>();
    List<ByteBuffer> trexBoxes = new ArrayList<>();

    nextTrackId = 1;
    long videoDurationUs = 0L;
    for (int i = 0; i < tracks.size(); i++) {
      Track track = tracks.get(i);
      // For a non fragmented MP4 file, avoid writing an empty track.
      if (!isFragmentedMp4 && track.writtenSamples.isEmpty()) {
        continue;
      }
      Format format = track.format;
      if ((Objects.equals(track.format.sampleMimeType, MimeTypes.VIDEO_AV1)
              || Objects.equals(track.format.sampleMimeType, MimeTypes.VIDEO_VP9))
          && format.initializationData.isEmpty()) {
        format =
            format
                .buildUpon()
                .setInitializationData(ImmutableList.of(checkNotNull(track.parsedCsd)))
                .build();
      }
      String languageCode = Util.bcp47LanguageTagToIso3(format.language);

      // Generate the sample durations to calculate the total duration for tkhd, elst and mvhd
      // boxes.
      long endOfStreamTimestampUs =
          getEndOfStreamTimestampUs(track, tracks, lastSampleDurationBehavior);
      List<Integer> sampleDurationsVu =
          convertPresentationTimestampsToDurationsVu(
              track.writtenSamples,
              track.videoUnitTimebase(),
              lastSampleDurationBehavior,
              endOfStreamTimestampUs);

      long trackDurationInTrackUnitsVu = 0;
      for (int j = 0; j < sampleDurationsVu.size(); j++) {
        trackDurationInTrackUnitsVu += sampleDurationsVu.get(j);
      }

      long firstInputPtsUs =
          track.writtenSamples.isEmpty() ? 0 : track.writtenSamples.get(0).presentationTimeUs;
      long trackDurationUs = usFromVu(trackDurationInTrackUnitsVu, track.videoUnitTimebase());
      // Samples with negative timestamps are valid: the edit list skips them, so the presentation
      // starts at 0. The presentation duration can still be negative or 0 here because the moov box
      // is also written periodically while samples are still being written (before the end of
      // stream buffer is received), so clamp it and validate it only once all samples are written
      // (see checkTrackDurations).
      long presentationTrackDurationUs =
          max(
              0L,
              getPresentationTrackDurationUs(
                  track, trackDurationUs, lastSampleDurationBehavior, endOfStreamTimestampUs));

      @C.TrackType int trackType = MimeTypes.getTrackType(format.sampleMimeType);
      ByteBuffer stts = stts(sampleDurationsVu);
      ByteBuffer ctts =
          MimeTypes.isVideo(format.sampleMimeType)
              ? ctts(track.writtenSamples, sampleDurationsVu, track.videoUnitTimebase())
              : ByteBuffer.allocate(0);
      ByteBuffer stsz = stsz(track.writtenSamples);
      ByteBuffer stsc = stsc(track.writtenChunkSampleCounts);
      ByteBuffer chunkOffsetBox =
          isFragmentedMp4 ? stco(track.writtenChunkOffsets) : co64(track.writtenChunkOffsets);

      String handlerType;
      String handlerName;
      ByteBuffer mhdBox;
      ByteBuffer sampleEntryBox;
      ByteBuffer stsdBox;
      ByteBuffer stblBox;

      switch (trackType) {
        case C.TRACK_TYPE_VIDEO:
          handlerType = "vide";
          handlerName = "VideoHandle";
          mhdBox = vmhd();
          sampleEntryBox = videoSampleEntry(format);
          stsdBox = stsd(sampleEntryBox);
          stblBox =
              stbl(stsdBox, stts, ctts, stsz, stsc, chunkOffsetBox, stss(track.writtenSamples));
          break;
        case C.TRACK_TYPE_AUDIO:
          handlerType = "soun";
          handlerName = "SoundHandle";
          mhdBox = smhd();
          sampleEntryBox = audioSampleEntry(format);
          stsdBox = stsd(sampleEntryBox);
          stblBox = stbl(stsdBox, stts, stsz, stsc, chunkOffsetBox);
          break;
        case C.TRACK_TYPE_METADATA:
        case C.TRACK_TYPE_UNKNOWN:
          handlerType = "meta";
          handlerName = "MetaHandle";
          mhdBox = nmhd();
          sampleEntryBox = getMetadataSampleEntry(format);
          stsdBox = stsd(sampleEntryBox);
          stblBox = stbl(stsdBox, stts, stsz, stsc, chunkOffsetBox);
          break;
        default:
          throw new IllegalArgumentException("Unsupported track type");
      }

      Map<Integer, List<Integer>> trackReferences = new HashMap<>();
      for (Map.Entry<Integer, List<Integer>> entry : track.trackReferences.entrySet()) {
        List<Integer> newIds = new ArrayList<>();
        for (Integer oldId : entry.getValue()) {
          if (trackIdToFinalTrackIdMap.containsKey(oldId)) {
            newIds.add(trackIdToFinalTrackIdMap.get(oldId));
          }
        }
        if (!newIds.isEmpty()) {
          trackReferences.put(entry.getKey(), newIds);
        }
      }

      ByteBuffer trefBox =
          trackReferences.isEmpty() ? ByteBuffer.allocate(0) : tref(trackReferences);

      ByteBuffer trakBox =
          trak(
              tkhd(
                  nextTrackId,
                  presentationTrackDurationUs,
                  creationTimestampSeconds,
                  modificationTimestampSeconds,
                  metadataCollector.orientationData.orientation,
                  format),
              trefBox,
              edts(
                  firstInputPtsUs,
                  minInputPtsUs,
                  presentationTrackDurationUs,
                  trackDurationUs,
                  MVHD_TIMEBASE,
                  track.videoUnitTimebase()),
              mdia(
                  mdhd(
                      trackDurationInTrackUnitsVu,
                      track.videoUnitTimebase(),
                      creationTimestampSeconds,
                      modificationTimestampSeconds,
                      languageCode),
                  hdlr(handlerType, handlerName),
                  minf(mhdBox, dinf(dref(localUrl())), stblBox)));

      trakBoxes.add(trakBox);
      videoDurationUs = max(videoDurationUs, presentationTrackDurationUs);
      trexBoxes.add(trex(nextTrackId));
      nextTrackId++;
    }

    ByteBuffer mvhdBox =
        mvhd(nextTrackId, creationTimestampSeconds, modificationTimestampSeconds, videoDurationUs);
    ByteBuffer udtaBox = udta(metadataCollector.locationData, metadataCollector.coverArtData);
    ByteBuffer metaBox =
        metadataCollector.metadataEntries.isEmpty()
            ? ByteBuffer.allocate(0)
            : meta(
                hdlr(/* handlerType= */ "mdta", /* handlerName= */ ""),
                keys(Lists.newArrayList(metadataCollector.metadataEntries)),
                ilst(Lists.newArrayList(metadataCollector.metadataEntries)));

    List<ByteBuffer> subBoxes = new ArrayList<>();
    subBoxes.add(mvhdBox);
    subBoxes.add(udtaBox);
    subBoxes.add(metaBox);
    subBoxes.addAll(trakBoxes);
    if (isFragmentedMp4) {
      subBoxes.add(mvex(trexBoxes));
    }

    ByteBuffer moovBox = BoxUtils.wrapBoxesIntoBox("moov", subBoxes);

    if (metadataCollector.xmpData != null) {
      return BoxUtils.concatenateBuffers(
          moovBox, uuid(XmpData.XMP_UUID, ByteBuffer.wrap(metadataCollector.xmpData.data)));
    } else {
      // No need for another copy if there is no XMP to be appended.
      return moovBox;
    }
  }

  /**
   * Returns the tkhd box.
   *
   * <p>This is a per-track header box.
   */
  public static ByteBuffer tkhd(
      int trackId,
      long trackDurationUs,
      int creationTimestampSeconds,
      int modificationTimestampSeconds,
      int orientation,
      Format format) {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0x00000007); // version and flags: allow presentation, etc.

    contents.putInt(creationTimestampSeconds); // creation_time: unsigned int(32)
    contents.putInt(modificationTimestampSeconds); // modification_time: unsigned int(32)

    contents.putInt(trackId);
    contents.putInt(0); // reserved

    // Using the time base of the entire file, not that of the track; otherwise,
    // Quicktime will stretch the audio accordingly, see b/158120042.
    int trackDurationVu = (int) vuFromUs(trackDurationUs, MVHD_TIMEBASE);
    contents.putInt(trackDurationVu);

    contents.putInt(0); // reserved
    contents.putInt(0); // reserved

    contents.putInt(0); // layer = 0 and alternate_group = 0
    contents.putShort(MimeTypes.isAudio(format.sampleMimeType) ? (short) 0x0100 : 0); // volume
    contents.putShort((short) 0); // reserved

    contents.put(rotationMatrixFromOrientation(orientation));

    int width = format.width != Format.NO_VALUE ? format.width : 0;
    int height = format.height != Format.NO_VALUE ? format.height : 0;

    contents.putInt(width << 16);
    contents.putInt(height << 16);

    contents.flip();
    return BoxUtils.wrapIntoBox("tkhd", contents);
  }

  /**
   * Returns the mvhd box.
   *
   * <p>This is the movie header for the entire MP4 file.
   */
  public static ByteBuffer mvhd(
      int nextEmptyTrackId,
      int creationTimestampSeconds,
      int modificationTimestampSeconds,
      long videoDurationUs) {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0); // version and flags

    contents.putInt(creationTimestampSeconds); // creation_time: unsigned int(32)
    contents.putInt(modificationTimestampSeconds); // modification_time: unsigned int(32)
    contents.putInt((int) MVHD_TIMEBASE); // The per-track timescales might be different.
    contents.putInt(
        (int) vuFromUs(videoDurationUs, MVHD_TIMEBASE)); // Duration of the entire video.
    contents.putInt(0x00010000); // rate = 1.0
    contents.putShort((short) 0x0100); // volume = full volume
    contents.putShort((short) 0); // reserved

    contents.putInt(0); // reserved
    contents.putInt(0); // reserved

    // Default values (unity matrix). It looks like that this needs to be an identity matrix, since
    // some players will apply both this and the per-track transformation, while some only go with
    // the per-track one.
    int[] matrix = {0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000};
    for (int i = 0; i < matrix.length; i++) {
      contents.putInt(matrix[i]);
    }

    for (int i = 0; i < 6; i++) {
      contents.putInt(0); // pre_defined
    }

    // Next empty track id.
    contents.putInt(nextEmptyTrackId);

    contents.flip();
    return BoxUtils.wrapIntoBox("mvhd", contents);
  }

  /**
   * Returns the mdhd box.
   *
   * <p>This is a per-track (media) header.
   */
  public static ByteBuffer mdhd(
      long trackDurationVu,
      int videoUnitTimebase,
      int creationTimestampSeconds,
      int modificationTimestampSeconds,
      @Nullable String languageCode) {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0x0); // version and flags

    contents.putInt(creationTimestampSeconds); // creation_time: unsigned int(32)
    contents.putInt(modificationTimestampSeconds); // modification_time: unsigned int(32)

    contents.putInt(videoUnitTimebase);

    contents.putInt((int) trackDurationVu);

    contents.putShort(languageCodeFromString(languageCode));
    contents.putShort((short) 0);

    contents.flip();
    return BoxUtils.wrapIntoBox("mdhd", contents);
  }

  /**
   * Returns the vmhd box.
   *
   * <p>This is a header for video tracks.
   */
  public static ByteBuffer vmhd() {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0x0); // version and flags

    contents.putShort((short) 0); // graphicsmode
    // opcolor (red, green, blue)
    contents.putShort((short) 0);
    contents.putShort((short) 0);
    contents.putShort((short) 0);

    contents.flip();
    return BoxUtils.wrapIntoBox("vmhd", contents);
  }

  /**
   * Returns the smhd box.
   *
   * <p>This is a header for audio tracks.
   */
  public static ByteBuffer smhd() {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0x0); // version and flags

    contents.putShort((short) 0); // balance
    contents.putShort((short) 0); // reserved

    contents.flip();
    return BoxUtils.wrapIntoBox("smhd", contents);
  }

  /**
   * Returns the nmhd box.
   *
   * <p>This is a header for metadata tracks.
   */
  public static ByteBuffer nmhd() {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0x0); // version and flags

    contents.flip();
    return BoxUtils.wrapIntoBox("nmhd", contents);
  }

  /** Returns the metadata sample entry box. */
  public static ByteBuffer getMetadataSampleEntry(Format format) {
    return MimeTypes.APPLICATION_ITUT_T35.equals(format.sampleMimeType)
        ? t35MetadataSampleEntry(format)
        : textMetadataSampleEntry(format);
  }

  private static ByteBuffer t35MetadataSampleEntry(Format format) {
    checkArgument(format.initializationData.size() == 1);
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);

    // SampleEntry fields
    contents.putInt(0); // reserved
    contents.putShort((short) 0); // reserved
    contents.putShort((short) 1); // data_reference_index

    // it35 specific fields
    if (format.initializationData.get(0).length > 255) {
      throw new IllegalArgumentException("t35_identifier cannot be longer than 255 bytes.");
    }
    contents.put((byte) format.initializationData.get(0).length); // t35_identifier_length
    contents.put(format.initializationData.get(0)); // t35_identifier
    contents.flip();
    return BoxUtils.wrapIntoBox("it35", contents);
  }

  /**
   * Returns a text metadata sample entry box as per ISO/IEC 14496-12: 8.5.2.2.
   *
   * <p>This contains the sample entry (to be placed within the sample description box) for the text
   * metadata tracks.
   */
  private static ByteBuffer textMetadataSampleEntry(Format format) {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    String mimeType = checkNotNull(format.sampleMimeType);
    byte[] mimeBytes = Util.getUtf8Bytes(mimeType);

    contents.putInt(0); // reserved
    contents.putShort((short) 0); // reserved
    contents.putShort((short) 1); // data_reference_index

    contents.put(mimeBytes); // content_encoding
    contents.put((byte) 0x0);
    contents.put(mimeBytes); // mime_format
    contents.put((byte) 0x0);

    contents.flip();
    return BoxUtils.wrapIntoBox("mett", contents);
  }

  /** Returns the minf (media info) box. */
  public static ByteBuffer minf(ByteBuffer... subBoxes) {
    return BoxUtils.wrapBoxesIntoBox("minf", Arrays.asList(subBoxes));
  }

  /** Returns the dref (data references) box. */
  public static ByteBuffer dref(ByteBuffer... dataLocationBoxes) {
    ByteBuffer header = ByteBuffer.allocate(8);
    header.putInt(0);
    header.putInt(dataLocationBoxes.length);
    header.flip();

    List<ByteBuffer> contents = new ArrayList<>();
    contents.add(header);
    Collections.addAll(contents, dataLocationBoxes);

    return BoxUtils.wrapBoxesIntoBox("dref", contents);
  }

  /** Returns the dinf (data information) box. */
  public static ByteBuffer dinf(ByteBuffer dref) {
    return BoxUtils.wrapIntoBox("dinf", dref);
  }

  /**
   * Returns the url box.
   *
   * <p>This box declares the location of media data (whether it is in this file or in some other
   * remote file).
   */
  public static ByteBuffer localUrl() {
    ByteBuffer contents = ByteBuffer.allocate(4);

    // Indicates that the data is in this file instead of in a remote URL. Hence no URL is written.
    contents.putInt(1);

    contents.flip();
    return BoxUtils.wrapIntoBox("url ", contents);
  }

  /**
   * Returns the hdlr box.
   *
   * <p>This box includes tha handler specification for a track (signals whether this is video,
   * audio or metadata).
   *
   * @param handlerType The handle type, as defined in ISO/IEC 14496-12: 8.4.3.3.
   * @param handlerName The handler name, a human-readable name to identify track type for debugging
   *     and inspection purposes.
   * @return {@link ByteBuffer} containing the hdlr box.
   */
  public static ByteBuffer hdlr(String handlerType, String handlerName) {
    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0x0); // version and flags
    contents.putInt(0); // pre_defined
    contents.put(Util.getUtf8Bytes(handlerType)); // handler_type
    contents.putInt(0); // reserved
    contents.putInt(0); // reserved
    contents.putInt(0); // reserved
    contents.put(Util.getUtf8Bytes(handlerName)); // name
    contents.put((byte) 0); // The null terminator for name

    contents.flip();
    return BoxUtils.wrapIntoBox("hdlr", contents);
  }

  /**
   * Returns the mdia box.
   *
   * <p>This box describes the media format of a track.
   */
  public static ByteBuffer mdia(ByteBuffer... subBoxes) {
    return BoxUtils.wrapBoxesIntoBox("mdia", Arrays.asList(subBoxes));
  }

  /**
   * Returns the trak box.
   *
   * <p>This is a top level track descriptor box; each track has one.
   */
  public static ByteBuffer trak(ByteBuffer... subBoxes) {
    return BoxUtils.wrapBoxesIntoBox("trak", Arrays.asList(subBoxes));
  }

  /**
   * Returns the udta box.
   *
   * <p>This box contains user data like location info.
   */
  public static ByteBuffer udta(@Nullable Mp4LocationData location) {
    return udta(location, /* coverArt= */ null);
  }

  /**
   * Returns the udta box.
   *
   * <p>This box contains user data like location info and cover art.
   */
  public static ByteBuffer udta(
      @Nullable Mp4LocationData location, @Nullable Mp4CoverArtData coverArt) {
    List<ByteBuffer> subBoxes = new ArrayList<>();
    if (location != null) {
      subBoxes.add(xyz(location));
    }
    if (coverArt != null) {
      subBoxes.add(coverArtMeta(coverArt));
    }
    if (subBoxes.isEmpty()) {
      return ByteBuffer.allocate(0);
    }
    return BoxUtils.wrapBoxesIntoBox("udta", subBoxes);
  }

  private static ByteBuffer xyz(Mp4LocationData location) {
    String locationString =
        location.altitude != Mp4LocationData.ALTITUDE_UNSET
            ? Util.formatInvariant(
                "%+.4f%+.4f%+.4f/", location.latitude, location.longitude, location.altitude)
            : Util.formatInvariant("%+.4f%+.4f/", location.latitude, location.longitude);

    ByteBuffer xyzBoxContents = ByteBuffer.allocate(locationString.length() + 2 + 2);
    xyzBoxContents.putShort((short) (xyzBoxContents.capacity() - 4));
    xyzBoxContents.putShort((short) 0x15C7); // language code

    xyzBoxContents.put(Util.getUtf8Bytes(locationString));
    checkState(xyzBoxContents.limit() == xyzBoxContents.capacity());
    xyzBoxContents.flip();

    return BoxUtils.wrapIntoBox(
        new byte[] {
          (byte) 0xA9, // copyright symbol
          'x',
          'y',
          'z'
        },
        xyzBoxContents);
  }

  /**
   * Returns an iTunes-style meta box holding the cover art.
   *
   * <p>Unlike the QuickTime-style {@link #meta} box written for {@link MdtaMetadataEntry}, this
   * one is a full box, so it starts with four bytes for version and flags. The platform reads the
   * picture from {@code moov/udta/meta/ilst/covr}.
   */
  private static ByteBuffer coverArtMeta(Mp4CoverArtData coverArt) {
    ByteBuffer dataContents = ByteBuffer.allocate(2 * Integer.BYTES + coverArt.data.length);
    dataContents.putInt(coverArt.dataType); // version (0) and flags (the data type)
    dataContents.putInt(0); // locale
    dataContents.put(coverArt.data);
    dataContents.flip();

    ByteBuffer covrBox =
        BoxUtils.wrapIntoBox("covr", BoxUtils.wrapIntoBox("data", dataContents));
    ByteBuffer ilstBox = BoxUtils.wrapIntoBox("ilst", covrBox);
    ByteBuffer hdlrBox = hdlr(/* handlerType= */ "mdir", /* handlerName= */ "");

    ByteBuffer metaContents =
        ByteBuffer.allocate(Integer.BYTES + hdlrBox.remaining() + ilstBox.remaining());
    metaContents.putInt(0x0); // version and flags
    metaContents.put(hdlrBox);
    metaContents.put(ilstBox);
    metaContents.flip();
    return BoxUtils.wrapIntoBox("meta", metaContents);
  }

  /**
   * Returns the keys box.
   *
   * <p>This box contains a list of metadata keys.
   */
  public static ByteBuffer keys(List<MdtaMetadataEntry> mdtaMetadataEntries) {
    int totalSizeToStoreKeys = 0;
    for (int i = 0; i < mdtaMetadataEntries.size(); i++) {
      // Add header size to wrap each key into a "mdta" box.
      totalSizeToStoreKeys += mdtaMetadataEntries.get(i).key.length() + BOX_HEADER_SIZE;
    }
    ByteBuffer contents = ByteBuffer.allocate(2 * Integer.BYTES + totalSizeToStoreKeys);
    contents.putInt(0x0); // version and flags
    contents.putInt(mdtaMetadataEntries.size()); // Entry count

    for (int i = 0; i < mdtaMetadataEntries.size(); i++) {
      ByteBuffer keyNameBuffer = ByteBuffer.wrap(Util.getUtf8Bytes(mdtaMetadataEntries.get(i).key));
      contents.put(BoxUtils.wrapIntoBox("mdta", keyNameBuffer));
    }

    contents.flip();
    return BoxUtils.wrapIntoBox("keys", contents);
  }

  /**
   * Returns the ilst box.
   *
   * <p>This box contains a list of metadata values.
   */
  public static ByteBuffer ilst(List<MdtaMetadataEntry> mdtaMetadataEntries) {
    int totalSizeToStoreValues = 0;
    for (int i = 0; i < mdtaMetadataEntries.size(); i++) {
      // Add additional 16 bytes for writing metadata associated to each value.
      // Add header size to wrap each value into a "data" box.
      totalSizeToStoreValues +=
          mdtaMetadataEntries.get(i).value.length + 4 * Integer.BYTES + BOX_HEADER_SIZE;
    }

    ByteBuffer contents = ByteBuffer.allocate(totalSizeToStoreValues);

    for (int i = 0; i < mdtaMetadataEntries.size(); i++) {
      int keyId = i + 1;
      MdtaMetadataEntry currentMdtaMetadataEntry = mdtaMetadataEntries.get(i);

      ByteBuffer valueContents =
          ByteBuffer.allocate(2 * Integer.BYTES + currentMdtaMetadataEntry.value.length);
      valueContents.putInt(currentMdtaMetadataEntry.typeIndicator);
      valueContents.putInt(currentMdtaMetadataEntry.localeIndicator);
      valueContents.put(currentMdtaMetadataEntry.value);

      valueContents.flip();
      ByteBuffer valueBox = BoxUtils.wrapIntoBox("data", valueContents);
      contents.putInt(valueBox.remaining() + BOX_HEADER_SIZE);
      contents.putInt(keyId);
      contents.put(valueBox);
    }

    contents.flip();
    return BoxUtils.wrapIntoBox("ilst", contents);
  }

  /** Returns the meta (metadata) box. */
  public static ByteBuffer meta(ByteBuffer... subBoxes) {
    return BoxUtils.wrapBoxesIntoBox("meta", Arrays.asList(subBoxes));
  }

  /**
   * Returns the uuid box.
   *
   * <p>This box is used for XMP and other metadata.
   */
  public static ByteBuffer uuid(UUID uuid, ByteBuffer contents) {
    checkArgument(contents.remaining() > 0);
    ByteBuffer uuidBuffer = ByteBuffer.allocate(16);
    uuidBuffer.putLong(uuid.getMostSignificantBits());
    uuidBuffer.putLong(uuid.getLeastSignificantBits());
    uuidBuffer.flip();
    return BoxUtils.wrapBoxesIntoBox("uuid", ImmutableList.of(uuidBuffer, contents));
  }

  /**
   * Checks that a track with the given {@link Format} can be written, by creating its sample entry
   * box.
   *
   * <p>Missing {@linkplain Format#initializationData codec-specific data} does not throw as it
   * might be obtained from the bitstream later.
   *
   * @throws IllegalArgumentException If the track can not be written.
   */
  public static void checkFormatSupported(Format format) {
    checkArgument(format.sampleMimeType != null, "The sample MIME type is not set.");
    try {
      switch (MimeTypes.getTrackType(format.sampleMimeType)) {
        case C.TRACK_TYPE_VIDEO:
          ByteBuffer unusedVideoSampleEntry = videoSampleEntry(format);
          break;
        case C.TRACK_TYPE_AUDIO:
          ByteBuffer unusedAudioSampleEntry = audioSampleEntry(format);
          break;
        case C.TRACK_TYPE_METADATA:
        case C.TRACK_TYPE_UNKNOWN:
          ByteBuffer unusedMetadataSampleEntry = getMetadataSampleEntry(format);
          break;
        default:
          throw new IllegalArgumentException("Unsupported track type");
      }
    } catch (MissingCodecSpecificDataException e) {
      // Missing codec-specific data is valid at this point, as it might be obtained from the
      // bitstream later. Malformed codec-specific data is invalid and throws above.
    }
  }

  /**
   * Evaluates {@code expression} and throws a {@link MissingCodecSpecificDataException} if the
   * expression evaluates to {@code false}.
   *
   * @param expression A boolean expression.
   * @param errorMessage The exception message.
   * @throws MissingCodecSpecificDataException If {@code expression} is false.
   */
  private static void checkCodecSpecificDataPresent(boolean expression, String errorMessage) {
    if (!expression) {
      throw new MissingCodecSpecificDataException(errorMessage);
    }
  }

  /** Exception thrown when required codec-specific data (CSD) is missing. */
  private static final class MissingCodecSpecificDataException extends IllegalArgumentException {
    private MissingCodecSpecificDataException(String message) {
      super(message);
    }
  }

  /** Returns an audio sample entry box based on the MIME type. */
  public static ByteBuffer audioSampleEntry(Format format) {
    String fourcc = codecSpecificFourcc(format);
    ByteBuffer codecSpecificBox = codecSpecificBox(format);

    ByteBuffer contents =
        ByteBuffer.allocate(codecSpecificBox.remaining() + MAX_FIXED_LEAF_BOX_SIZE);

    contents.putInt(0x0); // reserved
    contents.putShort((short) 0x0); // reserved
    contents.putShort((short) 0x1); // data ref index (points to the first entry in dref table)
    contents.putInt(0x0); // reserved
    contents.putInt(0x0); // reserved

    final boolean isIamf = Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_IAMF);
    final int channelCount = isIamf ? 0 : format.channelCount;
    contents.putShort((short) channelCount);
    // In AudioSampleEntry v0, sample_size is fixed to 16 as a template value (ISO/IEC 14496-12).
    // The actual PCM bit depth for fpcm/ipcm is specified in the pcmC box.
    contents.putShort((short) 16); // sample size
    contents.putShort((short) 0x0); // predefined
    contents.putShort((short) 0x0); // reserved

    final int sampleRate = isIamf ? 0 : format.sampleRate;
    contents.putInt(sampleRate << 16); // 16.16 fixed-point format.

    contents.put(codecSpecificBox);

    contents.flip();
    return BoxUtils.wrapIntoBox(fourcc, contents);
  }

  /** Returns a codec specific box. */
  @SuppressWarnings("MergeCases")
  public static ByteBuffer codecSpecificBox(Format format) {
    String mimeType = checkNotNull(format.sampleMimeType);
    // LINT.IfChange(codec_specific_boxes)
    switch (mimeType) {
      case MimeTypes.AUDIO_AAC:
      case MimeTypes.AUDIO_VORBIS:
        return esdsBox(format);
      case MimeTypes.AUDIO_AMR_NB:
        return damrBox(/* mode= */ (short) 0x81FF); // mode set: all enabled for AMR-NB
      case MimeTypes.AUDIO_AMR_WB:
        return damrBox(/* mode= */ (short) 0x83FF); // mode set: all enabled for AMR-WB
      case MimeTypes.AUDIO_OPUS:
        return dOpsBox(format);
      case MimeTypes.AUDIO_E_AC3:
      case MimeTypes.AUDIO_E_AC3_JOC:
        return dec3Box(format);
      case MimeTypes.AUDIO_IAMF:
        return iacbBox(format);
      case MimeTypes.AUDIO_RAW:
        if (!isEncodingLinearPcm(format.pcmEncoding) || format.pcmEncoding == C.ENCODING_PCM_8BIT) {
          throw new IllegalArgumentException("Unsupported encoding: " + format.pcmEncoding);
        }
        if (format.pcmEncoding == C.ENCODING_PCM_16BIT
            || format.pcmEncoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN) {
          return ByteBuffer.allocate(0);
        }
        return pcmCBox(format);
      case MimeTypes.VIDEO_H263:
        return d263Box(format);
      case MimeTypes.VIDEO_H264:
        return avcCBox(format);
      case MimeTypes.VIDEO_H265:
        return hvcCBox(format);
      case MimeTypes.VIDEO_AV1:
        return av1CBox(format);
      case MimeTypes.VIDEO_APV:
        return apvCBox(format);
      case MimeTypes.VIDEO_MP4V:
        return esdsBox(format);
      case MimeTypes.VIDEO_VP9:
        return vpcCBox(format);
      case MimeTypes.VIDEO_DOLBY_VISION:
        return doviSpecificBox(format);
      default:
        throw new IllegalArgumentException("Unsupported format: " + mimeType);
    }
    // LINT.ThenChange(Mp4Muxer.java:supported_mime_types,
    // FragmentedMp4Muxer.java:supported_mime_types)
  }

  /**
   * Returns a {@code VisualSampleEntry} box based upon the MIME type.
   *
   * <p>The {@code VisualSampleEntry} schema is defined in ISO/IEC 14496-12: 8.5.2.2.
   */
  public static ByteBuffer videoSampleEntry(Format format) {
    ByteBuffer codecSpecificBox = codecSpecificBox(format);
    String fourcc = codecSpecificFourcc(format);

    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE + codecSpecificBox.limit());

    // reserved = 0 (6 bytes)
    contents.putInt(0);
    contents.putShort((short) 0);

    contents.putShort((short) 1); // data_reference_index

    contents.putShort((short) 0); // pre_defined
    contents.putShort((short) 0); // reserved

    // pre_defined
    contents.putInt(0);
    contents.putInt(0);
    contents.putInt(0);

    contents.putShort(format.width != Format.NO_VALUE ? (short) format.width : 0);
    contents.putShort(format.height != Format.NO_VALUE ? (short) format.height : 0);

    contents.putInt(0x00480000); // horizresolution = 72 dpi
    contents.putInt(0x00480000); // vertresolution = 72 dpi

    contents.putInt(0); // reserved

    contents.putShort((short) 1); // frame_count

    // compressorname
    contents.putLong(0);
    contents.putLong(0);
    contents.putLong(0);
    contents.putLong(0);

    contents.putShort((short) 0x0018); // depth
    contents.putShort((short) -1); // pre_defined

    contents.put(codecSpecificBox);
    if (format.colorInfo != null && fourcc.equals("vp09")) {
      contents.put(smDmBox(format.colorInfo));
    }

    contents.put(paspBox());

    if (format.colorInfo != null) {
      contents.put(colrBox(format.colorInfo));
    }

    contents.flip();
    return BoxUtils.wrapIntoBox(fourcc, contents);
  }

  /**
   * Checks that every track has a valid presentation duration once all of its samples (and its end
   * of stream buffer, if any) have been written.
   *
   * <p>The presentation duration is written as the edit list {@code segment_duration}, which is
   * unsigned (ISO/IEC 14496-12, section 8.6.6), so it cannot be negative. A duration of 0 is also
   * rejected for tracks starting before 0, because none of the track would be presented.
   *
   * @throws IllegalStateException If a track starting before 0 does not extend past 0, or if the
   *     end of stream timestamp of a track is not after the start of its presentation.
   */
  /* package */ static void checkTrackDurations(
      List<Track> tracks, @Mp4Muxer.LastSampleDurationBehavior int lastSampleDurationBehavior) {
    for (int i = 0; i < tracks.size(); i++) {
      Track track = tracks.get(i);
      if (track.writtenSamples.isEmpty()) {
        continue;
      }
      long endOfStreamTimestampUs =
          getEndOfStreamTimestampUs(track, tracks, lastSampleDurationBehavior);
      List<Integer> sampleDurationsVu =
          convertPresentationTimestampsToDurationsVu(
              track.writtenSamples,
              track.videoUnitTimebase(),
              lastSampleDurationBehavior,
              endOfStreamTimestampUs);
      long trackDurationInTrackUnitsVu = 0;
      for (int j = 0; j < sampleDurationsVu.size(); j++) {
        trackDurationInTrackUnitsVu += sampleDurationsVu.get(j);
      }
      long presentationTrackDurationUs =
          getPresentationTrackDurationUs(
              track,
              usFromVu(trackDurationInTrackUnitsVu, track.videoUnitTimebase()),
              lastSampleDurationBehavior,
              endOfStreamTimestampUs);
      if (usesEndOfStreamTimestamp(endOfStreamTimestampUs, lastSampleDurationBehavior)) {
        checkState(
            presentationTrackDurationUs > 0,
            "The end of stream timestamp must be after the start of the presentation.");
      } else {
        // A zero duration is valid for tracks starting at or after 0 (for example, a single sample
        // whose duration is set to 0), but a track starting before 0 must extend past 0 to have a
        // presentable duration.
        long firstInputPtsUs = track.writtenSamples.get(0).presentationTimeUs;
        checkState(
            firstInputPtsUs < 0
                ? presentationTrackDurationUs > 0
                : presentationTrackDurationUs >= 0,
            "Track duration must be positive. Pass an end of stream buffer to set the track"
                + " duration.");
      }
    }
  }

  /**
   * Returns the presentation duration of the track (the duration presented after applying the edit
   * list), which may be negative or zero for invalid inputs.
   */
  private static long getPresentationTrackDurationUs(
      Track track,
      long trackDurationUs,
      @Mp4Muxer.LastSampleDurationBehavior int lastSampleDurationBehavior,
      long endOfStreamTimestampUs) {
    long firstInputPtsUs =
        track.writtenSamples.isEmpty() ? 0 : track.writtenSamples.get(0).presentationTimeUs;
    if (usesEndOfStreamTimestamp(endOfStreamTimestampUs, lastSampleDurationBehavior)
        && !track.writtenSamples.isEmpty()) {
      long maxSamplePtsUs = getLastPresentationTimestampUs(track);
      if (endOfStreamTimestampUs <= maxSamplePtsUs) {
        // The end of the track is trimmed by the edit list.
        return endOfStreamTimestampUs - max(0L, firstInputPtsUs);
      }
    }
    return firstInputPtsUs < 0 ? trackDurationUs - abs(firstInputPtsUs) : trackDurationUs;
  }

  private static boolean usesEndOfStreamTimestamp(
      long endOfStreamTimestampUs,
      @Mp4Muxer.LastSampleDurationBehavior int lastSampleDurationBehavior) {
    return lastSampleDurationBehavior
            == Mp4Muxer
                .LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS
        && endOfStreamTimestampUs != C.TIME_UNSET;
  }

  /** Returns the edts (edit) box. */
  /* package */ static ByteBuffer edts(
      long firstInputPtsUs,
      long minInputPtsUs,
      long presentationTrackDurationUs,
      long trackDurationUs,
      long mvhdTimescale,
      long trackTimescale) {
    // If the minInputPtsUs is positive, then subtract it from all tracks. This ensures that at
    // least one track starts at zero, with others starting relative to that.
    if (minInputPtsUs > 0) {
      firstInputPtsUs -= minInputPtsUs;
    }
    // Return an empty box if the first presentation timestamp is 0 and the track is not trimmed.
    return firstInputPtsUs != 0 || presentationTrackDurationUs < trackDurationUs
        ? BoxUtils.wrapIntoBox(
            "edts",
            elst(firstInputPtsUs, presentationTrackDurationUs, mvhdTimescale, trackTimescale))
        : ByteBuffer.allocate(0);
  }

  /** Returns an elst (edit list) entry. */
  private static ByteBuffer elstEntry(
      long editDurationVu, long mediaTimeVu, int mediaRateInt, int mediaRateFraction) {
    ByteBuffer contents = ByteBuffer.allocate(20);
    contents.putLong(editDurationVu);
    contents.putLong(mediaTimeVu);
    contents.putShort((short) mediaRateInt);
    contents.putShort((short) mediaRateFraction);
    contents.flip();
    return contents;
  }

  /** Returns the elst (edit list) box. */
  private static ByteBuffer elst(
      long firstSamplePtsUs, long trackDurationUs, long mvhdTimescale, long trackTimescale) {
    ByteBuffer elstContent = ByteBuffer.allocate(50);
    int versionAndFlags = 1 << 24; // version (value 1, 8 bits) + flag (value 0, 24 bits)
    elstContent.putInt(versionAndFlags);
    if (firstSamplePtsUs > 0) {
      elstContent.putInt(2); // Entry count
      // Add an empty list to represent starting offset of a track.
      elstContent.put(
          elstEntry(
              /* editDurationVu= */ vuFromUs(firstSamplePtsUs, mvhdTimescale),
              /* mediaTimeVu= */ -1,
              /* mediaRateInt= */ 1,
              /* mediaRateFraction= */ 0));
      elstContent.put(
          elstEntry(
              /* editDurationVu= */ vuFromUs(trackDurationUs, mvhdTimescale),
              /* mediaTimeVu= */ 0,
              /* mediaRateInt= */ 1,
              /* mediaRateFraction= */ 0));
    } else {
      // Indicates that the samples with the negative timestamps should not be rendered.
      elstContent.putInt(1); // Entry count
      elstContent.put(
          elstEntry(
              /* editDurationVu= */ vuFromUs(trackDurationUs, mvhdTimescale),
              /* mediaTimeVu= */ vuFromUs(abs(firstSamplePtsUs), trackTimescale),
              /* mediaRateInt= */ 1,
              /* mediaRateFraction= */ 0));
    }
    elstContent.flip();
    return BoxUtils.wrapIntoBox("elst", elstContent);
  }

  /**
   * Converts sample presentation times (in microseconds) to sample durations (in timebase units).
   *
   * @param samplesInfo A list of {@linkplain BufferInfo sample info}.
   * @param videoUnitTimescale The timescale of the track.
   * @param lastSampleDurationBehavior The behaviour for the last sample duration.
   * @param endOfStreamTimestampUs The timestamp (in microseconds) of the end of stream sample.
   * @return A list of all the sample durations.
   */
  public static List<Integer> convertPresentationTimestampsToDurationsVu(
      List<BufferInfo> samplesInfo,
      int videoUnitTimescale,
      @Mp4Muxer.LastSampleDurationBehavior int lastSampleDurationBehavior,
      long endOfStreamTimestampUs) {
    List<Long> presentationTimestampsUs = new ArrayList<>(samplesInfo.size());
    List<Integer> durationsVu = new ArrayList<>(samplesInfo.size());

    if (samplesInfo.isEmpty()) {
      return durationsVu;
    }

    boolean hasBframe = false;
    long lastSampleCompositionTimeUs = 0L;
    for (int sampleId = 0; sampleId < samplesInfo.size(); sampleId++) {
      long currentSampleCompositionTimeUs = samplesInfo.get(sampleId).presentationTimeUs;
      presentationTimestampsUs.add(currentSampleCompositionTimeUs);
      if (currentSampleCompositionTimeUs < lastSampleCompositionTimeUs) {
        hasBframe = true;
      }
      lastSampleCompositionTimeUs = currentSampleCompositionTimeUs;
    }

    if (hasBframe) {
      Collections.sort(presentationTimestampsUs);
    }

    long currentSampleTimeUs = presentationTimestampsUs.get(0);
    for (int nextSampleId = 1; nextSampleId < presentationTimestampsUs.size(); nextSampleId++) {
      long nextSampleTimeUs = presentationTimestampsUs.get(nextSampleId);
      // Convert timestamps in microseconds to VU first and then calculate the duration in VU to
      // avoid error accumulation.
      long currentSampleDurationVu =
          vuFromUs(nextSampleTimeUs, videoUnitTimescale)
              - vuFromUs(currentSampleTimeUs, videoUnitTimescale);
      checkState(
          currentSampleDurationVu <= Integer.MAX_VALUE, "Only 32-bit sample duration is allowed");
      durationsVu.add((int) currentSampleDurationVu);
      currentSampleTimeUs = nextSampleTimeUs;
    }

    long lastSampleDurationVuFromEndOfStream = C.LENGTH_UNSET;
    if (endOfStreamTimestampUs != C.TIME_UNSET && endOfStreamTimestampUs > currentSampleTimeUs) {
      lastSampleDurationVuFromEndOfStream =
          vuFromUs(endOfStreamTimestampUs, videoUnitTimescale)
              - vuFromUs(currentSampleTimeUs, videoUnitTimescale);
      checkState(
          lastSampleDurationVuFromEndOfStream <= Integer.MAX_VALUE,
          "Only 32-bit sample duration is allowed");
    }

    durationsVu.add(
        getLastSampleDurationVu(
            durationsVu, lastSampleDurationBehavior, (int) lastSampleDurationVuFromEndOfStream));

    return durationsVu;
  }

  /** Generates the stts (decoding time to sample) box. */
  public static ByteBuffer stts(List<Integer> durationsVu) {
    ByteBuffer contents = ByteBuffer.allocate(durationsVu.size() * 8 + MAX_FIXED_LEAF_BOX_SIZE);

    contents.putInt(0x0); // version and flags

    // Total entry count is known only after processing all sample durations, so put in a
    // placeholder for total entry count and store its index.
    int totalEntryCountIndex = contents.position();
    contents.putInt(0x0); // entry_count

    int totalEntryCount = 0;
    long lastDurationVu = -1L;
    int lastSampleCountIndex = -1;

    for (int i = 0; i < durationsVu.size(); i++) {
      int durationVu = durationsVu.get(i);
      if (lastDurationVu != durationVu) {
        lastDurationVu = durationVu;
        lastSampleCountIndex = contents.position();

        // sample_count; this will be updated instead of adding a new entry if the next sample has
        // the same duration.
        contents.putInt(1);
        contents.putInt(durationVu); // sample_delta
        totalEntryCount++;
      } else {
        contents.putInt(lastSampleCountIndex, contents.getInt(lastSampleCountIndex) + 1);
      }
    }

    contents.putInt(totalEntryCountIndex, totalEntryCount);

    contents.flip();
    return BoxUtils.wrapIntoBox("stts", contents);
  }

  /** Returns the ctts (composition time to sample) box. */
  public static ByteBuffer ctts(
      List<BufferInfo> samplesInfo, List<Integer> durationVu, int videoUnitTimescale) {
    // Generate the sample composition offsets list to create ctts box.
    List<Integer> compositionOffsets =
        calculateSampleCompositionTimeOffsets(samplesInfo, durationVu, videoUnitTimescale);

    if (compositionOffsets.isEmpty()) {
      return ByteBuffer.allocate(0);
    }

    ByteBuffer contents =
        ByteBuffer.allocate(2 * Integer.BYTES + 2 * compositionOffsets.size() * Integer.BYTES);

    int versionAndFlags = 1 << 24; // version (value 1, 8 bits) + flag (value 0, 24 bits)
    contents.putInt(versionAndFlags);

    // Total entry count is known only after processing all the composition offsets, so put in
    // a placeholder for total entry count and store its index.
    int totalEntryCountIndex = contents.position();
    contents.putInt(0x0); // entry_count

    int totalEntryCount = 0;
    int lastCompositionOffset = -1;
    int lastSampleCountIndex = -1;

    for (int i = 0; i < compositionOffsets.size(); i++) {
      int currentCompositionOffset = compositionOffsets.get(i);
      if (lastCompositionOffset != currentCompositionOffset) {
        lastCompositionOffset = currentCompositionOffset;
        lastSampleCountIndex = contents.position();

        // sample_count; this will be updated instead of adding a new entry if the next sample has
        // the same composition offset.
        contents.putInt(1); // sample_count
        contents.putInt(currentCompositionOffset); // sample_offset
        totalEntryCount++;
      } else {
        contents.putInt(lastSampleCountIndex, contents.getInt(lastSampleCountIndex) + 1);
      }
    }

    contents.putInt(totalEntryCountIndex, totalEntryCount);

    contents.flip();
    return BoxUtils.wrapIntoBox("ctts", contents);
  }

  /**
   * Calculates sample composition time offsets (in timebase units).
   *
   * <p>The sample composition time offset gives offset between composition time (CT) and decoding
   * time (DT), such that {@code CT(n) = DT(n) + sample_offset(n)}.
   *
   * @param samplesInfo A list of {@linkplain BufferInfo sample info}.
   * @param durationVu A list of all the sample durations.
   * @param videoUnitTimescale The timescale of the track.
   * @return A list of all the sample composition time offsets.
   */
  public static List<Integer> calculateSampleCompositionTimeOffsets(
      List<BufferInfo> samplesInfo, List<Integer> durationVu, int videoUnitTimescale) {
    List<Integer> compositionOffsets = new ArrayList<>(samplesInfo.size());
    if (samplesInfo.isEmpty()) {
      return compositionOffsets;
    }

    long currentSampleDecodeTime = 0L;
    long firstSamplePresentationTimeUs = samplesInfo.get(0).presentationTimeUs;
    boolean hasBFrame = false;
    long lastSampleCompositionTimeUs = 0L;

    for (int sampleId = 0; sampleId < samplesInfo.size(); sampleId++) {
      long currentSampleCompositionTimeUs =
          samplesInfo.get(sampleId).presentationTimeUs - firstSamplePresentationTimeUs;
      long currentCompositionOffsetVu =
          vuFromUs(currentSampleCompositionTimeUs, videoUnitTimescale) - currentSampleDecodeTime;
      checkState(
          currentCompositionOffsetVu <= Integer.MAX_VALUE,
          "Only 32-bit composition offset is allowed");
      currentSampleDecodeTime += durationVu.get(sampleId); // DT(n+1) = DT(n) + STTS(n)
      compositionOffsets.add((int) currentCompositionOffsetVu);

      if (currentSampleCompositionTimeUs < lastSampleCompositionTimeUs) {
        hasBFrame = true;
      }
      lastSampleCompositionTimeUs = currentSampleCompositionTimeUs;
    }

    if (!hasBFrame) {
      compositionOffsets.clear();
    }
    return compositionOffsets;
  }

  /** Returns the stsz (sample size) box. */
  public static ByteBuffer stsz(List<BufferInfo> writtenSamples) {
    boolean sameSampleSize = !writtenSamples.isEmpty() && writtenSamples.get(0).size != 0;
    int firstSampleSize = writtenSamples.isEmpty() ? 0 : writtenSamples.get(0).size;
    if (sameSampleSize) {
      for (int i = 1; i < writtenSamples.size(); i++) {
        if (writtenSamples.get(i).size != firstSampleSize) {
          sameSampleSize = false;
          break;
        }
      }
    }

    int capacity =
        sameSampleSize
            ? MAX_FIXED_LEAF_BOX_SIZE
            : (writtenSamples.size() * 4 + MAX_FIXED_LEAF_BOX_SIZE);
    ByteBuffer contents = ByteBuffer.allocate(capacity);

    contents.putInt(0x0); // version and flags

    if (sameSampleSize) {
      contents.putInt(firstSampleSize); // sample_size
      contents.putInt(writtenSamples.size()); // sample_count
    } else {
      contents.putInt(0); // sample_size
      contents.putInt(writtenSamples.size()); // sample_count
      for (int i = 0; i < writtenSamples.size(); i++) {
        contents.putInt(writtenSamples.get(i).size); // entry_size
      }
    }

    contents.flip();
    return BoxUtils.wrapIntoBox("stsz", contents);
  }

  /** Returns the stsc (sample to chunk) box. */
  public static ByteBuffer stsc(List<Integer> writtenChunkSampleCounts) {
    ByteBuffer contents =
        ByteBuffer.allocate(writtenChunkSampleCounts.size() * 12 + MAX_FIXED_LEAF_BOX_SIZE);

    contents.putInt(0x0); // version and flags
    int totalEntryCountIndex = contents.position();
    contents.putInt(0); // entry_count

    int currentChunk = 1;
    int prevChunkSampleCount = -1;
    int totalEntryCount = 0;

    for (int i = 0; i < writtenChunkSampleCounts.size(); i++) {
      int samplesInChunk = writtenChunkSampleCounts.get(i);
      // For exact same chunks, add only first chunk number.
      if (samplesInChunk != prevChunkSampleCount) {
        contents.putInt(currentChunk); // first_chunk
        contents.putInt(samplesInChunk); // samples_per_chunk
        // sample_description_index: there is only one sample description in each track.
        contents.putInt(1);
        totalEntryCount++;
        prevChunkSampleCount = samplesInChunk;
      }
      currentChunk += 1;
    }

    contents.putInt(totalEntryCountIndex, totalEntryCount);
    contents.flip();
    return BoxUtils.wrapIntoBox("stsc", contents);
  }

  /** Returns the stco (32-bit chunk offset) box. */
  public static ByteBuffer stco(List<Long> writtenChunkOffsets) {
    ByteBuffer contents =
        ByteBuffer.allocate(2 * Integer.BYTES + writtenChunkOffsets.size() * Integer.BYTES);

    contents.putInt(0x0); // version and flags
    contents.putInt(writtenChunkOffsets.size()); // entry_count: unsigned int(32)

    for (int i = 0; i < writtenChunkOffsets.size(); i++) {
      long chunkOffset = writtenChunkOffsets.get(i);
      checkState(chunkOffset <= UNSIGNED_INT_MAX_VALUE, "Only 32-bit chunk offset is allowed");
      contents.putInt((int) chunkOffset); // chunk_offset: unsigned int(32)
    }

    contents.flip();
    return BoxUtils.wrapIntoBox("stco", contents);
  }

  /** Returns the co64 (64-bit chunk offset) box. */
  public static ByteBuffer co64(List<Long> writtenChunkOffsets) {
    ByteBuffer contents =
        ByteBuffer.allocate(2 * Integer.BYTES + 2 * writtenChunkOffsets.size() * Integer.BYTES);

    contents.putInt(0x0); // version and flags
    contents.putInt(writtenChunkOffsets.size()); // entry_count: unsigned int(32)

    for (int i = 0; i < writtenChunkOffsets.size(); i++) {
      contents.putLong(writtenChunkOffsets.get(i)); // chunk_offset: unsigned int(64)
    }

    contents.flip();
    return BoxUtils.wrapIntoBox("co64", contents);
  }

  /** Returns the stss (sync sample) box. */
  public static ByteBuffer stss(List<BufferInfo> writtenSamples) {
    ByteBuffer contents = ByteBuffer.allocate(writtenSamples.size() * 4 + MAX_FIXED_LEAF_BOX_SIZE);

    contents.putInt(0x0); // version and flags

    // Total entry count is known only after processing all sample, so put in a placeholder
    // for total entry count and store its index.
    int totalEntryCountIndex = contents.position();
    contents.putInt(writtenSamples.size()); // entry_count

    int currentSampleNumber = 1;
    int totalKeyFrames = 0;
    for (int i = 0; i < writtenSamples.size(); i++) {
      BufferInfo info = writtenSamples.get(i);
      if ((info.flags & C.BUFFER_FLAG_KEY_FRAME) > 0) {
        contents.putInt(currentSampleNumber);
        totalKeyFrames++;
      }

      currentSampleNumber++;
    }

    contents.putInt(totalEntryCountIndex, totalKeyFrames);

    contents.flip();
    return BoxUtils.wrapIntoBox("stss", contents);
  }

  /** Returns the stsd (sample description) box. */
  public static ByteBuffer stsd(ByteBuffer sampleEntryBox) {
    ByteBuffer contents = ByteBuffer.allocate(sampleEntryBox.limit() + MAX_FIXED_LEAF_BOX_SIZE);

    contents.putInt(0x0); // version and flags
    contents.putInt(1); // entry_count: there is only one sample description in each track.
    contents.put(sampleEntryBox);

    contents.flip();
    return BoxUtils.wrapIntoBox("stsd", contents);
  }

  /** Returns the stbl (sample table) box. */
  public static ByteBuffer stbl(ByteBuffer... subBoxes) {
    return BoxUtils.wrapBoxesIntoBox("stbl", Arrays.asList(subBoxes));
  }

  /**
   * Creates the ftyp box.
   *
   * @param additionalCompatibleBrands Additional compatible brands to declare, beyond the default
   *     set ({@code isom}, {@code iso2}, {@code mp41}).
   */
  /* package */ static ByteBuffer ftyp(List<String> additionalCompatibleBrands) {
    List<ByteBuffer> boxBytes = new ArrayList<>();

    String majorVersion = "isom";
    boxBytes.add(ByteBuffer.wrap(Util.getUtf8Bytes(majorVersion)));

    int minorVersion = 0x020000;
    ByteBuffer minorBytes = ByteBuffer.allocate(4);
    minorBytes.putInt(minorVersion);
    minorBytes.flip();
    boxBytes.add(minorBytes);

    List<String> compatibleBrands = new ArrayList<>(Arrays.asList("isom", "iso2", "mp41"));
    compatibleBrands.addAll(additionalCompatibleBrands);
    for (String compatibleBrand : compatibleBrands) {
      byte[] compatibleBrandBytes = Util.getUtf8Bytes(compatibleBrand);
      checkArgument(
          compatibleBrandBytes.length == 4,
          "Compatible brand must be 4 bytes: %s",
          compatibleBrand);
      boxBytes.add(ByteBuffer.wrap(compatibleBrandBytes));
    }

    return BoxUtils.wrapBoxesIntoBox("ftyp", boxBytes);
  }

  /** Returns the movie fragment (moof) box. */
  public static ByteBuffer moof(ByteBuffer mfhdBox, List<ByteBuffer> trafBoxes) {
    return BoxUtils.wrapBoxesIntoBox(
        "moof", new ImmutableList.Builder<ByteBuffer>().add(mfhdBox).addAll(trafBoxes).build());
  }

  /** Returns the movie fragment header (mfhd) box. */
  public static ByteBuffer mfhd(int sequenceNumber) {
    ByteBuffer contents = ByteBuffer.allocate(MFHD_BOX_CONTENT_SIZE);
    contents.putInt(0x0); // version and flags
    contents.putInt(sequenceNumber); // An unsigned int(32)
    contents.flip();
    return BoxUtils.wrapIntoBox("mfhd", contents);
  }

  /** Returns a track fragment (traf) box. */
  public static ByteBuffer traf(ByteBuffer tfhdBox, ByteBuffer tfdtBox, ByteBuffer trunBox) {
    return BoxUtils.wrapBoxesIntoBox("traf", ImmutableList.of(tfhdBox, tfdtBox, trunBox));
  }

  /** Returns a track fragment base media decode time (tfdt) box. */
  public static ByteBuffer tfdt(long baseMediaDecodeTime) {
    ByteBuffer contents = ByteBuffer.allocate(TFDT_BOX_CONTENT_SIZE);
    contents.putInt(0x01000000); // Version 1 (64-bit), flags = 0
    contents.putLong(baseMediaDecodeTime);
    contents.flip();
    return BoxUtils.wrapIntoBox("tfdt", contents);
  }

  /** Returns a track fragment header (tfhd) box. */
  public static ByteBuffer tfhd(int trackId, long baseDataOffset) {
    ByteBuffer contents = ByteBuffer.allocate(TFHD_BOX_CONTENT_SIZE);
    // 0x000001 base-data-offset-present: indicates the presence of the base-data-offset field.
    contents.putInt(0x0 | 0x000001); // version and flags
    contents.putInt(trackId);
    contents.putLong(baseDataOffset);
    contents.flip();
    return BoxUtils.wrapIntoBox("tfhd", contents);
  }

  /** Returns a track fragment run (trun) box. */
  public static ByteBuffer trun(
      Format trackFormat, List<SampleMetadata> samplesMetadata, int dataOffset, boolean hasBFrame) {
    ByteBuffer contents =
        ByteBuffer.allocate(getTrunBoxContentSize(samplesMetadata.size(), hasBFrame));

    // 0x000001 data-offset-present.
    // 0x000100 sample-duration-present: indicates that each sample has its own duration, otherwise
    // the default is used.
    // 0x000200 sample-size-present: indicates that each sample has its own size, otherwise the
    // default is used.
    // 0x000400 sample-flags-present: indicates that each sample has its own flags, otherwise the
    // default is used.
    // 0x000800 sample-composition-time-offsets-present: indicates that each sample has its own
    // composition time offset, otherwise default is used.
    // Version (the most significant byte of versionAndFlags) is 0x1.
    int versionAndFlags = 0x1 << 24 | 0x000001 | 0x000100 | 0x000200 | 0x000400;
    if (hasBFrame) {
      versionAndFlags |= 0x000800;
    }
    contents.putInt(versionAndFlags);
    contents.putInt(samplesMetadata.size()); // An unsigned int(32)
    contents.putInt(dataOffset); // A signed int(32)
    boolean allSamplesAreSyncSamples =
        allSamplesAreSyncSamples(trackFormat.sampleMimeType, trackFormat.codecs);
    for (int i = 0; i < samplesMetadata.size(); i++) {
      SampleMetadata currentSampleMetadata = samplesMetadata.get(i);
      contents.putInt(currentSampleMetadata.durationVu); // An unsigned int(32)
      contents.putInt(currentSampleMetadata.size); // An unsigned int(32)
      boolean isSyncSample =
          (currentSampleMetadata.flags & C.BUFFER_FLAG_KEY_FRAME) != 0 || allSamplesAreSyncSamples;
      contents.putInt(isSyncSample ? TRUN_BOX_SYNC_SAMPLE_FLAGS : TRUN_BOX_NON_SYNC_SAMPLE_FLAGS);
      if (hasBFrame) {
        contents.putInt(currentSampleMetadata.compositionTimeOffsetVu);
      }
    }
    contents.flip();
    return BoxUtils.wrapIntoBox("trun", contents);
  }

  /** Returns the size required for {@link #trun} box content. */
  public static int getTrunBoxContentSize(int sampleCount, boolean hasBFrame) {
    int trunBoxFixedSize = 3 * Integer.BYTES;
    int intWrittenPerSample = hasBFrame ? 4 : 3;
    return trunBoxFixedSize + intWrittenPerSample * sampleCount * Integer.BYTES;
  }

  /** Returns a movie extends (mvex) box. */
  public static ByteBuffer mvex(List<ByteBuffer> trexBoxes) {
    return BoxUtils.wrapBoxesIntoBox("mvex", trexBoxes);
  }

  /** Returns a track extends (trex) box. */
  public static ByteBuffer trex(int trackId) {
    ByteBuffer contents = ByteBuffer.allocate(6 * Integer.BYTES);
    contents.putInt(0x0); // version and flags
    contents.putInt(trackId);
    contents.putInt(1); // default_sample_description_index
    contents.putInt(0); // default_sample_duration
    contents.putInt(0); // default_sample_size
    contents.putInt(0); // default_sample_flags
    contents.flip();
    return BoxUtils.wrapIntoBox("trex", contents);
  }

  /** Returns the axte box header. */
  public static ByteBuffer getAxteBoxHeader(long payloadSize) {
    ByteBuffer axteBoxHeader = ByteBuffer.allocate(LARGE_SIZE_BOX_HEADER_SIZE);
    axteBoxHeader.putInt(1); // indicating a 64-bit length field
    axteBoxHeader.put(Util.getUtf8Bytes("axte"));
    axteBoxHeader.putLong(LARGE_SIZE_BOX_HEADER_SIZE + payloadSize); // the actual length
    axteBoxHeader.flip();
    return axteBoxHeader;
  }

  /** Returns the tref (track reference) box. */
  public static ByteBuffer tref(Map<Integer, List<Integer>> trackReferences) {
    List<ByteBuffer> refBoxes = new ArrayList<>();
    for (Map.Entry<Integer, List<Integer>> entry : trackReferences.entrySet()) {
      refBoxes.add(trefTypeBox(entry.getKey(), entry.getValue()));
    }
    return BoxUtils.wrapBoxesIntoBox("tref", refBoxes);
  }

  /** Returns the track reference type box. */
  private static ByteBuffer trefTypeBox(int referenceType, List<Integer> trackIds) {
    ByteBuffer contents = ByteBuffer.allocate(trackIds.size() * Integer.BYTES);
    for (int i = 0; i < trackIds.size(); i++) {
      contents.putInt(trackIds.get(i));
    }
    contents.flip();
    byte[] typeBytes = Ints.toByteArray(referenceType);
    return BoxUtils.wrapIntoBox(typeBytes, contents);
  }

  /** Converts video units to microseconds, using the provided timebase. */
  private static long usFromVu(long timestampVu, long videoUnitTimebase) {
    // TODO: b/372204124 - Switch to scaleLargeTimestamp when it uses HALF_UP rounding.
    return Util.scaleLargeValue(
        timestampVu, C.MICROS_PER_SECOND, videoUnitTimebase, RoundingMode.HALF_UP);
  }

  /** Returns the duration of the last sample (in video units). */
  private static int getLastSampleDurationVu(
      List<Integer> sampleDurationsExceptLast,
      @Mp4Muxer.LastSampleDurationBehavior int lastSampleDurationBehavior,
      int lastSampleDurationVuFromEndOfStream) {
    switch (lastSampleDurationBehavior) {
      case Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO:
        return 0;
      case Mp4Muxer
          .LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS:
        if (lastSampleDurationVuFromEndOfStream != C.LENGTH_UNSET) {
          return lastSampleDurationVuFromEndOfStream;
        }
        // For a track having less than 3 samples, duplicating the last frame duration will
        // significantly increase the overall track duration, so avoid that.
        return sampleDurationsExceptLast.size() < 2
            ? 0
            : Iterables.getLast(sampleDurationsExceptLast);
      default:
        throw new IllegalArgumentException(
            "Unexpected value for the last frame duration behavior " + lastSampleDurationBehavior);
    }
  }

  /** Returns the d263Box box as per 3GPP ETSI TS 126 244: 6.8. */
  private static ByteBuffer d263Box(Format format) {
    ByteBuffer d263Box = ByteBuffer.allocate(7);
    d263Box.put("    ".getBytes(UTF_8)); // 4 spaces (vendor)
    d263Box.put((byte) 0x00); // decoder version
    Pair<Integer, Integer> profileAndLevel = getH263ProfileAndLevel(format);
    d263Box.put(profileAndLevel.second.byteValue()); // level
    d263Box.put(profileAndLevel.first.byteValue()); // profile

    d263Box.flip();
    return BoxUtils.wrapIntoBox("d263", d263Box);
  }

  /** Returns the avcC box as per ISO/IEC 14496-15: 5.3.3.1.2. */
  private static ByteBuffer avcCBox(Format format) {
    checkCodecSpecificDataPresent(
        format.initializationData.size() >= 2,
        "csd-0 and/or csd-1 not found in the format for avcC box.");

    byte[] csd0 = format.initializationData.get(0);
    checkArgument(csd0.length > 0, "csd-0 is empty for avcC box.");

    byte[] csd1 = format.initializationData.get(1);
    checkArgument(csd1.length > 0, "csd-1 is empty for avcC box.");

    ByteBuffer csd0ByteBuffer = ByteBuffer.wrap(csd0);
    ByteBuffer csd1ByteBuffer = ByteBuffer.wrap(csd1);

    ByteBuffer contents =
        ByteBuffer.allocate(
            csd0ByteBuffer.limit() + csd1ByteBuffer.limit() + MAX_FIXED_LEAF_BOX_SIZE);

    contents.put((byte) 0x01); // configurationVersion

    ImmutableList<ByteBuffer> csd0NalUnits = AnnexBUtils.findNalUnits(csd0ByteBuffer);
    // TODO: b/436789610 - Handle more than one SPS data.
    checkArgument(!csd0NalUnits.isEmpty(), "SPS data not found in csd0 for avcC box.");

    ByteBuffer sps = csd0NalUnits.get(0);
    byte[] spsData = new byte[sps.remaining()];
    sps.get(spsData);
    sps.rewind();

    NalUnitUtil.SpsData h264SpsData;
    try {
      h264SpsData = NalUnitUtil.parseSpsNalUnit(spsData, /* nalOffset= */ 0, spsData.length);
    } catch (IllegalStateException | IndexOutOfBoundsException e) {
      // The NAL unit bit reader throws these when reading beyond the end of a truncated SPS.
      throw new IllegalArgumentException("Invalid SPS in csd-0 for avcC box.", e);
    }
    contents.put((byte) h264SpsData.profileIdc); // AVCProfileIndication
    contents.put((byte) h264SpsData.constraintsFlagsAndReservedZero2Bits); // profile_compatibility
    contents.put((byte) h264SpsData.levelIdc); // AVCLevelIndication

    contents.put((byte) 0xFF); // 6 bits reserved ('0b111111') + 2 bits lengthSizeMinusOne (3)
    contents.put((byte) 0xE1); // 3 bits reserved ('0b111') + 5 bits numOfSequenceParameterSets (1)
    contents.putShort((short) sps.remaining()); // sequenceParameterSetLength
    contents.put(sps); // sequenceParameterSetNALUnit
    sps.rewind();

    ImmutableList<ByteBuffer> csd1NalUnits = AnnexBUtils.findNalUnits(csd1ByteBuffer);
    // TODO: b/436789610 - Handle more than one PPS data.
    checkArgument(!csd1NalUnits.isEmpty(), "PPS data not found in csd1 for avcC box.");

    contents.put((byte) 0x01); // numOfPictureParameterSets

    ByteBuffer pps = csd1NalUnits.get(0);
    contents.putShort((short) pps.remaining()); // pictureParameterSetLength
    contents.put(pps); // pictureParameterSetNALUnit
    pps.rewind();

    contents.flip();
    return BoxUtils.wrapIntoBox("avcC", contents);
  }

  private static ByteBuffer dec3Box(Format format) {
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 not found in format for dec3 box.");
    byte[] csd0 = format.initializationData.get(0);
    checkArgument(csd0.length > 0, "csd-0 is empty for dec3 box.");
    return BoxUtils.wrapIntoBox("dec3", ByteBuffer.wrap(csd0));
  }

  /** Returns the hvcC box as per ISO/IEC 14496-15: 8.3.3.1.2. */
  private static ByteBuffer hvcCBox(Format format) {
    // For H.265, all three codec-specific NALUs (VPS, SPS, PPS) are packed into csd-0.
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 not found in the format for hvcC box.");

    byte[] csd0 = format.initializationData.get(0);
    checkArgument(csd0.length > 0, "csd-0 is empty for hvcC box.");

    ByteBuffer csd0ByteBuffer = ByteBuffer.wrap(csd0);

    ByteBuffer contents = ByteBuffer.allocate(csd0ByteBuffer.limit() + MAX_FIXED_LEAF_BOX_SIZE);

    ImmutableList<ByteBuffer> nalusWithEmulationPrevention =
        AnnexBUtils.findNalUnits(csd0ByteBuffer);
    checkArgument(
        nalusWithEmulationPrevention.size() >= 2,
        "VPS and SPS data not found in csd-0 for hvcC box.");

    // Remove emulation prevention bytes to parse the actual csd-0 data.
    // For storing the csd-0 data into MP4 file, use original NALUs with emulation prevention bytes.
    List<ByteBuffer> nalusWithoutEmulationPrevention = new ArrayList<>();
    for (int i = 0; i < nalusWithEmulationPrevention.size(); i++) {
      checkArgument(
          nalusWithEmulationPrevention.get(i).hasRemaining(), "Empty NALU in csd-0 for hvcC box.");
      nalusWithoutEmulationPrevention.add(
          AnnexBUtils.stripEmulationPrevention(nalusWithEmulationPrevention.get(i)));
    }

    contents.put((byte) 0x01); // configurationVersion

    // Assuming that VPS, SPS and PPS are in this order in csd-0.
    ByteBuffer vps = nalusWithoutEmulationPrevention.get(0);

    if (vps.get(vps.position()) != 0x40) {
      throw new IllegalArgumentException("First NALU in csd-0 is not the VPS.");
    }
    // The VPS fields up to general_level_idc (byte 17) are read below.
    checkArgument(vps.remaining() >= 18, "VPS in csd-0 is too short for hvcC box.");

    // general_profile_space (2 bits) + general_tier_flag (1 bit) + general_profile_idc (5 bits)
    contents.put(vps.get(6));

    contents.putInt(vps.getInt(7)); // general_profile_compatibility_flags

    // general_constraint_indicator_flags (6 bytes)
    contents.putInt(vps.getInt(11));
    contents.putShort(vps.getShort(15));

    contents.put(vps.get(17)); // general_level_idc

    // First 4 bits reserved + min_spatial_segmentation_idc (12 bits)
    contents.putShort((short) 0xF000);

    // First 6 bits reserved + parallelismType (2 bits)
    contents.put((byte) 0xFC);

    ByteBuffer sps = nalusWithEmulationPrevention.get(1);
    byte[] spsArray = new byte[sps.remaining()];
    sps.get(spsArray);
    sps.rewind();

    NalUnitUtil.H265SpsData h265SpsData;
    try {
      h265SpsData =
          NalUnitUtil.parseH265SpsNalUnit(
              spsArray, /* nalOffset= */ 0, /* nalLimit= */ spsArray.length, /* vpsData= */ null);
    } catch (IllegalStateException | IndexOutOfBoundsException e) {
      // The NAL unit bit reader throws these when reading beyond the end of a truncated SPS.
      throw new IllegalArgumentException("Invalid SPS in csd-0 for hvcC box.", e);
    }

    byte chromaFormat = (byte) (0xFC | h265SpsData.chromaFormatIdc); // First 6 bits reserved
    byte bitDepthLumaMinus8 =
        (byte) (0xF8 | h265SpsData.bitDepthLumaMinus8); // First 5 bits reserved
    byte bitDepthChromaMinus8 =
        (byte) (0xF8 | h265SpsData.bitDepthChromaMinus8); // First 5 bits reserved
    contents.put(chromaFormat);
    contents.put(bitDepthLumaMinus8);
    contents.put(bitDepthChromaMinus8);

    // avgFrameRate: value 0 indicates an unspecified average frame rate.
    contents.putShort((short) 0);

    // constantFrameRate (2 bits) + numTemporalLayers (3 bits) + temporalIdNested (1 bit) +
    // lengthSizeMinusOne (2 bits)
    contents.put((byte) 0x0F);

    // Put all NALUs.
    contents.put((byte) nalusWithEmulationPrevention.size()); // numOfArrays

    for (int i = 0; i < nalusWithEmulationPrevention.size(); i++) {
      ByteBuffer nalu = nalusWithEmulationPrevention.get(i);

      // array_completeness (1 bit) + reserved (1 bit) + NAL_unit_type (6 bits)
      byte naluType = (byte) ((nalu.get(0) >> 1) & 0x3F);
      contents.put(naluType);

      contents.putShort((short) 1); // numNalus; number of NALUs in array
      contents.putShort((short) nalu.limit()); // nalUnitLength
      contents.put(nalu);
    }

    contents.flip();
    return BoxUtils.wrapIntoBox("hvcC", contents);
  }

  /** Returns the apvC box. */
  private static ByteBuffer apvCBox(Format format) {
    // For APV, the entire codec-specific box is packed into csd-0.
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 is not found in the format for apvC box");

    byte[] csd0 = format.initializationData.get(0);
    checkArgument(csd0.length > 0, "csd-0 is empty for apvC box.");

    int versionAndFlags = 0;
    ByteBuffer apvcBoxContent = ByteBuffer.allocate(csd0.length + Integer.BYTES);
    apvcBoxContent.putInt(versionAndFlags);
    apvcBoxContent.put(csd0);
    apvcBoxContent.flip();

    return BoxUtils.wrapIntoBox("apvC", apvcBoxContent);
  }

  /** Returns the av1C box. */
  private static ByteBuffer av1CBox(Format format) {
    // For AV1, the entire codec-specific box is packed into csd-0.
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 is not found in the format for av1C box");
    byte[] csd0 = format.initializationData.get(0);

    return BoxUtils.wrapIntoBox("av1C", ByteBuffer.wrap(csd0));
  }

  /** Returns a dvcC/dvwC/dvvC vision box which will be included in dolby vision box. */
  private static ByteBuffer doviBox(int profile, byte[] csd) {
    checkArgument(csd.length > 0, "csd is empty for dovi box.");
    if (profile == 5) {
      return BoxUtils.wrapIntoBox("dvcC", ByteBuffer.wrap(csd));
    } else if (profile == 8 || profile == 9) {
      return BoxUtils.wrapIntoBox("dvvC", ByteBuffer.wrap(csd));
    } else {
      throw new IllegalArgumentException("Unsupported Dolby Vision profile " + profile);
    }
  }

  /** Returns a dolby vision box as per Dolby Vision ISO media format. */
  private static ByteBuffer doviSpecificBox(Format format) {
    @Nullable Pair<Integer, Integer> profileAndLevel = getDolbyVisionProfileAndLevel(format);
    checkArgument(profileAndLevel != null, "Can't identify Dolby vision profile");
    ByteBuffer avcHevcBox = profileAndLevel.first <= 8 ? hvcCBox(format) : avcCBox(format);
    byte[] dolbyVisionCsd =
        CodecSpecificDataUtil.buildDolbyVisionInitializationData(
            profileAndLevel.first, profileAndLevel.second);
    ByteBuffer dolbyBox = doviBox(profileAndLevel.first, dolbyVisionCsd);
    return BoxUtils.concatenateBuffers(avcHevcBox, dolbyBox);
  }

  /** Returns the vpcC box as per VP Codec ISO Media File Format Binding v1.0. */
  private static ByteBuffer vpcCBox(Format format) {
    // For VP9, the CodecPrivate or vpcCBox data is packed into csd-0.
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 is not found in the format for vpcC box");
    byte[] csd0 = format.initializationData.get(0);
    checkArgument(csd0.length > 3, "csd-0 for vp9 is invalid.");
    int versionAndFlags = 1 << 24; // version (value 1, 8 bits) + flag (value 0, 24 bits)
    if (Ints.fromByteArray(csd0) == versionAndFlags) {
      // CSD is already in vpcC format.
      return BoxUtils.wrapIntoBox("vpcC", ByteBuffer.wrap(csd0));
    }

    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);

    contents.putInt(versionAndFlags);
    // Default value of videoRange is limited range (value 0).
    int videoRange =
        format.colorInfo != null && format.colorInfo.colorRange != Format.NO_VALUE
            ? format.colorInfo.colorRange
            : 0;
    ByteBuffer codecPrivateContent = parseVp9CodecPrivateFromCsd(csd0, videoRange);
    contents.put(codecPrivateContent);

    // The default values for optional fields as per the : <a
    // href="https://www.webmproject.org/vp9/mp4/#optional-fields">Vp9 webm spec</a>
    int colorPrimaries = 1;
    int transferCharacteristics = 1;
    int matrixCoefficients = 1;

    if (format.colorInfo != null) {
      colorPrimaries = ColorInfo.colorSpaceToIsoColorPrimaries(format.colorInfo.colorSpace);
      transferCharacteristics =
          ColorInfo.colorTransferToIsoTransferCharacteristics(format.colorInfo.colorTransfer);
      matrixCoefficients = ColorInfo.colorSpaceToIsoMatrixCoefficients(format.colorInfo.colorSpace);
    }

    contents.put((byte) colorPrimaries);
    contents.put((byte) transferCharacteristics);
    contents.put((byte) matrixCoefficients);
    contents.putShort((short) 0); // codecInitializationDataSize must be 0 for VP9
    // codecInitializationData is not used for VP9 so skipped writing to contents
    contents.flip();
    return BoxUtils.wrapIntoBox("vpcC", contents);
  }

  /**
   * Parses a Vp9 CodecPrivate as per <a
   * href="https://www.webmproject.org/docs/container/#vp9-codec-feature-metadata-codecprivate">Vp9
   * spec</a>
   */
  private static ByteBuffer parseVp9CodecPrivateFromCsd(byte[] csd0, int videoFullRange) {
    // The default values.
    byte profile = 0;
    byte level = 10;
    byte bitDepth = 8;
    byte chromaSubsampling = 0;
    // Each feature is defined by the binary format of ID (1 byte), length (1 byte), and data (1
    // byte).
    for (int i = 0; i < csd0.length; i += 3) {
      int id = csd0[i];
      int dataIndex = i + 2;
      if (id >= 1 && id <= 4) {
        checkArgument(dataIndex < csd0.length, "csd-0 for vp9 is invalid.");
      }
      switch (id) {
        case 1:
          profile = csd0[dataIndex];
          break;
        case 2:
          level = csd0[dataIndex];
          break;
        case 3:
          bitDepth = csd0[dataIndex];
          break;
        case 4:
          chromaSubsampling = csd0[dataIndex];
          break;
        default:
          break;
      }
    }
    ByteBuffer content = ByteBuffer.allocate(3);
    content.put(profile);
    content.put(level);
    // 4 bits of bitDepth + 3 bits of chromaSubsampling + 1 bit of videoRange
    byte combined = (byte) ((bitDepth << 4) | (chromaSubsampling << 1) | videoFullRange);
    content.put(combined);
    content.flip();
    return content;
  }

  /**
   * Returns smDm box as per <a
   * href="https://www.webmproject.org/vp9/mp4/#smpte-2086-mastering-display-metadata-box ">SmDm box
   * in Vp9 spec</a>
   */
  private static ByteBuffer smDmBox(ColorInfo colorInfo) {
    byte[] hdrStaticInfo = colorInfo.hdrStaticInfo;
    if (hdrStaticInfo != null) {
      ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);
      contents.putInt(0x0); // version and flag
      contents.put(hdrStaticInfo);
      contents.flip();
      return BoxUtils.wrapIntoBox("SmDm", contents);
    } else {
      // No HDR info
      return ByteBuffer.allocate(0);
    }
  }

  /** Returns the pasp box. */
  private static ByteBuffer paspBox() {
    ByteBuffer contents = ByteBuffer.allocate(8);

    contents.putInt(1 << 16); // hspacing
    contents.putInt(1 << 16); // vspacing

    contents.rewind();
    return BoxUtils.wrapIntoBox("pasp", contents);
  }

  /** Returns the colr box. */
  private static ByteBuffer colrBox(ColorInfo colorInfo) {
    ByteBuffer contents = ByteBuffer.allocate(20);
    contents.put((byte) 'n');
    contents.put((byte) 'c');
    contents.put((byte) 'l');
    contents.put((byte) 'x');

    short primaries = (short) ColorInfo.colorSpaceToIsoColorPrimaries(colorInfo.colorSpace);
    short transfer =
        (short) ColorInfo.colorTransferToIsoTransferCharacteristics(colorInfo.colorTransfer);
    short matrix = (short) ColorInfo.colorSpaceToIsoMatrixCoefficients(colorInfo.colorSpace);
    byte range = colorInfo.colorRange == C.COLOR_RANGE_FULL ? (byte) 0x80 : 0;

    contents.putShort(primaries);
    contents.putShort(transfer);
    contents.putShort(matrix);
    contents.put(range);

    contents.flip();
    return BoxUtils.wrapIntoBox("colr", contents);
  }

  /** Returns codec specific fourcc for Dolby vision. */
  private static String getDoviFourcc(Format format) {
    @Nullable Pair<Integer, Integer> profileAndLevel = getDolbyVisionProfileAndLevel(format);
    checkArgument(profileAndLevel != null, "Dolby Vision profile and level is not found.");
    switch (profileAndLevel.first) {
      case 5:
        return "dvh1";
      case 8:
        return "hvc1";
      case 9:
        return "avc1";
      default:
        throw new IllegalArgumentException(
            "Unsupported profile "
                + profileAndLevel.first
                + " for format: "
                + format.sampleMimeType);
    }
  }

  /** Returns codec specific fourcc. */
  private static String codecSpecificFourcc(Format format) {
    String mimeType = checkNotNull(format.sampleMimeType);
    switch (mimeType) {
      case MimeTypes.AUDIO_AAC:
      case MimeTypes.AUDIO_VORBIS:
        return "mp4a";
      case MimeTypes.AUDIO_AMR_NB:
        return "samr";
      case MimeTypes.AUDIO_AMR_WB:
        return "sawb";
      case MimeTypes.VIDEO_H263:
        return "s263";
      case MimeTypes.AUDIO_OPUS:
        return "Opus";
      case MimeTypes.AUDIO_E_AC3:
      case MimeTypes.AUDIO_E_AC3_JOC:
        return "ec-3";
      case MimeTypes.AUDIO_IAMF:
        return "iamf";
      case MimeTypes.AUDIO_RAW:
        if (!isEncodingLinearPcm(format.pcmEncoding) || format.pcmEncoding == C.ENCODING_PCM_8BIT) {
          throw new IllegalArgumentException("Unsupported encoding: " + format.pcmEncoding);
        }
        if (format.pcmEncoding == C.ENCODING_PCM_16BIT) {
          return "sowt";
        } else if (format.pcmEncoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN) {
          return "twos";
        } else if (isFloatPcmEncoding(format.pcmEncoding)) {
          return "fpcm";
        } else {
          return "ipcm";
        }
      case MimeTypes.VIDEO_H264:
        return "avc1";
      case MimeTypes.VIDEO_H265:
        return "hvc1";
      case MimeTypes.VIDEO_AV1:
        return "av01";
      case MimeTypes.VIDEO_APV:
        return "apv1";
      case MimeTypes.VIDEO_MP4V:
        return "mp4v-es";
      case MimeTypes.VIDEO_VP9:
        return "vp09";
      case MimeTypes.VIDEO_DOLBY_VISION:
        return getDoviFourcc(format);
      default:
        throw new IllegalArgumentException("Unsupported format: " + mimeType);
    }
  }

  /** Returns the pcmC (PCM configuration) box. */
  private static ByteBuffer pcmCBox(Format format) {
    checkArgument(Objects.equals(format.sampleMimeType, MimeTypes.AUDIO_RAW));
    // 16-bit integer PCM does not write a pcmC box and is written with 'sowt' or 'twos' sample
    // entry instead for wider compatibility.
    checkArgument(
        isEncodingLinearPcm(format.pcmEncoding)
            && format.pcmEncoding != C.ENCODING_PCM_8BIT
            && format.pcmEncoding != C.ENCODING_PCM_16BIT
            && format.pcmEncoding != C.ENCODING_PCM_16BIT_BIG_ENDIAN);

    ByteBuffer contents = ByteBuffer.allocate(6);
    contents.putInt(0x0); // version (0) and flags (0)
    // Format flags: bit 0 indicates Little-Endian (0x01), 0x00 is Big-Endian.
    byte formatFlags = isPcmEncodingBigEndian(format.pcmEncoding) ? (byte) 0x00 : (byte) 0x01;
    contents.put(formatFlags);
    contents.put((byte) (getPcmFrameSize(format.pcmEncoding, /* channelCount= */ 1) * 8));
    contents.flip();
    return BoxUtils.wrapIntoBox("pcmC", contents);
  }

  /** Returns the esds box. */
  private static ByteBuffer esdsBox(Format format) {
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 not found in the format for esds box.");

    byte[] csd0 = format.initializationData.get(0);
    checkArgument(csd0.length > 0, "csd-0 is empty for esds box.");

    String mimeType = checkNotNull(format.sampleMimeType);
    boolean isVorbis = mimeType.equals(MimeTypes.AUDIO_VORBIS);
    ByteBuffer csdByteBuffer =
        isVorbis
            ? CodecSpecificDataUtil.getVorbisInitializationData(format)
            : ByteBuffer.wrap(csd0);

    int peakBitrate = format.peakBitrate;
    int averageBitrate = format.averageBitrate;
    boolean isVideo = MimeTypes.isVideo(mimeType);

    int csdSize = csdByteBuffer.remaining();
    ByteBuffer dsiSizeBuffer = getSizeBuffer(csdSize);
    ByteBuffer dcdSizeBuffer = getSizeBuffer(csdSize + dsiSizeBuffer.remaining() + 14);
    ByteBuffer esdSizeBuffer =
        getSizeBuffer(csdSize + dsiSizeBuffer.remaining() + dcdSizeBuffer.remaining() + 21);

    ByteBuffer contents = ByteBuffer.allocate(csdSize + MAX_FIXED_LEAF_BOX_SIZE);
    contents.putInt(0x0); // version and flags
    contents.put((byte) 0x03); // ES_DescrTag

    contents.put(esdSizeBuffer);

    contents.putShort((short) 0x0000); // ES_ID
    // streamDependenceFlag (1 bit) + URL_Flag (1 bit) + OCRstreamFlag (1 bit) + streamPriority (5
    // bits)
    contents.put(isVideo ? (byte) 0x1f : (byte) 0x0);

    contents.put((byte) 0x04); // DecoderConfigDescrTag
    contents.put(dcdSizeBuffer);

    Byte objectType = checkNotNull(MimeTypes.getMp4ObjectTypeFromMimeType(mimeType));
    contents.put(objectType); // objectTypeIndication

    // streamType (6 bits) + upStream (1 bit) + reserved = 1 (1 bit)
    contents.put((byte) ((isVideo ? (0x04 << 2) : (0x05 << 2)) | 0x01));

    int size = isVideo ? 0x017700 : 0x000300;
    contents.putShort((short) ((size >> 8) & 0xFFFF)); // First 16 bits of buffer size.
    contents.put((byte) 0x0); // Last 8 bits of buffer size.

    contents.putInt(peakBitrate != Format.NO_VALUE ? peakBitrate : 0);
    contents.putInt(averageBitrate != Format.NO_VALUE ? averageBitrate : 0);

    contents.put((byte) 0x05); // DecoderSpecificInfoTag
    contents.put(dsiSizeBuffer);
    contents.put(csdByteBuffer);
    csdByteBuffer.rewind();

    contents.put((byte) 0x06); // SLConfigDescriptorTag
    contents.put((byte) 0x01);
    contents.put((byte) 0x02);

    contents.flip();
    return BoxUtils.wrapIntoBox("esds", contents);
  }

  private static ByteBuffer getSizeBuffer(int length) {
    int prefix = 0;
    ArrayDeque<Byte> esdsSizeBytes = new ArrayDeque<>();
    do {
      esdsSizeBytes.push((byte) (prefix | (length & 0x7F)));
      length >>= 7;
      prefix = 0x80;
    } while (length > 0);

    ByteBuffer sizeBuffer = ByteBuffer.allocate(esdsSizeBytes.size());
    while (!esdsSizeBytes.isEmpty()) {
      sizeBuffer.put(esdsSizeBytes.removeFirst());
    }
    sizeBuffer.flip();
    return sizeBuffer;
  }

  /** Returns the audio damr box. */
  private static ByteBuffer damrBox(short mode) {

    ByteBuffer contents = ByteBuffer.allocate(MAX_FIXED_LEAF_BOX_SIZE);

    contents.put("    ".getBytes(UTF_8)); // vendor: 4 bytes
    contents.put((byte) 0); // decoder version
    contents.putShort(mode);
    contents.put((byte) 0); // mode change period
    contents.put((byte) 1); // frames per sample

    contents.flip();
    return BoxUtils.wrapIntoBox("damr", contents);
  }

  /**
   * Returns the audio iacb box for IAMF codec.
   *
   * <p>Per the spec, the iacb box is a Box with the payload of:
   *
   * <ul>
   *   <li>uint8 configurationVersion = 1;
   *   <li>uleb128 configOBUs_size;
   *   <li>(uint8 x configOBUs_size) configOBUs;
   * </ul>
   */
  private static ByteBuffer iacbBox(Format format) {
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 not found in the format for iacb box.");
    checkArgument(
        format.initializationData.size() == 1,
        "Expected only 1 byte array of initialization data for IAMF codec, but found %s.",
        format.initializationData.size());
    ByteBuffer csd0 = ByteBuffer.wrap(format.initializationData.get(0));

    int configObusSize = csd0.remaining();
    byte[] leb128Bytes = BoxUtils.getUleb128Bytes(configObusSize);
    ByteBuffer contents = ByteBuffer.allocate(1 + leb128Bytes.length + configObusSize);
    contents.put((byte) 1); // configurationVersion = 1
    contents.put(leb128Bytes);
    contents.put(csd0);
    contents.flip();
    return BoxUtils.wrapIntoBox("iacb", contents);
  }

  /**
   * Returns the audio {@code dOps} box for Opus codec as per Opus-in-ISOBMFF Section 4.3.2,
   * converted from {@code csd-0} ({@code OpusHead} per RFC 7845 Section 5.1).
   */
  private static ByteBuffer dOpsBox(Format format) {
    checkCodecSpecificDataPresent(
        !format.initializationData.isEmpty(), "csd-0 not found in the format for dOps box.");

    int opusHeadSignatureLength = 8;
    int minimumDopsPayloadSize = 11;
    byte[] csd0 = CodecSpecificDataUtil.getOpusInitializationData(format);
    // As csd0 contains 'OpusHead' in first 8 bytes followed by at least 11 bytes of header payload,
    // csd0 length must be at least 19.
    checkArgument(csd0.length >= opusHeadSignatureLength + minimumDopsPayloadSize);
    int dOpsPayloadSize = csd0.length - opusHeadSignatureLength;
    ByteBuffer csd0Buffer =
        ByteBuffer.wrap(csd0, opusHeadSignatureLength, dOpsPayloadSize)
            .order(ByteOrder.LITTLE_ENDIAN);

    // For encapsulation of OPUS in MP4, the version byte in dOps box should be 0 and multi-byte
    // fields (PreSkip, InputSampleRate, OutputGain) are big-endian
    // (See https://opus-codec.org/docs/opus_in_isobmff.html, Section 4.3.2 Opus Specific Box),
    // whereas RFC 7845 OpusHead uses version 1 and little-endian byte order
    // (See https://www.rfc-editor.org/rfc/rfc7845#section-5.1).
    byte version = csd0Buffer.get();
    checkArgument(version == 0 || version == 1, "Invalid OpusHead version in csd-0 for dOps box.");
    ByteBuffer contents = ByteBuffer.allocate(dOpsPayloadSize);
    contents.put((byte) 0); // Version (0 in dOps)
    contents.put(csd0Buffer.get()); // OutputChannelCount
    contents.putShort(csd0Buffer.getShort()); // PreSkip
    contents.putInt(csd0Buffer.getInt()); // InputSampleRate
    contents.putShort(csd0Buffer.getShort()); // OutputGain
    contents.put(csd0Buffer); // ChannelMappingFamily and optional ChannelMappingTable

    contents.flip();

    return BoxUtils.wrapIntoBox("dOps", contents);
  }

  /**
   * Packs a three-letter language code into a short, packing 3x5 bits.
   *
   * <p>A default value 0 is returned if the {@code code} is not recognized.
   */
  private static short languageCodeFromString(@Nullable String code) {
    short defaultLanguageCode = 0;
    if (code == null) {
      return defaultLanguageCode;
    }

    byte[] bytes = Util.getUtf8Bytes(code);

    if (bytes.length != 3) {
      return defaultLanguageCode;
    }

    // Take only last 5 bits of each letter.
    int value = (bytes[2] & 0x1F);
    value += (bytes[1] & 0x1F) << 5;
    value += (bytes[0] & 0x1F) << 10;

    // Total 15 bits for the language code and the 16th bit should be 0.
    return (short) (value & 0x7FFF);
  }

  /**
   * Generates an orientation matrix, to be included in the MP4 header.
   *
   * <p>The supported values are 0, 90, 180 and 270 (degrees).
   */
  private static byte[] rotationMatrixFromOrientation(int orientation) {
    // The transformation matrix is defined as below:
    // | a b u |
    // | c d v |
    // | x y w |
    // To specify the orientation (u, v, w) are restricted to (0, 0, 0x40000000).
    // Reference: ISO/IEC 14496-12: 8.2.2.3.
    int fixedOne = 65536;
    switch (orientation) {
      case 0:
        return Util.toByteArray(fixedOne, 0, 0, 0, fixedOne, 0, 0, 0, 0x40000000);
      case 90:
        return Util.toByteArray(0, fixedOne, 0, -fixedOne, 0, 0, 0, 0, 0x40000000);
      case 180:
        return Util.toByteArray(-fixedOne, 0, 0, 0, -fixedOne, 0, 0, 0, 0x40000000);
      case 270:
        return Util.toByteArray(0, -fixedOne, 0, fixedOne, 0, 0, 0, 0, 0x40000000);
      default:
        throw new IllegalArgumentException("invalid orientation " + orientation);
    }
  }

  /** Converts microseconds to video units, using the provided timebase. */
  private static long vuFromUs(long timestampUs, long videoUnitTimebase) {
    // TODO: b/372204124 - Switch to scaleLargeTimestamp when it uses HALF_UP rounding.
    return Util.scaleLargeValue(
        timestampUs, videoUnitTimebase, C.MICROS_PER_SECOND, RoundingMode.HALF_UP);
  }

  private static long findMinimumPresentationTimestampUsAcrossTracks(List<Track> tracks) {
    long minInputPtsUs = Long.MAX_VALUE;
    for (int i = 0; i < tracks.size(); i++) {
      Track track = tracks.get(i);
      if (!track.writtenSamples.isEmpty()) {
        minInputPtsUs = min(track.writtenSamples.get(0).presentationTimeUs, minInputPtsUs);
      }
    }
    return minInputPtsUs != Long.MAX_VALUE ? minInputPtsUs : C.TIME_UNSET;
  }

  /**
   * Returns the end of stream timestamp (in microseconds) of the {@code track}, or {@link
   * C#TIME_UNSET} if there is none.
   *
   * <p>With {@link
   * Mp4Muxer#LAST_SAMPLE_DURATION_BEHAVIOR_SET_FROM_END_OF_STREAM_BUFFER_OR_DUPLICATE_PREVIOUS}
   * only, a track without an end of stream sample that has a {@link
   * Mp4Muxer#TRACK_REFERENCE_TYPE_RNDR} reference ends where the referenced tracks end, if that is
   * after its last sample and the last sample duration fits in 32 bits.
   */
  private static long getEndOfStreamTimestampUs(
      Track track,
      List<Track> tracks,
      @Mp4Muxer.LastSampleDurationBehavior int lastSampleDurationBehavior) {
    @Nullable List<Integer> referencedTrackIds =
        track.trackReferences.get(Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR);
    if (track.endOfStreamTimestampUs != C.TIME_UNSET
        || referencedTrackIds == null
        || track.writtenSamples.isEmpty()
        || lastSampleDurationBehavior == Mp4Muxer.LAST_SAMPLE_DURATION_BEHAVIOR_SET_TO_ZERO) {
      return track.endOfStreamTimestampUs;
    }
    long referencedTracksEndTimestampUs = C.TIME_UNSET;
    for (int i = 0; i < tracks.size(); i++) {
      Track referencedTrack = tracks.get(i);
      if (!referencedTrackIds.contains(referencedTrack.id)
          || referencedTrack.writtenSamples.isEmpty()) {
        continue;
      }
      long referencedTrackEndTimestampUs;
      if (referencedTrack.endOfStreamTimestampUs != C.TIME_UNSET) {
        referencedTrackEndTimestampUs = referencedTrack.endOfStreamTimestampUs;
      } else {
        int videoUnitTimebase = referencedTrack.videoUnitTimebase();
        List<Integer> sampleDurationsVu =
            convertPresentationTimestampsToDurationsVu(
                referencedTrack.writtenSamples,
                videoUnitTimebase,
                lastSampleDurationBehavior,
                referencedTrack.endOfStreamTimestampUs);
        long endTimestampVu =
            vuFromUs(getLastPresentationTimestampUs(referencedTrack), videoUnitTimebase)
                + Iterables.getLast(sampleDurationsVu);
        referencedTrackEndTimestampUs = usFromVu(endTimestampVu, videoUnitTimebase);
      }
      referencedTracksEndTimestampUs =
          max(referencedTracksEndTimestampUs, referencedTrackEndTimestampUs);
    }
    long lastPresentationTimestampUs = getLastPresentationTimestampUs(track);
    if (referencedTracksEndTimestampUs <= lastPresentationTimestampUs) {
      return C.TIME_UNSET;
    }
    long lastSampleDurationVu =
        vuFromUs(referencedTracksEndTimestampUs, track.videoUnitTimebase())
            - vuFromUs(lastPresentationTimestampUs, track.videoUnitTimebase());
    return lastSampleDurationVu <= Integer.MAX_VALUE
        ? referencedTracksEndTimestampUs
        : C.TIME_UNSET;
  }

  /** Returns the largest presentation timestamp (in microseconds) of the written samples. */
  private static long getLastPresentationTimestampUs(Track track) {
    long lastPresentationTimestampUs = C.TIME_UNSET;
    for (int i = 0; i < track.writtenSamples.size(); i++) {
      lastPresentationTimestampUs =
          max(lastPresentationTimestampUs, track.writtenSamples.get(i).presentationTimeUs);
    }
    return lastPresentationTimestampUs;
  }

  /** Returns whether the Dolby Vision profile of the given {@link Format} is supported. */
  /* package */ static boolean isDolbyVisionProfileSupported(Format format) {
    @Nullable Pair<Integer, Integer> profileAndLevel = getDolbyVisionProfileAndLevel(format);
    return profileAndLevel != null
        && (profileAndLevel.first == 5 || profileAndLevel.first == 8 || profileAndLevel.first == 9);
  }

  /** Returns profile and level of dolby vision */
  /* package */ static @Nullable Pair<Integer, Integer> getDolbyVisionProfileAndLevel(
      Format format) {
    if (format.codecs == null) {
      return null;
    }
    List<String> parts = Splitter.on('.').splitToList(format.codecs);
    if (parts.size() < 3) {
      // The codec has fewer parts than required by the Dolby Vision codec string format.
      Log.w(TAG, "Invalid Dolby Vision codec string: " + format.codecs);
      return null;
    }
    try {
      int profile = Integer.parseInt(parts.get(1));
      int level = Integer.parseInt(parts.get(2));
      return Pair.create(profile, level);
    } catch (NumberFormatException e) {
      Log.w(TAG, "Invalid Dolby Vision codec string: " + format.codecs, e);
      return null;
    }
  }

  /** Returns H263 profile and level from codec string. */
  private static Pair<Integer, Integer> getH263ProfileAndLevel(Format format) {
    if (format.codecs == null) {
      return DEFAULT_H263_PROFILE_AND_LEVEL;
    }
    List<String> parts = Splitter.on('.').splitToList(format.codecs);
    if (parts.size() < 3) {
      return DEFAULT_H263_PROFILE_AND_LEVEL;
    }
    int profile;
    int level;
    try {
      profile = Integer.parseInt(parts.get(1));
      level = Integer.parseInt(parts.get(2));
      return new Pair<>(profile, level);
    } catch (NumberFormatException e) {
      return DEFAULT_H263_PROFILE_AND_LEVEL;
    }
  }

  /** Represents an entry in the 'tfra' (Track Fragment Random Access) box. */
  public static class TfraEntry {
    public final long time;
    public final long moofOffset;
    public final int trafNumber;
    public final int trunNumber;
    public final int sampleNumber;

    public TfraEntry(long time, long moofOffset, int trafNumber) {
      this.time = time;
      this.moofOffset = moofOffset;
      this.trafNumber = trafNumber;
      this.trunNumber = 1;
      this.sampleNumber = 1;
    }
  }

  /** Returns a 'tfra' (Track Fragment Random Access) box. */
  public static ByteBuffer tfra(int trackId, List<TfraEntry> entries) {
    int headerSize = 4; // version (1 byte) + flags (3 bytes)
    int fixedFieldsSize =
        4 // track_ID (4 bytes)
            + 4 // length_size_of_traf_num (2 bits), length_size_of_trun_num (2 bits),
            // length_size_of_sample_num (2 bits), reserved (26 bits)
            + 4; // number_of_entry (4 bytes)

    int entrySize = 8 + 8 + 1 + 1 + 1;
    int contentSize = headerSize + fixedFieldsSize + (entries.size() * entrySize);

    ByteBuffer contents = ByteBuffer.allocate(contentSize);
    contents.putInt(1 << 24); // version 1 (byte 0 = 0x01), flags = 0 (bytes 1-3 = 0x000000)
    contents.putInt(trackId);
    // Reserved (26 bits = 0) + length_size_of_traf_num (2 bits = 0: 1 byte)
    // + length_size_of_trun_num (2 bits = 0: 1 byte) + length_size_of_sample_num (2 bits = 0: 1
    // byte).
    contents.putInt(0x00000000);
    contents.putInt(entries.size());

    for (int i = 0; i < entries.size(); i++) {
      TfraEntry entry = entries.get(i);
      checkState(entry.trafNumber <= 255, "trafNumber must fit in 1 byte");
      checkState(entry.trunNumber <= 255, "trunNumber must fit in 1 byte");
      checkState(entry.sampleNumber <= 255, "sampleNumber must fit in 1 byte");
      contents.putLong(entry.time);
      contents.putLong(entry.moofOffset);
      contents.put((byte) entry.trafNumber); // 1-based index of traf box in enclosing moof
      contents.put((byte) entry.trunNumber); // 1-based index of trun box in enclosing traf
      contents.put((byte) entry.sampleNumber); // 1-based index of sample in enclosing trun
    }

    contents.flip();
    return BoxUtils.wrapIntoBox("tfra", contents);
  }

  /** Returns an 'mfro' (Movie Fragment Random Access Offset) box. */
  public static ByteBuffer mfro(int mfraSize) {
    ByteBuffer contents = ByteBuffer.allocate(8);
    contents.putInt(0x00000000); // version 0, flags = 0
    contents.putInt(mfraSize);
    contents.flip();
    return BoxUtils.wrapIntoBox("mfro", contents);
  }

  /** Returns an 'mfra' (Movie Fragment Random Access) box containing all tfra boxes and mfro. */
  public static ByteBuffer mfra(List<ByteBuffer> tfraBoxes) {
    int totalTfraSize = 0;
    for (int i = 0; i < tfraBoxes.size(); i++) {
      totalTfraSize += tfraBoxes.get(i).remaining();
    }
    int mfroBoxSize = BOX_HEADER_SIZE + 8; // 16 bytes total
    int mfraBoxSize = BOX_HEADER_SIZE + totalTfraSize + mfroBoxSize;

    List<ByteBuffer> allBoxes = new ArrayList<>(tfraBoxes.size() + 1);
    allBoxes.addAll(tfraBoxes);
    allBoxes.add(mfro(mfraBoxSize));

    return BoxUtils.wrapBoxesIntoBox("mfra", allBoxes);
  }
}
