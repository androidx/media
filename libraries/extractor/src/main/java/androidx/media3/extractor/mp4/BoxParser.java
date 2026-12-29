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
package androidx.media3.extractor.mp4;

import static androidx.media3.common.MimeTypes.getMimeTypeFromMp4ObjectType;
import static androidx.media3.common.util.Util.castNonNull;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.abs;
import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.nio.ByteOrder.LITTLE_ENDIAN;

import android.util.Pair;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.ColorInfo;
import androidx.media3.common.DrmInitData;
import androidx.media3.common.Format;
import androidx.media3.common.Label;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.ParsableBitArray;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.container.DolbyVisionConfig;
import androidx.media3.container.Mp4AlternateGroupData;
import androidx.media3.container.Mp4Box;
import androidx.media3.container.Mp4Box.LeafBox;
import androidx.media3.container.Mp4LocationData;
import androidx.media3.container.Mp4TimestampData;
import androidx.media3.container.Mp4TrackReferenceData;
import androidx.media3.container.NalUnitUtil;
import androidx.media3.container.OpusUtil;
import androidx.media3.extractor.AacUtil;
import androidx.media3.extractor.Ac3Util;
import androidx.media3.extractor.Ac4Util;
import androidx.media3.extractor.Av1Config;
import androidx.media3.extractor.AvcConfig;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorUtil;
import androidx.media3.extractor.GaplessInfoHolder;
import androidx.media3.extractor.HevcConfig;
import androidx.media3.extractor.VorbisUtil;
import androidx.media3.extractor.VvcConfig;
import androidx.media3.extractor.metadata.Chapter;
import androidx.media3.extractor.text.vobsub.VobsubParser;
import com.google.common.base.Joiner;
import com.google.common.collect.ImmutableList;
import com.google.common.math.LongMath;
import com.google.common.primitives.ImmutableLongArray;
import com.google.common.primitives.Ints;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Utility methods for parsing MP4 format box payloads according to ISO/IEC 14496-12. */
@SuppressWarnings("ConstantField")
@UnstableApi
public final class BoxParser {

  private static final String TAG = "BoxParsers";

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_clcp = 0x636c6370;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_mdta = 0x6d647461;

  @SuppressWarnings({"ConstantCaseForConstants", "IdentifierName"})
  private static final int TYPE_me4c = 0x6d653463;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_meta = 0x6d657461;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_nclc = 0x6e636c63;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_nclx = 0x6e636c78;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_sbtl = 0x7362746c;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_soun = 0x736f756e;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_subt = 0x73756274;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_subp = 0x73756270;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_text = 0x74657874;

  @SuppressWarnings("ConstantCaseForConstants")
  private static final int TYPE_vide = 0x76696465;

  private static final int SAMPLE_RATE_AMR_NB = 8_000;
  private static final int SAMPLE_RATE_AMR_WB = 16_000;

  /**
   * The threshold number of samples to trim from the start/end of an audio track when applying an
   * edit below which gapless info can be used (rather than removing samples from the sample table).
   */
  private static final int MAX_GAPLESS_TRIM_SIZE_SAMPLES = 4;

  /**
   * The minimum tolerance for comparing track durations, in track timescale units, to account for
   * small rounding errors when scaling edit list durations from the movie timescale to the track
   * timescale.
   */
  private static final int MIN_EDIT_LIST_DURATION_TOLERANCE_TIMESCALE_UNITS = 2;

  /** The magic signature for an Opus Identification header, as defined in RFC-7845. */
  private static final byte[] opusMagic = Util.getUtf8Bytes("OpusHead");

  /** Parses the version number out of the additional integer component of a full box. */
  public static int parseFullBoxVersion(int fullBoxInt) {
    return 0x000000FF & (fullBoxInt >> 24);
  }

  /** Parses the box flags out of the additional integer component of a full box. */
  public static int parseFullBoxFlags(int fullBoxInt) {
    return 0x00FFFFFF & fullBoxInt;
  }

  /**
   * Parse the trak boxes in a moov box (defined in ISO/IEC 14496-12).
   *
   * @param moov Moov box to decode.
   * @param gaplessInfoHolder Holder to populate with gapless playback information.
   * @param duration The duration in units of the timescale declared in the mvhd box, or {@link
   *     C#TIME_UNSET} if the duration should be parsed from the tkhd box.
   * @param drmInitData {@link DrmInitData} to be included in the format, or {@code null}.
   * @param ignoreEditLists Whether to ignore any edit lists in the trak boxes.
   * @param isQuickTime True for QuickTime media. False otherwise.
   * @param modifyTrackFunction A function to apply to the {@link Track Tracks} in the result.
   * @param omitTrackSampleTable Whether to optimize for metadata retrieval by skipping allocation
   *     and population of per-sample arrays in the {@link TrackSampleTable}.
   * @return A list of {@link TrackSampleTable} instances.
   * @throws ParserException Thrown if the trak boxes can't be parsed.
   */
  public static List<TrackSampleTable> parseTraks(
      Mp4Box.ContainerBox moov,
      GaplessInfoHolder gaplessInfoHolder,
      long duration,
      @Nullable DrmInitData drmInitData,
      boolean ignoreEditLists,
      boolean isQuickTime,
      Function<@Nullable Track, @Nullable Track> modifyTrackFunction,
      boolean omitTrackSampleTable)
      throws ParserException {
    List<TrackSampleTable> trackSampleTables = new ArrayList<>();
    for (int i = 0; i < moov.containerChildren.size(); i++) {
      Mp4Box.ContainerBox atom = moov.containerChildren.get(i);
      if (atom.type != Mp4Box.TYPE_trak) {
        continue;
      }
      @Nullable Track track =
          modifyTrackFunction.apply(
              parseTrak(
                  atom,
                  checkNotNull(moov.getLeafBoxOfType(Mp4Box.TYPE_mvhd)),
                  duration,
                  drmInitData,
                  ignoreEditLists,
                  isQuickTime));
      if (track == null) {
        continue;
      }
      Mp4Box.ContainerBox stblAtom =
          checkNotNull(
              checkNotNull(
                      checkNotNull(atom.getContainerBoxOfType(Mp4Box.TYPE_mdia))
                          .getContainerBoxOfType(Mp4Box.TYPE_minf))
                  .getContainerBoxOfType(Mp4Box.TYPE_stbl));
      TrackSampleTable trackSampleTable =
          parseStbl(track, stblAtom, gaplessInfoHolder, omitTrackSampleTable);
      trackSampleTables.add(trackSampleTable);
    }
    return trackSampleTables;
  }

  /**
   * Parses a udta box.
   *
   * @param udtaBox The udta (user data) box to decode.
   * @param ignoreArtwork Whether to ignore artwork metadata.
   * @return Parsed metadata.
   */
  public static Metadata parseUdta(LeafBox udtaBox, boolean ignoreArtwork) {
    ParsableByteArray udtaData = udtaBox.data;
    if (udtaData.limit() < Mp4Box.HEADER_SIZE) {
      return new Metadata();
    }
    udtaData.setPosition(Mp4Box.HEADER_SIZE);
    Metadata metadata = new Metadata();
    while (udtaData.bytesLeft() >= Mp4Box.HEADER_SIZE) {
      int atomPosition = udtaData.getPosition();
      int atomSize = udtaData.readInt();
      int atomType = udtaData.readInt();
      if (atomSize < Mp4Box.HEADER_SIZE || atomSize - Mp4Box.HEADER_SIZE > udtaData.bytesLeft()) {
        break;
      }
      if (atomType == Mp4Box.TYPE_meta) {
        udtaData.setPosition(atomPosition);
        metadata =
            metadata.copyWithAppendedEntriesFrom(
                parseUdtaMeta(udtaData, atomPosition + atomSize, ignoreArtwork));
      } else if (atomType == Mp4Box.TYPE_smta) {
        udtaData.setPosition(atomPosition);
        metadata =
            metadata.copyWithAppendedEntriesFrom(
                SmtaAtomUtil.parseSmta(udtaData, atomPosition + atomSize));
      } else if (atomType == Mp4Box.TYPE_xyz) {
        metadata =
            metadata.copyWithAppendedEntriesFrom(parseXyz(udtaData, atomPosition + atomSize));
      } else if (atomType == Mp4Box.TYPE_chpl) {
        metadata =
            metadata.copyWithAppendedEntriesFrom(parseChpl(udtaData, atomPosition + atomSize));
      }
      udtaData.setPosition(atomPosition + atomSize);
    }
    return metadata;
  }

  /**
   * Parses an mvhd box (defined in ISO/IEC 14496-12).
   *
   * @param mvhd Contents of the mvhd box to be parsed.
   * @return An object containing the parsed data.
   */
  public static Mp4TimestampData parseMvhd(ParsableByteArray mvhd) {
    mvhd.setPosition(Mp4Box.HEADER_SIZE);
    int fullAtom = mvhd.readInt();
    int version = parseFullBoxVersion(fullAtom);
    long creationTimestampSeconds;
    long modificationTimestampSeconds;
    if (version == 0) {
      creationTimestampSeconds = mvhd.readUnsignedInt();
      modificationTimestampSeconds = mvhd.readUnsignedInt();
    } else {
      creationTimestampSeconds = mvhd.readLong();
      modificationTimestampSeconds = mvhd.readLong();
    }

    long timescale = mvhd.readUnsignedInt();
    return new Mp4TimestampData(creationTimestampSeconds, modificationTimestampSeconds, timescale);
  }

  /**
   * Parses a metadata meta box if it contains metadata with handler 'mdta'.
   *
   * @param meta The metadata box to decode.
   * @return Parsed metadata, or null.
   */
  public static @Nullable Metadata parseMdtaFromMeta(Mp4Box.ContainerBox meta) {
    @Nullable LeafBox hdlrAtom = meta.getLeafBoxOfType(Mp4Box.TYPE_hdlr);
    @Nullable LeafBox keysAtom = meta.getLeafBoxOfType(Mp4Box.TYPE_keys);
    @Nullable LeafBox ilstAtom = meta.getLeafBoxOfType(Mp4Box.TYPE_ilst);
    if (hdlrAtom == null
        || keysAtom == null
        || ilstAtom == null
        || hdlrAtom.data.limit() < Mp4Box.FULL_HEADER_SIZE + 8
        || parseHdlr(hdlrAtom.data) != TYPE_mdta) {
      // There isn't enough information to parse the metadata, or the handler type is unexpected.
      return null;
    }

    // Parse metadata keys.
    ParsableByteArray keys = keysAtom.data;
    if (keys.limit() < Mp4Box.FULL_HEADER_SIZE + 4) {
      return null;
    }
    keys.setPosition(Mp4Box.FULL_HEADER_SIZE);
    int entryCount = keys.readInt();
    // Each key entry starts with 4-byte entrySize and 4-byte keyNamespace.
    if (entryCount < 0 || entryCount > keys.bytesLeft() / Mp4Box.HEADER_SIZE) {
      return null;
    }
    String[] keyNames = new String[entryCount];
    for (int i = 0; i < entryCount; i++) {
      if (keys.bytesLeft() < Mp4Box.HEADER_SIZE) {
        return null;
      }
      int entrySize = keys.readInt();
      keys.skipBytes(4); // keyNamespace
      if (entrySize < Mp4Box.HEADER_SIZE || entrySize - Mp4Box.HEADER_SIZE > keys.bytesLeft()) {
        return null;
      }
      int keySize = entrySize - Mp4Box.HEADER_SIZE;
      keyNames[i] = keys.readString(keySize);
    }

    // Parse metadata items.
    ParsableByteArray ilst = ilstAtom.data;
    if (ilst.limit() < Mp4Box.HEADER_SIZE) {
      return null;
    }
    ilst.setPosition(Mp4Box.HEADER_SIZE);
    ArrayList<Metadata.Entry> entries = new ArrayList<>();
    while (ilst.bytesLeft() > Mp4Box.HEADER_SIZE) {
      int atomPosition = ilst.getPosition();
      int atomSize = ilst.readInt();
      int keyIndex = ilst.readInt() - 1;
      if (atomSize < Mp4Box.HEADER_SIZE || atomSize - Mp4Box.HEADER_SIZE > ilst.bytesLeft()) {
        break;
      }
      if (keyIndex >= 0 && keyIndex < keyNames.length) {
        String key = keyNames[keyIndex];
        Metadata.@Nullable Entry entry =
            MetadataUtil.parseMdtaMetadataEntryFromIlst(ilst, atomPosition + atomSize, key);
        if (entry != null) {
          entries.add(entry);
        }
      } else {
        Log.w(TAG, "Skipped metadata with unknown key index: " + keyIndex);
      }
      ilst.setPosition(atomPosition + atomSize);
    }
    return entries.isEmpty() ? null : new Metadata(entries);
  }

  /**
   * Possibly skips the version and flags fields (1+3 byte) of a full meta box.
   *
   * <p>Boxes of type {@link Mp4Box#TYPE_meta} are defined to be full boxes which have four
   * additional bytes for a version and a flags field (see 4.2 'Object Structure' in ISO/IEC
   * 14496-12:2005). QuickTime do not have such a full box structure. Since some of these files are
   * encoded wrongly, we can't rely on the file type though. Instead we must check the 8 bytes after
   * the common header bytes ourselves.
   *
   * @param meta The 8 or more bytes following the meta box size and type.
   */
  public static void maybeSkipRemainingMetaBoxHeaderBytes(ParsableByteArray meta) {
    int endPosition = meta.getPosition();
    // The next 8 bytes can be either:
    // (iso) [1 byte version + 3 bytes flags][4 byte size of next atom]
    // (qt)  [4 byte size of next atom      ][4 byte hdlr atom type   ]
    // In case of (iso) we need to skip the next 4 bytes.
    meta.skipBytes(4);
    if (meta.readInt() != Mp4Box.TYPE_hdlr) {
      endPosition += 4;
    }
    meta.setPosition(endPosition);
  }

  /**
   * Parses a trak box (defined in ISO/IEC 14496-12).
   *
   * @param trak Box to decode.
   * @param mvhd Movie header box, used to get the timescale.
   * @param duration The duration in units of the timescale declared in the mvhd box, or {@link
   *     C#TIME_UNSET} if the duration should be parsed from the tkhd box.
   * @param drmInitData {@link DrmInitData} to be included in the format, or {@code null}.
   * @param ignoreEditLists Whether to ignore any edit lists in the trak box.
   * @param isQuickTime True for QuickTime media. False otherwise.
   * @return A {@link Track} instance, or {@code null} if the track's type isn't supported.
   * @throws ParserException Thrown if the trak box can't be parsed.
   */
  public static @Nullable Track parseTrak(
      Mp4Box.ContainerBox trak,
      LeafBox mvhd,
      long duration,
      @Nullable DrmInitData drmInitData,
      boolean ignoreEditLists,
      boolean isQuickTime)
      throws ParserException {
    Mp4Box.ContainerBox mdia = checkNotNull(trak.getContainerBoxOfType(Mp4Box.TYPE_mdia));
    @C.TrackType
    int trackType =
        getTrackTypeForHdlr(parseHdlr(checkNotNull(mdia.getLeafBoxOfType(Mp4Box.TYPE_hdlr)).data));
    if (trackType == C.TRACK_TYPE_UNKNOWN) {
      return null;
    }

    TkhdData tkhdData = parseTkhd(checkNotNull(trak.getLeafBoxOfType(Mp4Box.TYPE_tkhd)).data);
    if (duration == C.TIME_UNSET) {
      duration = tkhdData.duration;
    }
    long movieTimescale = parseMvhd(mvhd.data).timescale;
    long durationUs;
    if (duration == C.TIME_UNSET) {
      durationUs = C.TIME_UNSET;
    } else {
      durationUs = Util.scaleLargeTimestamp(duration, C.MICROS_PER_SECOND, movieTimescale);
    }
    Mp4Box.ContainerBox stbl =
        checkNotNull(
            checkNotNull(mdia.getContainerBoxOfType(Mp4Box.TYPE_minf))
                .getContainerBoxOfType(Mp4Box.TYPE_stbl));

    MdhdData mdhdData = parseMdhd(checkNotNull(mdia.getLeafBoxOfType(Mp4Box.TYPE_mdhd)).data);
    LeafBox stsd = stbl.getLeafBoxOfType(Mp4Box.TYPE_stsd);
    if (stsd == null) {
      Log.w(
          TAG,
          "Ignoring track where sample table (stbl) box is missing a sample description (stsd).");
      return null;
    }
    StsdData stsdData = parseStsd(stsd.data, tkhdData, mdhdData.language, drmInitData, isQuickTime);

    int chapterTrackId = C.INDEX_UNSET;
    @Nullable Mp4TrackReferenceData cdscTrackReference = null;
    @Nullable Mp4TrackReferenceData rndrTrackReference = null;
    Mp4Box.@Nullable ContainerBox tref = trak.getContainerBoxOfType(Mp4Box.TYPE_tref);
    if (tref != null) {
      Mp4Box.@Nullable LeafBox chap = tref.getLeafBoxOfType(Mp4Box.TYPE_chap);
      if (chap != null) {
        ParsableByteArray chapData = chap.data;
        chapData.setPosition(Mp4Box.HEADER_SIZE);
        if (chapData.bytesLeft() >= 4) {
          chapterTrackId = chapData.readInt();
        }
      }
      Mp4Box.@Nullable LeafBox cdsc = tref.getLeafBoxOfType(Mp4Box.TYPE_cdsc);
      if (cdsc != null) {
        cdscTrackReference = parseTrackReference(cdsc);
      }
      Mp4Box.@Nullable LeafBox rndr = tref.getLeafBoxOfType(Mp4Box.TYPE_rndr);
      if (rndr != null) {
        rndrTrackReference = parseTrackReference(rndr);
      }
    }

    @Nullable ImmutableLongArray editListDurations = null;
    @Nullable ImmutableLongArray editListMediaTimes = null;
    if (!ignoreEditLists) {
      Mp4Box.@Nullable ContainerBox edtsAtom = trak.getContainerBoxOfType(Mp4Box.TYPE_edts);
      if (edtsAtom != null) {
        @Nullable Pair<ImmutableLongArray, ImmutableLongArray> edtsData = parseEdts(edtsAtom);
        if (edtsData != null) {
          editListDurations = edtsData.first;
          editListMediaTimes = edtsData.second;
        }
      }
    }
    if (stsdData.format == null) {
      return null;
    }
    Format stsdFormat = stsdData.format;
    List<Metadata.Entry> additionalMetadataEntries = new ArrayList<>();
    if (tkhdData.alternateGroup != 0) {
      additionalMetadataEntries.add(new Mp4AlternateGroupData(tkhdData.alternateGroup));
    }
    if (cdscTrackReference != null) {
      additionalMetadataEntries.add(cdscTrackReference);
    }
    if (rndrTrackReference != null) {
      additionalMetadataEntries.add(rndrTrackReference);
    }
    Format format;
    if (!additionalMetadataEntries.isEmpty()) {
      Metadata additionalMetadata = new Metadata(additionalMetadataEntries);
      format =
          stsdFormat
              .buildUpon()
              .setMetadata(
                  stsdFormat.metadata != null
                      ? stsdFormat.metadata.copyWithAppendedEntriesFrom(additionalMetadata)
                      : additionalMetadata)
              .build();
    } else {
      format = stsdFormat;
    }
    boolean shouldBeExposed = !Objects.equals(format.sampleMimeType, MimeTypes.TEXT_UNKNOWN);
    return new Track.Builder()
        .setId(tkhdData.id)
        .setType(trackType)
        .setTimescale(mdhdData.timescale)
        .setMovieTimescale(movieTimescale)
        .setDurationUs(durationUs)
        .setMediaDurationUs(mdhdData.mediaDurationUs)
        .setFormat(format)
        .setSampleTransformation(stsdData.requiredSampleTransformation)
        .setSampleDescriptionEncryptionBoxes(stsdData.trackEncryptionBoxes)
        .setNalUnitLengthFieldLength(stsdData.nalUnitLengthFieldLength)
        .setEditListDurations(editListDurations)
        .setEditListMediaTimes(editListMediaTimes)
        .setShouldBeExposed(shouldBeExposed)
        .setChapterTrackId(chapterTrackId)
        .build();
  }

  /**
   * Parses an stbl box (defined in ISO/IEC 14496-12).
   *
   * @param track Track to which this sample table corresponds.
   * @param stblBox stbl (sample table) box to decode.
   * @param gaplessInfoHolder Holder to populate with gapless playback information.
   * @param omitTrackSampleTable Whether to optimize for metadata retrieval by skipping allocation
   *     and population of per-sample arrays in the {@link TrackSampleTable}.
   * @return Sample table described by the stbl box.
   * @throws ParserException Thrown if the stbl box can't be parsed.
   */
  public static TrackSampleTable parseStbl(
      Track track,
      Mp4Box.ContainerBox stblBox,
      GaplessInfoHolder gaplessInfoHolder,
      boolean omitTrackSampleTable)
      throws ParserException {
    SampleSizeBox sampleSizeBox;
    @Nullable LeafBox stszAtom = stblBox.getLeafBoxOfType(Mp4Box.TYPE_stsz);
    if (stszAtom != null) {
      sampleSizeBox = new StszSampleSizeBox(stszAtom, track.format);
    } else {
      @Nullable LeafBox stz2Atom = stblBox.getLeafBoxOfType(Mp4Box.TYPE_stz2);
      if (stz2Atom == null) {
        throw ParserException.createForMalformedContainer(
            "Track has no sample table size information", /* cause= */ null);
      }
      sampleSizeBox = new Stz2SampleSizeBox(stz2Atom);
    }

    int sampleCount = sampleSizeBox.getSampleCount();
    if (sampleCount == 0) {
      return createEmptyTrackSampleTable(track);
    }

    if (track.type == C.TRACK_TYPE_VIDEO && track.mediaDurationUs > 0) {
      float frameRate = sampleCount / (track.mediaDurationUs / 1000000f);
      Format format = track.format.buildUpon().setFrameRate(frameRate).build();
      track = track.buildUpon().setFormat(format).build();
    }

    // Entries are byte offsets of chunks.
    boolean chunkOffsetsAreLongs = false;
    @Nullable LeafBox chunkOffsetsAtom = stblBox.getLeafBoxOfType(Mp4Box.TYPE_stco);
    if (chunkOffsetsAtom == null) {
      chunkOffsetsAreLongs = true;
      chunkOffsetsAtom = checkNotNull(stblBox.getLeafBoxOfType(Mp4Box.TYPE_co64));
    }
    ParsableByteArray chunkOffsets = chunkOffsetsAtom.data;
    // Entries are (chunk number, number of samples per chunk, sample description index).
    ParsableByteArray stsc = checkNotNull(stblBox.getLeafBoxOfType(Mp4Box.TYPE_stsc)).data;
    // Entries are (number of samples, timestamp delta between those samples).
    ParsableByteArray stts = checkNotNull(stblBox.getLeafBoxOfType(Mp4Box.TYPE_stts)).data;
    // Entries are the indices of samples that are synchronization samples.
    @Nullable LeafBox stssAtom = stblBox.getLeafBoxOfType(Mp4Box.TYPE_stss);
    @Nullable ParsableByteArray stss = stssAtom != null ? stssAtom.data : null;
    // Entries are (number of samples, timestamp offset).
    @Nullable LeafBox cttsAtom = stblBox.getLeafBoxOfType(Mp4Box.TYPE_ctts);
    @Nullable ParsableByteArray ctts = cttsAtom != null ? cttsAtom.data : null;

    // Prepare to read chunk information.
    ChunkIterator chunkIterator = new ChunkIterator(stsc, chunkOffsets, chunkOffsetsAreLongs);

    // Prepare to read sample timestamps.
    stts.setPosition(Mp4Box.FULL_HEADER_SIZE);
    int remainingTimestampDeltaChanges = stts.readUnsignedIntToInt() - 1;
    int remainingSamplesAtTimestampDelta = stts.readUnsignedIntToInt();
    int timestampDeltaInTimeUnits = stts.readUnsignedIntToInt();

    // Prepare to read sample timestamp offsets, if ctts is present.
    int remainingSamplesAtTimestampOffset = 0;
    int remainingTimestampOffsetChanges = 0;
    int timestampOffset = 0;
    if (ctts != null) {
      ctts.setPosition(Mp4Box.FULL_HEADER_SIZE);
      remainingTimestampOffsetChanges = ctts.readUnsignedIntToInt();
    }

    int nextSynchronizationSampleIndex = C.INDEX_UNSET;
    int remainingSynchronizationSamples = 0;
    if (stss != null) {
      stss.setPosition(Mp4Box.FULL_HEADER_SIZE);
      remainingSynchronizationSamples = stss.readUnsignedIntToInt();
      if (remainingSynchronizationSamples > 0) {
        nextSynchronizationSampleIndex = stss.readUnsignedIntToInt() - 1;
      } else {
        // Ignore empty stss boxes, which causes all samples to be treated as sync samples.
        stss = null;
      }
    }

    // Fixed sample size raw audio may need to be rechunked.
    int fixedSampleSize = sampleSizeBox.getFixedSampleSize();
    @Nullable String sampleMimeType = track.format.sampleMimeType;
    boolean rechunkFixedSizeSamples =
        fixedSampleSize != C.LENGTH_UNSET
            && (MimeTypes.AUDIO_RAW.equals(sampleMimeType)
                || MimeTypes.AUDIO_MLAW.equals(sampleMimeType)
                || MimeTypes.AUDIO_ALAW.equals(sampleMimeType))
            && remainingTimestampDeltaChanges == 0
            && remainingTimestampOffsetChanges == 0
            && remainingSynchronizationSamples == 0;

    long[] offsets;
    int[] sizes;
    int maximumSize = 0;
    long[] timestamps;
    int[] flags;
    List<Integer> syncSampleIndicesList = new ArrayList<>();
    boolean hasOnlySyncSamples = stss == null;
    long timestampTimeUnits = 0;
    long duration;
    long totalSize = 0;

    if (rechunkFixedSizeSamples) {
      long[] chunkOffsetsBytes = new long[chunkIterator.length];
      int[] chunkSampleCounts = new int[chunkIterator.length];
      while (chunkIterator.moveNext()) {
        chunkOffsetsBytes[chunkIterator.index] = chunkIterator.offset;
        chunkSampleCounts[chunkIterator.index] = chunkIterator.numSamples;
      }
      FixedSampleSizeRechunker.Results rechunkedResults =
          FixedSampleSizeRechunker.rechunk(
              fixedSampleSize, chunkOffsetsBytes, chunkSampleCounts, timestampDeltaInTimeUnits);
      offsets = omitTrackSampleTable ? new long[0] : rechunkedResults.offsets;
      sizes = omitTrackSampleTable ? new int[0] : rechunkedResults.sizes;
      timestamps = omitTrackSampleTable ? new long[0] : rechunkedResults.timestamps;
      flags = omitTrackSampleTable ? new int[0] : rechunkedResults.flags;
      maximumSize = rechunkedResults.maximumSize;
      duration = rechunkedResults.duration;
      totalSize = rechunkedResults.totalSize;
      sampleCount = rechunkedResults.offsets.length;
      if (sampleCount == 0) {
        return createEmptyTrackSampleTable(track);
      }
    } else {
      long chunkTableSampleCount = chunkIterator.getSampleCount();
      if (chunkTableSampleCount < sampleCount) {
        Log.w(TAG, "Unexpected end of chunk data");
        sampleCount = (int) chunkTableSampleCount;
      }
      if (sampleCount == 0) {
        return createEmptyTrackSampleTable(track);
      }
      offsets = omitTrackSampleTable ? new long[0] : new long[sampleCount];
      sizes = omitTrackSampleTable ? new int[0] : new int[sampleCount];
      timestamps = omitTrackSampleTable ? new long[0] : new long[sampleCount];
      flags = omitTrackSampleTable ? new int[0] : new int[sampleCount];
      long offset = 0;
      int remainingSamplesInChunk = 0;

      for (int i = 0; i < sampleCount; i++) {
        // Advance to the next chunk if necessary.
        while (remainingSamplesInChunk == 0) {
          checkState(chunkIterator.moveNext());
          offset = chunkIterator.offset;
          remainingSamplesInChunk = chunkIterator.numSamples;
        }

        // Add on the timestamp offset if ctts is present.
        if (ctts != null) {
          while (remainingSamplesAtTimestampOffset == 0 && remainingTimestampOffsetChanges > 0) {
            remainingSamplesAtTimestampOffset = ctts.readUnsignedIntToInt();
            // The BMFF spec (ISO/IEC 14496-12) states that sample offsets should be unsigned
            // integers in version 0 ctts boxes, however some streams violate the spec and use
            // signed integers instead. It's safe to always decode sample offsets as signed integers
            // here, because unsigned integers will still be parsed correctly (unless their top bit
            // is set, which is never true in practice because sample offsets are always small).
            timestampOffset = ctts.readInt();
            remainingTimestampOffsetChanges--;
          }
          remainingSamplesAtTimestampOffset--;
        }

        int currentSampleSize = sampleSizeBox.readNextSampleSize();
        totalSize += currentSampleSize;
        if (currentSampleSize > maximumSize) {
          maximumSize = currentSampleSize;
        }

        if (!omitTrackSampleTable) {
          offsets[i] = offset;
          sizes[i] = currentSampleSize;
          timestamps[i] = timestampTimeUnits + timestampOffset;
          // All samples are synchronization samples if the stss is not present.
          flags[i] = stss == null ? C.BUFFER_FLAG_KEY_FRAME : 0;
          if (i == nextSynchronizationSampleIndex) {
            flags[i] = C.BUFFER_FLAG_KEY_FRAME;
            syncSampleIndicesList.add(i);
          }
        }

        if (stss != null && i == nextSynchronizationSampleIndex) {
          remainingSynchronizationSamples--;
          if (remainingSynchronizationSamples > 0) {
            nextSynchronizationSampleIndex = checkNotNull(stss).readUnsignedIntToInt() - 1;
          }
        }

        // Add on the duration of this sample.
        timestampTimeUnits += timestampDeltaInTimeUnits;
        remainingSamplesAtTimestampDelta--;
        if (remainingSamplesAtTimestampDelta == 0 && remainingTimestampDeltaChanges > 0) {
          remainingSamplesAtTimestampDelta = stts.readUnsignedIntToInt();
          // The BMFF spec (ISO/IEC 14496-12) states that sample deltas should be unsigned integers
          // in stts boxes, however some streams violate the spec and use signed integers instead.
          // See https://github.com/google/ExoPlayer/issues/3384. It's safe to always decode sample
          // deltas as signed integers here, because unsigned integers will still be parsed
          // correctly (unless their top bit is set, which is never true in practice because sample
          // deltas are always small).
          timestampDeltaInTimeUnits = stts.readInt();
          remainingTimestampDeltaChanges--;
        }

        offset += currentSampleSize;
        remainingSamplesInChunk--;
      }
      duration = timestampTimeUnits + timestampOffset;

      // If the stbl's child boxes are not consistent the container is malformed, but the stream may
      // still be playable.
      boolean isCttsValid = true;
      if (ctts != null) {
        while (remainingTimestampOffsetChanges > 0) {
          if (ctts.readUnsignedIntToInt() != 0) {
            isCttsValid = false;
            break;
          }
          ctts.readInt(); // Ignore offset.
          remainingTimestampOffsetChanges--;
        }
      }
      if (remainingSynchronizationSamples != 0
          || remainingSamplesAtTimestampDelta != 0
          || remainingSamplesInChunk != 0
          || remainingTimestampDeltaChanges != 0
          || remainingSamplesAtTimestampOffset != 0
          || !isCttsValid) {
        Log.w(
            TAG,
            "Inconsistent stbl box for track "
                + track.id
                + ": remainingSynchronizationSamples "
                + remainingSynchronizationSamples
                + ", remainingSamplesAtTimestampDelta "
                + remainingSamplesAtTimestampDelta
                + ", remainingSamplesInChunk "
                + remainingSamplesInChunk
                + ", remainingTimestampDeltaChanges "
                + remainingTimestampDeltaChanges
                + ", remainingSamplesAtTimestampOffset "
                + remainingSamplesAtTimestampOffset
                + (!isCttsValid ? ", ctts invalid" : ""));
      }
    }

    if (track.mediaDurationUs > 0) {
      long averageBitrate =
          Util.scaleLargeValue(
              totalSize * C.BITS_PER_BYTE,
              C.MICROS_PER_SECOND,
              track.mediaDurationUs,
              RoundingMode.HALF_DOWN);
      if (averageBitrate > 0 && averageBitrate < Integer.MAX_VALUE) {
        Format format = track.format.buildUpon().setAverageBitrate((int) averageBitrate).build();
        track = track.buildUpon().setFormat(format).build();
      }
    }

    long durationUs = Util.scaleLargeTimestamp(duration, C.MICROS_PER_SECOND, track.timescale);
    int[] syncSampleIndices = Ints.toArray(syncSampleIndicesList);

    if (track.editListDurations == null) {
      if (!omitTrackSampleTable) {
        Util.scaleLargeTimestampsInPlace(timestamps, C.MICROS_PER_SECOND, track.timescale);
      }
      return new TrackSampleTable(
          track,
          offsets,
          sizes,
          maximumSize,
          timestamps,
          flags,
          syncSampleIndices,
          hasOnlySyncSamples,
          durationUs,
          sampleCount);
    }

    if (omitTrackSampleTable) {
      long editedDurationUs;
      if (track.editListDurations.length() == 1 && track.editListDurations.get(0) == 0) {
        long editStartTime = checkNotNull(track.editListMediaTimes).get(0);
        editedDurationUs =
            Util.scaleLargeTimestamp(
                duration - editStartTime, C.MICROS_PER_SECOND, track.timescale);
      } else {
        long pts = 0;
        for (int i = 0; i < track.editListDurations.length(); i++) {
          pts += track.editListDurations.get(i);
        }
        editedDurationUs = Util.scaleLargeTimestamp(pts, C.MICROS_PER_SECOND, track.movieTimescale);
      }
      return new TrackSampleTable(
          track,
          offsets,
          sizes,
          maximumSize,
          timestamps,
          flags,
          syncSampleIndices,
          hasOnlySyncSamples,
          editedDurationUs,
          sampleCount);
    }

    // See the BMFF spec (ISO/IEC 14496-12) subsection 8.6.6. Edit lists that require prerolling
    // from a sync sample after reordering are not supported. Partial audio sample truncation is
    // only supported in edit lists with one edit that removes less than
    // MAX_GAPLESS_TRIM_SIZE_SAMPLES samples from the start/end of the track. This implementation
    // handles simple discarding/delaying of samples. The extractor may place further restrictions
    // on what edited streams are playable.

    if (track.editListDurations.length() == 1
        && track.type == C.TRACK_TYPE_AUDIO
        && track.format.sampleRate > 0
        && track.movieTimescale > 0
        && timestamps.length >= 2) {
      long editStartTime = checkNotNull(track.editListMediaTimes).get(0);
      long editEndTime =
          editStartTime
              + Util.scaleLargeTimestamp(
                  track.editListDurations.get(0), track.timescale, track.movieTimescale);
      long lastSampleDuration = duration - timestamps[timestamps.length - 1];
      long previousSampleDuration =
          timestamps[timestamps.length - 1] - timestamps[timestamps.length - 2];
      // Some muxers (e.g. FFmpeg) shorten the last stts entry for AAC to exclude trailing encoder
      // padding, even though the AAC decoder still outputs a full frame. Require the two preceding
      // sample durations to match so that a timestamp gap is not mistaken for a shortened sample.
      boolean isLastAacSampleShortened =
          Objects.equals(sampleMimeType, MimeTypes.AUDIO_AAC)
              && track.timescale == track.format.sampleRate
              && timestamps.length >= 3
              && timestamps[timestamps.length - 2] - timestamps[timestamps.length - 3]
                  == previousSampleDuration
              && lastSampleDuration > 0
              && lastSampleDuration < previousSampleDuration;
      long decodedDuration =
          isLastAacSampleShortened
              ? timestamps[timestamps.length - 1] + previousSampleDuration
              : duration;
      long movieTimescaleUnit = Util.scaleLargeTimestamp(1, track.timescale, track.movieTimescale);
      long editEndTolerance =
          max(MIN_EDIT_LIST_DURATION_TOLERANCE_TIMESCALE_UNITS, movieTimescaleUnit);
      if (canApplyEditWithGaplessInfo(
          timestamps, decodedDuration, editStartTime, editEndTime, editEndTolerance)) {
        long paddingTimeUnits;
        if (isLastAacSampleShortened && abs(editEndTime - duration) <= max(1, movieTimescaleUnit)) {
          // The edit ends at the shortened stts duration to within the precision of the movie
          // timescale, so the shortened stts entry gives the padding exactly.
          paddingTimeUnits = decodedDuration - duration;
        } else {
          // Clamp padding to 0 to account for rounding errors where editEndTime is slightly
          // greater than decodedDuration.
          paddingTimeUnits = max(0, decodedDuration - editEndTime);
        }
        long encoderDelay =
            Util.scaleLargeTimestamp(
                editStartTime - timestamps[0], track.format.sampleRate, track.timescale);
        long encoderPadding =
            Util.scaleLargeTimestamp(paddingTimeUnits, track.format.sampleRate, track.timescale);
        if ((encoderDelay != 0 || encoderPadding != 0)
            && encoderDelay <= Integer.MAX_VALUE
            && encoderPadding <= Integer.MAX_VALUE) {
          gaplessInfoHolder.encoderDelay = (int) encoderDelay;
          gaplessInfoHolder.encoderPadding = (int) encoderPadding;
          Util.scaleLargeTimestampsInPlace(timestamps, C.MICROS_PER_SECOND, track.timescale);
          long editedDurationUs =
              Util.scaleLargeTimestamp(
                  track.editListDurations.get(0), C.MICROS_PER_SECOND, track.movieTimescale);
          return new TrackSampleTable(
              track,
              offsets,
              sizes,
              maximumSize,
              timestamps,
              flags,
              syncSampleIndices,
              hasOnlySyncSamples,
              editedDurationUs,
              sampleCount);
        }
      }
    }

    if (track.editListDurations.length() == 1 && track.editListDurations.get(0) == 0) {
      // The current version of the spec leaves handling of an edit with zero segment_duration in
      // unfragmented files open to interpretation. We handle this as a special case and include all
      // samples in the edit.
      long editStartTime = checkNotNull(track.editListMediaTimes).get(0);
      for (int i = 0; i < timestamps.length; i++) {
        timestamps[i] =
            Util.scaleLargeTimestamp(
                timestamps[i] - editStartTime, C.MICROS_PER_SECOND, track.timescale);
      }
      durationUs =
          Util.scaleLargeTimestamp(duration - editStartTime, C.MICROS_PER_SECOND, track.timescale);
      return new TrackSampleTable(
          track,
          offsets,
          sizes,
          maximumSize,
          timestamps,
          flags,
          syncSampleIndices,
          hasOnlySyncSamples,
          durationUs,
          sampleCount);
    }

    // When applying edit lists, we need to include any partial clipped samples at the end to ensure
    // the final output is rendered correctly (see https://github.com/google/ExoPlayer/issues/2408).
    // For audio only, we can omit any sample that starts at exactly the end point of an edit as
    // there is no partial audio in this case.
    boolean omitZeroDurationClippedSample = track.type == C.TRACK_TYPE_AUDIO;

    // Count the number of samples after applying edits.
    long editedSampleCountLong = 0;
    int nextSampleIndex = 0;
    boolean copyMetadata = false;
    int[] startIndices = new int[track.editListDurations.length()];
    int[] endIndices = new int[track.editListDurations.length()];
    ImmutableLongArray editListMediaTimes = checkNotNull(track.editListMediaTimes);
    for (int i = 0; i < track.editListDurations.length(); i++) {
      long editMediaTime = editListMediaTimes.get(i);
      if (editMediaTime != -1) {
        long editDuration =
            Util.scaleLargeTimestamp(
                track.editListDurations.get(i), track.timescale, track.movieTimescale);
        long editEndTime = editMediaTime + editDuration;

        // The timestamps array is in the order read from the media, which might not be strictly
        // sorted. However, all sync frames are guaranteed to be in order. The logic below
        // searches for the true start and end of the edit, accounting for out-of-order frames.

        // The startIndices calculation finds the sample at or just before the edit start time.
        // It then walks backward to ensure the index points to a sync frame, since
        // decoding must start from a keyframe.
        startIndices[i] =
            Util.binarySearchFloor(
                timestamps, editMediaTime, /* inclusive= */ true, /* stayInBounds= */ true);

        // The endIndices calculation finds the true end of the edit by searching past the
        // naive end point for any out-of-order frames that belong in the clip.
        int firstSampleAfterEdit =
            Util.binarySearchCeil(
                timestamps,
                editEndTime,
                /* inclusive= */ omitZeroDurationClippedSample,
                /* stayInBounds= */ false);

        // To account for out-of-order frames, we use a search that continues until we have seen
        // more out-of-boundary frames than the reorder limit (maxNumReorderSamples), which
        // guarantees no more valid frames will be found.
        int samplesSeenAfterEnd = 0;
        int maxValidIndexInWindow = firstSampleAfterEdit - 1;
        for (int j = firstSampleAfterEdit; j < timestamps.length; j++) {
          if (timestamps[j] < editEndTime) {
            // This is an out-of-order frame that belongs in the edit. Update our max index.
            maxValidIndexInWindow = j;
          } else {
            // This frame is outside the edit. Increment our counter of seen "post-roll" frames.
            samplesSeenAfterEnd++;
            if (samplesSeenAfterEnd > track.format.maxNumReorderSamples) {
              // We've exhausted our search budget. We can be sure no more valid frames will appear.
              break;
            }
          }
        }
        endIndices[i] = maxValidIndexInWindow + 1;

        // Ensure we start decoding from a sync frame by searching backwards.
        int initialStartIndex = startIndices[i];
        while (startIndices[i] > 0 && (flags[startIndices[i]] & C.BUFFER_FLAG_KEY_FRAME) == 0) {
          startIndices[i]--;
        }

        // If we searched all the way back and didn't find a sync frame, search forward from the
        // original start.
        if (startIndices[i] == 0 && (flags[0] & C.BUFFER_FLAG_KEY_FRAME) == 0) {
          startIndices[i] = initialStartIndex;
          while (startIndices[i] < endIndices[i]
              && (flags[startIndices[i]] & C.BUFFER_FLAG_KEY_FRAME) == 0) {
            startIndices[i]++;
          }
        }

        int editSampleCount = endIndices[i] - startIndices[i];
        ExtractorUtil.checkContainerInput(
            editSampleCount >= 0, "Invalid edit sample count: " + editSampleCount);
        editedSampleCountLong += editSampleCount;
        ExtractorUtil.checkContainerInput(
            editedSampleCountLong <= Integer.MAX_VALUE,
            "Edited sample count exceeds Integer.MAX_VALUE: " + editedSampleCountLong);
        copyMetadata |= nextSampleIndex != startIndices[i];
        nextSampleIndex = endIndices[i];
      }
    }
    int editedSampleCount = (int) editedSampleCountLong;
    copyMetadata |= editedSampleCount != sampleCount;

    // Calculate edited sample timestamps and update the corresponding metadata arrays.
    long[] editedOffsets = copyMetadata ? new long[editedSampleCount] : offsets;
    int[] editedSizes = copyMetadata ? new int[editedSampleCount] : sizes;
    int editedMaximumSize = copyMetadata ? 0 : maximumSize;
    int[] editedFlags = copyMetadata ? new int[editedSampleCount] : flags;
    List<Integer> editedSyncSampleIndicesList =
        copyMetadata ? new ArrayList<>() : syncSampleIndicesList;
    long[] editedTimestamps = new long[editedSampleCount];
    long pts = 0;
    int sampleIndex = 0;
    for (int i = 0; i < track.editListDurations.length(); i++) {
      long editMediaTime = track.editListMediaTimes.get(i);
      int startIndex = startIndices[i];
      int endIndex = endIndices[i];
      if (copyMetadata) {
        int count = endIndex - startIndex;
        System.arraycopy(offsets, startIndex, editedOffsets, sampleIndex, count);
        System.arraycopy(sizes, startIndex, editedSizes, sampleIndex, count);
        System.arraycopy(flags, startIndex, editedFlags, sampleIndex, count);
      }
      for (int j = startIndex; j < endIndex; j++) {
        long ptsUs = Util.scaleLargeTimestamp(pts, C.MICROS_PER_SECOND, track.movieTimescale);
        long timeInSegmentUs =
            Util.scaleLargeTimestamp(
                timestamps[j] - editMediaTime, C.MICROS_PER_SECOND, track.timescale);
        editedTimestamps[sampleIndex] = ptsUs + timeInSegmentUs;
        if (copyMetadata && editedSizes[sampleIndex] > editedMaximumSize) {
          editedMaximumSize = sizes[j];
        }
        if (copyMetadata
            && !hasOnlySyncSamples
            && (editedFlags[sampleIndex] & C.BUFFER_FLAG_KEY_FRAME) != 0) {
          editedSyncSampleIndicesList.add(sampleIndex);
        }
        sampleIndex++;
      }
      pts += track.editListDurations.get(i);
    }
    long editedDurationUs =
        Util.scaleLargeTimestamp(pts, C.MICROS_PER_SECOND, track.movieTimescale);
    return new TrackSampleTable(
        track,
        editedOffsets,
        editedSizes,
        editedMaximumSize,
        editedTimestamps,
        editedFlags,
        Ints.toArray(editedSyncSampleIndicesList),
        hasOnlySyncSamples,
        editedDurationUs,
        editedOffsets.length);
  }

  private static TrackSampleTable createEmptyTrackSampleTable(Track track) {
    return new TrackSampleTable(
        track,
        /* offsets= */ new long[0],
        /* sizes= */ new int[0],
        /* maximumSize= */ 0,
        /* timestampsUs= */ new long[0],
        /* flags= */ new int[0],
        /* syncSampleIndices= */ new int[0],
        /* hasOnlySyncSamples= */ false,
        /* durationUs= */ 0,
        /* sampleCount= */ 0);
  }

  private static @Nullable Metadata parseUdtaMeta(
      ParsableByteArray meta, int limit, boolean ignoreArtwork) {
    // Minimum valid meta box: 8-byte box header + 8 bytes inspected by
    // maybeSkipRemainingMetaBoxHeaderBytes.
    if (limit - meta.getPosition() < Mp4Box.HEADER_SIZE + 8) {
      return null;
    }
    meta.skipBytes(Mp4Box.HEADER_SIZE);
    maybeSkipRemainingMetaBoxHeaderBytes(meta);
    while (limit - meta.getPosition() >= Mp4Box.HEADER_SIZE) {
      int atomPosition = meta.getPosition();
      int atomSize = meta.readInt();
      int atomType = meta.readInt();
      if (atomSize < Mp4Box.HEADER_SIZE
          || atomSize - Mp4Box.HEADER_SIZE > limit - meta.getPosition()) {
        break;
      }
      if (atomType == Mp4Box.TYPE_ilst) {
        meta.setPosition(atomPosition);
        return parseIlst(meta, atomPosition + atomSize, ignoreArtwork);
      }
      meta.setPosition(atomPosition + atomSize);
    }
    return null;
  }

  private static @Nullable Metadata parseIlst(
      ParsableByteArray ilst, int limit, boolean ignoreArtwork) {
    ilst.skipBytes(Mp4Box.HEADER_SIZE);
    ArrayList<Metadata.Entry> entries = new ArrayList<>();
    while (limit - ilst.getPosition() >= 4) {
      Metadata.@Nullable Entry entry = MetadataUtil.parseIlstElement(ilst, limit, ignoreArtwork);
      if (entry != null) {
        entries.add(entry);
      }
    }
    return entries.isEmpty() ? null : new Metadata(entries);
  }

  /**
   * Parses an {@code ftyp} box and returns whether its major brand or any compatible brand is
   * {@link Sniffer#BRAND_QUICKTIME}.
   *
   * @param ftypData The {@code ftyp} box data, including its {@link Mp4Box#HEADER_SIZE}-byte box
   *     header.
   * @return Whether the {@code ftyp} box declares QuickTime compatibility.
   */
  /* package */ static boolean isQuickTimeFtyp(ParsableByteArray ftypData) {
    if (ftypData.limit() < Mp4Box.HEADER_SIZE + Integer.BYTES) {
      return false;
    }
    ftypData.setPosition(Mp4Box.HEADER_SIZE);
    if (ftypData.readInt() == Sniffer.BRAND_QUICKTIME) {
      return true;
    }
    if (ftypData.bytesLeft() < Integer.BYTES) {
      return false;
    }
    ftypData.skipBytes(Integer.BYTES); // minor_version
    while (ftypData.bytesLeft() >= Integer.BYTES) {
      if (ftypData.readInt() == Sniffer.BRAND_QUICKTIME) {
        return true;
      }
    }
    return false;
  }

  /**
   * Validates that a leaf atom uses a standard header, fits in an {@code int} buffer, and ends
   * within its enclosing container without overflowing {@code long}.
   *
   * <p>The caller must ensure {@code input} is positioned immediately after the {@code
   * atomHeaderBytesRead}-byte header and {@code atomSize >= atomHeaderBytesRead}.
   */
  /* package */ static void validateLeafAtomSize(
      ExtractorInput input,
      long atomSize,
      int atomHeaderBytesRead,
      Mp4Box.@Nullable ContainerBox parentContainer)
      throws ParserException {
    if (atomHeaderBytesRead != Mp4Box.HEADER_SIZE) {
      throw ParserException.createForUnsupportedContainerFeature(
          "Leaf atom defines extended atom size (unsupported).");
    }
    if (atomSize > Integer.MAX_VALUE) {
      throw ParserException.createForUnsupportedContainerFeature(
          "Leaf atom with length > 2147483647 (unsupported).");
    }
    // Intentionally omit validation against input.getLength(): some callers pass a subrange length
    // rather than an end byte position, and truncated inputs should fail with EOFException on read.
    validateAtomEndPosition(input, atomSize, atomHeaderBytesRead, parentContainer);
  }

  /**
   * Validates that an atom's end position does not overflow {@code long} or exceed its enclosing
   * container, and returns that end position.
   *
   * <p>The caller must ensure {@code input} is positioned immediately after the {@code
   * atomHeaderBytesRead}-byte header and {@code atomSize >= atomHeaderBytesRead}.
   */
  @CanIgnoreReturnValue
  /* package */ static long validateAtomEndPosition(
      ExtractorInput input,
      long atomSize,
      int atomHeaderBytesRead,
      Mp4Box.@Nullable ContainerBox parentContainer)
      throws ParserException {
    long inputPosition = input.getPosition();
    long atomPayloadSize = atomSize - atomHeaderBytesRead;
    if (atomPayloadSize > Long.MAX_VALUE - inputPosition) {
      throw ParserException.createForMalformedContainer(
          "Atom end position overflows long (position="
              + inputPosition
              + ", payloadSize="
              + atomPayloadSize
              + ")",
          /* cause= */ null);
    }
    long atomEndPosition = inputPosition + atomPayloadSize;
    if (parentContainer != null && atomEndPosition > parentContainer.endPosition) {
      throw ParserException.createForMalformedContainer(
          "Atom end position ("
              + atomEndPosition
              + ") exceeds enclosing container end position ("
              + parentContainer.endPosition
              + ")",
          /* cause= */ null);
    }
    return atomEndPosition;
  }

  private static final Pattern XYZ_PATTERN =
      Pattern.compile("([+-][0-9.]+)([+-][0-9.]+)(?:([+-][0-9.]+))?(?:CRS[^/]*)?/.*");

  /**
   * Parses the location metadata from the xyz atom.
   *
   * @param xyzBox The {@link ParsableByteArray} positioned at the start of the xyz payload.
   * @param limit The exclusive end position of the xyz atom within {@code xyzBox}.
   * @return The parsed {@link Metadata}, or {@code null} if the atom is truncated or invalid.
   */
  @VisibleForTesting
  /* package */ static @Nullable Metadata parseXyz(ParsableByteArray xyzBox, int limit) {
    int endPosition = min(limit, xyzBox.limit());
    if (endPosition < xyzBox.getPosition() || endPosition - xyzBox.getPosition() < 4) {
      // Fewer bytes than 2 bytes length + 2 bytes language code.
      return null;
    }
    int length = xyzBox.readUnsignedShort();
    xyzBox.skipBytes(2); // language code.
    if (endPosition - xyzBox.getPosition() < length) {
      return null;
    }
    String location = xyzBox.readString(length);
    // The location string looks like "+35.1345-15.1020/" or "+37.7749-122.4194+15.0000/".
    Matcher matcher = XYZ_PATTERN.matcher(location);
    if (!matcher.matches()) {
      return null;
    }
    String latitudeString = castNonNull(matcher.group(1));
    String longitudeString = castNonNull(matcher.group(2));
    try {
      float latitude = Float.parseFloat(latitudeString);
      float longitude = Float.parseFloat(longitudeString);
      @Nullable String altitudeString = matcher.group(3);
      if (altitudeString != null) {
        float altitude = Float.parseFloat(altitudeString);
        return new Metadata(new Mp4LocationData(latitude, longitude, altitude));
      }
      return new Metadata(new Mp4LocationData(latitude, longitude));
    } catch (IllegalArgumentException exception) {
      // Invalid input (e.g. NumberFormatException or invalid latitude/longitude range).
      return null;
    }
  }

  /**
   * Parses the Nero chapters from the chpl atom.
   *
   * @param chplData The {@link ParsableByteArray} positioned at the start of the chpl payload.
   * @param limit The exclusive end position of the chpl atom within {@code chplData}.
   * @return The parsed {@link Metadata}, or {@code null} if the atom is truncated or contains no
   *     chapters.
   */
  @VisibleForTesting
  /* package */ static @Nullable Metadata parseChpl(ParsableByteArray chplData, int limit) {
    int endPosition = min(limit, chplData.limit());
    if (endPosition < chplData.getPosition() || endPosition - chplData.getPosition() < 9) {
      // Fewer bytes than 1 byte version + 3 bytes flags + 1 byte reserved + 4 bytes chapter count.
      return null;
    }
    chplData.skipBytes(5); // 1 byte version + 3 bytes flags + 1 byte reserved.
    int chapterCount = chplData.readInt();
    if (chapterCount <= 0 || chapterCount > (endPosition - chplData.getPosition()) / 9) {
      return null;
    }
    List<Metadata.Entry> chapters = new ArrayList<>();
    for (int i = 0; i < chapterCount; i++) {
      if (endPosition - chplData.getPosition() < 9) {
        // Fewer bytes than 8 bytes start time + 1 byte title length.
        return null;
      }
      long startTimeMs = chplData.readLong() / 10000; // Start time in 100-nanoseconds resolution
      if (startTimeMs < 0) {
        startTimeMs = C.TIME_UNSET;
      }
      int titleLength = chplData.readUnsignedByte();
      if (endPosition - chplData.getPosition() < titleLength) {
        return null;
      }
      String title = chplData.readString(titleLength);
      chapters.add(
          new Chapter.Builder()
              .setStartTimeMs(startTimeMs)
              .setTitle(new Label(null, title))
              .build());
    }
    return new Metadata(chapters);
  }

  /**
   * Parses a tkhd atom (defined in ISO/IEC 14496-12).
   *
   * @param tkhd Contents of the tkhd atom to be parsed.
   * @return An object containing the parsed data.
   */
  private static TkhdData parseTkhd(ParsableByteArray tkhd) {
    tkhd.setPosition(Mp4Box.HEADER_SIZE);
    int fullAtom = tkhd.readInt();
    int version = parseFullBoxVersion(fullAtom);

    tkhd.skipBytes(version == 0 ? 8 : 16);
    int trackId = tkhd.readInt();

    tkhd.skipBytes(4);
    boolean durationUnknown = true;
    int durationPosition = tkhd.getPosition();
    int durationByteCount = version == 0 ? 4 : 8;
    for (int i = 0; i < durationByteCount; i++) {
      if (tkhd.getData()[durationPosition + i] != -1) {
        durationUnknown = false;
        break;
      }
    }
    long duration;
    if (durationUnknown) {
      tkhd.skipBytes(durationByteCount);
      duration = C.TIME_UNSET;
    } else {
      duration = version == 0 ? tkhd.readUnsignedInt() : tkhd.readUnsignedLongToLong();
      if (duration == 0) {
        // 0 duration normally indicates that the file is fully fragmented (i.e. all of the media
        // samples are in fragments). Treat as unknown.
        duration = C.TIME_UNSET;
      }
    }

    tkhd.skipBytes(10);
    int alternateGroup = tkhd.readUnsignedShort();
    tkhd.skipBytes(4);
    int a00 = tkhd.readInt();
    int a01 = tkhd.readInt();
    tkhd.skipBytes(4);
    int a10 = tkhd.readInt();
    int a11 = tkhd.readInt();

    // Matrices which imply reflection are resolved to a correct rotation and a horizontal mirror.
    int rotationDegrees;
    int fixedOne = 65536;
    if (a00 == 0 && a01 == fixedOne && (a10 == -fixedOne || a10 == fixedOne) && a11 == 0) {
      rotationDegrees = 90;
    } else if (a00 == 0 && a01 == -fixedOne && (a10 == fixedOne || a10 == -fixedOne) && a11 == 0) {
      rotationDegrees = 270;
    } else if ((a00 == -fixedOne || a00 == fixedOne) && a01 == 0 && a10 == 0 && a11 == -fixedOne) {
      rotationDegrees = 180;
    } else {
      // Only 0, 90, 180 and 270 are supported. Treat anything else as 0.
      rotationDegrees = 0;
    }
    // skip remaining 4 matrix entries
    tkhd.skipBytes(16);
    // ignore fractional part of width and height
    int width = tkhd.readShort();
    tkhd.skipBytes(2);
    int height = tkhd.readShort();

    long determinant = (long) a00 * a11 - (long) a01 * a10;
    boolean mirrorHorizontal = determinant < 0;

    return new TkhdData(
        trackId, duration, alternateGroup, rotationDegrees, mirrorHorizontal, width, height);
  }

  /**
   * Parses a {@code TrackReferenceTypeBox} child of a {@code tref} box (defined in ISO/IEC 14496-12
   * section 8.3.3).
   *
   * @param trefTypeBox The leaf box containing the track reference type and referenced track IDs.
   * @return The parsed {@link Mp4TrackReferenceData}, or {@code null} if the box contains no track
   *     IDs.
   */
  @VisibleForTesting
  /* package */ static @Nullable Mp4TrackReferenceData parseTrackReference(LeafBox trefTypeBox) {
    ParsableByteArray data = trefTypeBox.data;
    data.setPosition(Mp4Box.HEADER_SIZE);
    ImmutableList.Builder<Integer> trackIds = new ImmutableList.Builder<>();
    while (data.bytesLeft() >= 4) {
      trackIds.add(data.readInt());
    }
    ImmutableList<Integer> referencedTrackIds = trackIds.build();
    if (referencedTrackIds.isEmpty()) {
      return null;
    }
    return new Mp4TrackReferenceData(trefTypeBox.type, referencedTrackIds);
  }

  /**
   * Parses an hdlr atom.
   *
   * @param hdlr The hdlr atom to decode.
   * @return The handler value.
   */
  private static int parseHdlr(ParsableByteArray hdlr) {
    hdlr.setPosition(Mp4Box.FULL_HEADER_SIZE + 4);
    return hdlr.readInt();
  }

  /** Returns the track type for a given handler value. */
  private static @C.TrackType int getTrackTypeForHdlr(int hdlr) {
    if (hdlr == TYPE_soun) {
      return C.TRACK_TYPE_AUDIO;
    } else if (hdlr == TYPE_vide) {
      return C.TRACK_TYPE_VIDEO;
    } else if (hdlr == TYPE_text
        || hdlr == TYPE_sbtl
        || hdlr == TYPE_subt
        || hdlr == TYPE_clcp
        || hdlr == TYPE_subp) {
      return C.TRACK_TYPE_TEXT;
    } else if (hdlr == TYPE_meta) {
      return C.TRACK_TYPE_METADATA;
    } else {
      return C.TRACK_TYPE_UNKNOWN;
    }
  }

  /**
   * Parses an mdhd atom (defined in ISO/IEC 14496-12).
   *
   * @param mdhd The mdhd atom to decode.
   * @return An {@link MdhdData} object containing the parsed data.
   */
  private static MdhdData parseMdhd(ParsableByteArray mdhd) {
    mdhd.setPosition(Mp4Box.HEADER_SIZE);
    int fullAtom = mdhd.readInt();
    int version = parseFullBoxVersion(fullAtom);
    mdhd.skipBytes(version == 0 ? 8 : 16);
    long timescale = mdhd.readUnsignedInt();
    boolean mediaDurationUnknown = true;
    int mediaDurationPosition = mdhd.getPosition();
    int mediaDurationByteCount = version == 0 ? 4 : 8;
    for (int i = 0; i < mediaDurationByteCount; i++) {
      if (mdhd.getData()[mediaDurationPosition + i] != -1) {
        mediaDurationUnknown = false;
        break;
      }
    }
    long mediaDurationUs;
    if (mediaDurationUnknown) {
      mdhd.skipBytes(mediaDurationByteCount);
      mediaDurationUs = C.TIME_UNSET;
    } else {
      long mediaDuration = version == 0 ? mdhd.readUnsignedInt() : mdhd.readUnsignedLongToLong();
      if (mediaDuration == 0) {
        // 0 duration normally indicates that the file is fully fragmented (i.e. all of the media
        // samples are in fragments). Treat as unknown.
        mediaDurationUs = C.TIME_UNSET;
      } else {
        mediaDurationUs = Util.scaleLargeTimestamp(mediaDuration, C.MICROS_PER_SECOND, timescale);
      }
    }

    String language = getLanguageFromCode(/* languageCode= */ mdhd.readUnsignedShort());
    return new MdhdData(timescale, mediaDurationUs, language);
  }

  private static @Nullable String getLanguageFromCode(int languageCode) {
    char[] chars = {
      (char) (((languageCode >> 10) & 0x1F) + 0x60),
      (char) (((languageCode >> 5) & 0x1F) + 0x60),
      (char) ((languageCode & 0x1F) + 0x60)
    };

    for (char c : chars) {
      if (c < 'a' || c > 'z') {
        return null;
      }
    }
    return new String(chars);
  }

  /**
   * Parses a stsd atom (defined in ISO/IEC 14496-12).
   *
   * @param stsd The stsd atom to decode.
   * @param tkhdData The track header data from the tkhd box.
   * @param language The language of the track, or {@code null} if unset.
   * @param drmInitData {@link DrmInitData} to be included in the format, or {@code null}.
   * @param isQuickTime True for QuickTime media. False otherwise.
   * @return An object containing the parsed data.
   */
  private static StsdData parseStsd(
      ParsableByteArray stsd,
      TkhdData tkhdData,
      @Nullable String language,
      @Nullable DrmInitData drmInitData,
      boolean isQuickTime)
      throws ParserException {
    ExtractorUtil.checkContainerInput(
        stsd.limit() >= Mp4Box.FULL_HEADER_SIZE + Integer.BYTES,
        "stsd box is too short: " + stsd.limit());
    stsd.setPosition(Mp4Box.FULL_HEADER_SIZE);
    int numberOfEntries = stsd.readInt();
    ExtractorUtil.checkContainerInput(
        numberOfEntries >= 0 && numberOfEntries <= stsd.bytesLeft() / Mp4Box.HEADER_SIZE,
        "Invalid stsd entryCount: " + numberOfEntries);
    StsdData out = new StsdData(numberOfEntries);
    for (int i = 0; i < numberOfEntries; i++) {
      int childStartPosition = stsd.getPosition();
      int childAtomSize = readChildAtomSize(stsd, stsd.limit());
      int childAtomType = stsd.readInt();
      if (childAtomType == Mp4Box.TYPE_avc1
          || childAtomType == Mp4Box.TYPE_avc3
          || childAtomType == Mp4Box.TYPE_encv
          || childAtomType == Mp4Box.TYPE_m1v_
          || childAtomType == Mp4Box.TYPE_mp4v
          || childAtomType == Mp4Box.TYPE_hvc1
          || childAtomType == Mp4Box.TYPE_hev1
          || childAtomType == Mp4Box.TYPE_vvc1
          || childAtomType == Mp4Box.TYPE_vvi1
          || childAtomType == Mp4Box.TYPE_s263
          || childAtomType == Mp4Box.TYPE_H263
          || childAtomType == Mp4Box.TYPE_h263
          || childAtomType == Mp4Box.TYPE_vp08
          || childAtomType == Mp4Box.TYPE_vp09
          || childAtomType == Mp4Box.TYPE_av01
          || childAtomType == Mp4Box.TYPE_dvav
          || childAtomType == Mp4Box.TYPE_dva1
          || childAtomType == Mp4Box.TYPE_dvhe
          || childAtomType == Mp4Box.TYPE_dvh1
          || childAtomType == Mp4Box.TYPE_apv1
          || childAtomType == Mp4Box.TYPE_dav1) {
        parseVideoSampleEntry(
            stsd,
            childAtomType,
            childStartPosition,
            childAtomSize,
            tkhdData,
            language,
            drmInitData,
            out,
            i);
      } else if (childAtomType == Mp4Box.TYPE_mp4a
          || childAtomType == Mp4Box.TYPE_enca
          || childAtomType == Mp4Box.TYPE_ac_3
          || childAtomType == Mp4Box.TYPE_ec_3
          || childAtomType == Mp4Box.TYPE_ac_4
          || childAtomType == Mp4Box.TYPE_mlpa
          || childAtomType == Mp4Box.TYPE_dtsc
          || childAtomType == Mp4Box.TYPE_dtse
          || childAtomType == Mp4Box.TYPE_dtsh
          || childAtomType == Mp4Box.TYPE_dtsl
          || childAtomType == Mp4Box.TYPE_dtsx
          || childAtomType == Mp4Box.TYPE_samr
          || childAtomType == Mp4Box.TYPE_sawb
          || childAtomType == Mp4Box.TYPE_lpcm
          || childAtomType == Mp4Box.TYPE_sowt
          || childAtomType == Mp4Box.TYPE_twos
          || childAtomType == Mp4Box.TYPE_in24
          || childAtomType == Mp4Box.TYPE_in32
          || childAtomType == Mp4Box.TYPE_fl32
          || childAtomType == Mp4Box.TYPE_fl64
          || childAtomType == Mp4Box.TYPE__mp2
          || childAtomType == Mp4Box.TYPE__mp3
          || childAtomType == Mp4Box.TYPE_mha1
          || childAtomType == Mp4Box.TYPE_mhm1
          || childAtomType == Mp4Box.TYPE_alac
          || childAtomType == Mp4Box.TYPE_alaw
          || childAtomType == Mp4Box.TYPE_ulaw
          || childAtomType == Mp4Box.TYPE_Opus
          || childAtomType == Mp4Box.TYPE_fLaC
          || childAtomType == Mp4Box.TYPE_iamf
          || childAtomType == Mp4Box.TYPE_ipcm
          || childAtomType == Mp4Box.TYPE_fpcm) {
        parseAudioSampleEntry(
            stsd,
            childAtomType,
            childStartPosition,
            childAtomSize,
            tkhdData.id,
            language,
            /* isQuickTime= */ isQuickTime || isQuickTimePcmAtom(childAtomType),
            drmInitData,
            out,
            i);
      } else if (childAtomType == Mp4Box.TYPE_TTML
          || childAtomType == Mp4Box.TYPE_tx3g
          || childAtomType == Mp4Box.TYPE_wvtt
          || childAtomType == Mp4Box.TYPE_stpp
          || childAtomType == Mp4Box.TYPE_c608
          || childAtomType == Mp4Box.TYPE_mp4s
          || childAtomType == TYPE_text) {
        parseTextSampleEntry(
            stsd, childAtomType, childStartPosition, childAtomSize, tkhdData, language, out);
      } else if (childAtomType == Mp4Box.TYPE_mett
          || childAtomType == Mp4Box.TYPE_it35
          || childAtomType == Mp4Box.TYPE_mebx) {
        parseMetaDataSampleEntry(
            stsd, childAtomType, childStartPosition, childAtomSize, tkhdData.id, out);
      } else if (childAtomType == Mp4Box.TYPE_camm) {
        out.format =
            new Format.Builder()
                .setId(tkhdData.id)
                .setSampleMimeType(MimeTypes.APPLICATION_CAMERA_MOTION)
                .build();
      }
      stsd.setPosition(childStartPosition + childAtomSize);
    }
    return out;
  }

  private static void parseTextSampleEntry(
      ParsableByteArray parent,
      int atomType,
      int position,
      int atomSize,
      TkhdData tkhdData,
      @Nullable String language,
      StsdData out)
      throws ParserException {
    int sampleDescriptionLength = atomSize - Mp4Box.HEADER_SIZE - StsdData.STSD_HEADER_SIZE;
    ExtractorUtil.checkContainerInput(
        sampleDescriptionLength >= 0, "Text sample entry atom is too short: " + atomSize);
    parent.setPosition(position + Mp4Box.HEADER_SIZE + StsdData.STSD_HEADER_SIZE);

    // Default values.
    @Nullable ImmutableList<byte[]> initializationData = null;
    long subsampleOffsetUs = Format.OFFSET_SAMPLE_RELATIVE;

    @Nullable String mimeType = null;
    if (atomType == Mp4Box.TYPE_TTML) {
      mimeType = MimeTypes.APPLICATION_TTML;
    } else if (atomType == Mp4Box.TYPE_tx3g) {
      mimeType = MimeTypes.APPLICATION_TX3G;
      byte[] sampleDescriptionData = new byte[sampleDescriptionLength];
      parent.readBytes(sampleDescriptionData, 0, sampleDescriptionLength);
      initializationData = ImmutableList.of(sampleDescriptionData);
    } else if (atomType == Mp4Box.TYPE_wvtt) {
      mimeType = MimeTypes.APPLICATION_MP4VTT;
    } else if (atomType == Mp4Box.TYPE_stpp) {
      mimeType = MimeTypes.APPLICATION_TTML;
      subsampleOffsetUs = 0; // Subsample timing is absolute.
    } else if (atomType == Mp4Box.TYPE_c608) {
      // Defined by the QuickTime File Format specification.
      mimeType = MimeTypes.APPLICATION_MP4CEA608;
      out.requiredSampleTransformation = Track.TRANSFORMATION_CEA608_CDAT;
    } else if (atomType == Mp4Box.TYPE_mp4s) {
      int pos = parent.getPosition();
      int childAtomSize = readChildAtomSize(parent, position + atomSize);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_esds) {
        EsdsData esds = parseEsdsFromParent(parent, pos, childAtomSize);
        if (esds.initializationData == null || esds.initializationData.length != 64) {
          return;
        }
        mimeType = MimeTypes.APPLICATION_VOBSUB;
        String idx = formatVobsubIdx(esds.initializationData, tkhdData.width, tkhdData.height);
        initializationData = ImmutableList.of(Util.getUtf8Bytes(idx));
      }
    } else if (atomType == TYPE_text) {
      // The TYPE_text track is a generic fallback text format. We assign a placeholder MIME type so
      // the track is not discarded. This preserves the track's sample table for downstream
      // extractors to use (e.g., for QuickTime chapters).
      mimeType = MimeTypes.TEXT_UNKNOWN;
    } else {
      // Never happens.
      throw new IllegalStateException();
    }

    if (mimeType != null) {
      out.format =
          new Format.Builder()
              .setId(tkhdData.id)
              .setSampleMimeType(mimeType)
              .setLanguage(language)
              .setSubsampleOffsetUs(subsampleOffsetUs)
              .setInitializationData(initializationData)
              .build();
    }
  }

  /**
   * Format {@link EsdsData#initializationData} as a VobSub IDX string for consumption by {@link
   * VobsubParser}.
   */
  private static String formatVobsubIdx(byte[] src, int width, int height) {
    checkState(src.length == 64);
    List<String> palette = new ArrayList<>(16);
    for (int i = 0; i < src.length - 3; i += 4) {
      int yuv = Ints.fromBytes(src[i], src[i + 1], src[i + 2], src[i + 3]);
      palette.add(String.format("%06x", vobsubYuvToRgb(yuv)));
    }
    return "size: " + width + "x" + height + "\npalette: " + Joiner.on(", ").join(palette) + "\n";
  }

  /**
   * Convert a VobSub YUV palette color (as stored in {@link EsdsData#initializationData}) to RGB
   * (as consumed by {@link VobsubParser}).
   *
   * <p>This uses conversion coefficients derived from BT.601.
   */
  private static int vobsubYuvToRgb(int yuv) {
    int y = (yuv >> 16) & 0xFF;
    int v = (yuv >> 8) & 0xFF;
    int u = yuv & 0xFF;

    int r = y + 14075 * (v - 128) / 10000;
    int g = y - 3455 * (u - 128) / 10000 - 7169 * (v - 128) / 10000;
    int b = y + 17790 * (u - 128) / 10000;

    return (Util.constrainValue(r, 0, 255) << 16)
        | (Util.constrainValue(g, 0, 255) << 8)
        | Util.constrainValue(b, 0, 255);
  }

  // hdrStaticInfo is allocated using allocate() in allocateHdrStaticInfo().
  @SuppressWarnings("ByteBufferBackingArray")
  private static void parseVideoSampleEntry(
      ParsableByteArray parent,
      int atomType,
      int position,
      int size,
      TkhdData tkhdData,
      @Nullable String language,
      @Nullable DrmInitData drmInitData,
      StsdData out,
      int entryIndex)
      throws ParserException {
    parent.setPosition(position + Mp4Box.HEADER_SIZE + StsdData.STSD_HEADER_SIZE);

    parent.skipBytes(16);
    int width = parent.readUnsignedShort();
    int height = parent.readUnsignedShort();
    boolean pixelWidthHeightRatioFromPasp = false;
    float pixelWidthHeightRatio = 1;
    // Set default luma and chroma bit depths to 8 as old codecs might not even signal them
    int bitdepthLuma = 8;
    int bitdepthChroma = 8;
    parent.skipBytes(50);

    int childPosition = parent.getPosition();
    if (atomType == Mp4Box.TYPE_encv) {
      @Nullable Pair<Integer, TrackEncryptionBox> sampleEntryEncryptionData =
          parseSampleEntryEncryptionData(parent, position, size);
      if (sampleEntryEncryptionData != null) {
        atomType = sampleEntryEncryptionData.first;
        drmInitData =
            drmInitData == null
                ? null
                : drmInitData.copyWithSchemeType(sampleEntryEncryptionData.second.schemeType);
        out.trackEncryptionBoxes[entryIndex] = sampleEntryEncryptionData.second;
      }
      parent.setPosition(childPosition);
    }
    // TODO: Uncomment when [Internal: b/63092960] is fixed.
    // else {
    //   drmInitData = null;
    // }

    @Nullable String mimeType = null;
    if (atomType == Mp4Box.TYPE_m1v_) {
      mimeType = MimeTypes.VIDEO_MPEG;
    } else if (atomType == Mp4Box.TYPE_H263) {
      mimeType = MimeTypes.VIDEO_H263;
    }

    @Nullable List<byte[]> initializationData = null;
    @Nullable String codecs = null;
    byte @Nullable [] projectionData = null;
    @C.StereoMode int stereoMode = Format.NO_VALUE;
    @Nullable EsdsData esdsData = null;
    @Nullable BtrtData btrtData = null;
    int maxNumReorderSamples = Format.NO_VALUE;
    int maxSubLayers = Format.NO_VALUE;
    NalUnitUtil.@Nullable H265VpsData vpsData = null;
    int decodedWidth = Format.NO_VALUE;
    int decodedHeight = Format.NO_VALUE;

    // HDR related metadata.
    @C.ColorSpace int colorSpace = Format.NO_VALUE;
    @C.ColorRange int colorRange = Format.NO_VALUE;
    @C.ColorTransfer int colorTransfer = Format.NO_VALUE;
    // The format of HDR static info is defined in CTA-861-G:2017, Table 45.
    @Nullable ByteBuffer hdrStaticInfo = null;
    @Nullable DolbyVisionConfig dolbyVisionConfig = null;

    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childStartPosition = parent.getPosition();
      int remainingBytes = position + size - childStartPosition;
      ExtractorUtil.checkContainerInput(
          remainingBytes >= Integer.BYTES,
          "Truncated child atom header (remaining bytes: " + remainingBytes + ")");
      int childAtomSize = parent.readInt();
      if (childAtomSize == 0 && parent.getPosition() - position == size) {
        // Handle optional terminating four zero bytes in MOV files.
        break;
      }
      validateChildAtomSize(childAtomSize, childStartPosition, position + size);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_avcC) {
        ExtractorUtil.checkContainerInput(mimeType == null, /* message= */ null);
        mimeType = MimeTypes.VIDEO_H264;
        parent.setPosition(childStartPosition + Mp4Box.HEADER_SIZE);
        AvcConfig avcConfig = AvcConfig.parse(parent);
        initializationData = avcConfig.initializationData;
        out.nalUnitLengthFieldLength = avcConfig.nalUnitLengthFieldLength;
        if (!pixelWidthHeightRatioFromPasp) {
          pixelWidthHeightRatio = avcConfig.pixelWidthHeightRatio;
        }
        codecs = avcConfig.codecs;
        maxNumReorderSamples = avcConfig.maxNumReorderFrames;
        colorSpace = avcConfig.colorSpace;
        colorRange = avcConfig.colorRange;
        colorTransfer = avcConfig.colorTransfer;
        bitdepthLuma = avcConfig.bitdepthLuma;
        bitdepthChroma = avcConfig.bitdepthChroma;
      } else if (childAtomType == Mp4Box.TYPE_hvcC) {
        ExtractorUtil.checkContainerInput(mimeType == null, /* message= */ null);
        mimeType = MimeTypes.VIDEO_H265;
        parent.setPosition(childStartPosition + Mp4Box.HEADER_SIZE);
        HevcConfig hevcConfig = HevcConfig.parse(parent);
        initializationData = hevcConfig.initializationData;
        out.nalUnitLengthFieldLength = hevcConfig.nalUnitLengthFieldLength;
        if (!pixelWidthHeightRatioFromPasp) {
          pixelWidthHeightRatio = hevcConfig.pixelWidthHeightRatio;
        }
        maxNumReorderSamples = hevcConfig.maxNumReorderPics;
        maxSubLayers = hevcConfig.maxSubLayers;
        codecs = hevcConfig.codecs;
        if (hevcConfig.stereoMode != Format.NO_VALUE) {
          // HEVCDecoderConfigurationRecord may include 3D reference displays information SEI.
          stereoMode = hevcConfig.stereoMode;
        }
        decodedWidth = hevcConfig.decodedWidth;
        decodedHeight = hevcConfig.decodedHeight;
        colorSpace = hevcConfig.colorSpace;
        colorRange = hevcConfig.colorRange;
        colorTransfer = hevcConfig.colorTransfer;
        bitdepthLuma = hevcConfig.bitdepthLuma;
        bitdepthChroma = hevcConfig.bitdepthChroma;
        vpsData = hevcConfig.vpsData;
      } else if (childAtomType == Mp4Box.TYPE_lhvC) {
        // The lhvC atom must follow the hvcC atom; so the media type must be already set.
        ExtractorUtil.checkContainerInput(
            MimeTypes.VIDEO_H265.equals(mimeType), "lhvC must follow hvcC atom");
        ExtractorUtil.checkContainerInput(
            vpsData != null && vpsData.layerInfos.size() >= 2, "must have at least two layers");

        parent.setPosition(childStartPosition + Mp4Box.HEADER_SIZE);
        HevcConfig lhevcConfig = HevcConfig.parseLayered(parent, checkNotNull(vpsData));
        ExtractorUtil.checkContainerInput(
            out.nalUnitLengthFieldLength == lhevcConfig.nalUnitLengthFieldLength,
            "nalUnitLengthFieldLength must be same for both hvcC and lhvC atoms");

        // Only stereo MV-HEVC is currently supported, for which both views must have the same below
        // configuration values.
        if (lhevcConfig.colorSpace != Format.NO_VALUE) {
          ExtractorUtil.checkContainerInput(
              colorSpace == lhevcConfig.colorSpace, "colorSpace must be the same for both views");
        }
        if (lhevcConfig.colorRange != Format.NO_VALUE) {
          ExtractorUtil.checkContainerInput(
              colorRange == lhevcConfig.colorRange, "colorRange must be the same for both views");
        }
        if (lhevcConfig.colorTransfer != Format.NO_VALUE) {
          ExtractorUtil.checkContainerInput(
              colorTransfer == lhevcConfig.colorTransfer,
              "colorTransfer must be the same for both views");
        }
        ExtractorUtil.checkContainerInput(
            bitdepthLuma == lhevcConfig.bitdepthLuma,
            "bitdepthLuma must be the same for both views");
        ExtractorUtil.checkContainerInput(
            bitdepthChroma == lhevcConfig.bitdepthChroma,
            "bitdepthChroma must be the same for both views");

        mimeType = MimeTypes.VIDEO_MV_HEVC;
        if (initializationData != null) {
          initializationData =
              ImmutableList.<byte[]>builder()
                  .addAll(initializationData)
                  .addAll(lhevcConfig.initializationData)
                  .build();
        } else {
          ExtractorUtil.checkContainerInput(
              false, "initializationData must be already set from hvcC atom");
        }
        codecs = lhevcConfig.codecs;
      } else if (childAtomType == Mp4Box.TYPE_vvcC) {
        ExtractorUtil.checkContainerInput(mimeType == null, /* message= */ null);
        mimeType = MimeTypes.VIDEO_H266;
        parent.setPosition(childStartPosition + Mp4Box.HEADER_SIZE);
        VvcConfig vvcConfig = VvcConfig.parse(parent);
        initializationData = vvcConfig.initializationData;
        out.nalUnitLengthFieldLength = vvcConfig.nalUnitLengthFieldLength;
        codecs = vvcConfig.codecs;
        bitdepthLuma = vvcConfig.bitdepthLuma;
        bitdepthChroma = vvcConfig.bitdepthLuma;
        // The VVC specification (ITU-T H.266, Annex A) allows a maximum of 16 pictures for
        // reordering in the decoded picture buffer. Using 16 as a safe default avoids the need to
        // parse the SPS bitstream for the exact value.
        maxNumReorderSamples = 16;
      } else if (childAtomType == Mp4Box.TYPE_vexu) {
        VexuData vexuData = parseVideoExtendedUsageBox(parent, childStartPosition, childAtomSize);
        if (vexuData != null && vexuData.eyesData != null) {
          if (vpsData != null && vpsData.layerInfos.size() >= 2) {
            // This is MV-HEVC case, so both eye views should be marked as available.
            ExtractorUtil.checkContainerInput(
                vexuData.hasBothEyeViews(), "both eye views must be marked as available");
            // Based on subsection 1.4.3 of Apple’s proposed ISOBMFF extensions for stereo video
            // (https://developer.apple.com/av-foundation/Stereo-Video-ISOBMFF-Extensions.pdf):
            // "For multiview coding, there is no implied ordering and the eye_views_reversed field
            // should be set to 0".
            ExtractorUtil.checkContainerInput(
                !vexuData.eyesData.striData.eyeViewsReversed,
                "for MV-HEVC, eye_views_reversed must be set to false");
          } else if (stereoMode == Format.NO_VALUE) {
            stereoMode =
                vexuData.eyesData.striData.eyeViewsReversed
                    ? C.STEREO_MODE_INTERLEAVED_RIGHT_PRIMARY
                    : C.STEREO_MODE_INTERLEAVED_LEFT_PRIMARY;
          }
        }
      } else if (childAtomType == Mp4Box.TYPE_dvcC
          || childAtomType == Mp4Box.TYPE_dvvC
          || childAtomType == Mp4Box.TYPE_dvwC) {
        dolbyVisionConfig = DolbyVisionConfig.parse(parent);
      } else if (childAtomType == Mp4Box.TYPE_vpcC) {
        ExtractorUtil.checkContainerInput(mimeType == null, /* message= */ null);
        mimeType = (atomType == Mp4Box.TYPE_vp08) ? MimeTypes.VIDEO_VP8 : MimeTypes.VIDEO_VP9;
        parent.setPosition(childStartPosition + Mp4Box.FULL_HEADER_SIZE);
        // See vpcC atom syntax: https://www.webmproject.org/vp9/mp4/#syntax_1
        byte profile = parent.readByte();
        byte level = parent.readByte();
        int byte3 = parent.readUnsignedByte();
        bitdepthLuma = byte3 >> 4;
        bitdepthChroma = bitdepthLuma;
        byte chromaSubsampling = (byte) ((byte3 >> 1) & 0b111);
        if (mimeType.equals(MimeTypes.VIDEO_VP9)) {
          // CSD should be in CodecPrivate format according to VP9 Codec spec.
          initializationData =
              CodecSpecificDataUtil.buildVp9CodecPrivateInitializationData(
                  profile, level, (byte) bitdepthLuma, chromaSubsampling);
        }
        boolean fullRangeFlag = (byte3 & 0b1) != 0;
        int colorPrimaries = parent.readUnsignedByte();
        int transferCharacteristics = parent.readUnsignedByte();
        colorSpace = ColorInfo.isoColorPrimariesToColorSpace(colorPrimaries);
        colorRange = fullRangeFlag ? C.COLOR_RANGE_FULL : C.COLOR_RANGE_LIMITED;
        colorTransfer =
            ColorInfo.isoTransferCharacteristicsToColorTransfer(transferCharacteristics);
      } else if (childAtomType == Mp4Box.TYPE_av1C) {
        mimeType = MimeTypes.VIDEO_AV1;

        int childAtomBodySize = childAtomSize - Mp4Box.HEADER_SIZE;
        byte[] initializationDataChunk = new byte[childAtomBodySize];
        parent.readBytes(initializationDataChunk, /* offset= */ 0, childAtomBodySize);

        initializationData = ImmutableList.of(initializationDataChunk);
        Av1Config av1Config = Av1Config.parse(initializationDataChunk);
        if (av1Config != null) {
          bitdepthLuma = av1Config.bitdepth;
          bitdepthChroma = av1Config.bitdepth;
          colorSpace = av1Config.colorSpace;
          colorRange = av1Config.colorRange;
          colorTransfer = av1Config.colorTransfer;
          codecs = av1Config.codecs;
        }
      } else if (childAtomType == Mp4Box.TYPE_clli) {
        if (hdrStaticInfo == null) {
          hdrStaticInfo = allocateHdrStaticInfo();
        }
        // The contents of the clli box occupy the last 4 bytes of the HDR static info array. Note
        // that each field is read in big endian and written in little endian.
        hdrStaticInfo.position(21);
        hdrStaticInfo.putShort(parent.readShort()); // max_content_light_level.
        hdrStaticInfo.putShort(parent.readShort()); // max_pic_average_light_level.
      } else if (childAtomType == Mp4Box.TYPE_mdcv) {
        if (hdrStaticInfo == null) {
          hdrStaticInfo = allocateHdrStaticInfo();
        }
        // The contents of the mdcv box occupy 20 bytes after the first byte of the HDR static info
        // array. Note that each field is read in big endian and written in little endian.
        short displayPrimariesGX = parent.readShort();
        short displayPrimariesGY = parent.readShort();
        short displayPrimariesBX = parent.readShort();
        short displayPrimariesBY = parent.readShort();
        short displayPrimariesRX = parent.readShort();
        short displayPrimariesRY = parent.readShort();
        short whitePointX = parent.readShort();
        short whitePointY = parent.readShort();
        long maxDisplayMasteringLuminance = parent.readUnsignedInt();
        long minDisplayMasteringLuminance = parent.readUnsignedInt();

        hdrStaticInfo.position(1);
        hdrStaticInfo.putShort(displayPrimariesRX);
        hdrStaticInfo.putShort(displayPrimariesRY);
        hdrStaticInfo.putShort(displayPrimariesGX);
        hdrStaticInfo.putShort(displayPrimariesGY);
        hdrStaticInfo.putShort(displayPrimariesBX);
        hdrStaticInfo.putShort(displayPrimariesBY);
        hdrStaticInfo.putShort(whitePointX);
        hdrStaticInfo.putShort(whitePointY);
        hdrStaticInfo.putShort((short) (maxDisplayMasteringLuminance / 10000));
        hdrStaticInfo.putShort((short) (minDisplayMasteringLuminance / 10000));
      } else if (childAtomType == Mp4Box.TYPE_d263) {
        ExtractorUtil.checkContainerInput(mimeType == null, /* message= */ null);
        mimeType = MimeTypes.VIDEO_H263;
        // 3GPP TS 26.244 section 6.8: d263 body starts with vendor (4 bytes),
        // decoder_version (1 byte), H263_Level (1 byte), and H263_Profile (1 byte).
        if (childAtomSize >= Mp4Box.HEADER_SIZE + 7) {
          parent.skipBytes(5);
          int level = parent.readUnsignedByte();
          int profile = parent.readUnsignedByte();
          codecs = CodecSpecificDataUtil.buildH263CodecString(profile, level);
        }
      } else if (childAtomType == Mp4Box.TYPE_esds) {
        ExtractorUtil.checkContainerInput(mimeType == null, /* message= */ null);
        esdsData = parseEsdsFromParent(parent, childStartPosition, childAtomSize);
        mimeType = esdsData.mimeType;
        byte @Nullable [] initializationDataBytes = esdsData.initializationData;
        if (initializationDataBytes != null) {
          initializationData = ImmutableList.of(initializationDataBytes);
        }
      } else if (childAtomType == Mp4Box.TYPE_btrt) {
        btrtData = parseBtrtFromParent(parent, childStartPosition);
      } else if (childAtomType == Mp4Box.TYPE_pasp) {
        pixelWidthHeightRatio = parsePaspFromParent(parent, childStartPosition);
        pixelWidthHeightRatioFromPasp = true;
      } else if (childAtomType == Mp4Box.TYPE_sv3d) {
        projectionData = parseProjFromParent(parent, childStartPosition, childAtomSize);
      } else if (childAtomType == Mp4Box.TYPE_st3d) {
        int version = parent.readUnsignedByte();
        parent.skipBytes(3); // Flags.
        if (version == 0) {
          int layout = parent.readUnsignedByte();
          switch (layout) {
            case 0:
              stereoMode = C.STEREO_MODE_MONO;
              break;
            case 1:
              stereoMode = C.STEREO_MODE_TOP_BOTTOM;
              break;
            case 2:
              stereoMode = C.STEREO_MODE_LEFT_RIGHT;
              break;
            case 3:
              stereoMode = C.STEREO_MODE_STEREO_MESH;
              break;
            default:
              break;
          }
        }
      } else if (childAtomType == Mp4Box.TYPE_apvC) {
        mimeType = MimeTypes.VIDEO_APV;

        int childAtomBodySize = childAtomSize - Mp4Box.FULL_HEADER_SIZE;
        ExtractorUtil.checkContainerInput(
            childAtomBodySize >= 0, "apvC box is too short: " + childAtomSize);
        byte[] initializationDataChunk = new byte[childAtomBodySize];
        parent.setPosition(childStartPosition + Mp4Box.FULL_HEADER_SIZE); // Skip version and flags.
        parent.readBytes(initializationDataChunk, /* offset= */ 0, childAtomBodySize);
        codecs = CodecSpecificDataUtil.buildApvCodecString(initializationDataChunk);
        initializationData = ImmutableList.of(initializationDataChunk);

        ColorInfo colorInfo = parseApvc(new ParsableByteArray(initializationDataChunk));

        bitdepthLuma = colorInfo.lumaBitdepth;
        bitdepthChroma = colorInfo.chromaBitdepth;
        colorSpace = colorInfo.colorSpace;
        colorRange = colorInfo.colorRange;
        colorTransfer = colorInfo.colorTransfer;
      } else if (childAtomType == Mp4Box.TYPE_colr) {
        // Only modify these values if 'colorSpace' and 'colorTransfer' have not been previously
        // established by the bitstream. The absence of color descriptors ('colorSpace' and
        // 'colorTransfer') does not necessarily mean that 'colorRange' has default values, hence it
        // is not being verified here.
        // If 'Atom.TYPE_avcC', 'Atom.TYPE_hvcC', 'Atom.TYPE_vpcC' or 'Atom.TYPE_av1c' is available,
        // they will take precedence and overwrite any existing values.
        if (colorSpace == Format.NO_VALUE && colorTransfer == Format.NO_VALUE) {
          int colorType = parent.readInt();
          if (colorType == TYPE_nclx || colorType == TYPE_nclc) {
            // For more info on syntax, see Section 8.5.2.2 in ISO/IEC 14496-12:2012(E) and
            // https://developer.apple.com/library/archive/documentation/QuickTime/QTFF/QTFFChap3/qtff3.html.
            int colorPrimaries = parent.readUnsignedShort();
            int transferCharacteristics = parent.readUnsignedShort();
            parent.skipBytes(2); // matrix_coefficients.

            // Only try and read full_range_flag if the box is long enough. It should be present in
            // all colr boxes with type=nclx (Section 8.5.2.2 in ISO/IEC 14496-12:2012(E)) but some
            // device cameras record videos with type=nclx without this final flag (and therefore
            // size=18): https://github.com/google/ExoPlayer/issues/9332
            boolean fullRangeFlag =
                childAtomSize == 19 && (parent.readUnsignedByte() & 0b10000000) != 0;
            colorSpace = ColorInfo.isoColorPrimariesToColorSpace(colorPrimaries);
            colorRange = fullRangeFlag ? C.COLOR_RANGE_FULL : C.COLOR_RANGE_LIMITED;
            colorTransfer =
                ColorInfo.isoTransferCharacteristicsToColorTransfer(transferCharacteristics);
          } else {
            Log.w(TAG, "Unsupported color type: " + Mp4Box.getBoxTypeString(colorType));
          }
        }
      }
      childPosition += childAtomSize;
    }

    if (dolbyVisionConfig != null) {
      mimeType = MimeTypes.VIDEO_DOLBY_VISION;
      codecs = dolbyVisionConfig.codecs;
    }

    // If the media type was not recognized, ignore the track.
    if (mimeType == null) {
      return;
    }

    Format.Builder formatBuilder =
        new Format.Builder()
            .setId(tkhdData.id)
            .setSampleMimeType(mimeType)
            .setCodecs(codecs)
            .setWidth(width)
            .setHeight(height)
            .setDecodedWidth(decodedWidth)
            .setDecodedHeight(decodedHeight)
            .setPixelWidthHeightRatio(pixelWidthHeightRatio)
            .setRotationDegrees(tkhdData.rotationDegrees)
            .setMirrorHorizontal(tkhdData.mirrorHorizontal)
            .setProjectionData(projectionData)
            .setStereoMode(stereoMode)
            .setInitializationData(initializationData)
            .setMaxNumReorderSamples(maxNumReorderSamples)
            .setMaxSubLayers(maxSubLayers)
            .setDrmInitData(drmInitData)
            .setLanguage(language)
            // Note that if either mdcv or clli are missing, we leave the corresponding HDR static
            // metadata bytes with value zero. See [Internal ref: b/194535665].
            .setColorInfo(
                new ColorInfo.Builder()
                    .setColorSpace(colorSpace)
                    .setColorRange(colorRange)
                    .setColorTransfer(colorTransfer)
                    .setHdrStaticInfo(hdrStaticInfo != null ? hdrStaticInfo.array() : null)
                    .setLumaBitdepth(bitdepthLuma)
                    .setChromaBitdepth(bitdepthChroma)
                    .build());

    // Prefer btrtData over esdsData for video track.
    if (btrtData != null) {
      formatBuilder
          .setAverageBitrate(Ints.saturatedCast(btrtData.avgBitrate))
          .setPeakBitrate(Ints.saturatedCast(btrtData.maxBitrate));
    } else if (esdsData != null) {
      formatBuilder
          .setAverageBitrate(Ints.saturatedCast(esdsData.bitrate))
          .setPeakBitrate(Ints.saturatedCast(esdsData.peakBitrate));
    }

    out.format = formatBuilder.build();
  }

  /**
   * Parses the apvC configuration record and returns a {@link ColorInfo} from its data.
   *
   * <p>See apvC configuration record syntax from the <a
   * href="https://github.com/openapv/openapv/blob/main/readme/apv_isobmff.md#syntax-1">spec</a>.
   *
   * <p>The sections referenced in the method are from this spec.
   *
   * @param data The apvC atom data.
   * @return {@link ColorInfo} parsed from the apvC data.
   */
  private static ColorInfo parseApvc(ParsableByteArray data) {
    ColorInfo.Builder colorInfo = new ColorInfo.Builder();
    ParsableBitArray bitArray = new ParsableBitArray(data.getData());
    bitArray.setPosition(data.getPosition() * 8); // Convert byte to bit position.
    // See APVDecoderConfigurationRecord syntax.
    bitArray.skipBytes(1); // configurationVersion
    int numConfigurationEntries = bitArray.readBits(8); // number_of_configuration_entry
    for (int i = 0; i < numConfigurationEntries; i++) {
      bitArray.skipBytes(1); // pbu_type
      int numberOfFrameInfo = bitArray.readBits(8);
      for (int j = 0; j < numberOfFrameInfo; j++) {
        bitArray.skipBits(6); // reserved_zero_6bits
        boolean isColorDescriptionPresent =
            bitArray.readBit(); // color_description_present_flag_info
        bitArray.skipBit(); // capture_time_distance_ignored
        // Skip profile_idc (1 byte), level_idc (1 byte), band_idc (1 byte), frame_width (4 bytes),
        // frame_height (4 bytes).
        bitArray.skipBytes(11);
        bitArray.skipBits(4); // chroma_format_idc (4 bits)
        int bitDepth = bitArray.readBits(4) + 8; // bit_depth_minus8 + 8
        colorInfo.setLumaBitdepth(bitDepth);
        colorInfo.setChromaBitdepth(bitDepth);
        bitArray.skipBytes(1); // capture_time_distance
        if (isColorDescriptionPresent) {
          int colorPrimaries = bitArray.readBits(8); // color_primaries
          int transferCharacteristics = bitArray.readBits(8); // transfer_characteristics
          bitArray.skipBytes(1); // matrix_coefficients
          boolean fullRangeFlag = bitArray.readBit(); // full_range_flag
          colorInfo
              .setColorSpace(ColorInfo.isoColorPrimariesToColorSpace(colorPrimaries))
              .setColorRange(fullRangeFlag ? C.COLOR_RANGE_FULL : C.COLOR_RANGE_LIMITED)
              .setColorTransfer(
                  ColorInfo.isoTransferCharacteristicsToColorTransfer(transferCharacteristics));
        }
      }
    }
    return colorInfo.build();
  }

  private static ByteBuffer allocateHdrStaticInfo() {
    // For HDR static info, Android decoders expect a 25-byte array. The first byte is zero to
    // represent Static Metadata Type 1, as per CTA-861-G:2017, Table 44. The following 24 bytes
    // follow CTA-861-G:2017, Table 45.
    return ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN);
  }

  private static void parseMetaDataSampleEntry(
      ParsableByteArray parent, int atomType, int position, int size, int trackId, StsdData out)
      throws ParserException {
    parent.setPosition(position + Mp4Box.HEADER_SIZE + StsdData.STSD_HEADER_SIZE);
    if (atomType == Mp4Box.TYPE_mett) {
      parent.readNullTerminatedString(); // Skip optional content_encoding
      @Nullable String mimeType = parent.readNullTerminatedString();
      if (mimeType != null) {
        out.format = new Format.Builder().setId(trackId).setSampleMimeType(mimeType).build();
      }
    } else if (atomType == Mp4Box.TYPE_it35) {
      int identifierLength = parent.readUnsignedByte();
      byte[] identifier = new byte[identifierLength];
      parent.readBytes(identifier, 0, identifierLength);
      out.format =
          new Format.Builder()
              .setId(trackId)
              .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
              .setInitializationData(ImmutableList.of(identifier))
              .build();
    } else if (atomType == Mp4Box.TYPE_mebx) {
      int childStartPosition = parent.getPosition();
      int keysPosition = findBoxPosition(parent, Mp4Box.TYPE_keys, position, size);
      if (keysPosition != C.INDEX_UNSET) {
        parent.setPosition(keysPosition);
        int keysAtomSize = parent.readInt();
        int keysAtomBodySize = keysAtomSize - Mp4Box.HEADER_SIZE;
        parent.skipBytes(4); // Skip "keys" box type.
        if (keysAtomBodySize > 0) {
          byte[] keysPayload = new byte[keysAtomBodySize];
          parent.readBytes(keysPayload, /* offset= */ 0, keysAtomBodySize);
          Format.Builder formatBuilder =
              new Format.Builder()
                  .setId(trackId)
                  .setSampleMimeType(MimeTypes.APPLICATION_MEBX)
                  .setInitializationData(ImmutableList.of(keysPayload));
          parent.setPosition(childStartPosition);
          int btrtPosition = findBoxPosition(parent, Mp4Box.TYPE_btrt, position, size);
          if (btrtPosition != C.INDEX_UNSET) {
            BtrtData btrtData = parseBtrtFromParent(parent, btrtPosition);
            formatBuilder
                .setAverageBitrate(Ints.saturatedCast(btrtData.avgBitrate))
                .setPeakBitrate(Ints.saturatedCast(btrtData.maxBitrate));
          }
          out.format = formatBuilder.build();
        }
      }
    }
  }

  /**
   * Converts an {@link MimeTypes#APPLICATION_MEBX} track to an {@link
   * MimeTypes#APPLICATION_ITUT_T35} track with {@link Track#TRANSFORMATION_MEBX_UNBOX} if its
   * {@code keys} box contains an {@code it35} key entry ({@code key_namespace == 'me4c'} and {@code
   * key_value == 'it35'} with a {@code setu} setup box), or returns {@code null} to drop the {@code
   * mebx} track if no valid {@code it35} key entry with setup configuration is present.
   *
   * <p>See ISO/IEC 14496-12:2024 section 12.8.4.
   *
   * <p>Non-{@code mebx} tracks are returned unchanged.
   */
  /* package */ static @Nullable Track maybeConvertMebxTrackToIt35(Track track) {
    if (!Objects.equals(track.format.sampleMimeType, MimeTypes.APPLICATION_MEBX)) {
      return track;
    }
    if (track.format.initializationData.isEmpty()) {
      return null;
    }
    ParsableByteArray data = new ParsableByteArray(track.format.initializationData.get(0));
    int matchedKeyId = C.INDEX_UNSET;
    byte @Nullable [] matchedIdentifier = null;
    // Each entry in 'keys' is a MetadataKeyBox: [size (4B)][local_key_id (4B)][child boxes...].
    while (data.bytesLeft() >= Mp4Box.HEADER_SIZE) {
      int keyBoxStart = data.getPosition();
      int keyBoxSize = data.readInt();
      int localKeyId = data.readInt();
      if (keyBoxSize < Mp4Box.HEADER_SIZE || keyBoxSize - Mp4Box.HEADER_SIZE > data.bytesLeft()) {
        break;
      }
      int keyBoxEnd = keyBoxStart + keyBoxSize;
      boolean hasIt35Keyd = false;
      byte @Nullable [] setuIdentifier = null;
      while (data.getPosition() + Mp4Box.HEADER_SIZE <= keyBoxEnd) {
        int childStart = data.getPosition();
        int childSize = data.readInt();
        int childType = data.readInt();
        if (childSize < Mp4Box.HEADER_SIZE || childSize > keyBoxEnd - childStart) {
          break;
        }
        if (childType == Mp4Box.TYPE_keyd && childSize >= Mp4Box.HEADER_SIZE + 4) {
          int keyNamespace = data.readInt();
          // For the 'me4c' namespace (Metadata sample entry four-character-code), key_value is a
          // 4-byte sample entry fourCC.
          if (keyNamespace == TYPE_me4c
              && childSize == Mp4Box.HEADER_SIZE + 8
              && data.readInt() == Mp4Box.TYPE_it35) {
            hasIt35Keyd = true;
          }
        } else if (childType == Mp4Box.TYPE_setu && childSize >= Mp4Box.HEADER_SIZE + 1) {
          // For an 'it35' key, the 'setu' box begins with the same [identifier_length (1B)]
          // [identifier] payload as an 'it35' sample entry (and may be followed by trailing boxes
          // such as 'hrsd').
          int identifierLength = data.readUnsignedByte();
          if (childSize - (Mp4Box.HEADER_SIZE + 1) >= identifierLength) {
            setuIdentifier = new byte[identifierLength];
            data.readBytes(setuIdentifier, /* offset= */ 0, identifierLength);
          }
        }
        data.setPosition(childStart + childSize);
      }
      if (hasIt35Keyd && setuIdentifier != null) {
        boolean isHagc =
            CodecSpecificDataUtil.isHagcMetadata(setuIdentifier, setuIdentifier.length);
        if (matchedIdentifier == null || isHagc) {
          matchedKeyId = localKeyId;
          matchedIdentifier = setuIdentifier;
          if (isHagc) {
            break;
          }
        }
      }
      data.setPosition(keyBoxEnd);
    }
    if (matchedIdentifier == null) {
      return null;
    }
    Format it35Format =
        track
            .format
            .buildUpon()
            .setSampleMimeType(MimeTypes.APPLICATION_ITUT_T35)
            .setInitializationData(ImmutableList.of(matchedIdentifier))
            .build();
    return track
        .buildUpon()
        .setFormat(it35Format)
        .setSampleTransformation(Track.TRANSFORMATION_MEBX_UNBOX)
        .setMebxKeyId(matchedKeyId)
        .build();
  }

  /**
   * Positions {@code sampleData} at the payload of the first box whose 4-byte type equals {@code
   * targetKeyId} and sets its limit to the end of that box payload, or returns {@code false} if no
   * matching box is present or a box header is malformed.
   *
   * <p>See ISO/IEC 14496-12:2024 section 12.8.4.
   */
  /* package */ static boolean positionAtMebxBoxPayload(
      ParsableByteArray sampleData, int targetKeyId) {
    while (sampleData.bytesLeft() >= Mp4Box.HEADER_SIZE) {
      int boxStart = sampleData.getPosition();
      int boxSize = sampleData.readInt();
      int boxType = sampleData.readInt();
      int payloadSize = boxSize - Mp4Box.HEADER_SIZE;
      if (payloadSize < 0 || payloadSize > sampleData.bytesLeft()) {
        return false;
      }
      if (boxType == targetKeyId) {
        sampleData.setLimit(boxStart + boxSize);
        return true;
      }
      sampleData.skipBytes(payloadSize);
    }
    return false;
  }

  /**
   * Parses the edts atom (defined in ISO/IEC 14496-12 subsection 8.6.5).
   *
   * @param edtsAtom edts (edit box) atom to decode.
   * @return Pair of edit list durations and edit list media times, or {@code null} if they are not
   *     present.
   */
  private static @Nullable Pair<ImmutableLongArray, ImmutableLongArray> parseEdts(
      Mp4Box.ContainerBox edtsAtom) throws ParserException {
    @Nullable LeafBox elstAtom = edtsAtom.getLeafBoxOfType(Mp4Box.TYPE_elst);
    if (elstAtom == null) {
      return null;
    }
    ParsableByteArray elstData = elstAtom.data;
    ExtractorUtil.checkContainerInput(
        elstData.limit() >= Mp4Box.FULL_HEADER_SIZE + Integer.BYTES,
        "elst box is too short: " + elstData.limit());
    elstData.setPosition(Mp4Box.HEADER_SIZE);
    int fullAtom = elstData.readInt();
    int version = parseFullBoxVersion(fullAtom);
    int entryCount = elstData.readInt();
    // Version 1: duration (8) + mediaTime (8) + rate (4). Version 0: 4 + 4 + 4.
    int entrySize = version == 1 ? 20 : 12;
    ExtractorUtil.checkContainerInput(
        entryCount >= 0 && entryCount <= elstData.bytesLeft() / entrySize,
        "Invalid elst entryCount: " + entryCount);
    ImmutableLongArray.Builder editListDurations = ImmutableLongArray.builder(entryCount);
    ImmutableLongArray.Builder editListMediaTimes = ImmutableLongArray.builder(entryCount);
    for (int i = 0; i < entryCount; i++) {
      editListDurations.add(
          version == 1 ? elstData.readUnsignedLongToLong() : elstData.readUnsignedInt());
      editListMediaTimes.add(version == 1 ? elstData.readLong() : elstData.readInt());
      int mediaRateInteger = elstData.readShort();
      if (mediaRateInteger != 1) {
        // The extractor does not handle dwell edits (mediaRateInteger == 0).
        throw new IllegalArgumentException("Unsupported media rate.");
      }
      elstData.skipBytes(2);
    }
    return Pair.create(editListDurations.build(), editListMediaTimes.build());
  }

  private static float parsePaspFromParent(ParsableByteArray parent, int position) {
    parent.setPosition(position + Mp4Box.HEADER_SIZE);
    int hSpacing = parent.readUnsignedIntToInt();
    int vSpacing = parent.readUnsignedIntToInt();
    return (float) hSpacing / vSpacing;
  }

  private static void parseAudioSampleEntry(
      ParsableByteArray parent,
      int atomType,
      int position,
      int size,
      int trackId,
      @Nullable String language,
      boolean isQuickTime,
      @Nullable DrmInitData drmInitData,
      StsdData out,
      int entryIndex)
      throws ParserException {
    parent.setPosition(position + Mp4Box.HEADER_SIZE + StsdData.STSD_HEADER_SIZE);

    int quickTimeSoundDescriptionVersion = 0;
    if (isQuickTime) {
      quickTimeSoundDescriptionVersion = parent.readUnsignedShort();
      parent.skipBytes(6);
    } else {
      parent.skipBytes(8);
    }

    int channelCount;
    int sampleRate;
    int sampleRateMlp = 0;
    @C.PcmEncoding int pcmEncoding = Format.NO_VALUE;
    @Nullable String codecs = null;
    @Nullable EsdsData esdsData = null;
    @Nullable BtrtData btrtData = null;

    if (quickTimeSoundDescriptionVersion == 0 || quickTimeSoundDescriptionVersion == 1) {
      channelCount = parent.readUnsignedShort();
      parent.skipBytes(6); // sampleSize, compressionId, packetSize.

      sampleRate = parent.readUnsignedFixedPoint1616();
      // The sample rate has been redefined as a 32-bit value for Dolby TrueHD (MLP) streams.
      parent.setPosition(parent.getPosition() - 4);
      sampleRateMlp = parent.readInt();

      if (quickTimeSoundDescriptionVersion == 1) {
        parent.skipBytes(16);
      }
    } else if (quickTimeSoundDescriptionVersion == 2) {
      parent.skipBytes(16); // always[3,16,Minus2,0,65536], sizeOfStructOnly

      sampleRate = (int) Math.round(parent.readDouble());
      channelCount = parent.readUnsignedIntToInt();

      parent.skipBytes(4); // always7F000000
      int bitsPerSample = parent.readUnsignedIntToInt();
      int formatSpecificFlags = parent.readUnsignedIntToInt();
      boolean isFloat = (formatSpecificFlags & 1) != 0;
      boolean isBigEndian = (formatSpecificFlags & (1 << 1)) != 0;
      pcmEncoding =
          isFloat
              ? Util.getFloatPcmEncoding(bitsPerSample, isBigEndian ? BIG_ENDIAN : LITTLE_ENDIAN)
              : Util.getPcmEncoding(bitsPerSample, isBigEndian ? BIG_ENDIAN : LITTLE_ENDIAN);
      if (pcmEncoding == C.ENCODING_INVALID) {
        pcmEncoding = Format.NO_VALUE;
      }
      parent.skipBytes(8); // constBytesPerAudioPacket, constLPCMFramesPerAudioPacket
    } else {
      // Unsupported version.
      return;
    }

    if (atomType == Mp4Box.TYPE_iamf) {
      // As per the IAMF spec (https://aomediacodec.github.io/iamf/#iasampleentry-section),
      // channelCount and sampleRate SHALL be set to 0 and ignored. We ignore it by using
      // Format.NO_VALUE instead of 0.
      channelCount = Format.NO_VALUE;
      sampleRate = Format.NO_VALUE;
    } else if (atomType == Mp4Box.TYPE_samr) {
      // AMR NB audio is always mono, 8kHz
      channelCount = 1;
      sampleRate = SAMPLE_RATE_AMR_NB;
    } else if (atomType == Mp4Box.TYPE_sawb) {
      // AMR WB audio is always mono, 16kHz
      channelCount = 1;
      sampleRate = SAMPLE_RATE_AMR_WB;
    }

    int childPosition = parent.getPosition();
    if (atomType == Mp4Box.TYPE_enca) {
      @Nullable Pair<Integer, TrackEncryptionBox> sampleEntryEncryptionData =
          parseSampleEntryEncryptionData(parent, position, size);
      if (sampleEntryEncryptionData != null) {
        atomType = sampleEntryEncryptionData.first;
        drmInitData =
            drmInitData == null
                ? null
                : drmInitData.copyWithSchemeType(sampleEntryEncryptionData.second.schemeType);
        out.trackEncryptionBoxes[entryIndex] = sampleEntryEncryptionData.second;
      }
      parent.setPosition(childPosition);
    }
    // TODO: Uncomment when [Internal: b/63092960] is fixed.
    // else {
    //   drmInitData = null;
    // }

    // If the atom type determines a MIME type, set it immediately.
    @Nullable String mimeType = null;
    if (atomType == Mp4Box.TYPE_ac_3) {
      mimeType = MimeTypes.AUDIO_AC3;
    } else if (atomType == Mp4Box.TYPE_ec_3) {
      mimeType = MimeTypes.AUDIO_E_AC3;
    } else if (atomType == Mp4Box.TYPE_ac_4) {
      mimeType = MimeTypes.AUDIO_AC4;
    } else if (atomType == Mp4Box.TYPE_dtsc) {
      mimeType = MimeTypes.AUDIO_DTS;
    } else if (atomType == Mp4Box.TYPE_dtsh || atomType == Mp4Box.TYPE_dtsl) {
      mimeType = MimeTypes.AUDIO_DTS_HD;
    } else if (atomType == Mp4Box.TYPE_dtse) {
      mimeType = MimeTypes.AUDIO_DTS_EXPRESS;
    } else if (atomType == Mp4Box.TYPE_dtsx) {
      mimeType = MimeTypes.AUDIO_DTS_UHD_P2;
    } else if (atomType == Mp4Box.TYPE_samr) {
      mimeType = MimeTypes.AUDIO_AMR_NB;
    } else if (atomType == Mp4Box.TYPE_sawb) {
      mimeType = MimeTypes.AUDIO_AMR_WB;
    } else if (atomType == Mp4Box.TYPE_sowt) {
      mimeType = MimeTypes.AUDIO_RAW;
      pcmEncoding = C.ENCODING_PCM_16BIT;
    } else if (atomType == Mp4Box.TYPE_twos) {
      mimeType = MimeTypes.AUDIO_RAW;
      pcmEncoding = C.ENCODING_PCM_16BIT_BIG_ENDIAN;
    } else if (atomType == Mp4Box.TYPE_lpcm) {
      mimeType = MimeTypes.AUDIO_RAW;
      if (pcmEncoding == Format.NO_VALUE) {
        pcmEncoding = C.ENCODING_PCM_16BIT;
      }
    } else if (isQuickTimePcmAtom(atomType)) {
      mimeType = MimeTypes.AUDIO_RAW;
      if (pcmEncoding == Format.NO_VALUE) {
        pcmEncoding = getQuickTimePcmEncoding(atomType, BIG_ENDIAN);
      }
    } else if (atomType == Mp4Box.TYPE__mp2 || atomType == Mp4Box.TYPE__mp3) {
      mimeType = MimeTypes.AUDIO_MPEG;
    } else if (atomType == Mp4Box.TYPE_mha1) {
      mimeType = MimeTypes.AUDIO_MPEGH_MHA1;
    } else if (atomType == Mp4Box.TYPE_mhm1) {
      mimeType = MimeTypes.AUDIO_MPEGH_MHM1;
    } else if (atomType == Mp4Box.TYPE_alac) {
      mimeType = MimeTypes.AUDIO_ALAC;
    } else if (atomType == Mp4Box.TYPE_alaw) {
      mimeType = MimeTypes.AUDIO_ALAW;
    } else if (atomType == Mp4Box.TYPE_ulaw) {
      mimeType = MimeTypes.AUDIO_MLAW;
    } else if (atomType == Mp4Box.TYPE_Opus) {
      mimeType = MimeTypes.AUDIO_OPUS;
    } else if (atomType == Mp4Box.TYPE_fLaC) {
      mimeType = MimeTypes.AUDIO_FLAC;
    } else if (atomType == Mp4Box.TYPE_mlpa) {
      mimeType = MimeTypes.AUDIO_TRUEHD;
    } else if (atomType == Mp4Box.TYPE_iamf) {
      mimeType = MimeTypes.AUDIO_IAMF;
    }

    @Nullable List<byte[]> initializationData = null;
    byte @Nullable [] mpeghConfig = null;
    byte @Nullable [] mpeghCompatibleProfileLevelSet = null;
    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childAtomSize = readChildAtomSize(parent, position + size);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_mhaC && isMpeghMimeType(mimeType)) {
        // See ISO_IEC_23008-3;2022 MHADecoderConfigurationRecord
        // The header consists of: size (4), boxtype 'mhaC' (4), configurationVersion (1),
        // mpegh3daProfileLevelIndication (1), referenceChannelLayout (1), mpegh3daConfigLength (2).
        int childAtomBodySize = childAtomSize - Mp4Box.HEADER_SIZE;
        ExtractorUtil.checkContainerInput(
            childAtomBodySize >= 5, "mhaC box is truncated: " + childAtomSize);
        parent.setPosition(childPosition + Mp4Box.HEADER_SIZE);
        parent.skipBytes(1); // configurationVersion
        int mpeghProfileLevelIndication = parent.readUnsignedByte();
        parent.skipBytes(1); // mpeghReferenceChannelLayout
        codecs =
            Objects.equals(mimeType, MimeTypes.AUDIO_MPEGH_MHM1)
                ? String.format("mhm1.%02X", mpeghProfileLevelIndication)
                : String.format("mha1.%02X", mpeghProfileLevelIndication);
        int mpegh3daConfigLength = parent.readUnsignedShort();
        ExtractorUtil.checkContainerInput(
            mpegh3daConfigLength <= childAtomBodySize - 5,
            "mhaC config length exceeds box size: " + mpegh3daConfigLength);
        mpeghConfig = new byte[mpegh3daConfigLength];
        parent.readBytes(mpeghConfig, 0, mpegh3daConfigLength);
      } else if (childAtomType == Mp4Box.TYPE_mhaP && isMpeghMimeType(mimeType)) {
        // See ISO_IEC_23008-3;2022 MHAProfileAndLevelCompatibilitySetBox
        // The header consists of: size (4), boxtype 'mhaP' (4), numCompatibleSets (1).
        int childAtomBodySize = childAtomSize - Mp4Box.HEADER_SIZE;
        ExtractorUtil.checkContainerInput(
            childAtomBodySize >= 1, "mhaP box is truncated: " + childAtomSize);
        parent.setPosition(childPosition + Mp4Box.HEADER_SIZE);
        int numCompatibleSets = parent.readUnsignedByte();
        ExtractorUtil.checkContainerInput(
            numCompatibleSets <= childAtomBodySize - 1,
            "mhaP compatible sets count exceeds box size: " + numCompatibleSets);
        if (numCompatibleSets > 0) {
          mpeghCompatibleProfileLevelSet = new byte[numCompatibleSets];
          parent.readBytes(mpeghCompatibleProfileLevelSet, 0, numCompatibleSets);
        }
      } else if (childAtomType == Mp4Box.TYPE_wave && isQuickTimePcmAtom(atomType)) {
        int endaAtomPosition =
            findBoxPosition(parent, Mp4Box.TYPE_enda, childPosition, childAtomSize);
        if (endaAtomPosition != C.INDEX_UNSET) {
          @Nullable ByteOrder byteOrder = parseEndaByteOrder(parent, endaAtomPosition);
          if (byteOrder != null) {
            pcmEncoding = getQuickTimePcmEncoding(atomType, byteOrder);
          }
        }
      } else if (childAtomType == Mp4Box.TYPE_enda && isQuickTimePcmAtom(atomType)) {
        @Nullable ByteOrder byteOrder = parseEndaByteOrder(parent, childPosition);
        if (byteOrder != null) {
          pcmEncoding = getQuickTimePcmEncoding(atomType, byteOrder);
        }
      } else if (childAtomType == Mp4Box.TYPE_esds
          || (isQuickTime && childAtomType == Mp4Box.TYPE_wave)) {
        int esdsAtomPosition =
            childAtomType == Mp4Box.TYPE_esds
                ? childPosition
                : findBoxPosition(parent, Mp4Box.TYPE_esds, childPosition, childAtomSize);
        if (esdsAtomPosition != C.INDEX_UNSET) {
          parent.setPosition(esdsAtomPosition);
          int esdsAtomSize = parent.readInt();
          esdsData = parseEsdsFromParent(parent, esdsAtomPosition, esdsAtomSize);
          mimeType = esdsData.mimeType;
          byte @Nullable [] initializationDataBytes = esdsData.initializationData;
          if (initializationDataBytes != null) {
            if (MimeTypes.AUDIO_VORBIS.equals(mimeType)) {
              initializationData =
                  VorbisUtil.parseVorbisCsdFromEsdsInitializationData(initializationDataBytes);
            } else {
              if (MimeTypes.AUDIO_AAC.equals(mimeType)) {
                // Update sampleRate and channelCount from the AudioSpecificConfig initialization
                // data, which is more reliable. See [Internal: b/10903778].
                AacUtil.Config aacConfig =
                    AacUtil.parseAudioSpecificConfig(initializationDataBytes);
                sampleRate = aacConfig.sampleRateHz;
                channelCount = aacConfig.channelCount;
                codecs = aacConfig.codecs;
              }
              initializationData = ImmutableList.of(initializationDataBytes);
            }
          }
        }
      } else if (childAtomType == Mp4Box.TYPE_btrt) {
        btrtData = parseBtrtFromParent(parent, childPosition);
      } else if (childAtomType == Mp4Box.TYPE_dac3) {
        parent.setPosition(Mp4Box.HEADER_SIZE + childPosition);
        out.format =
            Ac3Util.parseAc3AnnexFFormat(parent, Integer.toString(trackId), language, drmInitData);
      } else if (childAtomType == Mp4Box.TYPE_dec3) {
        int childAtomBodySize = childAtomSize - Mp4Box.HEADER_SIZE;
        byte[] dec3Payload = new byte[childAtomBodySize];
        parent.setPosition(childPosition + Mp4Box.HEADER_SIZE);
        parent.readBytes(dec3Payload, 0, childAtomBodySize);
        parent.setPosition(childPosition + Mp4Box.HEADER_SIZE);
        Format parsedFormat =
            Ac3Util.parseEAc3AnnexFFormat(parent, Integer.toString(trackId), language, drmInitData);
        out.format =
            parsedFormat.buildUpon().setInitializationData(ImmutableList.of(dec3Payload)).build();
      } else if (childAtomType == Mp4Box.TYPE_dac4) {
        parent.setPosition(Mp4Box.HEADER_SIZE + childPosition);
        out.format =
            Ac4Util.parseAc4AnnexEFormat(parent, Integer.toString(trackId), language, drmInitData);
      } else if (childAtomType == Mp4Box.TYPE_dmlp) {
        if (sampleRateMlp <= 0) {
          throw ParserException.createForMalformedContainer(
              "Invalid sample rate for Dolby TrueHD MLP stream: " + sampleRateMlp,
              /* cause= */ null);
        }
        sampleRate = sampleRateMlp;
        // The channel count from the sample entry must be ignored for Dolby TrueHD (MLP) streams
        // because these streams can carry simultaneously multiple representations of the same
        // audio. Use stereo by default.
        channelCount = 2;
      } else if (childAtomType == Mp4Box.TYPE_ddts || childAtomType == Mp4Box.TYPE_udts) {
        out.format =
            new Format.Builder()
                .setId(trackId)
                .setSampleMimeType(mimeType)
                .setChannelCount(channelCount)
                .setSampleRate(sampleRate)
                .setDrmInitData(drmInitData)
                .setLanguage(language)
                .build();
      } else if (childAtomType == Mp4Box.TYPE_dOps) {
        // Build an Opus Identification Header (defined in RFC-7845 Section 5.1) from the dOps atom
        // (defined in https://opus-codec.org/docs/opus_in_isobmff.html Section 4.3.2).
        int childAtomBodySize = childAtomSize - Mp4Box.HEADER_SIZE;
        ExtractorUtil.checkContainerInput(
            childAtomBodySize >= 11, "dOps box body is too short: " + childAtomBodySize);
        // RFC-7845 OpusHead uses little-endian byte order, whereas the MP4 dOps atom uses
        // big-endian.
        ByteBuffer headerBytes =
            ByteBuffer.allocate(opusMagic.length + childAtomBodySize).order(LITTLE_ENDIAN);
        headerBytes.put(opusMagic);
        headerBytes.put((byte) 1); // RFC-7845 OpusHead Version is 1.
        // Skip dOps Version (1 byte) to read OutputChannelCount, PreSkip, InputSampleRate, and
        // OutputGain.
        parent.setPosition(childPosition + Mp4Box.HEADER_SIZE + 1);
        headerBytes.put(parent.readByte()); // OutputChannelCount
        headerBytes.putShort(parent.readShort()); // PreSkip
        headerBytes.putInt(parent.readInt()); // InputSampleRate
        headerBytes.putShort(parent.readShort()); // OutputGain
        // Copy remaining bytes (ChannelMappingFamily and optional ChannelMappingTable).
        parent.readBytes(headerBytes, childPosition + childAtomSize - parent.getPosition());
        initializationData = OpusUtil.buildInitializationData(headerBytes.array());
      } else if (childAtomType == Mp4Box.TYPE_dfLa) {
        int childAtomBodySize = childAtomSize - Mp4Box.FULL_HEADER_SIZE;
        ExtractorUtil.checkContainerInput(
            childAtomBodySize >= 0, "dfLa box is too short: " + childAtomSize);
        byte[] initializationDataBytes = new byte[4 + childAtomBodySize];
        initializationDataBytes[0] = 0x66; // f
        initializationDataBytes[1] = 0x4C; // L
        initializationDataBytes[2] = 0x61; // a
        initializationDataBytes[3] = 0x43; // C
        parent.setPosition(childPosition + Mp4Box.FULL_HEADER_SIZE);
        parent.readBytes(initializationDataBytes, /* offset= */ 4, childAtomBodySize);
        initializationData = ImmutableList.of(initializationDataBytes);
      } else if (childAtomType == Mp4Box.TYPE_alac) {
        int childAtomBodySize = childAtomSize - Mp4Box.FULL_HEADER_SIZE;
        ExtractorUtil.checkContainerInput(
            childAtomBodySize >= 0, "alac box is too short: " + childAtomSize);
        byte[] initializationDataBytes = new byte[childAtomBodySize];
        parent.setPosition(childPosition + Mp4Box.FULL_HEADER_SIZE);
        parent.readBytes(initializationDataBytes, /* offset= */ 0, childAtomBodySize);
        // Update sampleRate and channelCount from the AudioSpecificConfig initialization data,
        // which is more reliable. See https://github.com/google/ExoPlayer/pull/6629.
        int[] parsedAlacConfig =
            CodecSpecificDataUtil.parseAlacAudioSpecificConfig(initializationDataBytes);
        sampleRate = parsedAlacConfig[0];
        channelCount = parsedAlacConfig[1];
        int bitDepth = parsedAlacConfig[2];
        pcmEncoding = Util.getPcmEncoding(bitDepth);
        if (pcmEncoding == C.ENCODING_INVALID) {
          pcmEncoding = Format.NO_VALUE;
        }
        initializationData = ImmutableList.of(initializationDataBytes);
      } else if (childAtomType == Mp4Box.TYPE_iacb) {
        int iacbEndPosition = childPosition + childAtomSize;
        int configObusSizePosition =
            childPosition + Mp4Box.HEADER_SIZE + 1; // header and configuration version
        ExtractorUtil.checkContainerInput(
            configObusSizePosition < iacbEndPosition, "iacb box is too short: " + childAtomSize);
        parent.setPosition(configObusSizePosition);
        int configObusSize = readBoundedLeb128Size(parent, iacbEndPosition);
        byte[] initializationDataBytes = new byte[configObusSize];
        parent.readBytes(initializationDataBytes, /* offset= */ 0, configObusSize);
        codecs = CodecSpecificDataUtil.buildIamfCodecString(initializationDataBytes);
        initializationData = ImmutableList.of(initializationDataBytes);
      } else if (childAtomType == Mp4Box.TYPE_pcmC) {
        // See ISO 23003-5 for the definition of the pcmC box.
        parent.setPosition(childPosition + Mp4Box.FULL_HEADER_SIZE);
        int formatFlags = parent.readUnsignedByte();
        ByteOrder byteOrder = (formatFlags & 0x1) != 0 ? LITTLE_ENDIAN : BIG_ENDIAN;
        int sampleSize = parent.readUnsignedByte();
        if (atomType == Mp4Box.TYPE_ipcm) {
          pcmEncoding = Util.getPcmEncoding(sampleSize, byteOrder);
        } else if (atomType == Mp4Box.TYPE_fpcm) {
          pcmEncoding = Util.getFloatPcmEncoding(sampleSize, byteOrder);
        }
        if (pcmEncoding == C.ENCODING_INVALID) {
          pcmEncoding = Format.NO_VALUE;
        }
        if (pcmEncoding != Format.NO_VALUE) {
          mimeType = MimeTypes.AUDIO_RAW;
        }
      }
      childPosition += childAtomSize;
    }

    if (isMpeghMimeType(mimeType)) {
      if (mpeghCompatibleProfileLevelSet != null) {
        // The mpegh3daConfig is always at index 0 (empty if absent) and compatible profile-level
        // sets at index 1, matching MpeghReader.
        initializationData =
            ImmutableList.of(
                mpeghConfig != null ? mpeghConfig : Util.EMPTY_BYTE_ARRAY,
                mpeghCompatibleProfileLevelSet);
      } else if (mpeghConfig != null) {
        initializationData = ImmutableList.of(mpeghConfig);
      }
    }

    if (out.format == null && mimeType != null) {
      Format.Builder formatBuilder =
          new Format.Builder()
              .setId(trackId)
              .setSampleMimeType(mimeType)
              .setCodecs(codecs)
              .setChannelCount(channelCount)
              .setSampleRate(sampleRate)
              .setPcmEncoding(pcmEncoding)
              .setInitializationData(initializationData)
              .setDrmInitData(drmInitData)
              .setLanguage(language);

      // Prefer esdsData over btrtData for audio track.
      if (esdsData != null) {
        formatBuilder
            .setAverageBitrate(Ints.saturatedCast(esdsData.bitrate))
            .setPeakBitrate(Ints.saturatedCast(esdsData.peakBitrate));
      } else if (btrtData != null) {
        formatBuilder
            .setAverageBitrate(Ints.saturatedCast(btrtData.avgBitrate))
            .setPeakBitrate(Ints.saturatedCast(btrtData.maxBitrate));
      }

      out.format = formatBuilder.build();
    }
  }

  private static boolean isMpeghMimeType(@Nullable String mimeType) {
    return Objects.equals(mimeType, MimeTypes.AUDIO_MPEGH_MHA1)
        || Objects.equals(mimeType, MimeTypes.AUDIO_MPEGH_MHM1);
  }

  private static boolean isQuickTimePcmAtom(int atomType) {
    return atomType == Mp4Box.TYPE_in24
        || atomType == Mp4Box.TYPE_in32
        || atomType == Mp4Box.TYPE_fl32
        || atomType == Mp4Box.TYPE_fl64;
  }

  private static @C.PcmEncoding int getQuickTimePcmEncoding(int atomType, ByteOrder byteOrder) {
    switch (atomType) {
      case Mp4Box.TYPE_in24:
        return Util.getPcmEncoding(/* bitDepth= */ 24, byteOrder);
      case Mp4Box.TYPE_in32:
        return Util.getPcmEncoding(/* bitDepth= */ 32, byteOrder);
      case Mp4Box.TYPE_fl32:
        return Util.getFloatPcmEncoding(/* bitDepth= */ 32, byteOrder);
      case Mp4Box.TYPE_fl64:
        return Util.getFloatPcmEncoding(/* bitDepth= */ 64, byteOrder);
      default:
        throw new IllegalArgumentException("Unexpected atom type: " + atomType);
    }
  }

  private static @Nullable ByteOrder parseEndaByteOrder(
      ParsableByteArray parent, int endaAtomPosition) {
    // See QuickTime File Format Specification, Audio Endian Atom ('enda'):
    // size (4), box type 'enda' (4), littleEndian (2: 0 = big-endian, non-zero = little-endian).
    parent.setPosition(endaAtomPosition);
    int endaAtomSize = parent.readInt();
    if (endaAtomSize < Mp4Box.HEADER_SIZE + 2) {
      return null;
    }
    parent.skipBytes(4); // box type ('enda')
    return parent.readUnsignedShort() != 0 ? LITTLE_ENDIAN : BIG_ENDIAN;
  }

  /**
   * Returns the position of the first box with the given {@code boxType} within {@code parent}, or
   * {@link C#INDEX_UNSET} if no such box is found. Validates that each inspected child box
   * (including any matched box) has a header and size fitting within the parent box.
   *
   * @param parent The {@link ParsableByteArray} to search. The search will start from the {@link
   *     ParsableByteArray#getPosition() current position}.
   * @param boxType The box type to search for.
   * @param parentBoxPosition The position in {@code parent} of the box we are searching.
   * @param parentBoxSize The size of the parent box we are searching in bytes.
   * @return The position of the first box with the given {@code boxType} within {@code parent}, or
   *     {@link C#INDEX_UNSET} if no such box is found.
   */
  private static int findBoxPosition(
      ParsableByteArray parent, int boxType, int parentBoxPosition, int parentBoxSize)
      throws ParserException {
    int childAtomPosition = parent.getPosition();
    ExtractorUtil.checkContainerInput(childAtomPosition >= parentBoxPosition, /* message= */ null);
    while (childAtomPosition - parentBoxPosition < parentBoxSize) {
      parent.setPosition(childAtomPosition);
      int childAtomSize = readChildAtomSize(parent, parentBoxPosition + parentBoxSize);
      int childType = parent.readInt();
      if (childType == boxType) {
        return childAtomPosition;
      }
      childAtomPosition += childAtomSize;
    }
    return C.INDEX_UNSET;
  }

  /** Returns codec-specific initialization data contained in an esds box. */
  private static EsdsData parseEsdsFromParent(ParsableByteArray parent, int position, int size)
      throws ParserException {
    int endPosition = position + size;
    parent.setPosition(position + Mp4Box.HEADER_SIZE + 4);
    // Start of the ES_Descriptor (defined in ISO/IEC 14496-1)
    parent.skipBytes(1); // ES_Descriptor tag
    parseExpandableClassSize(parent, endPosition);
    parent.skipBytes(2); // ES_ID

    int flags = parent.readUnsignedByte();
    if ((flags & 0x80 /* streamDependenceFlag */) != 0) {
      parent.skipBytes(2);
    }
    if ((flags & 0x40 /* URL_Flag */) != 0) {
      parent.skipBytes(parent.readUnsignedByte());
    }
    if ((flags & 0x20 /* OCRstreamFlag */) != 0) {
      parent.skipBytes(2);
    }

    // Start of the DecoderConfigDescriptor (defined in ISO/IEC 14496-1)
    parent.skipBytes(1); // DecoderConfigDescriptor tag
    parseExpandableClassSize(parent, endPosition);

    // Set the MIME type based on the object type indication (ISO/IEC 14496-1 table 5).
    int objectTypeIndication = parent.readUnsignedByte();
    @Nullable String mimeType = getMimeTypeFromMp4ObjectType(objectTypeIndication);
    if (MimeTypes.AUDIO_MPEG.equals(mimeType)
        || MimeTypes.AUDIO_DTS.equals(mimeType)
        || MimeTypes.AUDIO_DTS_HD.equals(mimeType)) {
      return new EsdsData(
          mimeType,
          /* initializationData= */ null,
          /* bitrate= */ Format.NO_VALUE,
          /* peakBitrate= */ Format.NO_VALUE);
    }

    parent.skipBytes(4);
    long peakBitrate = parent.readUnsignedInt();
    long bitrate = parent.readUnsignedInt();

    // Start of the DecoderSpecificInfo.
    parent.skipBytes(1); // DecoderSpecificInfo tag
    int initializationDataSize = parseExpandableClassSize(parent, endPosition);
    int remainingBytes = endPosition - parent.getPosition();
    ExtractorUtil.checkContainerInput(
        initializationDataSize <= remainingBytes,
        "esds initializationDataSize ("
            + initializationDataSize
            + ") exceeds remaining box bytes ("
            + remainingBytes
            + ")");
    byte[] initializationData = new byte[initializationDataSize];
    parent.readBytes(initializationData, 0, initializationDataSize);

    // Skipping zero values as unknown.
    return new EsdsData(
        mimeType,
        /* initializationData= */ initializationData,
        /* bitrate= */ bitrate > 0 ? bitrate : Format.NO_VALUE,
        /* peakBitrate= */ peakBitrate > 0 ? peakBitrate : Format.NO_VALUE);
  }

  /**
   * Returns bitrate data contained in a btrt box, as specified by Section 8.5.2.2 in ISO/IEC
   * 14496-12:2012(E).
   */
  private static BtrtData parseBtrtFromParent(ParsableByteArray parent, int position) {
    parent.setPosition(position + Mp4Box.HEADER_SIZE);

    parent.skipBytes(4); // bufferSizeDB
    long maxBitrate = parent.readUnsignedInt();
    long avgBitrate = parent.readUnsignedInt();

    return new BtrtData(avgBitrate, maxBitrate);
  }

  /**
   * Returns stereo video playback related meta data from the vexu box. See
   * https://developer.apple.com/av-foundation/Stereo-Video-ISOBMFF-Extensions.pdf for ref.
   */
  /* package */ static @Nullable VexuData parseVideoExtendedUsageBox(
      ParsableByteArray parent, int position, int size) throws ParserException {
    parent.setPosition(position + Mp4Box.HEADER_SIZE);
    int childPosition = parent.getPosition();
    @Nullable EyesData eyesData = null;
    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childAtomSize = readChildAtomSize(parent, position + size);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_eyes) {
        eyesData = parseStereoViewBox(parent, childPosition, childAtomSize);
      }
      childPosition += childAtomSize;
    }
    return eyesData == null ? null : new VexuData(eyesData);
  }

  private static @Nullable EyesData parseStereoViewBox(
      ParsableByteArray parent, int position, int size) throws ParserException {
    parent.setPosition(position + Mp4Box.HEADER_SIZE);
    int childPosition = parent.getPosition();
    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childAtomSize = readChildAtomSize(parent, position + size);
      if (parent.readInt() == Mp4Box.TYPE_stri) {
        // The stri box extends FullBox that includes version (8 bits) and flags (24 bits).
        parent.skipBytes(4);
        int striInfo = parent.readUnsignedByte() & 0x0F;
        return new EyesData(
            new StriData(
                ((striInfo & 0x01) == 0x01),
                ((striInfo & 0x02) == 0x02),
                ((striInfo & 0x08) == 0x08)));
      }
      childPosition += childAtomSize;
    }
    return null;
  }

  /**
   * Parses encryption data from an audio/video sample entry, returning a pair consisting of the
   * unencrypted atom type and a {@link TrackEncryptionBox}. Null is returned if no common
   * encryption sinf atom was present.
   */
  private static @Nullable Pair<Integer, TrackEncryptionBox> parseSampleEntryEncryptionData(
      ParsableByteArray parent, int position, int size) throws ParserException {
    int childPosition = parent.getPosition();
    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childAtomSize = readChildAtomSize(parent, position + size);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_sinf) {
        @Nullable Pair<Integer, TrackEncryptionBox> result =
            parseCommonEncryptionSinfFromParent(parent, childPosition, childAtomSize);
        if (result != null) {
          return result;
        }
      }
      childPosition += childAtomSize;
    }
    return null;
  }

  /* package */ static @Nullable Pair<Integer, TrackEncryptionBox>
      parseCommonEncryptionSinfFromParent(ParsableByteArray parent, int position, int size)
          throws ParserException {
    int childPosition = position + Mp4Box.HEADER_SIZE;
    int schemeInformationBoxPosition = C.INDEX_UNSET;
    int schemeInformationBoxSize = 0;
    @Nullable String schemeType = null;
    @Nullable Integer dataFormat = null;
    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childAtomSize = readChildAtomSize(parent, position + size);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_frma) {
        dataFormat = parent.readInt();
      } else if (childAtomType == Mp4Box.TYPE_schm) {
        parent.skipBytes(4);
        // Common encryption scheme_type values are defined in ISO/IEC 23001-7:2016, section 4.1.
        schemeType = parent.readString(4);
      } else if (childAtomType == Mp4Box.TYPE_schi) {
        schemeInformationBoxPosition = childPosition;
        schemeInformationBoxSize = childAtomSize;
      }
      childPosition += childAtomSize;
    }

    if (C.CENC_TYPE_cenc.equals(schemeType)
        || C.CENC_TYPE_cbc1.equals(schemeType)
        || C.CENC_TYPE_cens.equals(schemeType)
        || C.CENC_TYPE_cbcs.equals(schemeType)) {
      ExtractorUtil.checkContainerInput(dataFormat != null, "frma atom is mandatory");
      ExtractorUtil.checkContainerInput(
          schemeInformationBoxPosition != C.INDEX_UNSET, "schi atom is mandatory");
      @Nullable TrackEncryptionBox encryptionBox =
          parseSchiFromParent(
              parent, schemeInformationBoxPosition, schemeInformationBoxSize, schemeType);
      ExtractorUtil.checkContainerInput(encryptionBox != null, "tenc atom is mandatory");
      return Pair.create(dataFormat, castNonNull(encryptionBox));
    } else {
      return null;
    }
  }

  private static @Nullable TrackEncryptionBox parseSchiFromParent(
      ParsableByteArray parent, int position, int size, String schemeType) throws ParserException {
    int childPosition = position + Mp4Box.HEADER_SIZE;
    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childAtomSize = readChildAtomSize(parent, position + size);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_tenc) {
        int fullAtom = parent.readInt();
        int version = parseFullBoxVersion(fullAtom);
        parent.skipBytes(1); // reserved = 0.
        int defaultCryptByteBlock = 0;
        int defaultSkipByteBlock = 0;
        if (version == 0) {
          parent.skipBytes(1); // reserved = 0.
        } else /* version 1 or greater */ {
          int patternByte = parent.readUnsignedByte();
          defaultCryptByteBlock = (patternByte & 0xF0) >> 4;
          defaultSkipByteBlock = patternByte & 0x0F;
        }
        boolean defaultIsProtected = parent.readUnsignedByte() == 1;
        int defaultPerSampleIvSize = parent.readUnsignedByte();
        byte[] defaultKeyId = new byte[16];
        parent.readBytes(defaultKeyId, 0, defaultKeyId.length);
        byte[] constantIv = null;
        if (defaultIsProtected && defaultPerSampleIvSize == 0) {
          int constantIvSize = parent.readUnsignedByte();
          constantIv = new byte[constantIvSize];
          parent.readBytes(constantIv, 0, constantIvSize);
        }
        return new TrackEncryptionBox(
            defaultIsProtected,
            schemeType,
            defaultPerSampleIvSize,
            defaultKeyId,
            defaultCryptByteBlock,
            defaultSkipByteBlock,
            constantIv);
      }
      childPosition += childAtomSize;
    }
    return null;
  }

  /** Parses the proj box from sv3d box, as specified by https://github.com/google/spatial-media. */
  private static byte @Nullable [] parseProjFromParent(
      ParsableByteArray parent, int position, int size) throws ParserException {
    int childPosition = position + Mp4Box.HEADER_SIZE;
    while (childPosition - position < size) {
      parent.setPosition(childPosition);
      int childAtomSize = readChildAtomSize(parent, position + size);
      int childAtomType = parent.readInt();
      if (childAtomType == Mp4Box.TYPE_proj) {
        return Arrays.copyOfRange(parent.getData(), childPosition, childPosition + childAtomSize);
      }
      childPosition += childAtomSize;
    }
    return null;
  }

  private static int readChildAtomSize(ParsableByteArray parent, int parentEndPosition)
      throws ParserException {
    int childStartPosition = parent.getPosition();
    int remainingBytes = parentEndPosition - childStartPosition;
    ExtractorUtil.checkContainerInput(
        remainingBytes >= Mp4Box.HEADER_SIZE,
        "Truncated child atom header (remaining bytes: " + remainingBytes + ")");
    int childAtomSize = parent.readInt();
    validateChildAtomSize(childAtomSize, childStartPosition, parentEndPosition);
    return childAtomSize;
  }

  private static void validateChildAtomSize(
      int childAtomSize, int childStartPosition, int parentEndPosition) throws ParserException {
    int remainingBytes = parentEndPosition - childStartPosition;
    ExtractorUtil.checkContainerInput(
        childAtomSize >= Mp4Box.HEADER_SIZE && childAtomSize <= remainingBytes,
        "Invalid childAtomSize: " + childAtomSize + " (remaining bytes: " + remainingBytes + ")");
  }

  private static int readBoundedLeb128Size(ParsableByteArray data, int endPosition)
      throws ParserException {
    int previousLimit = data.limit();
    data.setLimit(endPosition);
    try {
      // IAMF leb128() uses at most 8 bytes (IAMF v1.0.0 section 3.7).
      long value = data.readUnsignedLeb128ToLong(/* maxBytes= */ 8);
      ExtractorUtil.checkContainerInput(
          value <= data.bytesLeft(),
          "LEB128 size (" + value + ") exceeds remaining box bytes (" + data.bytesLeft() + ")");
      return (int) value;
    } catch (IllegalStateException e) {
      throw ParserException.createForMalformedContainer("Invalid LEB128 value", e);
    } finally {
      data.setLimit(previousLimit);
    }
  }

  /** Parses the size of an expandable class, as specified by ISO/IEC 14496-1 subsection 8.3.3. */
  @CanIgnoreReturnValue
  private static int parseExpandableClassSize(ParsableByteArray data, int endPosition)
      throws ParserException {
    ExtractorUtil.checkContainerInput(
        data.getPosition() < endPosition, "Truncated expandable class size");
    int currentByte = data.readUnsignedByte();
    int size = currentByte & 0x7F;
    while ((currentByte & 0x80) == 0x80) {
      ExtractorUtil.checkContainerInput(
          data.getPosition() < endPosition, "Truncated expandable class size");
      ExtractorUtil.checkContainerInput(
          size <= (Integer.MAX_VALUE >> 7), "Expandable class size overflows int");
      currentByte = data.readUnsignedByte();
      size = (size << 7) | (currentByte & 0x7F);
    }
    return size;
  }

  /** Returns whether it's possible to apply the specified edit using gapless playback info. */
  private static boolean canApplyEditWithGaplessInfo(
      long[] timestamps,
      long duration,
      long editStartTime,
      long editEndTime,
      long durationTolerance) {
    int lastIndex = timestamps.length - 1;
    int latestDelayIndex = Util.constrainValue(MAX_GAPLESS_TRIM_SIZE_SAMPLES, 0, lastIndex);
    int earliestPaddingIndex =
        Util.constrainValue(timestamps.length - MAX_GAPLESS_TRIM_SIZE_SAMPLES, 0, lastIndex);
    return timestamps[0] <= editStartTime
        && editStartTime < timestamps[latestDelayIndex]
        && timestamps[earliestPaddingIndex] < editEndTime
        && editEndTime <= LongMath.saturatedAdd(duration, durationTolerance);
  }

  private BoxParser() {
    // Prevent instantiation.
  }

  private static final class ChunkIterator {

    public final int length;

    public int index;
    public int numSamples;
    public long offset;

    private final boolean chunkOffsetsAreLongs;
    private final ParsableByteArray chunkOffsets;
    private final ParsableByteArray stsc;

    private int nextSamplesPerChunkChangeIndex;
    private int remainingSamplesPerChunkChanges;

    public ChunkIterator(
        ParsableByteArray stsc, ParsableByteArray chunkOffsets, boolean chunkOffsetsAreLongs)
        throws ParserException {
      this.stsc = stsc;
      this.chunkOffsets = chunkOffsets;
      this.chunkOffsetsAreLongs = chunkOffsetsAreLongs;
      chunkOffsets.setPosition(Mp4Box.FULL_HEADER_SIZE);
      length = chunkOffsets.readUnsignedIntToInt();
      int chunkOffsetEntrySize = chunkOffsetsAreLongs ? Long.BYTES : Integer.BYTES;
      if (length > chunkOffsets.bytesLeft() / chunkOffsetEntrySize) {
        throw ParserException.createForMalformedContainer(
            "Chunk offset entry_count ("
                + length
                + ") exceeds remaining box size ("
                + chunkOffsets.bytesLeft()
                + " bytes)",
            /* cause= */ null);
      }
      stsc.setPosition(Mp4Box.FULL_HEADER_SIZE);
      remainingSamplesPerChunkChanges = stsc.readUnsignedIntToInt();
      if (remainingSamplesPerChunkChanges > stsc.bytesLeft() / 12) {
        throw ParserException.createForMalformedContainer(
            "stsc entry_count ("
                + remainingSamplesPerChunkChanges
                + ") exceeds remaining box size ("
                + stsc.bytesLeft()
                + " bytes)",
            /* cause= */ null);
      }
      if (length > 0) {
        ExtractorUtil.checkContainerInput(
            remainingSamplesPerChunkChanges > 0, "stsc box has no entries");
        ExtractorUtil.checkContainerInput(stsc.readInt() == 1, "first_chunk must be 1");
      }
      index = -1;
    }

    /** Returns the total number of samples described by the chunk table. */
    private long getSampleCount() {
      if (length == 0) {
        return 0;
      }
      int savedPosition = stsc.getPosition();
      try {
        long totalSamples = 0;
        int chunkIndex = 0;
        int remainingChanges = remainingSamplesPerChunkChanges;
        while (chunkIndex < length) {
          int samplesPerChunk = stsc.readUnsignedIntToInt();
          stsc.skipBytes(4); // Skip sample_description_index
          remainingChanges--;
          int nextChangeChunkIndex = length;
          if (remainingChanges > 0) {
            int nextIndex = stsc.readUnsignedIntToInt() - 1;
            if (nextIndex > chunkIndex && nextIndex < length) {
              nextChangeChunkIndex = nextIndex;
            }
          }
          long runSamples = (long) (nextChangeChunkIndex - chunkIndex) * samplesPerChunk;
          totalSamples = LongMath.saturatedAdd(totalSamples, runSamples);
          chunkIndex = nextChangeChunkIndex;
        }
        return totalSamples;
      } finally {
        stsc.setPosition(savedPosition);
      }
    }

    public boolean moveNext() {
      if (++index == length) {
        return false;
      }
      offset =
          chunkOffsetsAreLongs
              ? chunkOffsets.readUnsignedLongToLong()
              : chunkOffsets.readUnsignedInt();
      if (index == nextSamplesPerChunkChangeIndex) {
        numSamples = stsc.readUnsignedIntToInt();
        stsc.skipBytes(4); // Skip sample_description_index
        nextSamplesPerChunkChangeIndex =
            --remainingSamplesPerChunkChanges > 0
                ? (stsc.readUnsignedIntToInt() - 1)
                : C.INDEX_UNSET;
      }
      return true;
    }
  }

  /** Holds data parsed from a tkhd atom. */
  private static final class TkhdData {

    private final int id;
    private final long duration;
    private final int alternateGroup;
    private final int rotationDegrees;
    private final boolean mirrorHorizontal;
    private final int width;
    private final int height;

    public TkhdData(
        int id,
        long duration,
        int alternateGroup,
        int rotationDegrees,
        boolean mirrorHorizontal,
        int width,
        int height) {
      this.id = id;
      this.duration = duration;
      this.alternateGroup = alternateGroup;
      this.rotationDegrees = rotationDegrees;
      this.mirrorHorizontal = mirrorHorizontal;
      this.width = width;
      this.height = height;
    }
  }

  /** Holds data parsed from an stsd atom and its children. */
  private static final class StsdData {

    public static final int STSD_HEADER_SIZE = 8;

    public final TrackEncryptionBox[] trackEncryptionBoxes;

    public @Nullable Format format;
    public int nalUnitLengthFieldLength;
    public @Track.Transformation int requiredSampleTransformation;

    public StsdData(int numberOfEntries) {
      trackEncryptionBoxes = new TrackEncryptionBox[numberOfEntries];
      requiredSampleTransformation = Track.TRANSFORMATION_NONE;
    }
  }

  /** Data parsed from an esds box. */
  private static final class EsdsData {
    private final @Nullable String mimeType;
    private final byte @Nullable [] initializationData;
    private final long bitrate;
    private final long peakBitrate;

    public EsdsData(
        @Nullable String mimeType,
        byte @Nullable [] initializationData,
        long bitrate,
        long peakBitrate) {
      this.mimeType = mimeType;
      this.initializationData = initializationData;
      this.bitrate = bitrate;
      this.peakBitrate = peakBitrate;
    }
  }

  /** Data parsed from btrt box. */
  private static final class BtrtData {
    private final long avgBitrate;
    private final long maxBitrate;

    public BtrtData(long avgBitrate, long maxBitrate) {
      this.avgBitrate = avgBitrate;
      this.maxBitrate = maxBitrate;
    }
  }

  /** Data parsed from stri box. */
  private static final class StriData {
    private final boolean hasLeftEyeView;
    private final boolean hasRightEyeView;
    private final boolean eyeViewsReversed;

    public StriData(boolean hasLeftEyeView, boolean hasRightEyeView, boolean eyeViewsReversed) {
      this.hasLeftEyeView = hasLeftEyeView;
      this.hasRightEyeView = hasRightEyeView;
      this.eyeViewsReversed = eyeViewsReversed;
    }
  }

  /** Data parsed from eyes box. */
  private static final class EyesData {
    private final StriData striData;

    public EyesData(StriData striData) {
      this.striData = striData;
    }
  }

  /** Data parsed from mdhd box. */
  private static final class MdhdData {
    private final long timescale;
    private final long mediaDurationUs;
    private final @Nullable String language;

    public MdhdData(long timescale, long mediaDurationUs, @Nullable String language) {
      this.timescale = timescale;
      this.mediaDurationUs = mediaDurationUs;
      this.language = language;
    }
  }

  /** Data parsed from vexu box. */
  /* package */ static final class VexuData {
    private final @Nullable EyesData eyesData;

    public VexuData(EyesData eyesData) {
      this.eyesData = eyesData;
    }

    public boolean hasBothEyeViews() {
      return eyesData != null
          && eyesData.striData.hasLeftEyeView
          && eyesData.striData.hasRightEyeView;
    }
  }

  /** A box containing sample sizes (e.g. stsz, stz2). */
  private interface SampleSizeBox {

    /** Returns the number of samples. */
    int getSampleCount();

    /** Returns the size of each sample if fixed, or {@link C#LENGTH_UNSET} otherwise. */
    int getFixedSampleSize();

    /** Returns the size for the next sample. */
    int readNextSampleSize();
  }

  /** An stsz sample size box. */
  /* package */ static final class StszSampleSizeBox implements SampleSizeBox {

    private final int fixedSampleSize;
    private final int sampleCount;
    private final ParsableByteArray data;

    public StszSampleSizeBox(LeafBox stszAtom, Format trackFormat) throws ParserException {
      data = stszAtom.data;
      data.setPosition(Mp4Box.FULL_HEADER_SIZE);
      int fixedSampleSize = data.readUnsignedIntToInt();
      if (MimeTypes.AUDIO_RAW.equals(trackFormat.sampleMimeType)) {
        int pcmFrameSize = Util.getPcmFrameSize(trackFormat.pcmEncoding, trackFormat.channelCount);
        if (fixedSampleSize % pcmFrameSize != 0) {
          // The sample size from the stsz box is inconsistent with the PCM encoding and channel
          // count derived from the stsd box. Choose stsd box as source of truth
          // [Internal ref: b/171627904].
          Log.w(
              TAG,
              "Audio sample size mismatch. stsd sample size: "
                  + pcmFrameSize
                  + ", stsz sample size: "
                  + fixedSampleSize);
          fixedSampleSize = pcmFrameSize;
        }
      }
      this.fixedSampleSize = fixedSampleSize == 0 ? C.LENGTH_UNSET : fixedSampleSize;
      sampleCount = data.readUnsignedIntToInt();
      if (this.fixedSampleSize == C.LENGTH_UNSET
          && sampleCount > data.bytesLeft() / Integer.BYTES) {
        throw ParserException.createForMalformedContainer(
            "stsz sample_count ("
                + sampleCount
                + ") exceeds remaining box size ("
                + data.bytesLeft()
                + " bytes)",
            /* cause= */ null);
      }
    }

    @Override
    public int getSampleCount() {
      return sampleCount;
    }

    @Override
    public int getFixedSampleSize() {
      return fixedSampleSize;
    }

    @Override
    public int readNextSampleSize() {
      return fixedSampleSize == C.LENGTH_UNSET ? data.readUnsignedIntToInt() : fixedSampleSize;
    }
  }

  /** An stz2 sample size box. */
  /* package */ static final class Stz2SampleSizeBox implements SampleSizeBox {

    private final ParsableByteArray data;
    private final int sampleCount;
    private final int fieldSize; // Can be 4, 8, or 16.

    // Used only if fieldSize == 4.
    private int sampleIndex;
    private int currentByte;

    public Stz2SampleSizeBox(LeafBox stz2Atom) throws ParserException {
      data = stz2Atom.data;
      data.setPosition(Mp4Box.FULL_HEADER_SIZE);
      fieldSize = data.readUnsignedIntToInt() & 0x000000FF;
      if (fieldSize != 4 && fieldSize != 8 && fieldSize != 16) {
        throw ParserException.createForMalformedContainer(
            "Invalid stz2 field_size: " + fieldSize, /* cause= */ null);
      }
      sampleCount = data.readUnsignedIntToInt();
      long maxSampleCount =
          Util.scaleLargeValue(data.bytesLeft(), C.BITS_PER_BYTE, fieldSize, RoundingMode.FLOOR);
      if (sampleCount > maxSampleCount) {
        throw ParserException.createForMalformedContainer(
            "stz2 sample_count ("
                + sampleCount
                + ") with field_size "
                + fieldSize
                + " exceeds remaining box size ("
                + data.bytesLeft()
                + " bytes)",
            /* cause= */ null);
      }
    }

    @Override
    public int getSampleCount() {
      return sampleCount;
    }

    @Override
    public int getFixedSampleSize() {
      return C.LENGTH_UNSET;
    }

    @Override
    public int readNextSampleSize() {
      if (fieldSize == 8) {
        return data.readUnsignedByte();
      } else if (fieldSize == 16) {
        return data.readUnsignedShort();
      } else {
        // fieldSize == 4.
        if ((sampleIndex++ % 2) == 0) {
          // Read the next byte into our cached byte when we are reading the upper bits.
          currentByte = data.readUnsignedByte();
          // Read the upper bits from the byte and shift them to the lower 4 bits.
          return (currentByte & 0xF0) >> 4;
        } else {
          // Mask out the upper 4 bits of the last byte we read.
          return currentByte & 0x0F;
        }
      }
    }
  }
}
