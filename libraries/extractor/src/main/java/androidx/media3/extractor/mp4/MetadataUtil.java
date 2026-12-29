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

import static java.lang.Math.min;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.container.MdtaMetadataEntry;
import androidx.media3.container.Mp4Box;
import androidx.media3.extractor.GaplessInfoHolder;
import androidx.media3.extractor.metadata.id3.ApicFrame;
import androidx.media3.extractor.metadata.id3.CommentFrame;
import androidx.media3.extractor.metadata.id3.Id3Frame;
import androidx.media3.extractor.metadata.id3.Id3Util;
import androidx.media3.extractor.metadata.id3.InternalFrame;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import com.google.common.base.Predicate;
import com.google.common.collect.ImmutableList;
import org.jspecify.annotations.Nullable;

/** Utilities for handling metadata in MP4. */
/* package */ final class MetadataUtil {

  private static final String TAG = "MetadataUtil";

  // Codes that start with the copyright character (omitted) and have equivalent ID3 frames.
  private static final int SHORT_TYPE_NAME_1 = 0x006e616d;
  private static final int SHORT_TYPE_NAME_2 = 0x0074726b;
  private static final int SHORT_TYPE_COMMENT = 0x00636d74;
  private static final int SHORT_TYPE_YEAR = 0x00646179;
  private static final int SHORT_TYPE_ARTIST = 0x00415254;
  private static final int SHORT_TYPE_ENCODER = 0x00746f6f;
  private static final int SHORT_TYPE_ALBUM = 0x00616c62;
  private static final int SHORT_TYPE_COMPOSER_1 = 0x00636f6d;
  private static final int SHORT_TYPE_COMPOSER_2 = 0x00777274;
  private static final int SHORT_TYPE_LYRICS = 0x006c7972;
  private static final int SHORT_TYPE_GENRE = 0x0067656e;
  private static final int SHORT_TYPE_MOVEMENT_NAME = 0x006d766e; // ©mvn
  private static final int SHORT_TYPE_MOVEMENT_INDEX = 0x006d7669; // ©mvi

  // Codes that have equivalent ID3 frames.
  private static final int TYPE_COVER_ART = 0x636f7672;
  private static final int TYPE_GENRE = 0x676e7265;
  private static final int TYPE_GROUPING = 0x00677270;
  private static final int TYPE_DISK_NUMBER = 0x6469736b;
  private static final int TYPE_TRACK_NUMBER = 0x74726b6e;
  private static final int TYPE_TEMPO = 0x746d706f;
  private static final int TYPE_COMPILATION = 0x6370696c;
  private static final int TYPE_ALBUM_ARTIST = 0x61415254;
  private static final int TYPE_SORT_TRACK_NAME = 0x736f6e6d;
  private static final int TYPE_SORT_ALBUM = 0x736f616c;
  private static final int TYPE_SORT_ARTIST = 0x736f6172;
  private static final int TYPE_SORT_ALBUM_ARTIST = 0x736f6161;
  private static final int TYPE_SORT_COMPOSER = 0x736f636f;

  // Types that do not have equivalent ID3 frames.
  private static final int TYPE_RATING = 0x72746e67;
  private static final int TYPE_GAPLESS_ALBUM = 0x70676170;
  private static final int TYPE_TV_SORT_SHOW = 0x736f736e;
  private static final int TYPE_TV_SHOW = 0x74767368;

  // Type for items that are intended for internal use by the player.
  private static final int TYPE_INTERNAL = 0x2d2d2d2d;

  private static final int PICTURE_TYPE_FRONT_COVER = 3;

  private static final int TYPE_TOP_BYTE_COPYRIGHT = 0xA9;
  private static final int TYPE_TOP_BYTE_REPLACEMENT = 0xFD; // Truncated value of \uFFFD.

  private MetadataUtil() {}

  /**
   * Updates a {@link Format.Builder} to include metadata from the provided sources.
   *
   * @param trackType The {@link C.TrackType} of the track.
   * @param mdtaMetadata The {@link Metadata} from the {@code mdta} box if present, otherwise null.
   * @param formatBuilder A {@link Format.Builder} to append the metadata too.
   * @param existingMetadata The {@link Format#metadata} from {@code formatBuilder}.
   * @param additionalMetadata Additional metadata to append.
   */
  public static void setFormatMetadata(
      @C.TrackType int trackType,
      @Nullable Metadata mdtaMetadata,
      Format.Builder formatBuilder,
      @Nullable Metadata existingMetadata,
      @Nullable Metadata... additionalMetadata) {
    Metadata formatMetadata = existingMetadata != null ? existingMetadata : new Metadata();
    if (mdtaMetadata != null) {
      for (MdtaMetadataEntry mdtaMetadataEntry :
          mdtaMetadata.getEntriesOfType(MdtaMetadataEntry.class)) {
        // If KEY_ANDROID_CAPTURE_FPS key is present in the moov.meta box it should only be exposed
        // in video track metadata. All other mdta entries can be added to all tracks.
        if (!mdtaMetadataEntry.key.equals(MdtaMetadataEntry.KEY_ANDROID_CAPTURE_FPS)
            || trackType == C.TRACK_TYPE_VIDEO) {
          formatMetadata = formatMetadata.copyWithAppendedEntries(mdtaMetadataEntry);
        }
      }
    }

    for (Metadata metadata : additionalMetadata) {
      formatMetadata = formatMetadata.copyWithAppendedEntriesFrom(metadata);
    }

    if (formatMetadata.length() > 0) {
      formatBuilder.setMetadata(formatMetadata);
    }
  }

  /**
   * Updates a {@link Format.Builder} to include audio gapless information from the provided source.
   */
  public static void setFormatGaplessInfo(
      int trackType, GaplessInfoHolder gaplessInfoHolder, Format.Builder formatBuilder) {
    if (trackType == C.TRACK_TYPE_AUDIO && gaplessInfoHolder.hasGaplessInfo()) {
      formatBuilder
          .setEncoderDelay(gaplessInfoHolder.encoderDelay)
          .setEncoderPadding(gaplessInfoHolder.encoderPadding);
    }
  }

  /**
   * Parses a single userdata ilst element from a {@link ParsableByteArray}. The element is read
   * starting from the current position of the {@link ParsableByteArray}, and the position is
   * advanced by the size of the element (or to {@code limit} if the element is truncated). The
   * position is advanced even if the element's type is unrecognized.
   *
   * @param ilst Holds the data to be parsed.
   * @param limit The exclusive end position of the enclosing {@code ilst} box within {@code ilst}.
   * @param ignoreArtwork Whether to ignore artwork metadata.
   * @return The parsed element, or null if the element's type was not recognized or malformed.
   */
  public static Metadata.@Nullable Entry parseIlstElement(
      ParsableByteArray ilst, int limit, boolean ignoreArtwork) {
    int ilstEndPosition = min(limit, ilst.limit());
    int position = ilst.getPosition();
    if (ilstEndPosition < position) {
      return null;
    }
    if (ilstEndPosition - position < 4) {
      ilst.setPosition(ilstEndPosition);
      return null;
    }
    int size = ilst.readInt();
    if (size < Mp4Box.HEADER_SIZE) {
      Log.w(TAG, "Skipped empty metadata entry");
      return null;
    }
    if (size - 4 > ilstEndPosition - ilst.getPosition()) {
      Log.w(TAG, "Skipped truncated metadata entry");
      ilst.setPosition(ilstEndPosition);
      return null;
    }
    int endPosition = position + size;
    int type = ilst.readInt();
    int typeTopByte = (type >> 24) & 0xFF;
    try {
      int remainingPayloadSize = endPosition - ilst.getPosition();
      if (remainingPayloadSize < Mp4Box.HEADER_SIZE) {
        Log.w(TAG, "Skipped empty metadata entry: " + Mp4Box.getBoxTypeString(type));
        return null;
      }
      if (typeTopByte == TYPE_TOP_BYTE_COPYRIGHT || typeTopByte == TYPE_TOP_BYTE_REPLACEMENT) {
        int shortType = type & 0x00FFFFFF;
        if (shortType == SHORT_TYPE_COMMENT) {
          return parseCommentAttribute(type, ilst, endPosition);
        } else if (shortType == SHORT_TYPE_NAME_1 || shortType == SHORT_TYPE_NAME_2) {
          return parseTextAttribute(type, "TIT2", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_COMPOSER_1 || shortType == SHORT_TYPE_COMPOSER_2) {
          return parseTextAttribute(type, "TCOM", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_YEAR) {
          return parseTextAttribute(type, "TDRC", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_ARTIST) {
          return parseTextAttribute(type, "TPE1", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_ENCODER) {
          return parseTextAttribute(type, "TSSE", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_ALBUM) {
          return parseTextAttribute(type, "TALB", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_LYRICS) {
          return parseTextAttribute(type, "USLT", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_GENRE) {
          return parseTextAttribute(type, "TCON", ilst, endPosition);
        } else if (shortType == TYPE_GROUPING) {
          return parseTextAttribute(type, "TIT1", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_MOVEMENT_NAME) {
          return parseTextAttribute(type, "MVNM", ilst, endPosition);
        } else if (shortType == SHORT_TYPE_MOVEMENT_INDEX) {
          return parseIntegerAttribute(type, "MVIN", ilst, endPosition, true, false);
        }
      } else if (type == TYPE_GENRE) {
        return parseStandardGenreAttribute(ilst, endPosition);
      } else if (type == TYPE_DISK_NUMBER) {
        return parseIndexAndCountAttribute(type, "TPOS", ilst, endPosition);
      } else if (type == TYPE_TRACK_NUMBER) {
        return parseIndexAndCountAttribute(type, "TRCK", ilst, endPosition);
      } else if (type == TYPE_TEMPO) {
        return parseIntegerAttribute(type, "TBPM", ilst, endPosition, true, false);
      } else if (type == TYPE_COMPILATION) {
        return parseIntegerAttribute(type, "TCMP", ilst, endPosition, true, true);
      } else if (type == TYPE_COVER_ART) {
        return ignoreArtwork ? null : parseCoverArt(ilst, endPosition);
      } else if (type == TYPE_ALBUM_ARTIST) {
        return parseTextAttribute(type, "TPE2", ilst, endPosition);
      } else if (type == TYPE_SORT_TRACK_NAME) {
        return parseTextAttribute(type, "TSOT", ilst, endPosition);
      } else if (type == TYPE_SORT_ALBUM) {
        return parseTextAttribute(type, "TSOA", ilst, endPosition);
      } else if (type == TYPE_SORT_ARTIST) {
        return parseTextAttribute(type, "TSOP", ilst, endPosition);
      } else if (type == TYPE_SORT_ALBUM_ARTIST) {
        return parseTextAttribute(type, "TSO2", ilst, endPosition);
      } else if (type == TYPE_SORT_COMPOSER) {
        return parseTextAttribute(type, "TSOC", ilst, endPosition);
      } else if (type == TYPE_RATING) {
        return parseIntegerAttribute(type, "ITUNESADVISORY", ilst, endPosition, false, false);
      } else if (type == TYPE_GAPLESS_ALBUM) {
        return parseIntegerAttribute(type, "ITUNESGAPLESS", ilst, endPosition, false, true);
      } else if (type == TYPE_TV_SORT_SHOW) {
        return parseTextAttribute(type, "TVSHOWSORT", ilst, endPosition);
      } else if (type == TYPE_TV_SHOW) {
        return parseTextAttribute(type, "TVSHOW", ilst, endPosition);
      } else if (type == TYPE_INTERNAL) {
        return parseInternalAttribute(ilst, endPosition);
      }
      Log.d(TAG, "Skipped unknown metadata entry: " + Mp4Box.getBoxTypeString(type));
      return null;
    } finally {
      ilst.setPosition(endPosition);
    }
  }

  /**
   * Parses an 'mdta' metadata entry starting at the current position in an ilst box.
   *
   * @param ilst The ilst box.
   * @param endPosition The end position of the entry in the ilst box.
   * @param key The mdta metadata entry key for the entry.
   * @return The parsed element, or null if the entry wasn't recognized.
   */
  public static @Nullable MdtaMetadataEntry parseMdtaMetadataEntryFromIlst(
      ParsableByteArray ilst, int endPosition, String key) {
    int limit = min(endPosition, ilst.limit());
    if (limit < ilst.getPosition()) {
      return null;
    }
    while (limit - ilst.getPosition() >= Mp4Box.HEADER_SIZE) {
      int atomPosition = ilst.getPosition();
      int atomSize = ilst.readInt();
      int atomType = ilst.readInt();
      if (atomSize < Mp4Box.HEADER_SIZE
          || atomSize - Mp4Box.HEADER_SIZE > limit - ilst.getPosition()) {
        return null;
      }
      if (atomType == Mp4Box.TYPE_data) {
        if (atomSize < 16) {
          return null;
        }
        int typeIndicator = ilst.readInt();
        int localeIndicator = ilst.readInt();
        int dataSize = atomSize - 16;
        byte[] value = new byte[dataSize];
        ilst.readBytes(value, 0, dataSize);
        try {
          return new MdtaMetadataEntry(key, value, localeIndicator, typeIndicator);
        } catch (Exception e) {
          Log.w(TAG, "Failed to parse metadata entry with key: " + key);
          break;
        }
      }
      ilst.setPosition(atomPosition + atomSize);
    }
    return null;
  }

  /**
   * @deprecated Use {@link Metadata#getFirstMatchingEntry(Class, Predicate)} instead.
   */
  @Deprecated
  public static @Nullable MdtaMetadataEntry findMdtaMetadataEntryWithKey(
      Metadata metadata, String key) {
    for (int i = 0; i < metadata.length(); i++) {
      Metadata.Entry entry = metadata.get(i);
      if (entry instanceof MdtaMetadataEntry) {
        MdtaMetadataEntry mdtaMetadataEntry = (MdtaMetadataEntry) entry;
        if (mdtaMetadataEntry.key.equals(key)) {
          return mdtaMetadataEntry;
        }
      }
    }
    return null;
  }

  private static @Nullable TextInformationFrame parseTextAttribute(
      int type, String id, ParsableByteArray data, int endPosition) {
    int atomSize = readDataAtomSize(data, endPosition, /* minAtomSize= */ 16);
    if (atomSize != -1) {
      data.skipBytes(8); // version (1), flags (3), empty (4)
      String value = data.readNullTerminatedString(atomSize - 16);
      return new TextInformationFrame(id, /* description= */ null, ImmutableList.of(value));
    }
    Log.w(TAG, "Failed to parse text attribute: " + Mp4Box.getBoxTypeString(type));
    return null;
  }

  private static @Nullable CommentFrame parseCommentAttribute(
      int type, ParsableByteArray data, int endPosition) {
    int atomSize = readDataAtomSize(data, endPosition, /* minAtomSize= */ 16);
    if (atomSize != -1) {
      data.skipBytes(8); // version (1), flags (3), empty (4)
      String value = data.readNullTerminatedString(atomSize - 16);
      return new CommentFrame(C.LANGUAGE_UNDETERMINED, value, value);
    }
    Log.w(TAG, "Failed to parse comment attribute: " + Mp4Box.getBoxTypeString(type));
    return null;
  }

  private static @Nullable Id3Frame parseIntegerAttribute(
      int type,
      String id,
      ParsableByteArray data,
      int endPosition,
      boolean isTextInformationFrame,
      boolean isBoolean) {
    int value = parseIntegerAttribute(data, endPosition);
    if (isBoolean) {
      value = min(1, value);
    }
    if (value >= 0) {
      return isTextInformationFrame
          ? new TextInformationFrame(
              id, /* description= */ null, ImmutableList.of(Integer.toString(value)))
          : new CommentFrame(C.LANGUAGE_UNDETERMINED, id, Integer.toString(value));
    }
    Log.w(TAG, "Failed to parse uint8 attribute: " + Mp4Box.getBoxTypeString(type));
    return null;
  }

  private static int parseIntegerAttribute(ParsableByteArray data, int endPosition) {
    int atomSize = readDataAtomSize(data, endPosition, /* minAtomSize= */ 16);
    if (atomSize != -1) {
      data.skipBytes(8); // version (1), flags (3), empty (4)
      switch (atomSize - 16) {
        case 1:
          return data.readUnsignedByte();
        case 2:
          return data.readUnsignedShort();
        case 3:
          return data.readUnsignedInt24();
        case 4:
          if ((data.peekUnsignedByte() & 0x80) == 0) {
            return data.readUnsignedIntToInt();
          }
      }
    }
    Log.w(TAG, "Failed to parse data atom to int");
    return -1;
  }

  private static @Nullable TextInformationFrame parseIndexAndCountAttribute(
      int type, String attributeName, ParsableByteArray data, int endPosition) {
    int atomSize = readDataAtomSize(data, endPosition, /* minAtomSize= */ 22);
    if (atomSize != -1) {
      data.skipBytes(10); // version (1), flags (3), empty (4), empty (2)
      int index = data.readUnsignedShort();
      if (index > 0) {
        String value = "" + index;
        int count = data.readUnsignedShort();
        if (count > 0) {
          value += "/" + count;
        }
        return new TextInformationFrame(
            attributeName, /* description= */ null, ImmutableList.of(value));
      }
    }
    Log.w(TAG, "Failed to parse index/count attribute: " + Mp4Box.getBoxTypeString(type));
    return null;
  }

  private static @Nullable TextInformationFrame parseStandardGenreAttribute(
      ParsableByteArray data, int endPosition) {
    int genreCode = parseIntegerAttribute(data, endPosition);
    // ID3 tags are zero-indexed, but MP4 gnre codes are 1-indexed (the list of genres is otherwise
    // the same).
    @Nullable String genreString = Id3Util.resolveV1Genre(genreCode - 1);
    if (genreString != null) {
      return new TextInformationFrame(
          "TCON", /* description= */ null, ImmutableList.of(genreString));
    }
    Log.w(TAG, "Failed to parse standard genre code");
    return null;
  }

  private static @Nullable ApicFrame parseCoverArt(ParsableByteArray data, int endPosition) {
    int atomSize = readDataAtomSize(data, endPosition, /* minAtomSize= */ 16);
    if (atomSize != -1) {
      int fullVersionInt = data.readInt();
      int flags = BoxParser.parseFullBoxFlags(fullVersionInt);
      @Nullable String mimeType = flags == 13 ? "image/jpeg" : flags == 14 ? "image/png" : null;
      if (mimeType == null) {
        Log.w(TAG, "Unrecognized cover art flags: " + flags);
        return null;
      }
      data.skipBytes(4); // empty (4)
      byte[] pictureData = new byte[atomSize - 16];
      data.readBytes(pictureData, 0, pictureData.length);
      return new ApicFrame(
          mimeType,
          /* description= */ null,
          /* pictureType= */ PICTURE_TYPE_FRONT_COVER,
          pictureData);
    }
    Log.w(TAG, "Failed to parse cover art attribute");
    return null;
  }

  private static int readDataAtomSize(ParsableByteArray data, int endPosition, int minAtomSize) {
    int atomSize = data.readInt();
    int atomType = data.readInt();
    if (atomType != Mp4Box.TYPE_data
        || atomSize < minAtomSize
        || atomSize - Mp4Box.HEADER_SIZE > endPosition - data.getPosition()) {
      return -1;
    }
    return atomSize;
  }

  private static @Nullable Id3Frame parseInternalAttribute(
      ParsableByteArray data, int endPosition) {
    @Nullable String domain = null;
    @Nullable String name = null;
    int dataAtomPosition = -1;
    int dataAtomSize = -1;
    while (endPosition - data.getPosition() >= Mp4Box.HEADER_SIZE) {
      int atomPosition = data.getPosition();
      int atomSize = data.readInt();
      int atomType = data.readInt();
      if (atomSize < Mp4Box.HEADER_SIZE
          || atomSize - Mp4Box.HEADER_SIZE > endPosition - data.getPosition()) {
        return null;
      }
      if (atomType == Mp4Box.TYPE_mean) {
        if (atomSize < Mp4Box.FULL_HEADER_SIZE) {
          return null;
        }
        data.skipBytes(4); // version (1), flags (3)
        domain = data.readNullTerminatedString(atomSize - 12);
      } else if (atomType == Mp4Box.TYPE_name) {
        if (atomSize < Mp4Box.FULL_HEADER_SIZE) {
          return null;
        }
        data.skipBytes(4); // version (1), flags (3)
        name = data.readNullTerminatedString(atomSize - 12);
      } else {
        if (atomType == Mp4Box.TYPE_data) {
          dataAtomPosition = atomPosition;
          dataAtomSize = atomSize;
        }
        data.setPosition(atomPosition + atomSize);
      }
    }
    if (domain == null || name == null || dataAtomPosition == -1 || dataAtomSize < 16) {
      return null;
    }
    data.setPosition(dataAtomPosition);
    data.skipBytes(16); // size (4), type (4), version (1), flags (3), empty (4)
    String value = data.readNullTerminatedString(dataAtomSize - 16);
    return new InternalFrame(domain, name, value);
  }
}
