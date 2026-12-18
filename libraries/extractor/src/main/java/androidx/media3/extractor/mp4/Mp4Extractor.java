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

import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_DEPTH_INVERSE;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_DEPTH_LINEAR;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_ORIGINAL;
import static androidx.media3.common.C.AUXILIARY_TRACK_TYPE_UNDEFINED;
import static androidx.media3.common.Flags.FLAG_IGNORE_SHORT_MP4_MDHD_DURATION;
import static androidx.media3.common.Flags.FLAG_LAZY_ACCUMULATED_SAMPLE_SIZES;
import static androidx.media3.common.Flags.isEnabled;
import static androidx.media3.container.MdtaMetadataEntry.AUXILIARY_TRACKS_SAMPLES_NOT_INTERLEAVED;
import static androidx.media3.extractor.mp4.BoxParser.parseTraks;
import static androidx.media3.extractor.mp4.MimeTypeResolver.getContainerMimeType;
import static androidx.media3.extractor.mp4.Sniffer.BRAND_QUICKTIME;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.lang.annotation.ElementType.TYPE_USE;

import androidx.annotation.IntDef;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Label;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.CodecSpecificDataUtil;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.container.MdtaMetadataEntry;
import androidx.media3.container.Mp4Box;
import androidx.media3.container.Mp4Box.ContainerBox;
import androidx.media3.container.NalUnitUtil;
import androidx.media3.container.XmpData;
import androidx.media3.extractor.Ac3Util;
import androidx.media3.extractor.Ac4Util;
import androidx.media3.extractor.DtsUtil;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.GaplessInfoHolder;
import androidx.media3.extractor.MpegAudioUtil;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekPoint;
import androidx.media3.extractor.SniffFailure;
import androidx.media3.extractor.TrackAwareSeekMap;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.TrueHdSampleRechunker;
import androidx.media3.extractor.metadata.Chapter;
import androidx.media3.extractor.metadata.ThumbnailMetadata;
import androidx.media3.extractor.metadata.mp4.SlowMotionData;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.text.SubtitleTranscodingExtractorOutput;
import com.google.common.collect.ImmutableList;
import com.google.common.math.LongMath;
import java.io.IOException;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Extracts data from the MP4 container format. */
@UnstableApi
public final class Mp4Extractor implements Extractor {

  /**
   * Creates a factory for {@link Mp4Extractor} instances with the provided {@link
   * SubtitleParser.Factory}.
   */
  public static ExtractorsFactory newFactory(SubtitleParser.Factory subtitleParserFactory) {
    return () -> new Extractor[] {new Mp4Extractor(subtitleParserFactory)};
  }

  /**
   * Flags controlling the behavior of the extractor. Possible flag values are {@link
   * #FLAG_WORKAROUND_IGNORE_EDIT_LISTS}, {@link #FLAG_READ_SEF_DATA}, {@link
   * #FLAG_MARK_FIRST_VIDEO_TRACK_WITH_MAIN_ROLE}, {@link #FLAG_EMIT_RAW_SUBTITLE_DATA}, {@link
   * #FLAG_READ_AUXILIARY_TRACKS}, {@link #FLAG_OMIT_TRACK_SAMPLE_TABLE}, {@link
   * #FLAG_DISABLE_ARTWORK_METADATA}, {@link #FLAG_DISABLE_HAGC_METADATA}, {@link
   * #FLAG_READ_XMP_METADATA}, and {@link #FLAG_EMIT_RAW_MEBX_DATA}.
   */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef(
      flag = true,
      value = {
        FLAG_WORKAROUND_IGNORE_EDIT_LISTS,
        FLAG_READ_SEF_DATA,
        FLAG_MARK_FIRST_VIDEO_TRACK_WITH_MAIN_ROLE,
        FLAG_EMIT_RAW_SUBTITLE_DATA,
        FLAG_READ_AUXILIARY_TRACKS,
        FLAG_OMIT_TRACK_SAMPLE_TABLE,
        FLAG_DISABLE_ARTWORK_METADATA,
        FLAG_DISABLE_HAGC_METADATA,
        FLAG_READ_XMP_METADATA,
        FLAG_EMIT_RAW_MEBX_DATA
      })
  public @interface Flags {}

  /** Flag to ignore any edit lists in the stream. */
  public static final int FLAG_WORKAROUND_IGNORE_EDIT_LISTS = 1;

  /**
   * Flag to extract {@link SlowMotionData} metadata from Samsung Extension Format (SEF) slow motion
   * videos.
   */
  public static final int FLAG_READ_SEF_DATA = 1 << 2;

  /**
   * Flag to mark the first video track encountered as {@link C#ROLE_FLAG_MAIN} and all subsequent
   * video tracks as {@link C#ROLE_FLAG_ALTERNATE}.
   */
  public static final int FLAG_MARK_FIRST_VIDEO_TRACK_WITH_MAIN_ROLE = 1 << 3;

  public static final int FLAG_EMIT_RAW_SUBTITLE_DATA = 1 << 4;

  /**
   * Flag to extract the auxiliary tracks from the MP4 With Auxiliary Tracks Extension (MP4-AT) file
   * format.
   *
   * <p>Either primary video tracks or auxiliary tracks (but not both) will be extracted based on
   * the flag.
   *
   * <p>If the flag is set but the auxiliary tracks are not present, then it fallbacks to extract
   * primary tracks instead.
   *
   * <p>See the file format at https://developer.android.com/media/platform/mp4-at-file-format.
   */
  public static final int FLAG_READ_AUXILIARY_TRACKS = 1 << 6;

  /**
   * Flag to omit allocating and populating the large per-sample arrays (offsets, sizes, timestamps,
   * flags) within {@link TrackSampleTable}. This is used to reduce memory consumption in metadata
   * retrieval scenarios where individual sample data is not required.
   *
   * <p>When set, no samples are read and track {@link Format} instances are populated solely from
   * container headers (for example, MPEG audio tracks report {@link MimeTypes#AUDIO_MPEG} rather
   * than layer-specific MIME types, and DTS tracks report the container's base DTS MIME type).
   */
  public static final int FLAG_OMIT_TRACK_SAMPLE_TABLE = 1 << 8;

  /** Flag to disable parsing of artwork metadata. */
  public static final int FLAG_DISABLE_ARTWORK_METADATA = 1 << 9;

  /** Flag to disable parsing of HAGC (ST 2094-50) metadata. */
  public static final int FLAG_DISABLE_HAGC_METADATA = 1 << 10;

  /**
   * Flag to extract Adobe XMP metadata.
   *
   * <p>If set, the extractor will peek for a top-level uuid box containing XMP metadata immediately
   * following the moov box, and expose it inside {@link Format#metadata} for all tracks.
   */
  public static final int FLAG_READ_XMP_METADATA = 1 << 11;

  /**
   * Flag to emit {@code mebx} tracks as raw {@link MimeTypes#APPLICATION_MEBX} tracks without
   * converting {@code it35} keys to {@link MimeTypes#APPLICATION_ITUT_T35} or unboxing sample
   * payloads, regardless of whether {@link #FLAG_DISABLE_HAGC_METADATA} is set.
   */
  public static final int FLAG_EMIT_RAW_MEBX_DATA = 1 << 12;

  /** The maximum number of sync samples to scan when searching for a thumbnail. */
  private static final int MAX_SYNC_SAMPLES_TO_SCAN_FOR_THUMBNAIL = 20;

  /** The maximum duration to scan for a thumbnail, in microseconds. */
  private static final long MAX_DURATION_US_TO_SCAN_FOR_THUMBNAIL = 10_000_000L;

  /**
   * @deprecated Use {@link #newFactory(SubtitleParser.Factory)} instead.
   */
  @Deprecated
  public static final ExtractorsFactory FACTORY =
      () ->
          new Extractor[] {
            new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, FLAG_EMIT_RAW_SUBTITLE_DATA)
          };

  /** Parser states. */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef({
    STATE_READING_ATOM_HEADER,
    STATE_READING_ATOM_PAYLOAD,
    STATE_READING_SAMPLE,
    STATE_READING_SEF,
    STATE_READING_QUICKTIME_CHAPTERS,
  })
  private @interface State {}

  private static final int STATE_READING_ATOM_HEADER = 0;
  private static final int STATE_READING_ATOM_PAYLOAD = 1;
  private static final int STATE_READING_SAMPLE = 2;
  private static final int STATE_READING_SEF = 3;
  private static final int STATE_READING_QUICKTIME_CHAPTERS = 4;

  /** Supported file types. */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @Target(TYPE_USE)
  @IntDef({FILE_TYPE_MP4, FILE_TYPE_QUICKTIME})
  private @interface FileType {}

  private static final int FILE_TYPE_MP4 = 0;
  private static final int FILE_TYPE_QUICKTIME = 1;

  /**
   * When seeking within the source, if the offset is greater than or equal to this value (or the
   * offset is negative), the source will be reloaded.
   */
  private static final long RELOAD_MINIMUM_SEEK_DISTANCE = 256 * 1024;

  /**
   * For poorly interleaved streams, the maximum byte difference one track is allowed to be read
   * ahead before the source will be reloaded at a new position to read another track.
   */
  private static final long MAXIMUM_READ_AHEAD_BYTES_STREAM = 10 * 1024 * 1024;

  /**
   * Maximum number of samples to scan in {@link #mayRequireReloadToLaggingTrack} before falling
   * back to {@link #calculateAccumulatedSampleSizes} to bound per-sample overhead.
   */
  private static final int MAX_SAMPLES_TO_SCAN_FOR_READ_AHEAD = 64;

  private final SubtitleParser.Factory subtitleParserFactory;
  private final @Flags int flags;
  private final boolean omitTrackSampleTable;

  // Temporary arrays.
  private final ParsableByteArray nalStartCode;
  private final ParsableByteArray nalPrefix;
  private final ParsableByteArray scratch;

  private final ParsableByteArray atomHeader;
  private final ArrayDeque<ContainerBox> containerAtoms;
  private final SefReader sefReader;
  private final List<Metadata.Entry> slowMotionMetadataEntries;
  private final List<TrackSampleTable> chapterSampleTables;
  private final List<Chapter> quickTimeChapters;

  private ImmutableList<SniffFailure> lastSniffFailures;
  private @State int parserState;
  private int atomType;
  private long atomSize;
  private int atomHeaderBytesRead;
  private @Nullable ParsableByteArray atomData;
  private @Nullable XmpData xmpData;

  private int sampleTrackIndex;
  private int sampleBytesRead;
  private int sampleBytesWritten;
  private int sampleCurrentNalBytesRemaining;
  private boolean isSampleDependedOn;
  private boolean seenFtypAtom;
  private boolean seekToAxteAtom;
  private long axteAtomOffset;
  private boolean readingAuxiliaryTracks;
  private boolean moovAtomProcessed;
  private int chapterTrackIndex;
  private int chapterSampleIndex;

  // Used when auxiliary tracks samples are in the auxiliary tracks MP4 (inside axte atom).
  private long sampleOffsetForAuxiliaryTracks;

  // Extractor outputs.
  private ExtractorOutput extractorOutput;
  private @Nullable SubtitleTranscodingExtractorOutput subtitleTranscodingExtractorOutput;
  private Mp4Track[] tracks;

  private long @Nullable [][] accumulatedSampleSizes;
  private @FileType int fileType;

  /**
   * @deprecated Use {@link #Mp4Extractor(SubtitleParser.Factory)} instead
   */
  @Deprecated
  public Mp4Extractor() {
    this(SubtitleParser.Factory.UNSUPPORTED, /* flags= */ FLAG_EMIT_RAW_SUBTITLE_DATA);
  }

  /**
   * Creates a new extractor for unfragmented MP4 streams.
   *
   * @param subtitleParserFactory The {@link SubtitleParser.Factory} for parsing subtitles during
   *     extraction.
   */
  public Mp4Extractor(SubtitleParser.Factory subtitleParserFactory) {
    this(subtitleParserFactory, /* flags= */ 0);
  }

  /**
   * @deprecated Use {@link #Mp4Extractor(SubtitleParser.Factory, int)} instead
   */
  @Deprecated
  public Mp4Extractor(@Flags int flags) {
    this(SubtitleParser.Factory.UNSUPPORTED, flags);
  }

  /**
   * Creates a new extractor for unfragmented MP4 streams, using the specified flags to control the
   * extractor's behavior.
   *
   * @param subtitleParserFactory The {@link SubtitleParser.Factory} for parsing subtitles during
   *     extraction.
   * @param flags Flags that control the extractor's behavior.
   */
  public Mp4Extractor(SubtitleParser.Factory subtitleParserFactory, @Flags int flags) {
    this.subtitleParserFactory = subtitleParserFactory;
    this.flags = flags;
    omitTrackSampleTable = (flags & FLAG_OMIT_TRACK_SAMPLE_TABLE) != 0;
    lastSniffFailures = ImmutableList.of();
    parserState =
        ((flags & FLAG_READ_SEF_DATA) != 0) ? STATE_READING_SEF : STATE_READING_ATOM_HEADER;
    sefReader = new SefReader();
    slowMotionMetadataEntries = new ArrayList<>();
    atomHeader = new ParsableByteArray(Mp4Box.LONG_HEADER_SIZE);
    containerAtoms = new ArrayDeque<>();
    nalStartCode = new ParsableByteArray(NalUnitUtil.NAL_START_CODE);
    nalPrefix = new ParsableByteArray(6);
    scratch = new ParsableByteArray();
    sampleTrackIndex = C.INDEX_UNSET;
    extractorOutput = ExtractorOutput.PLACEHOLDER;
    tracks = new Mp4Track[0];
    chapterSampleTables = new ArrayList<>();
    quickTimeChapters = new ArrayList<>();
  }

  @Override
  public boolean sniff(ExtractorInput input) throws IOException {
    @Nullable SniffFailure sniffFailure = Sniffer.sniffUnfragmented(input);
    lastSniffFailures = sniffFailure != null ? ImmutableList.of(sniffFailure) : ImmutableList.of();
    return sniffFailure == null;
  }

  @Override
  public ImmutableList<SniffFailure> getSniffFailureDetails() {
    return lastSniffFailures;
  }

  @Override
  public void init(ExtractorOutput output) {
    if ((flags & FLAG_EMIT_RAW_SUBTITLE_DATA) == 0) {
      subtitleTranscodingExtractorOutput =
          new SubtitleTranscodingExtractorOutput(output, subtitleParserFactory);
      extractorOutput = subtitleTranscodingExtractorOutput;
    } else {
      extractorOutput = output;
    }
  }

  @Override
  public void seek(long position, long timeUs) {
    containerAtoms.clear();
    atomHeaderBytesRead = 0;
    atomData = null;
    sampleTrackIndex = C.INDEX_UNSET;
    sampleBytesRead = 0;
    sampleBytesWritten = 0;
    sampleCurrentNalBytesRemaining = 0;
    isSampleDependedOn = false;
    moovAtomProcessed = false;
    xmpData = null;
    chapterTrackIndex = 0;
    chapterSampleIndex = 0;
    chapterSampleTables.clear();
    quickTimeChapters.clear();
    if (position == 0) {
      readingAuxiliaryTracks = false;
      sampleOffsetForAuxiliaryTracks = 0;
      // Reading the SEF data occurs before normal MP4 parsing. Therefore we can not transition to
      // reading the atom header until that has completed.
      if (parserState != STATE_READING_SEF) {
        enterReadingAtomHeaderState();
      } else {
        sefReader.reset();
        slowMotionMetadataEntries.clear();
      }
    } else {
      for (Mp4Track track : tracks) {
        updateSampleIndex(track, timeUs);
        if (track.trueHdSampleRechunker != null) {
          track.trueHdSampleRechunker.reset();
        }
      }
    }
    if (subtitleTranscodingExtractorOutput != null) {
      subtitleTranscodingExtractorOutput.resetSubtitleParsers();
    }
  }

  @Override
  public void release() {
    // Do nothing
  }

  @Override
  public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
    if (omitTrackSampleTable && moovAtomProcessed) {
      return RESULT_END_OF_INPUT;
    }
    while (true) {
      switch (parserState) {
        case STATE_READING_ATOM_HEADER:
          if (!readAtomHeader(input)) {
            return RESULT_END_OF_INPUT;
          }
          break;
        case STATE_READING_ATOM_PAYLOAD:
          if (readAtomPayload(input, seekPosition)) {
            return RESULT_SEEK;
          }
          break;
        case STATE_READING_SAMPLE:
          return readSample(input, seekPosition);
        case STATE_READING_SEF:
          return readSefData(input, seekPosition);
        case STATE_READING_QUICKTIME_CHAPTERS:
          return readQuickTimeChapters(input, seekPosition);
        default:
          throw new IllegalStateException();
      }
    }
  }

  /**
   * Returns the list of sample timestamps of a {@code trackId}, in microseconds.
   *
   * @param trackId The id of the track to get the sample timestamps.
   * @return The corresponding sample timestmaps of the track.
   */
  public long[] getSampleTimestampsUs(int trackId) {
    if (tracks.length <= trackId) {
      return new long[0];
    }
    return tracks[trackId].sampleTable.timestampsUs;
  }

  // Private methods.

  private void enterReadingAtomHeaderState() {
    parserState = STATE_READING_ATOM_HEADER;
    atomHeaderBytesRead = 0;
  }

  private boolean readAtomHeader(ExtractorInput input) throws IOException {
    if (atomHeaderBytesRead == 0) {
      // Read the standard length atom header.
      if (!input.readFully(atomHeader.getData(), 0, Mp4Box.HEADER_SIZE, true)) {
        return false;
      }
      atomHeaderBytesRead = Mp4Box.HEADER_SIZE;
      atomHeader.setPosition(0);
      atomSize = atomHeader.readUnsignedInt();
      atomType = atomHeader.readInt();
    }

    if (atomSize == Mp4Box.DEFINES_LARGE_SIZE) {
      // Read the large size.
      int headerBytesRemaining = Mp4Box.LONG_HEADER_SIZE - Mp4Box.HEADER_SIZE;
      input.readFully(atomHeader.getData(), Mp4Box.HEADER_SIZE, headerBytesRemaining);
      atomHeaderBytesRead += headerBytesRemaining;
      atomSize = atomHeader.readUnsignedLongToLong();
    } else if (atomSize == Mp4Box.EXTENDS_TO_END_SIZE) {
      // The atom extends to the end of the file. Note that if the atom is within a container we can
      // work out its size even if the input length is unknown.
      long endPosition = input.getLength();
      if (endPosition == C.LENGTH_UNSET) {
        @Nullable ContainerBox containerAtom = containerAtoms.peek();
        if (containerAtom != null) {
          endPosition = containerAtom.endPosition;
        }
      }
      if (endPosition != C.LENGTH_UNSET) {
        atomSize = endPosition - input.getPosition() + atomHeaderBytesRead;
      }
    }

    if (atomSize < atomHeaderBytesRead) {
      if (atomType == Mp4Box.TYPE_free && atomHeaderBytesRead == Mp4Box.HEADER_SIZE) {
        // Workaround for writers that could create a malformed 'free' box with a size less than
        // its header, causing file corruption. [See internal: b/438187097].
        atomSize = atomHeaderBytesRead;
      } else {
        throw ParserException.createForUnsupportedContainerFeature(
            "Atom size less than header length (unsupported).");
      }
    }

    if (shouldParseContainerAtom(atomType)) {
      long endPosition = input.getPosition() + atomSize - atomHeaderBytesRead;
      if (atomSize != atomHeaderBytesRead && atomType == Mp4Box.TYPE_meta) {
        maybeSkipRemainingMetaAtomHeaderBytes(input);
      }
      containerAtoms.push(new ContainerBox(atomType, endPosition));
      if (atomSize == atomHeaderBytesRead) {
        processAtomEnded(input, endPosition);
      } else {
        // Start reading the first child atom.
        enterReadingAtomHeaderState();
      }
    } else if (shouldParseLeafAtom(atomType)) {
      if (atomHeaderBytesRead != Mp4Box.HEADER_SIZE) {
        throw ParserException.createForUnsupportedContainerFeature(
            "Leaf atom defines extended atom size (unsupported).");
      }
      if (atomSize > Integer.MAX_VALUE) {
        throw ParserException.createForUnsupportedContainerFeature(
            "Leaf atom with length > 2147483647 (unsupported).");
      }
      ParsableByteArray atomData = new ParsableByteArray((int) atomSize);
      System.arraycopy(atomHeader.getData(), 0, atomData.getData(), 0, Mp4Box.HEADER_SIZE);
      this.atomData = atomData;
      parserState = STATE_READING_ATOM_PAYLOAD;
    } else {
      atomData = null;
      parserState = STATE_READING_ATOM_PAYLOAD;
    }

    return true;
  }

  /**
   * Processes the atom payload.
   *
   * <p>If seek is required, {@code true} is returned and the caller should restart loading at the
   * position in {@code positionHolder}. Otherwise the atom is read/skipped.
   */
  private boolean readAtomPayload(ExtractorInput input, PositionHolder positionHolder)
      throws IOException {
    long atomPayloadSize = atomSize - atomHeaderBytesRead;
    long atomEndPosition = input.getPosition() + atomPayloadSize;
    boolean seekRequired = false;
    @Nullable ParsableByteArray atomData = this.atomData;
    if (atomData != null) {
      input.readFully(atomData.getData(), atomHeaderBytesRead, (int) atomPayloadSize);
      this.atomData = null; // Release reference to allow GC once the atom is processed.
      if (atomType == Mp4Box.TYPE_ftyp) {
        seenFtypAtom = true;
        fileType = processFtypAtom(atomData);
      } else if (!containerAtoms.isEmpty()) {
        containerAtoms.peek().add(new Mp4Box.LeafBox(atomType, atomData));
      }
    } else {
      if (!seenFtypAtom && atomType == Mp4Box.TYPE_mdat) {
        // The original QuickTime specification did not require files to begin with the ftyp atom.
        // See https://developer.apple.com/standards/qtff-2001.pdf.
        fileType = FILE_TYPE_QUICKTIME;
      }
      // We don't need the data. Skip or seek, depending on how large the atom is.
      if (atomPayloadSize < RELOAD_MINIMUM_SEEK_DISTANCE) {
        input.skipFully((int) atomPayloadSize);
      } else {
        positionHolder.position = input.getPosition() + atomPayloadSize;
        seekRequired = true;
      }
    }
    processAtomEnded(input, atomEndPosition);
    if (seekToAxteAtom) {
      readingAuxiliaryTracks = true;
      positionHolder.position = axteAtomOffset;
      seekRequired = true;
      seekToAxteAtom = false;
    }
    return seekRequired && parserState != STATE_READING_SAMPLE;
  }

  private @ReadResult int readSefData(ExtractorInput input, PositionHolder seekPosition)
      throws IOException {
    @ReadResult int result = sefReader.read(input, seekPosition, slowMotionMetadataEntries);
    if (result == RESULT_SEEK && seekPosition.position == 0) {
      enterReadingAtomHeaderState();
    }
    return result;
  }

  private void maybePeekUuidXmpMetadata(ExtractorInput input, long moovEndPosition) {
    if ((flags & FLAG_READ_XMP_METADATA) == 0 || input.getPosition() != moovEndPosition) {
      return;
    }
    // We expect uuid immediately after moov.
    try {
      scratch.reset(/* limit= */ Mp4Box.HEADER_SIZE);
      input.peekFully(scratch.getData(), /* offset= */ 0, /* length= */ Mp4Box.HEADER_SIZE);
      long size = scratch.readUnsignedInt();
      int type = scratch.readInt();
      if (type == Mp4Box.TYPE_uuid) {
        int headerSize = Mp4Box.HEADER_SIZE;
        if (size == Mp4Box.DEFINES_LARGE_SIZE) {
          scratch.reset(/* limit= */ 8);
          input.peekFully(scratch.getData(), /* offset= */ 0, /* length= */ 8);
          size = scratch.readUnsignedLongToLong();
          headerSize = Mp4Box.LONG_HEADER_SIZE;
        } else if (size == Mp4Box.EXTENDS_TO_END_SIZE) {
          return;
        }

        long payloadSize = size - headerSize;
        if (payloadSize > 16 && payloadSize <= 2 * 1024 * 1024) { // Only read up to 2MB.
          scratch.reset(/* limit= */ 16);
          input.peekFully(scratch.getData(), /* offset= */ 0, /* length= */ 16);
          if (scratch.readLong() == XmpData.XMP_UUID.getMostSignificantBits()
              && scratch.readLong() == XmpData.XMP_UUID.getLeastSignificantBits()) {
            byte[] xmpDataBytes = new byte[(int) (payloadSize - 16)];
            input.peekFully(xmpDataBytes, /* offset= */ 0, /* length= */ xmpDataBytes.length);
            xmpData = new XmpData(xmpDataBytes);
          }
        }
      }
    } catch (IOException | RuntimeException e) {
      // Ignore peek failures, we shouldn't fail moov parsing!
    } finally {
      input.resetPeekPosition();
    }
  }

  private void processAtomEnded(ExtractorInput input, long atomEndPosition) throws ParserException {
    while (!containerAtoms.isEmpty() && containerAtoms.peek().endPosition == atomEndPosition) {
      ContainerBox containerAtom = containerAtoms.pop();
      if (containerAtom.type == Mp4Box.TYPE_moov) {
        maybePeekUuidXmpMetadata(input, containerAtom.endPosition);
        // We've reached the end of the moov atom. Process it and prepare to read samples.
        processMoovAtom(containerAtom);
        containerAtoms.clear();
        moovAtomProcessed = true;
        if (!seekToAxteAtom && !omitTrackSampleTable) {
          parserState =
              !chapterSampleTables.isEmpty()
                  ? STATE_READING_QUICKTIME_CHAPTERS
                  : STATE_READING_SAMPLE;
        }
      } else if (!containerAtoms.isEmpty()) {
        containerAtoms.peek().add(containerAtom);
      }
    }
    if (parserState != STATE_READING_QUICKTIME_CHAPTERS && parserState != STATE_READING_SAMPLE) {
      enterReadingAtomHeaderState();
    }
  }

  /**
   * Processes moov atom and updates the stored track metadata.
   *
   * <p>The processing is aborted if the axte.moov atom needs to be processed instead.
   */
  private void processMoovAtom(ContainerBox moov) throws ParserException {
    // Process metadata first to determine whether to abort processing and seek to the axte atom.
    @Nullable Metadata mdtaMetadata = null;
    Mp4Box.@Nullable ContainerBox meta = moov.getContainerBoxOfType(Mp4Box.TYPE_meta);
    List<@C.AuxiliaryTrackType Integer> auxiliaryTrackTypesForAuxiliaryTracks = new ArrayList<>();
    if (meta != null) {
      mdtaMetadata = BoxParser.parseMdtaFromMeta(meta);
      if (readingAuxiliaryTracks) {
        checkNotNull(mdtaMetadata);
        maybeSetDefaultSampleOffsetForAuxiliaryTracks(mdtaMetadata);
        auxiliaryTrackTypesForAuxiliaryTracks =
            getAuxiliaryTrackTypesForAuxiliaryTracks(mdtaMetadata);
      } else if (shouldSeekToAxteAtom(mdtaMetadata)) {
        seekToAxteAtom = true;
        return;
      }
    }
    int firstVideoTrackIndex = C.INDEX_UNSET;
    long durationUs = C.TIME_UNSET;
    List<Mp4Track> tracks = new ArrayList<>();

    // Process remaining metadata.
    boolean isQuickTime = fileType == FILE_TYPE_QUICKTIME;
    GaplessInfoHolder gaplessInfoHolder = new GaplessInfoHolder();
    @Nullable Metadata udtaMetadata = null;
    Mp4Box.@Nullable LeafBox udta = moov.getLeafBoxOfType(Mp4Box.TYPE_udta);
    if (udta != null) {
      udtaMetadata =
          BoxParser.parseUdta(
              udta, /* ignoreArtwork= */ (flags & FLAG_DISABLE_ARTWORK_METADATA) != 0);
      gaplessInfoHolder.setFromMetadata(udtaMetadata);
    }

    Metadata mvhdMetadata =
        new Metadata(
            BoxParser.parseMvhd(checkNotNull(moov.getLeafBoxOfType(Mp4Box.TYPE_mvhd)).data));

    boolean ignoreEditLists = (flags & FLAG_WORKAROUND_IGNORE_EDIT_LISTS) != 0;
    List<TrackSampleTable> trackSampleTables =
        parseTraks(
            moov,
            gaplessInfoHolder,
            /* duration= */ C.TIME_UNSET,
            /* drmInitData= */ null,
            ignoreEditLists,
            isQuickTime,
            /* modifyTrackFunction= */ track -> {
              if (track == null) {
                return null;
              }
              if ((flags & FLAG_EMIT_RAW_MEBX_DATA) == 0) {
                track = BoxParser.maybeConvertMebxTrackToIt35(track);
                if (track == null) {
                  return null;
                }
              }
              if ((flags & FLAG_DISABLE_HAGC_METADATA) != 0
                  && CodecSpecificDataUtil.isHagcTrack(track.format)) {
                return null;
              }
              return track;
            },
            omitTrackSampleTable);

    if (readingAuxiliaryTracks) {
      checkState(
          auxiliaryTrackTypesForAuxiliaryTracks.size() == trackSampleTables.size(),
          String.format(
              Locale.US,
              "The number of auxiliary track types from metadata (%d) is not same as the number of"
                  + " auxiliary tracks (%d)",
              auxiliaryTrackTypesForAuxiliaryTracks.size(),
              trackSampleTables.size()));
    }

    chapterSampleTables.clear();
    if (!omitTrackSampleTable) {
      List<Integer> chapterTrackIds = new ArrayList<>();
      for (TrackSampleTable table : trackSampleTables) {
        if (table.track.chapterTrackId != C.INDEX_UNSET
            && !chapterTrackIds.contains(table.track.chapterTrackId)) {
          chapterTrackIds.add(table.track.chapterTrackId);
        }
      }
      for (TrackSampleTable table : trackSampleTables) {
        if (chapterTrackIds.contains(table.track.id)) {
          chapterSampleTables.add(table);
        }
      }
    }

    int trackIndex = 0;
    String containerMimeType = getContainerMimeType(trackSampleTables);
    for (int i = 0; i < trackSampleTables.size(); i++) {
      TrackSampleTable trackSampleTable = trackSampleTables.get(i);
      if (trackSampleTable.sampleCount == 0) {
        continue;
      }
      Track track = trackSampleTable.track;
      if (!track.shouldBeExposed) {
        continue;
      }
      Mp4Track mp4Track =
          new Mp4Track(track, trackSampleTable, extractorOutput.track(trackIndex++, track.type));
      long trackDurationUs = getTrackDurationUs(track, trackSampleTable);
      mp4Track.trackOutput.durationUs(trackDurationUs);
      durationUs = max(durationUs, trackDurationUs);

      int maxInputSize;
      if (MimeTypes.AUDIO_TRUEHD.equals(track.format.sampleMimeType)) {
        // TrueHD groups samples per chunks of TRUEHD_RECHUNK_SAMPLE_COUNT samples.
        maxInputSize = trackSampleTable.maximumSize * Ac3Util.TRUEHD_RECHUNK_SAMPLE_COUNT;
      } else {
        // Each sample has up to three bytes of overhead for the start code that replaces its
        // length. Allow ten source samples per output sample, like the platform extractor.
        maxInputSize = trackSampleTable.maximumSize + 3 * 10;
      }

      Format.Builder formatBuilder = track.format.buildUpon();
      formatBuilder.setMaxInputSize(maxInputSize);
      if (track.type == C.TRACK_TYPE_VIDEO) {
        @C.RoleFlags int roleFlags = track.format.roleFlags;
        if ((flags & FLAG_MARK_FIRST_VIDEO_TRACK_WITH_MAIN_ROLE) != 0) {
          roleFlags |=
              firstVideoTrackIndex == C.INDEX_UNSET ? C.ROLE_FLAG_MAIN : C.ROLE_FLAG_ALTERNATE;
        }
        if (readingAuxiliaryTracks) {
          roleFlags |= C.ROLE_FLAG_AUXILIARY;
          formatBuilder.setAuxiliaryTrackType(auxiliaryTrackTypesForAuxiliaryTracks.get(i));
        }
        formatBuilder.setRoleFlags(roleFlags);
      }

      @Nullable Metadata thumbnailMetadata = null;
      long thumbnailPresentationTimeUs =
          findBestThumbnailPresentationTimeUs(trackSampleTable, trackDurationUs);
      if (thumbnailPresentationTimeUs != C.TIME_UNSET) {
        thumbnailMetadata = new Metadata(new ThumbnailMetadata(thumbnailPresentationTimeUs));
      }

      MetadataUtil.setFormatGaplessInfo(track.type, gaplessInfoHolder, formatBuilder);
      MetadataUtil.setFormatMetadata(
          track.type,
          mdtaMetadata,
          formatBuilder,
          track.format.metadata,
          slowMotionMetadataEntries.isEmpty() ? null : new Metadata(slowMotionMetadataEntries),
          udtaMetadata,
          mvhdMetadata,
          thumbnailMetadata,
          xmpData != null ? new Metadata(xmpData) : null);
      formatBuilder.setContainerMimeType(containerMimeType);
      Format format = formatBuilder.build();
      // The moov and esds boxes don't contain enough information to distinguish between MPEG
      // audio layers 1, 2 and 3, but the distinction is important to select the right MIME type
      // for MediaCodec decoders (and other decoders that handle the same audio/mpeg-L1 and
      // audio/mpeg-L2 MIME types). DTS has a similar problem where we can't distinguish DTS,
      // DTS-HD and DTS Express. So we store the format with a placeholder MIME for now, and then
      // update the MIME type and pass it to TrackOutput.format(...) based on the info in the first
      // sample.
      boolean needsSamplesForMimeType =
          Objects.equals(track.format.sampleMimeType, MimeTypes.AUDIO_MPEG)
              || DtsUtil.isDtsBaseAudioMimeType(track.format.sampleMimeType);
      boolean needsChapterMetadata = false;
      if (track.chapterTrackId != C.INDEX_UNSET) {
        for (TrackSampleTable chapterSampleTable : chapterSampleTables) {
          if (chapterSampleTable.track.id == track.chapterTrackId) {
            needsChapterMetadata = true;
            break;
          }
        }
      }
      if (!omitTrackSampleTable && (needsSamplesForMimeType || needsChapterMetadata)) {
        mp4Track.pendingFormat = format;
      } else {
        mp4Track.trackOutput.format(format);
      }

      if (track.type == C.TRACK_TYPE_VIDEO && firstVideoTrackIndex == C.INDEX_UNSET) {
        firstVideoTrackIndex = tracks.size();
      }
      tracks.add(mp4Track);
    }
    this.tracks = tracks.toArray(new Mp4Track[0]);
    accumulatedSampleSizes =
        isEnabled(FLAG_LAZY_ACCUMULATED_SAMPLE_SIZES) || omitTrackSampleTable
            ? null
            : calculateAccumulatedSampleSizes(this.tracks);
    xmpData = null; // Release reference to allow GC once attached to track formats.

    extractorOutput.endTracks();
    extractorOutput.seekMap(new Mp4SeekMap(durationUs, this.tracks, firstVideoTrackIndex));
  }

  /**
   * Returns the duration of the track in microseconds.
   *
   * <p>If no edit list is applied to the samples, the {@code mdhd} duration is preferred because it
   * is expressed in the track's own timescale, which is typically finer than the movie timescale
   * used for the {@code tkhd} duration. However, if {@code mdhd} is shorter than {@code tkhd} by
   * more than one {@link Track#movieTimescale} tick, {@code mdhd} is likely under-reported and
   * {@link Track#durationUs} (from {@code tkhd}) is used instead. If an edit list is applied, the
   * {@code tkhd} duration reflects the edited presentation duration and is used instead.
   */
  private static long getTrackDurationUs(Track track, TrackSampleTable trackSampleTable) {
    if (track.editListDurations == null && track.mediaDurationUs != C.TIME_UNSET) {
      if (!isEnabled(FLAG_IGNORE_SHORT_MP4_MDHD_DURATION)
          || track.durationUs == C.TIME_UNSET
          || track.movieTimescale <= 0) {
        return track.mediaDurationUs;
      }
      long movieTimescaleTickUs =
          Util.scaleLargeValue(1, C.MICROS_PER_SECOND, track.movieTimescale, RoundingMode.CEILING);
      return track.mediaDurationUs >= track.durationUs - movieTimescaleTickUs
          ? track.mediaDurationUs
          : track.durationUs;
    }
    return track.durationUs != C.TIME_UNSET ? track.durationUs : trackSampleTable.durationUs;
  }

  private static long findBestThumbnailPresentationTimeUs(
      TrackSampleTable sampleTable, long durationUs) {
    if (!MimeTypes.isVideo(sampleTable.track.format.sampleMimeType)
        || !sampleTable.hasSampleTableData()) {
      return C.TIME_UNSET;
    }

    int bestSampleIndex = -1;
    int maxSampleSize = 0;

    int syncSampleCount =
        sampleTable.hasOnlySyncSamples
            ? sampleTable.sampleCount
            : sampleTable.syncSampleIndices.length;
    int scanLimit = min(syncSampleCount, MAX_SYNC_SAMPLES_TO_SCAN_FOR_THUMBNAIL);
    checkState(durationUs != C.TIME_UNSET);
    long maxDurationUsToScan = min(durationUs, MAX_DURATION_US_TO_SCAN_FOR_THUMBNAIL);

    for (int i = 0; i < scanLimit; i++) {
      int sampleIndex = sampleTable.hasOnlySyncSamples ? i : sampleTable.syncSampleIndices[i];
      long timestampUs = sampleTable.timestampsUs[sampleIndex];

      if (timestampUs > maxDurationUsToScan) {
        break;
      }

      if (timestampUs >= 0 && sampleTable.sizes[sampleIndex] > maxSampleSize) {
        maxSampleSize = sampleTable.sizes[sampleIndex];
        bestSampleIndex = sampleIndex;
      }
    }

    return bestSampleIndex == -1 ? C.TIME_UNSET : sampleTable.timestampsUs[bestSampleIndex];
  }

  private boolean shouldSeekToAxteAtom(@Nullable Metadata mdtaMetadata) {
    if (mdtaMetadata == null || (flags & FLAG_READ_AUXILIARY_TRACKS) == 0) {
      return false;
    }
    @Nullable MdtaMetadataEntry axteAtomOffsetMetadata =
        mdtaMetadata.getFirstMatchingEntry(
            MdtaMetadataEntry.class,
            mdtaEntry -> mdtaEntry.key.equals(MdtaMetadataEntry.KEY_AUXILIARY_TRACKS_OFFSET));
    if (axteAtomOffsetMetadata == null) {
      return false;
    }
    long offset = new ParsableByteArray(axteAtomOffsetMetadata.value).readUnsignedLongToLong();
    if (offset <= 0) {
      return false;
    }
    axteAtomOffset = offset;
    return true;
  }

  /**
   * Sets the sample offset for the auxiliary tracks, if the samples are in the auxiliary tracks MP4
   * (inside axte atom).
   */
  private void maybeSetDefaultSampleOffsetForAuxiliaryTracks(Metadata metadata) {
    @Nullable MdtaMetadataEntry samplesInterleavedMetadata =
        metadata.getFirstMatchingEntry(
            MdtaMetadataEntry.class,
            mdtaEntry -> mdtaEntry.key.equals(MdtaMetadataEntry.KEY_AUXILIARY_TRACKS_INTERLEAVED));
    if (samplesInterleavedMetadata != null
        && samplesInterleavedMetadata.value[0] == AUXILIARY_TRACKS_SAMPLES_NOT_INTERLEAVED) {
      sampleOffsetForAuxiliaryTracks = axteAtomOffset + 16; // 16 bits for axte atom header
    }
  }

  private List<@C.AuxiliaryTrackType Integer> getAuxiliaryTrackTypesForAuxiliaryTracks(
      Metadata metadata) {
    MdtaMetadataEntry trackTypesMetadata =
        checkNotNull(
            metadata.getFirstMatchingEntry(
                MdtaMetadataEntry.class,
                mdtaEntry -> mdtaEntry.key.equals(MdtaMetadataEntry.KEY_AUXILIARY_TRACKS_MAP)));
    List<Integer> auxiliaryTrackTypesFromMap = trackTypesMetadata.getAuxiliaryTrackTypesFromMap();
    List<@C.AuxiliaryTrackType Integer> auxiliaryTrackTypes =
        new ArrayList<>(auxiliaryTrackTypesFromMap.size());
    for (int i = 0; i < auxiliaryTrackTypesFromMap.size(); i++) {
      @C.AuxiliaryTrackType int auxiliaryTrackType;
      switch (auxiliaryTrackTypesFromMap.get(i)) {
        case 0:
          auxiliaryTrackType = AUXILIARY_TRACK_TYPE_ORIGINAL;
          break;
        case 1:
          auxiliaryTrackType = AUXILIARY_TRACK_TYPE_DEPTH_LINEAR;
          break;
        case 2:
          auxiliaryTrackType = AUXILIARY_TRACK_TYPE_DEPTH_INVERSE;
          break;
        case 3:
          auxiliaryTrackType = C.AUXILIARY_TRACK_TYPE_DEPTH_METADATA;
          break;
        default:
          auxiliaryTrackType = AUXILIARY_TRACK_TYPE_UNDEFINED;
      }
      auxiliaryTrackTypes.add(auxiliaryTrackType);
    }
    return auxiliaryTrackTypes;
  }

  /**
   * Attempts to extract the next sample in the current mdat atom for the specified track.
   *
   * <p>Returns {@link #RESULT_SEEK} if the source should be reloaded from the position in {@code
   * positionHolder}.
   *
   * <p>Returns {@link #RESULT_END_OF_INPUT} if no samples are left. Otherwise, returns {@link
   * #RESULT_CONTINUE}.
   *
   * @param input The {@link ExtractorInput} from which to read data.
   * @param positionHolder If {@link #RESULT_SEEK} is returned, this holder is updated to hold the
   *     position of the required data.
   * @return One of the {@code RESULT_*} flags in {@link Extractor}.
   * @throws IOException If an error occurs reading from the input.
   */
  private int readSample(ExtractorInput input, PositionHolder positionHolder) throws IOException {
    long inputPosition = input.getPosition();
    if (sampleTrackIndex == C.INDEX_UNSET) {
      sampleTrackIndex = getTrackIndexOfNextReadSample(inputPosition);
      if (sampleTrackIndex == C.INDEX_UNSET) {
        return RESULT_END_OF_INPUT;
      }
    }
    Mp4Track track = tracks[sampleTrackIndex];
    TrackOutput trackOutput = track.trackOutput;
    int sampleIndex = track.sampleIndex;
    long position = track.sampleTable.offsets[sampleIndex] + sampleOffsetForAuxiliaryTracks;
    int sampleSize = track.sampleTable.sizes[sampleIndex];
    @Nullable TrueHdSampleRechunker trueHdSampleRechunker = track.trueHdSampleRechunker;
    long skipAmount = position - inputPosition + sampleBytesRead;
    if (skipAmount < 0 || skipAmount >= RELOAD_MINIMUM_SEEK_DISTANCE) {
      positionHolder.position = position;
      return RESULT_SEEK;
    }
    if (track.track.sampleTransformation == Track.TRANSFORMATION_CEA608_CDAT) {
      // The sample information is contained in a cdat atom. The header must be discarded for
      // committing.
      skipAmount += Mp4Box.HEADER_SIZE;
      sampleSize -= Mp4Box.HEADER_SIZE;
    }
    input.skipFully((int) skipAmount);
    if (!canReadWithinGopSampleDependencies(track.track.format)) {
      isSampleDependedOn = true;
    }
    boolean shouldOutputSample = true;
    if (track.track.nalUnitLengthFieldLength != 0) {
      // Zero the top three bytes of the array that we'll use to decode nal unit lengths, in case
      // they're only 1 or 2 bytes long.
      byte[] nalPrefixData = nalPrefix.getData();
      nalPrefixData[0] = 0;
      nalPrefixData[1] = 0;
      nalPrefixData[2] = 0;
      int nalUnitLengthFieldLengthDiff = 4 - track.track.nalUnitLengthFieldLength;
      // NAL units are length delimited, but the decoder requires start code delimited units.
      // Loop until we've written the sample to the track output, replacing length delimiters with
      // start codes as we encounter them.
      while (sampleBytesRead < sampleSize) {
        if (sampleCurrentNalBytesRemaining == 0) {
          int nalUnitPrefixLength = track.track.nalUnitLengthFieldLength;
          int numberOfBytesToDetermineSampleDependencies = 0;
          if (!isSampleDependedOn
              && nalUnitPrefixLength + NalUnitUtil.numberOfBytesInNalUnitHeader(track.track.format)
                  <= sampleSize - sampleBytesRead) {
            // Parsing sample dependencies needs the first few NAL unit bytes. Read them in the same
            // readFully call that reads the NAL length. This ensures sampleBytesRead,
            // sampleBytesWritten and isSampleDependedOn remain in a consistent state if we have
            // read failures.
            numberOfBytesToDetermineSampleDependencies =
                NalUnitUtil.numberOfBytesInNalUnitHeader(track.track.format);
            nalUnitPrefixLength =
                track.track.nalUnitLengthFieldLength + numberOfBytesToDetermineSampleDependencies;
          }
          // Read the NAL length so that we know where we find the next one.
          input.readFully(nalPrefixData, nalUnitLengthFieldLengthDiff, nalUnitPrefixLength);
          sampleBytesRead += nalUnitPrefixLength;
          nalPrefix.setPosition(0);
          int nalLengthInt = nalPrefix.readInt();
          if (nalLengthInt < 0) {
            throw ParserException.createForMalformedContainer(
                "Invalid NAL length", /* cause= */ null);
          }
          sampleCurrentNalBytesRemaining =
              nalLengthInt - numberOfBytesToDetermineSampleDependencies;
          // Write a start code for the current NAL unit.
          nalStartCode.setPosition(0);
          trackOutput.sampleData(nalStartCode, 4);
          sampleBytesWritten += 4;
          if (numberOfBytesToDetermineSampleDependencies > 0) {
            // Write the first NAL unit bytes that were read.
            trackOutput.sampleData(nalPrefix, numberOfBytesToDetermineSampleDependencies);
            sampleBytesWritten += numberOfBytesToDetermineSampleDependencies;
            // If any NAL unit that's part of this sample can be depended on, treat the entire
            // sample as depended on.
            if (NalUnitUtil.isDependedOn(
                nalPrefixData,
                /* offset= */ 4,
                /* length= */ numberOfBytesToDetermineSampleDependencies,
                track.track.format)) {
              isSampleDependedOn = true;
            }
          }
        } else {
          // Write the payload of the NAL unit.
          int writtenBytes = trackOutput.sampleData(input, sampleCurrentNalBytesRemaining, false);
          sampleBytesRead += writtenBytes;
          sampleBytesWritten += writtenBytes;
          sampleCurrentNalBytesRemaining -= writtenBytes;
        }
      }
      sampleSize = sampleBytesWritten;
    } else if (track.track.sampleTransformation == Track.TRANSFORMATION_MEBX_UNBOX) {
      scratch.reset(sampleSize);
      input.readFully(scratch.getData(), /* offset= */ 0, sampleSize);
      sampleBytesRead += sampleSize;
      if (BoxParser.positionAtMebxBoxPayload(scratch, track.track.mebxKeyId)) {
        sampleSize = scratch.bytesLeft();
        trackOutput.sampleData(scratch, sampleSize);
        sampleBytesWritten += sampleSize;
      } else {
        shouldOutputSample = false;
      }
    } else {
      Format pendingFormat = track.pendingFormat;
      if (MimeTypes.AUDIO_AC4.equals(track.track.format.sampleMimeType)) {
        if (sampleBytesWritten == 0) {
          Ac4Util.getAc4SampleHeader(sampleSize, scratch);
          trackOutput.sampleData(scratch, Ac4Util.SAMPLE_HEADER_SIZE);
          sampleBytesWritten += Ac4Util.SAMPLE_HEADER_SIZE;
        }
        sampleSize += Ac4Util.SAMPLE_HEADER_SIZE;
      } else if (pendingFormat != null
          && Objects.equals(track.track.format.sampleMimeType, MimeTypes.AUDIO_MPEG)) {
        scratch.reset(/* limit= */ 4);
        input.peekFully(scratch.getData(), /* offset= */ 0, /* length= */ 4);
        input.resetPeekPosition();
        MpegAudioUtil.Header mpegHeader = new MpegAudioUtil.Header();
        track.trackOutput.format(
            mpegHeader.setForHeaderData(scratch.readInt())
                    && !Objects.equals(pendingFormat.sampleMimeType, mpegHeader.mimeType)
                ? pendingFormat
                    .buildUpon()
                    .setSampleMimeType(checkNotNull(mpegHeader.mimeType))
                    .build()
                : pendingFormat);
        track.pendingFormat = null;
      } else if (pendingFormat != null
          && DtsUtil.isDtsBaseAudioMimeType(track.track.format.sampleMimeType)) {
        track.trackOutput.format(
            DtsUtil.updateFormatWithDtsHdInfo(input, sampleSize, pendingFormat));
        track.pendingFormat = null;
      } else if (trueHdSampleRechunker != null) {
        trueHdSampleRechunker.startSample(input);
      }

      while (sampleBytesWritten < sampleSize) {
        int writtenBytes = trackOutput.sampleData(input, sampleSize - sampleBytesWritten, false);
        sampleBytesRead += writtenBytes;
        sampleBytesWritten += writtenBytes;
        sampleCurrentNalBytesRemaining -= writtenBytes;
      }
    }

    long timeUs = track.sampleTable.timestampsUs[sampleIndex];
    @C.BufferFlags int sampleFlags = track.sampleTable.flags[sampleIndex];
    if (!isSampleDependedOn) {
      sampleFlags |= C.BUFFER_FLAG_NOT_DEPENDED_ON;
    }
    if (trueHdSampleRechunker != null) {
      trueHdSampleRechunker.sampleMetadata(
          trackOutput, timeUs, sampleFlags, sampleSize, /* offset= */ 0, /* cryptoData= */ null);
      if (sampleIndex + 1 == track.sampleTable.sampleCount) {
        trueHdSampleRechunker.outputPendingSampleMetadata(trackOutput, /* cryptoData= */ null);
      }
    } else if (shouldOutputSample) {
      trackOutput.sampleMetadata(
          timeUs, sampleFlags, sampleSize, /* offset= */ 0, /* cryptoData= */ null);
    }

    track.sampleIndex++;
    sampleTrackIndex = C.INDEX_UNSET;
    sampleBytesRead = 0;
    sampleBytesWritten = 0;
    sampleCurrentNalBytesRemaining = 0;
    isSampleDependedOn = false;
    return RESULT_CONTINUE;
  }

  /**
   * Reads QuickTime chapter lists.
   *
   * <p>See the <a
   * href="https://developer.apple.com/documentation/quicktime-file-format/chapter_lists">QuickTime
   * File Format Chapter Lists specification</a>.
   */
  private int readQuickTimeChapters(ExtractorInput input, PositionHolder seekPosition)
      throws IOException {
    TrackSampleTable chapterSampleTable = chapterSampleTables.get(chapterTrackIndex);
    if (chapterSampleIndex < chapterSampleTable.sampleCount) {
      long offset = chapterSampleTable.offsets[chapterSampleIndex];
      if (input.getPosition() != offset) {
        seekPosition.position = offset;
        return Extractor.RESULT_SEEK;
      }
      int size = chapterSampleTable.sizes[chapterSampleIndex];
      scratch.reset(size);
      input.readFully(scratch.getData(), 0, size);
      int length = scratch.readUnsignedShort();
      int stringLength = Math.min(length, scratch.bytesLeft());
      String text = scratch.readString(stringLength);

      long startTimeMs = Util.usToMs(chapterSampleTable.timestampsUs[chapterSampleIndex]);
      long endTimeMs =
          chapterSampleIndex + 1 < chapterSampleTable.sampleCount
              ? Util.usToMs(chapterSampleTable.timestampsUs[chapterSampleIndex + 1])
              : Util.usToMs(chapterSampleTable.durationUs);
      quickTimeChapters.add(
          new Chapter.Builder()
              .setStartTimeMs(startTimeMs)
              .setEndTimeMs(endTimeMs)
              .setTitle(new Label(/* language= */ null, text))
              .build());
      chapterSampleIndex++;
      return Extractor.RESULT_CONTINUE;
    }

    for (Mp4Track track : tracks) {
      if (track.track.chapterTrackId == chapterSampleTable.track.id) {
        Format currentFormat = checkNotNull(track.pendingFormat);
        Metadata currentMetadata = currentFormat.metadata;
        List<Metadata.Entry> filteredEntries = new ArrayList<>();
        if (currentMetadata != null) {
          filteredEntries.addAll(
              currentMetadata.getMatchingEntries(
                  Metadata.Entry.class, entry -> !(entry instanceof Chapter)));
        }
        filteredEntries.addAll(quickTimeChapters);
        Format updatedFormat =
            currentFormat.buildUpon().setMetadata(new Metadata(filteredEntries)).build();

        // The format was kept pending in processMoovAtom either because it was waiting for chapter
        // metadata, or because it is MPEG or DTS audio (which needs to wait for the first sample to
        // determine the exact MIME type). We have now applied the chapter metadata, so we can
        // output the format, unless it is also MPEG or DTS audio.
        if (Objects.equals(updatedFormat.sampleMimeType, MimeTypes.AUDIO_MPEG)
            || DtsUtil.isDtsBaseAudioMimeType(updatedFormat.sampleMimeType)) {
          track.pendingFormat = updatedFormat;
        } else {
          track.trackOutput.format(updatedFormat);
          track.pendingFormat = null;
        }
      }
    }

    chapterTrackIndex++;
    chapterSampleIndex = 0;
    quickTimeChapters.clear();

    if (chapterTrackIndex == chapterSampleTables.size()) {
      chapterSampleTables.clear(); // Release references to allow GC once chapters are read.
      parserState = STATE_READING_SAMPLE;
    }
    return Extractor.RESULT_CONTINUE;
  }

  /**
   * Returns the index of the track that contains the next sample to be read, or {@link
   * C#INDEX_UNSET} if no samples remain.
   *
   * <p>The preferred choice is the sample with the smallest offset not requiring a source reload,
   * or if not available the sample with the smallest overall offset to avoid subsequent source
   * reloads.
   *
   * <p>To deal with poor sample interleaving, we also check whether the required memory to catch up
   * with the next logical sample (based on sample time) exceeds {@link
   * #MAXIMUM_READ_AHEAD_BYTES_STREAM}. If this is the case, we continue with this sample even
   * though it may require a source reload.
   *
   * <p>As an exception, dependent metadata tracks are prioritized over the aforementioned logic if
   * their timestamp is behind or equal to the primary track (e.g., video). This ensures they can be
   * extracted before the frames they apply to.
   */
  private int getTrackIndexOfNextReadSample(long inputPosition) {
    long preferredSkipAmount = Long.MAX_VALUE;
    boolean preferredRequiresReload = true;
    int preferredTrackIndex = C.INDEX_UNSET;
    int tracksRequiringReloadCount = 0;

    long minVideoTimestampUs = Long.MAX_VALUE;
    long minIt35TimestampUs = Long.MAX_VALUE;
    int minIt35TrackIndex = C.INDEX_UNSET;

    for (int trackIndex = 0; trackIndex < tracks.length; trackIndex++) {
      Mp4Track track = tracks[trackIndex];
      int sampleIndex = track.sampleIndex;
      if (sampleIndex == track.sampleTable.sampleCount) {
        continue;
      }

      long sampleTimestampUs = track.sampleTable.timestampsUs[sampleIndex];
      if (track.isVideo) {
        minVideoTimestampUs = Math.min(minVideoTimestampUs, sampleTimestampUs);
      } else if (track.isItutT35) {
        if (sampleTimestampUs < minIt35TimestampUs) {
          minIt35TimestampUs = sampleTimestampUs;
          minIt35TrackIndex = trackIndex;
        }
      }
      long sampleOffset = track.sampleTable.offsets[sampleIndex];
      long skipAmount = sampleOffset - inputPosition;
      boolean requiresReload = requiresReload(skipAmount);
      if (requiresReload) {
        tracksRequiringReloadCount++;
      }
      if ((!requiresReload && preferredRequiresReload)
          || (requiresReload == preferredRequiresReload && skipAmount < preferredSkipAmount)) {
        preferredRequiresReload = requiresReload;
        preferredSkipAmount = skipAmount;
        preferredTrackIndex = trackIndex;
      }
    }
    if (minVideoTimestampUs != Long.MAX_VALUE
        && minIt35TrackIndex != C.INDEX_UNSET
        && minIt35TimestampUs <= minVideoTimestampUs) {
      return minIt35TrackIndex;
    }

    if (preferredTrackIndex == C.INDEX_UNSET
        || tracksRequiringReloadCount <= (preferredRequiresReload ? 1 : 0)
        || (accumulatedSampleSizes == null
            && !mayRequireReloadToLaggingTrack(inputPosition, preferredTrackIndex))) {
      return preferredTrackIndex;
    }
    if (accumulatedSampleSizes == null) {
      accumulatedSampleSizes = calculateAccumulatedSampleSizes(tracks);
    }
    long preferredAccumulatedBytes =
        accumulatedSampleSizes[preferredTrackIndex][tracks[preferredTrackIndex].sampleIndex];
    long minAccumulatedBytes = Long.MAX_VALUE;
    int minAccumulatedBytesTrackIndex = preferredTrackIndex;
    for (int trackIndex = 0; trackIndex < tracks.length; trackIndex++) {
      Mp4Track track = tracks[trackIndex];
      int sampleIndex = track.sampleIndex;
      if (sampleIndex != track.sampleTable.sampleCount
          && accumulatedSampleSizes[trackIndex][sampleIndex] < minAccumulatedBytes) {
        minAccumulatedBytes = accumulatedSampleSizes[trackIndex][sampleIndex];
        minAccumulatedBytesTrackIndex = trackIndex;
      }
    }
    if (preferredAccumulatedBytes < minAccumulatedBytes + MAXIMUM_READ_AHEAD_BYTES_STREAM) {
      return preferredTrackIndex;
    }
    Mp4Track minAccumulatedBytesTrack = tracks[minAccumulatedBytesTrackIndex];
    long minAccumulatedBytesSkipAmount =
        minAccumulatedBytesTrack.sampleTable.offsets[minAccumulatedBytesTrack.sampleIndex]
            - inputPosition;
    return requiresReload(minAccumulatedBytesSkipAmount)
        ? minAccumulatedBytesTrackIndex
        : preferredTrackIndex;
  }

  private static boolean requiresReload(long skipAmount) {
    return skipAmount < 0 || skipAmount >= RELOAD_MINIMUM_SEEK_DISTANCE;
  }

  @VisibleForTesting
  /* package */ boolean hasAccumulatedSampleSizes() {
    return accumulatedSampleSizes != null;
  }

  /**
   * Returns whether any track other than {@code preferredTrackIndex} requires a reload and could
   * lag behind {@code preferredTrackIndex} by at least {@link #MAXIMUM_READ_AHEAD_BYTES_STREAM}.
   */
  private boolean mayRequireReloadToLaggingTrack(long inputPosition, int preferredTrackIndex) {
    Mp4Track preferredTrack = tracks[preferredTrackIndex];
    long maxPreferredTimestampUs = preferredTrack.getMaxTimestampUpTo(preferredTrack.sampleIndex);
    long minLaggingTimestampUs = Long.MAX_VALUE;
    boolean hasLaggingTrackRequiringReload = false;
    for (int trackIndex = 0; trackIndex < tracks.length; trackIndex++) {
      if (trackIndex == preferredTrackIndex) {
        continue;
      }
      Mp4Track track = tracks[trackIndex];
      int sampleIndex = track.sampleIndex;
      if (sampleIndex == track.sampleTable.sampleCount) {
        continue;
      }
      long sampleOffset = track.sampleTable.offsets[sampleIndex];
      long skipAmount = sampleOffset - inputPosition;
      if (!requiresReload(skipAmount)) {
        continue;
      }
      long sampleTimestampUs = track.sampleTable.timestampsUs[sampleIndex];
      if (sampleTimestampUs < maxPreferredTimestampUs
          || (sampleTimestampUs == maxPreferredTimestampUs && trackIndex > preferredTrackIndex)) {
        hasLaggingTrackRequiringReload = true;
        minLaggingTimestampUs = min(minLaggingTimestampUs, sampleTimestampUs);
      }
    }
    if (!hasLaggingTrackRequiringReload) {
      return false;
    }
    long maxReadAheadBytes = 0;
    int scannedSamples = 0;
    for (int trackIndex = 0; trackIndex < tracks.length; trackIndex++) {
      Mp4Track track = tracks[trackIndex];
      long[] timestampsUs = track.sampleTable.timestampsUs;
      int[] sizes = track.sampleTable.sizes;
      for (int j = track.sampleIndex - 1; j >= 0; j--) {
        if (track.getMaxTimestampUpTo(j) < minLaggingTimestampUs) {
          break;
        }
        maxReadAheadBytes += sizes[j];
        if (maxReadAheadBytes >= MAXIMUM_READ_AHEAD_BYTES_STREAM
            || ++scannedSamples > MAX_SAMPLES_TO_SCAN_FOR_READ_AHEAD) {
          return true;
        }
      }
      if (trackIndex != preferredTrackIndex) {
        for (int j = track.sampleIndex; j < track.sampleTable.sampleCount; j++) {
          long timestampUs = timestampsUs[j];
          if (timestampUs > maxPreferredTimestampUs
              || (timestampUs == maxPreferredTimestampUs && trackIndex < preferredTrackIndex)) {
            break;
          }
          maxReadAheadBytes += sizes[j];
          if (maxReadAheadBytes >= MAXIMUM_READ_AHEAD_BYTES_STREAM
              || ++scannedSamples > MAX_SAMPLES_TO_SCAN_FOR_READ_AHEAD) {
            return true;
          }
        }
      }
    }
    return false;
  }

  /** Updates a track's sample index to point its latest sync sample before/at {@code timeUs}. */
  private void updateSampleIndex(Mp4Track track, long timeUs) {
    TrackSampleTable sampleTable = track.sampleTable;
    int sampleIndex = sampleTable.getIndexOfEarlierOrEqualSynchronizationSample(timeUs);
    if (sampleIndex == C.INDEX_UNSET) {
      // Handle the case where the requested time is before the first synchronization sample.
      sampleIndex = sampleTable.getIndexOfLaterOrEqualSynchronizationSample(timeUs);
    }
    track.sampleIndex = sampleIndex;
  }

  private void maybeSkipRemainingMetaAtomHeaderBytes(ExtractorInput input) throws IOException {
    scratch.reset(Mp4Box.HEADER_SIZE);
    input.peekFully(scratch.getData(), 0, Mp4Box.HEADER_SIZE);
    BoxParser.maybeSkipRemainingMetaBoxHeaderBytes(scratch);
    input.skipFully(scratch.getPosition());
    input.resetPeekPosition();
  }

  /**
   * Returns whether reading within GOP sample dependencies is enabled for the sample {@link
   * Format}.
   */
  private static boolean canReadWithinGopSampleDependencies(Format format) {
    return Objects.equals(format.sampleMimeType, MimeTypes.VIDEO_H264)
        || Objects.equals(format.sampleMimeType, MimeTypes.VIDEO_H265)
        || Objects.equals(format.sampleMimeType, MimeTypes.VIDEO_APV);
  }

  /**
   * For each sample of each track, calculates accumulated size of all samples which need to be read
   * before this sample can be used.
   */
  private static long[][] calculateAccumulatedSampleSizes(Mp4Track[] tracks) {
    long[][] accumulatedSampleSizes = new long[tracks.length][];
    int[] nextSampleIndex = new int[tracks.length];
    long[] nextSampleTimesUs = new long[tracks.length];
    boolean[] tracksFinished = new boolean[tracks.length];
    for (int i = 0; i < tracks.length; i++) {
      accumulatedSampleSizes[i] = new long[tracks[i].sampleTable.sampleCount];
      nextSampleTimesUs[i] = tracks[i].sampleTable.timestampsUs[0];
    }
    long accumulatedSampleSize = 0;
    int finishedTracks = 0;
    while (finishedTracks < tracks.length) {
      long minTimeUs = Long.MAX_VALUE;
      int minTimeTrackIndex = -1;
      for (int i = 0; i < tracks.length; i++) {
        if (!tracksFinished[i] && nextSampleTimesUs[i] <= minTimeUs) {
          minTimeTrackIndex = i;
          minTimeUs = nextSampleTimesUs[i];
        }
      }
      int trackSampleIndex = nextSampleIndex[minTimeTrackIndex];
      accumulatedSampleSizes[minTimeTrackIndex][trackSampleIndex] = accumulatedSampleSize;
      accumulatedSampleSize += tracks[minTimeTrackIndex].sampleTable.sizes[trackSampleIndex];
      nextSampleIndex[minTimeTrackIndex] = ++trackSampleIndex;
      if (trackSampleIndex < accumulatedSampleSizes[minTimeTrackIndex].length) {
        nextSampleTimesUs[minTimeTrackIndex] =
            tracks[minTimeTrackIndex].sampleTable.timestampsUs[trackSampleIndex];
      } else {
        tracksFinished[minTimeTrackIndex] = true;
        finishedTracks++;
      }
    }
    return accumulatedSampleSizes;
  }

  /**
   * Adjusts a seek point offset to take into account the track with the given {@code sampleTable},
   * for a given {@code seekTimeUs}.
   *
   * @param sampleTable The sample table to use.
   * @param seekTimeUs The seek time in microseconds.
   * @param offset The current offset.
   * @return The adjusted offset.
   */
  private static long maybeAdjustSeekOffset(
      TrackSampleTable sampleTable, long seekTimeUs, long offset) {
    int sampleIndex = getSynchronizationSampleIndex(sampleTable, seekTimeUs);
    if (sampleIndex == C.INDEX_UNSET) {
      return offset;
    }
    long sampleOffset = sampleTable.offsets[sampleIndex];
    return min(sampleOffset, offset);
  }

  /**
   * Returns the index of the synchronization sample before or at {@code timeUs}, or the index of
   * the first synchronization sample if located after {@code timeUs}, or {@link C#INDEX_UNSET} if
   * there are no synchronization samples in the table.
   *
   * @param sampleTable The sample table in which to locate a synchronization sample.
   * @param timeUs A time in microseconds.
   * @return The index of the synchronization sample before or at {@code timeUs}, or the index of
   *     the first synchronization sample if located after {@code timeUs}, or {@link C#INDEX_UNSET}
   *     if there are no synchronization samples in the table.
   */
  private static int getSynchronizationSampleIndex(TrackSampleTable sampleTable, long timeUs) {
    int sampleIndex = sampleTable.getIndexOfEarlierOrEqualSynchronizationSample(timeUs);
    if (sampleIndex == C.INDEX_UNSET) {
      // Handle the case where the requested time is before the first synchronization sample.
      sampleIndex = sampleTable.getIndexOfLaterOrEqualSynchronizationSample(timeUs);
    }
    return sampleIndex;
  }

  /**
   * Process an ftyp atom to determine the corresponding {@link FileType}.
   *
   * @param atomData The ftyp atom data.
   * @return The {@link FileType}.
   */
  private static @FileType int processFtypAtom(ParsableByteArray atomData) {
    atomData.setPosition(Mp4Box.HEADER_SIZE);
    int majorBrand = atomData.readInt();
    @FileType int fileType = brandToFileType(majorBrand);
    if (fileType != FILE_TYPE_MP4) {
      return fileType;
    }
    atomData.skipBytes(4); // minor_version
    while (atomData.bytesLeft() > 0) {
      fileType = brandToFileType(atomData.readInt());
      if (fileType != FILE_TYPE_MP4) {
        return fileType;
      }
    }
    return FILE_TYPE_MP4;
  }

  private static @FileType int brandToFileType(int brand) {
    switch (brand) {
      case BRAND_QUICKTIME:
        return FILE_TYPE_QUICKTIME;
      default:
        return FILE_TYPE_MP4;
    }
  }

  /** Returns whether the extractor should decode a leaf atom with type {@code atom}. */
  private static boolean shouldParseLeafAtom(int atom) {
    return atom == Mp4Box.TYPE_mdhd
        || atom == Mp4Box.TYPE_mvhd
        || atom == Mp4Box.TYPE_hdlr
        || atom == Mp4Box.TYPE_stsd
        || atom == Mp4Box.TYPE_stts
        || atom == Mp4Box.TYPE_stss
        || atom == Mp4Box.TYPE_ctts
        || atom == Mp4Box.TYPE_elst
        || atom == Mp4Box.TYPE_stsc
        || atom == Mp4Box.TYPE_stsz
        || atom == Mp4Box.TYPE_stz2
        || atom == Mp4Box.TYPE_stco
        || atom == Mp4Box.TYPE_co64
        || atom == Mp4Box.TYPE_tkhd
        || atom == Mp4Box.TYPE_ftyp
        || atom == Mp4Box.TYPE_udta
        || atom == Mp4Box.TYPE_keys
        || atom == Mp4Box.TYPE_ilst
        || atom == Mp4Box.TYPE_chap
        || atom == Mp4Box.TYPE_cdsc
        || atom == Mp4Box.TYPE_rndr;
  }

  /** Returns whether the extractor should decode a container atom with type {@code atom}. */
  private static boolean shouldParseContainerAtom(int atom) {
    return atom == Mp4Box.TYPE_moov
        || atom == Mp4Box.TYPE_trak
        || atom == Mp4Box.TYPE_mdia
        || atom == Mp4Box.TYPE_minf
        || atom == Mp4Box.TYPE_stbl
        || atom == Mp4Box.TYPE_edts
        || atom == Mp4Box.TYPE_meta
        || atom == Mp4Box.TYPE_axte
        || atom == Mp4Box.TYPE_tref;
  }

  private static final class Mp4Track {

    public final Track track;
    public final TrackSampleTable sampleTable;
    public final TrackOutput trackOutput;
    public final @Nullable TrueHdSampleRechunker trueHdSampleRechunker;
    private final boolean isVideo;
    private final boolean isItutT35;

    public int sampleIndex;
    private long maxTimestampReorderingUs;

    /**
     * A {@link Format} that needs to be passed to {@link #trackOutput}, after being possibly
     * modified based on sample data, before {@link TrackOutput#sampleMetadata} is called.
     */
    private @Nullable Format pendingFormat;

    public Mp4Track(Track track, TrackSampleTable sampleTable, TrackOutput trackOutput) {
      this.track = track;
      this.sampleTable = sampleTable;
      this.trackOutput = trackOutput;
      this.isVideo = track.type == C.TRACK_TYPE_VIDEO;
      this.isItutT35 = Objects.equals(track.format.sampleMimeType, MimeTypes.APPLICATION_ITUT_T35);
      trueHdSampleRechunker =
          MimeTypes.AUDIO_TRUEHD.equals(track.format.sampleMimeType)
              ? new TrueHdSampleRechunker()
              : null;
      maxTimestampReorderingUs = C.TIME_UNSET;
    }

    private long getMaxTimestampUpTo(int sampleIndex) {
      if (sampleIndex == 0) {
        return sampleTable.timestampsUs[0];
      }
      if (maxTimestampReorderingUs == C.TIME_UNSET) {
        maxTimestampReorderingUs = calculateMaxTimestampReorderingUs(sampleTable.timestampsUs);
      }
      return LongMath.saturatedAdd(sampleTable.timestampsUs[sampleIndex], maxTimestampReorderingUs);
    }

    private static long calculateMaxTimestampReorderingUs(long[] timestampsUs) {
      long maxTimestampUs = Long.MIN_VALUE;
      long maxReorderingUs = 0;
      for (long timestampUs : timestampsUs) {
        if (timestampUs > maxTimestampUs) {
          maxTimestampUs = timestampUs;
        } else {
          maxReorderingUs =
              max(maxReorderingUs, LongMath.saturatedSubtract(maxTimestampUs, timestampUs));
        }
      }
      return maxReorderingUs;
    }
  }

  private static final class Mp4SeekMap implements TrackAwareSeekMap {
    private final long durationUs;
    private final Mp4Track[] tracks;
    private final int firstVideoTrackIndex;

    public Mp4SeekMap(long durationUs, Mp4Track[] tracks, int firstVideoTrackIndex) {
      this.durationUs = durationUs;
      this.tracks = tracks;
      this.firstVideoTrackIndex = firstVideoTrackIndex;
    }

    @Override
    public boolean isSeekable() {
      return true;
    }

    @Override
    public boolean isSeekable(int trackId) {
      return true;
    }

    @Override
    public long getDurationUs() {
      return durationUs;
    }

    @Override
    public SeekPoints getSeekPoints(long timeUs) {
      return getSeekPoints(timeUs, /* trackId= */ C.INDEX_UNSET);
    }

    @Override
    public SeekPoints getSeekPoints(long timeUs, int trackId) {
      if (tracks.length == 0) {
        return new SeekPoints(SeekPoint.START);
      }

      long firstTimeUs;
      long firstOffset;
      long secondTimeUs = C.TIME_UNSET;
      long secondOffset = C.INDEX_UNSET;

      // Note that the id matches the index in tracks.
      int mainTrackIndex = trackId != C.INDEX_UNSET ? trackId : firstVideoTrackIndex;
      // If we have a video track, use it to establish one or two seek points.
      if (mainTrackIndex != C.INDEX_UNSET) {
        TrackSampleTable sampleTable = tracks[mainTrackIndex].sampleTable;
        int sampleIndex = getSynchronizationSampleIndex(sampleTable, timeUs);
        if (sampleIndex == C.INDEX_UNSET) {
          return new SeekPoints(SeekPoint.START);
        }
        long sampleTimeUs = sampleTable.timestampsUs[sampleIndex];
        firstTimeUs = sampleTimeUs;
        firstOffset = sampleTable.offsets[sampleIndex];
        if (sampleTimeUs < timeUs && sampleIndex < sampleTable.sampleCount - 1) {
          int secondSampleIndex = sampleTable.getIndexOfLaterOrEqualSynchronizationSample(timeUs);
          if (secondSampleIndex != C.INDEX_UNSET && secondSampleIndex != sampleIndex) {
            secondTimeUs = sampleTable.timestampsUs[secondSampleIndex];
            secondOffset = sampleTable.offsets[secondSampleIndex];
          }
        }
      } else {
        firstTimeUs = timeUs;
        firstOffset = Long.MAX_VALUE;
      }

      if (trackId == C.INDEX_UNSET) {
        // Take into account other tracks, but only if the caller has not specified a trackId.
        for (int i = 0; i < tracks.length; i++) {
          if (i != firstVideoTrackIndex) {
            TrackSampleTable sampleTable = tracks[i].sampleTable;
            firstOffset = maybeAdjustSeekOffset(sampleTable, firstTimeUs, firstOffset);
            if (secondTimeUs != C.TIME_UNSET) {
              secondOffset = maybeAdjustSeekOffset(sampleTable, secondTimeUs, secondOffset);
            }
          }
        }
      }

      SeekPoint firstSeekPoint = new SeekPoint(firstTimeUs, firstOffset);
      if (secondTimeUs == C.TIME_UNSET) {
        return new SeekPoints(firstSeekPoint);
      } else {
        SeekPoint secondSeekPoint = new SeekPoint(secondTimeUs, secondOffset);
        return new SeekPoints(firstSeekPoint, secondSeekPoint);
      }
    }
  }
}
