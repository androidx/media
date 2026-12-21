/*
 * Copyright (C) 2019 The Android Open Source Project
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
package androidx.media3.extractor;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import androidx.media3.common.Metadata;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableBitArray;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.container.VorbisUtil;
import androidx.media3.container.VorbisUtil.CommentHeader;
import androidx.media3.extractor.flac.FlacConstants;
import androidx.media3.extractor.metadata.flac.PictureFrame;
import androidx.media3.extractor.metadata.id3.Id3Decoder;
import com.google.common.collect.ImmutableList;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Reads and peeks FLAC stream metadata elements according to RFC 9639. */
@UnstableApi
public final class FlacMetadataReader {

  /** Holds a {@link FlacStreamMetadata}. */
  public static final class FlacStreamMetadataHolder {
    /** The FLAC stream metadata. */
    public @Nullable FlacStreamMetadata flacStreamMetadata;

    public FlacStreamMetadataHolder(@Nullable FlacStreamMetadata flacStreamMetadata) {
      this.flacStreamMetadata = flacStreamMetadata;
    }
  }

  private static final int STREAM_MARKER = 0x664C6143; // ASCII for "fLaC"
  private static final int SYNC_CODE = 0x3FFE;
  private static final int SEEK_POINT_SIZE = 18;
  private static final byte[] metadataBlockPicturePrefix =
      "METADATA_BLOCK_PICTURE=".getBytes(US_ASCII);

  /**
   * Peeks ID3 Data.
   *
   * @param input Input stream to peek the ID3 data from.
   * @param parseData Whether to parse the ID3 frames.
   * @param ignoreArtwork Whether to ignore artwork metadata.
   * @return The parsed ID3 data, or {@code null} if there is no such data or if {@code parseData}
   *     is {@code false}.
   * @throws IOException If peeking from the input fails. In this case, there is no guarantee on the
   *     peek position.
   */
  public static @Nullable Metadata peekId3Metadata(
      ExtractorInput input, boolean parseData, boolean ignoreArtwork) throws IOException {
    Id3Decoder.@Nullable FramePredicate id3FramePredicate =
        !parseData
            ? Id3Decoder.NO_FRAMES_PREDICATE
            : (ignoreArtwork ? Id3Decoder.NO_ARTWORK_PREDICATE : null);
    @Nullable Metadata id3Metadata =
        new Id3Peeker().peekId3Data(input, id3FramePredicate, /* maxTagPeekBytes= */ 0);
    return id3Metadata == null || id3Metadata.length() == 0 ? null : id3Metadata;
  }

  /**
   * Peeks the FLAC stream marker.
   *
   * @param input Input stream to peek the stream marker from.
   * @return Whether the data peeked is the FLAC stream marker.
   * @throws IOException If peeking from the input fails. In this case, the peek position is left
   *     unchanged.
   */
  public static boolean checkAndPeekStreamMarker(ExtractorInput input) throws IOException {
    ParsableByteArray scratch = new ParsableByteArray(FlacConstants.STREAM_MARKER_SIZE);
    input.peekFully(scratch.getData(), 0, FlacConstants.STREAM_MARKER_SIZE);
    return scratch.readUnsignedInt() == STREAM_MARKER;
  }

  /**
   * Reads ID3 Data.
   *
   * <p>If no exception is thrown, the peek position of {@code input} is aligned with the read
   * position.
   *
   * @param input Input stream to read the ID3 data from.
   * @param parseData Whether to parse the ID3 frames.
   * @param ignoreArtwork Whether to ignore artwork metadata.
   * @return The parsed ID3 data, or {@code null} if there is no such data or if {@code parseData}
   *     is {@code false}.
   * @throws IOException If reading from the input fails. In this case, the read position is left
   *     unchanged and there is no guarantee on the peek position.
   */
  public static @Nullable Metadata readId3Metadata(
      ExtractorInput input, boolean parseData, boolean ignoreArtwork) throws IOException {
    input.resetPeekPosition();
    long startingPeekPosition = input.getPeekPosition();
    @Nullable Metadata id3Metadata = peekId3Metadata(input, parseData, ignoreArtwork);
    int peekedId3Bytes = (int) (input.getPeekPosition() - startingPeekPosition);
    input.skipFully(peekedId3Bytes);
    return id3Metadata;
  }

  /**
   * Reads the FLAC stream marker.
   *
   * @param input Input stream to read the stream marker from.
   * @throws ParserException If an error occurs parsing the stream marker. In this case, the
   *     position of {@code input} is advanced by {@link FlacConstants#STREAM_MARKER_SIZE} bytes.
   * @throws IOException If reading from the input fails. In this case, the position is left
   *     unchanged.
   */
  public static void readStreamMarker(ExtractorInput input) throws IOException {
    ParsableByteArray scratch = new ParsableByteArray(FlacConstants.STREAM_MARKER_SIZE);
    input.readFully(scratch.getData(), 0, FlacConstants.STREAM_MARKER_SIZE);
    if (scratch.readUnsignedInt() != STREAM_MARKER) {
      throw ParserException.createForMalformedContainer(
          "Failed to read FLAC stream marker.", /* cause= */ null);
    }
  }

  /**
   * Reads one FLAC metadata block.
   *
   * <p>If no exception is thrown, the peek position of {@code input} is aligned with the read
   * position.
   *
   * @param input Input stream to read the metadata block from (header included).
   * @param metadataHolder A holder for the metadata read. If the stream info block (which must be
   *     the first metadata block) is read, the holder contains a new instance representing the
   *     stream info data. If the block read is a Vorbis comment block or a picture block, the
   *     holder contains a copy of the existing stream metadata with the corresponding metadata
   *     added. Otherwise, the metadata in the holder is unchanged.
   * @param ignoreArtwork Whether to ignore artwork metadata.
   * @return Whether the block read is the last metadata block.
   * @throws IllegalArgumentException If the block read is not a stream info block and the metadata
   *     in {@code metadataHolder} is {@code null}. In this case, the read position will be at the
   *     start of a metadata block and there is no guarantee on the peek position.
   * @throws IOException If reading from the input fails. In this case, the read position will be at
   *     the start of a metadata block and there is no guarantee on the peek position.
   */
  public static boolean readMetadataBlock(
      ExtractorInput input, FlacStreamMetadataHolder metadataHolder, boolean ignoreArtwork)
      throws IOException {
    input.resetPeekPosition();
    ParsableBitArray scratch = new ParsableBitArray(new byte[4]);
    input.peekFully(scratch.data, 0, FlacConstants.METADATA_BLOCK_HEADER_SIZE);

    boolean isLastMetadataBlock = scratch.readBit();
    int type = scratch.readBits(7);
    int length = FlacConstants.METADATA_BLOCK_HEADER_SIZE + scratch.readBits(24);
    if (type == FlacConstants.METADATA_TYPE_STREAM_INFO) {
      metadataHolder.flacStreamMetadata = readStreamInfoBlock(input);
    } else {
      @Nullable FlacStreamMetadata flacStreamMetadata = metadataHolder.flacStreamMetadata;
      if (flacStreamMetadata == null) {
        throw new IllegalArgumentException();
      }
      if (type == FlacConstants.METADATA_TYPE_SEEK_TABLE) {
        FlacStreamMetadata.SeekTable seekTable = readSeekTableMetadataBlock(input, length);
        metadataHolder.flacStreamMetadata = flacStreamMetadata.copyWithSeekTable(seekTable);
      } else if (type == FlacConstants.METADATA_TYPE_VORBIS_COMMENT) {
        List<String> vorbisComments = readVorbisCommentMetadataBlock(input, length, ignoreArtwork);
        metadataHolder.flacStreamMetadata =
            flacStreamMetadata.copyWithVorbisComments(vorbisComments);
      } else if (type == FlacConstants.METADATA_TYPE_PICTURE) {
        if (ignoreArtwork) {
          input.skipFully(length);
        } else {
          ParsableByteArray pictureBlock = new ParsableByteArray(length);
          input.readFully(pictureBlock.getData(), 0, length);
          pictureBlock.skipBytes(FlacConstants.METADATA_BLOCK_HEADER_SIZE);
          PictureFrame pictureFrame = PictureFrame.fromPictureBlock(pictureBlock);
          metadataHolder.flacStreamMetadata =
              flacStreamMetadata.copyWithPictureFrames(ImmutableList.of(pictureFrame));
        }
      } else {
        input.skipFully(length);
      }
    }

    return isLastMetadataBlock;
  }

  /**
   * Reads a FLAC seek table metadata block.
   *
   * <p>The position of {@code data} is moved to the byte following the seek table metadata block
   * (placeholder points included).
   *
   * @param data The array to read the data from, whose position must correspond to the seek table
   *     metadata block (header included).
   * @return The seek table, without the placeholder points.
   */
  public static FlacStreamMetadata.SeekTable readSeekTableMetadataBlock(ParsableByteArray data) {
    data.skipBytes(1);
    int length = data.readUnsignedInt24();

    long seekTableEndPosition = (long) data.getPosition() + length;
    int seekPointCount = length / SEEK_POINT_SIZE;
    long[] pointSampleNumbers = new long[seekPointCount];
    long[] pointOffsets = new long[seekPointCount];
    for (int i = 0; i < seekPointCount; i++) {
      // The sample number is expected to fit in a signed long, except if it is a placeholder, in
      // which case its value is -1.
      long sampleNumber = data.readLong();
      if (sampleNumber == -1) {
        pointSampleNumbers = Arrays.copyOf(pointSampleNumbers, i);
        pointOffsets = Arrays.copyOf(pointOffsets, i);
        break;
      }
      pointSampleNumbers[i] = sampleNumber;
      pointOffsets[i] = data.readLong();
      data.skipBytes(2);
    }

    data.skipBytes((int) (seekTableEndPosition - data.getPosition()));
    return new FlacStreamMetadata.SeekTable(pointSampleNumbers, pointOffsets);
  }

  /**
   * Parses a {@link FlacStreamMetadata} from a FLAC header starting with the {@code fLaC} stream
   * marker followed by a {@code STREAMINFO} metadata block.
   *
   * <p>Any trailing metadata blocks after {@code STREAMINFO} are ignored.
   *
   * @param data The bytes to parse (for example, FLAC codec initialization data).
   * @return The parsed {@link FlacStreamMetadata}, or {@code null} if {@code data} does not start
   *     with the stream marker and a valid-length {@code STREAMINFO} block.
   */
  public static @Nullable FlacStreamMetadata parseStreamMarkerAndInfoBlock(byte[] data) {
    if (data.length < FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE) {
      return null;
    }
    ParsableBitArray header = new ParsableBitArray(data);
    if (header.readBits(32) != STREAM_MARKER) {
      return null;
    }
    header.skipBit(); // isLastMetadataBlock
    if (header.readBits(7) != FlacConstants.METADATA_TYPE_STREAM_INFO) {
      return null;
    }
    if (header.readBits(24)
        != FlacConstants.STREAM_INFO_BLOCK_SIZE - FlacConstants.METADATA_BLOCK_HEADER_SIZE) {
      return null;
    }
    return new FlacStreamMetadata(data, header.getBytePosition());
  }

  /**
   * Returns the frame start marker, consisting of the 2 first bytes of the first frame.
   *
   * <p>The read position of {@code input} is left unchanged and the peek position is aligned with
   * the read position.
   *
   * @param input Input stream to get the start marker from (starting from the read position).
   * @return The frame start marker (which must be the same for all the frames in the stream).
   * @throws ParserException If an error occurs parsing the frame start marker.
   * @throws IOException If peeking from the input fails.
   */
  public static int getFrameStartMarker(ExtractorInput input) throws IOException {
    input.resetPeekPosition();
    ParsableByteArray scratch = new ParsableByteArray(2);
    input.peekFully(scratch.getData(), 0, 2);

    int frameStartMarker = scratch.readUnsignedShort();
    int syncCode = frameStartMarker >> 2;
    if (syncCode != SYNC_CODE) {
      input.resetPeekPosition();
      throw ParserException.createForMalformedContainer(
          "First frame does not start with sync code.", /* cause= */ null);
    }

    input.resetPeekPosition();
    return frameStartMarker;
  }

  private static FlacStreamMetadata readStreamInfoBlock(ExtractorInput input) throws IOException {
    byte[] scratchData = new byte[FlacConstants.STREAM_INFO_BLOCK_SIZE];
    input.readFully(scratchData, 0, FlacConstants.STREAM_INFO_BLOCK_SIZE);
    return new FlacStreamMetadata(
        scratchData, /* offset= */ FlacConstants.METADATA_BLOCK_HEADER_SIZE);
  }

  private static FlacStreamMetadata.SeekTable readSeekTableMetadataBlock(
      ExtractorInput input, int length) throws IOException {
    ParsableByteArray scratch = new ParsableByteArray(length);
    input.readFully(scratch.getData(), 0, length);
    return readSeekTableMetadataBlock(scratch);
  }

  private static List<String> readVorbisCommentMetadataBlock(
      ExtractorInput input, int length, boolean ignoreArtwork) throws IOException {
    if (!ignoreArtwork) {
      ParsableByteArray scratch = new ParsableByteArray(length);
      input.readFully(scratch.getData(), 0, length);
      scratch.skipBytes(FlacConstants.METADATA_BLOCK_HEADER_SIZE);
      CommentHeader commentHeader =
          VorbisUtil.readVorbisCommentHeader(
              scratch, /* hasMetadataHeader= */ false, /* hasFramingBit= */ false);
      return Arrays.asList(commentHeader.comments);
    }

    long blockStartPosition = input.getPosition();
    try {
      input.skipFully(FlacConstants.METADATA_BLOCK_HEADER_SIZE);
      int remaining = length - FlacConstants.METADATA_BLOCK_HEADER_SIZE;
      int prefixLength = metadataBlockPicturePrefix.length;
      ParsableByteArray scratch = new ParsableByteArray(prefixLength);

      if (remaining < 4) {
        throw ParserException.createForMalformedContainer(
            "Vorbis comment block too short for vendor length", /* cause= */ null);
      }
      long vendorLength = readLittleEndianUnsignedInt(input, scratch);
      remaining -= 4;
      if (vendorLength > remaining) {
        throw ParserException.createForMalformedContainer(
            "Vorbis comment vendor length exceeds block size: " + vendorLength, /* cause= */ null);
      }
      input.skipFully((int) vendorLength);
      remaining -= (int) vendorLength;

      if (remaining < 4) {
        throw ParserException.createForMalformedContainer(
            "Vorbis comment block too short for comment count", /* cause= */ null);
      }
      long commentListLength = readLittleEndianUnsignedInt(input, scratch);
      remaining -= 4;
      if (commentListLength > remaining / 4) {
        throw ParserException.createForMalformedContainer(
            "Vorbis comment count exceeds block size: " + commentListLength, /* cause= */ null);
      }

      List<String> comments = new ArrayList<>();
      for (int i = 0; i < commentListLength; i++) {
        if (remaining < 4) {
          throw ParserException.createForMalformedContainer(
              "Vorbis comment block too short for comment length", /* cause= */ null);
        }
        long commentLength = readLittleEndianUnsignedInt(input, scratch);
        remaining -= 4;
        if (commentLength > remaining) {
          throw ParserException.createForMalformedContainer(
              "Vorbis comment length exceeds block size: " + commentLength, /* cause= */ null);
        }
        int commentLengthInt = (int) commentLength;
        remaining -= commentLengthInt;
        if (commentLengthInt >= prefixLength) {
          input.readFully(scratch.getData(), 0, prefixLength);
          if (Arrays.equals(scratch.getData(), metadataBlockPicturePrefix)) {
            input.skipFully(commentLengthInt - prefixLength);
          } else {
            byte[] commentBytes = new byte[commentLengthInt];
            System.arraycopy(scratch.getData(), 0, commentBytes, 0, prefixLength);
            input.readFully(commentBytes, prefixLength, commentLengthInt - prefixLength);
            comments.add(new String(commentBytes, UTF_8));
          }
        } else {
          input.readFully(scratch.getData(), 0, commentLengthInt);
          comments.add(new String(scratch.getData(), 0, commentLengthInt, UTF_8));
        }
      }
      if (remaining > 0) {
        input.skipFully(remaining);
      }
      return comments;
    } catch (IOException e) {
      input.setRetryPosition(blockStartPosition, e);
      throw e;
    }
  }

  private static long readLittleEndianUnsignedInt(ExtractorInput input, ParsableByteArray scratch)
      throws IOException {
    scratch.reset(/* limit= */ 4);
    input.readFully(scratch.getData(), 0, 4);
    return scratch.readLittleEndianUnsignedInt();
  }

  private FlacMetadataReader() {}
}
