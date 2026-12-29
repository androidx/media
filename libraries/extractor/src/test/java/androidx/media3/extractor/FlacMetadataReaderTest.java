/*
 * Copyright (C) 2020 The Android Open Source Project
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

import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertThrows;

import android.util.Base64;
import androidx.media3.common.Metadata;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.FlacMetadataReader.FlacStreamMetadataHolder;
import androidx.media3.extractor.flac.FlacConstants;
import androidx.media3.extractor.metadata.flac.PictureFrame;
import androidx.media3.extractor.metadata.vorbis.VorbisComment;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorInput.SimulatedIOException;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Unit tests for {@link FlacMetadataReader}.
 *
 * <p>Most expected results in these tests have been retrieved using the <a
 * href="https://xiph.org/flac/documentation_tools_metaflac.html">metaflac</a> command.
 */
@RunWith(AndroidJUnit4.class)
public class FlacMetadataReaderTest {

  @Test
  public void peekId3Metadata_updatesPeekPosition() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_id3.flac");

    Metadata unused =
        FlacMetadataReader.peekId3Metadata(
            input, /* parseData= */ false, /* ignoreArtwork= */ false);

    assertThat(input.getPosition()).isEqualTo(0);
    assertThat(input.getPeekPosition()).isNotEqualTo(0);
  }

  @Test
  public void peekId3Metadata_parseData_returnsNonEmptyMetadata() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_id3.flac");

    Metadata metadata =
        FlacMetadataReader.peekId3Metadata(
            input, /* parseData= */ true, /* ignoreArtwork= */ false);

    assertThat(metadata).isNotNull();
    assertThat(metadata.length()).isNotEqualTo(0);
  }

  @Test
  public void peekId3Metadata_doNotParseData_returnsNull() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_id3.flac");

    Metadata metadata =
        FlacMetadataReader.peekId3Metadata(
            input, /* parseData= */ false, /* ignoreArtwork= */ false);

    assertThat(metadata).isNull();
  }

  @Test
  public void peekId3Metadata_noId3Metadata_returnsNull() throws Exception {
    String fileWithoutId3Metadata = "media/flac/bear.flac";
    ExtractorInput input = buildExtractorInput(fileWithoutId3Metadata);

    Metadata metadata =
        FlacMetadataReader.peekId3Metadata(
            input, /* parseData= */ true, /* ignoreArtwork= */ false);

    assertThat(metadata).isNull();
  }

  @Test
  public void checkAndPeekStreamMarker_updatesPeekPosition() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");

    FlacMetadataReader.checkAndPeekStreamMarker(input);

    assertThat(input.getPosition()).isEqualTo(0);
    assertThat(input.getPeekPosition()).isEqualTo(FlacConstants.STREAM_MARKER_SIZE);
  }

  @Test
  public void checkAndPeekStreamMarker_validData_isTrue() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");

    boolean result = FlacMetadataReader.checkAndPeekStreamMarker(input);

    assertThat(result).isTrue();
  }

  @Test
  public void checkAndPeekStreamMarker_invalidData_isFalse() throws Exception {
    ExtractorInput input = buildExtractorInput("media/mp3/bear-vbr-xing-header.mp3");

    boolean result = FlacMetadataReader.checkAndPeekStreamMarker(input);

    assertThat(result).isFalse();
  }

  @Test
  public void readId3Metadata_updatesReadPositionAndAlignsPeekPosition() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_id3.flac");
    // Advance peek position after ID3 metadata.
    Metadata unusedPeek =
        FlacMetadataReader.peekId3Metadata(
            input, /* parseData= */ false, /* ignoreArtwork= */ false);
    input.advancePeekPosition(1);

    Metadata unusedRead =
        FlacMetadataReader.readId3Metadata(
            input, /* parseData= */ false, /* ignoreArtwork= */ false);

    assertThat(input.getPosition()).isNotEqualTo(0);
    assertThat(input.getPeekPosition()).isEqualTo(input.getPosition());
  }

  @Test
  public void readId3Metadata_parseData_returnsNonEmptyMetadata() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_id3.flac");

    Metadata metadata =
        FlacMetadataReader.readId3Metadata(
            input, /* parseData= */ true, /* ignoreArtwork= */ false);

    assertThat(metadata).isNotNull();
    assertThat(metadata.length()).isNotEqualTo(0);
  }

  @Test
  public void readId3Metadata_doNotParseData_returnsNull() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_id3.flac");

    Metadata metadata =
        FlacMetadataReader.readId3Metadata(
            input, /* parseData= */ false, /* ignoreArtwork= */ false);

    assertThat(metadata).isNull();
  }

  @Test
  public void readId3Metadata_noId3Metadata_returnsNull() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");

    Metadata metadata =
        FlacMetadataReader.readId3Metadata(
            input, /* parseData= */ true, /* ignoreArtwork= */ false);

    assertThat(metadata).isNull();
  }

  @Test
  public void readStreamMarker_updatesReadPosition() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");

    FlacMetadataReader.readStreamMarker(input);

    assertThat(input.getPosition()).isEqualTo(FlacConstants.STREAM_MARKER_SIZE);
    assertThat(input.getPeekPosition()).isEqualTo(input.getPosition());
  }

  @Test
  public void readStreamMarker_invalidData_throwsException() throws Exception {
    ExtractorInput input = buildExtractorInput("media/mp3/bear-vbr-xing-header.mp3");

    assertThrows(ParserException.class, () -> FlacMetadataReader.readStreamMarker(input));
  }

  @Test
  public void readMetadataBlock_updatesReadPositionAndAlignsPeekPosition() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE);
    // Advance peek position after metadata block.
    input.advancePeekPosition(FlacConstants.STREAM_INFO_BLOCK_SIZE + 1);

    boolean unused =
        FlacMetadataReader.readMetadataBlock(
            input,
            new FlacStreamMetadataHolder(/* flacStreamMetadata= */ null),
            /* ignoreArtwork= */ false);

    assertThat(input.getPosition()).isNotEqualTo(0);
    assertThat(input.getPeekPosition()).isEqualTo(input.getPosition());
  }

  @Test
  public void readMetadataBlock_lastMetadataBlock_isTrue() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_one_metadata_block.flac");
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE);

    boolean result =
        FlacMetadataReader.readMetadataBlock(
            input,
            new FlacStreamMetadataHolder(/* flacStreamMetadata= */ null),
            /* ignoreArtwork= */ false);

    assertThat(result).isTrue();
  }

  @Test
  public void readMetadataBlock_notLastMetadataBlock_isFalse() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE);

    boolean result =
        FlacMetadataReader.readMetadataBlock(
            input,
            new FlacStreamMetadataHolder(/* flacStreamMetadata= */ null),
            /* ignoreArtwork= */ false);

    assertThat(result).isFalse();
  }

  @Test
  public void readMetadataBlock_streamInfoBlock_setsStreamMetadata() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE);
    FlacStreamMetadataHolder metadataHolder =
        new FlacStreamMetadataHolder(/* flacStreamMetadata= */ null);

    boolean unused =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ false);

    assertThat(metadataHolder.flacStreamMetadata).isNotNull();
    assertThat(metadataHolder.flacStreamMetadata.sampleRate).isEqualTo(48000);
  }

  @Test
  public void readMetadataBlock_seekTableBlock_updatesStreamMetadata() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    // Skip to seek table block.
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE);
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());
    long originalSampleRate = metadataHolder.flacStreamMetadata.sampleRate;

    boolean unused =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ false);

    assertThat(metadataHolder.flacStreamMetadata).isNotNull();
    // Check that metadata passed has not been erased.
    assertThat(metadataHolder.flacStreamMetadata.sampleRate).isEqualTo(originalSampleRate);
    assertThat(metadataHolder.flacStreamMetadata.seekTable).isNotNull();
    assertThat(metadataHolder.flacStreamMetadata.seekTable.pointSampleNumbers.length).isEqualTo(32);
  }

  @Test
  public void readMetadataBlock_vorbisCommentBlock_updatesStreamMetadata() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_vorbis_comments.flac");
    // Skip to Vorbis comment block.
    input.skipFully(640);
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());
    long originalSampleRate = metadataHolder.flacStreamMetadata.sampleRate;

    boolean unused =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ false);

    assertThat(metadataHolder.flacStreamMetadata).isNotNull();
    // Check that metadata passed has not been erased.
    assertThat(metadataHolder.flacStreamMetadata.sampleRate).isEqualTo(originalSampleRate);
    Metadata metadata =
        metadataHolder.flacStreamMetadata.getMetadataCopyWithAppendedEntriesFrom(null);
    assertThat(metadata).isNotNull();
    VorbisComment vorbisComment = (VorbisComment) metadata.get(0);
    assertThat(vorbisComment.key).isEqualTo("TITLE");
    assertThat(vorbisComment.value).isEqualTo("test title");
  }

  @Test
  public void readMetadataBlock_vorbisPictureAndIgnoreArtwork_skipsPicture() throws Exception {
    byte[] blockBytes =
        buildVorbisCommentBlock(
            "TITLE=test title",
            "METADATA_BLOCK_PICTURE=" + buildBase64PictureBlock(),
            "METADATA_BLOCK_PICTURE_OTHER=value",
            "ARTIST=Google");
    ExtractorInput input = new FakeExtractorInput.Builder().setData(blockBytes).build();
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());

    boolean isLast =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ true);

    assertThat(isLast).isTrue();
    assertThat(input.getPosition()).isEqualTo(blockBytes.length);
    assertThat(input.getPeekPosition()).isEqualTo(input.getPosition());
    Metadata metadata =
        metadataHolder.flacStreamMetadata.getMetadataCopyWithAppendedEntriesFrom(/* other= */ null);
    assertThat(metadata).isNotNull();
    assertThat(metadata.length()).isEqualTo(3);
    assertThat(metadata.get(0)).isEqualTo(new VorbisComment("TITLE", "test title"));
    assertThat(metadata.get(1))
        .isEqualTo(new VorbisComment("METADATA_BLOCK_PICTURE_OTHER", "value"));
    assertThat(metadata.get(2)).isEqualTo(new VorbisComment("ARTIST", "Google"));
  }

  @Test
  public void readMetadataBlock_vorbisCommentWithPicture_parsesPicture() throws Exception {
    byte[] blockBytes =
        buildVorbisCommentBlock(
            "TITLE=test title", "METADATA_BLOCK_PICTURE=" + buildBase64PictureBlock());
    ExtractorInput input = new FakeExtractorInput.Builder().setData(blockBytes).build();
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());

    boolean isLast =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ false);

    assertThat(isLast).isTrue();
    assertThat(input.getPosition()).isEqualTo(blockBytes.length);
    Metadata metadata =
        metadataHolder.flacStreamMetadata.getMetadataCopyWithAppendedEntriesFrom(/* other= */ null);
    assertThat(metadata).isNotNull();
    assertThat(metadata.length()).isEqualTo(2);
    assertThat(metadata.get(0)).isEqualTo(new VorbisComment("TITLE", "test title"));
    assertThat(metadata.get(1))
        .isEqualTo(
            new PictureFrame(
                /* pictureType= */ 3,
                /* mimeType= */ "image/png",
                /* description= */ "cover",
                /* width= */ 1,
                /* height= */ 1,
                /* depth= */ 24,
                /* colors= */ 0,
                /* pictureData= */ new byte[] {1, 2, 3}));
  }

  @Test
  public void readMetadataBlock_vorbisPictureIgnoreArtworkIoError_retries() throws Exception {
    byte[] blockBytes =
        buildVorbisCommentBlock(
            "TITLE=test title",
            "METADATA_BLOCK_PICTURE=" + buildBase64PictureBlock(),
            "ARTIST=Google");
    ExtractorInput input =
        new FakeExtractorInput.Builder().setData(blockBytes).setSimulateIOErrors(true).build();
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());

    boolean isLast = false;
    int ioErrorCount = 0;
    while (true) {
      try {
        isLast =
            FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ true);
        break;
      } catch (SimulatedIOException e) {
        ioErrorCount++;
        assertThat(input.getPosition()).isEqualTo(0);
      }
    }

    assertThat(ioErrorCount).isGreaterThan(0);
    assertThat(isLast).isTrue();
    assertThat(input.getPosition()).isEqualTo(blockBytes.length);
    Metadata metadata =
        metadataHolder.flacStreamMetadata.getMetadataCopyWithAppendedEntriesFrom(/* other= */ null);
    assertThat(metadata).isNotNull();
    assertThat(metadata.length()).isEqualTo(2);
    assertThat(metadata.get(0)).isEqualTo(new VorbisComment("TITLE", "test title"));
    assertThat(metadata.get(1)).isEqualTo(new VorbisComment("ARTIST", "Google"));
  }

  @Test
  public void readMetadataBlock_malformedVorbisIgnoreArtwork_throws() throws Exception {
    byte[] malformedBlock = buildVorbisCommentBlock("TITLE=test title");
    // Corrupt the comment length to exceed the block size.
    ByteBuffer.wrap(malformedBlock, /* offset= */ 18, /* length= */ 4)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(1000);
    ExtractorInput input = new FakeExtractorInput.Builder().setData(malformedBlock).build();
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());

    assertThrows(
        ParserException.class,
        () ->
            FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ true));

    assertThat(input.getPosition()).isEqualTo(0);
  }

  @Test
  public void readMetadataBlock_vorbisTrailingBytesIgnoreArtwork_skipsToEnd() throws Exception {
    byte[] blockBytes =
        buildVorbisCommentBlockWithTrailingBytes(
            /* trailingBytes= */ 5,
            "TITLE=test title",
            "METADATA_BLOCK_PICTURE=" + buildBase64PictureBlock());
    ExtractorInput input = new FakeExtractorInput.Builder().setData(blockBytes).build();
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());

    boolean isLast =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ true);

    assertThat(isLast).isTrue();
    assertThat(input.getPosition()).isEqualTo(blockBytes.length);
    Metadata metadata =
        metadataHolder.flacStreamMetadata.getMetadataCopyWithAppendedEntriesFrom(/* other= */ null);
    assertThat(metadata).isNotNull();
    assertThat(metadata.length()).isEqualTo(1);
    assertThat(metadata.get(0)).isEqualTo(new VorbisComment("TITLE", "test title"));
  }

  @Test
  public void readMetadataBlock_pictureBlock_updatesStreamMetadata() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear_with_picture.flac");
    // Skip to picture block.
    input.skipFully(640);
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());
    long originalSampleRate = metadataHolder.flacStreamMetadata.sampleRate;

    boolean unused =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ false);

    assertThat(metadataHolder.flacStreamMetadata).isNotNull();
    // Check that metadata passed has not been erased.
    assertThat(metadataHolder.flacStreamMetadata.sampleRate).isEqualTo(originalSampleRate);
    Metadata metadata =
        metadataHolder.flacStreamMetadata.getMetadataCopyWithAppendedEntriesFrom(null);
    assertThat(metadata).isNotNull();
    PictureFrame pictureFrame = (PictureFrame) metadata.get(0);
    assertThat(pictureFrame.pictureType).isEqualTo(3);
    assertThat(pictureFrame.mimeType).isEqualTo("image/png");
    assertThat(pictureFrame.description).isEqualTo("");
    assertThat(pictureFrame.width).isEqualTo(371);
    assertThat(pictureFrame.height).isEqualTo(320);
    assertThat(pictureFrame.depth).isEqualTo(24);
    assertThat(pictureFrame.colors).isEqualTo(0);
    assertThat(pictureFrame.pictureData).hasLength(30943);
  }

  @Test
  public void readMetadataBlock_blockToSkip_updatesReadPosition() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    // Skip to padding block.
    input.skipFully(640);
    FlacStreamMetadataHolder metadataHolder = new FlacStreamMetadataHolder(buildStreamMetadata());

    boolean unused =
        FlacMetadataReader.readMetadataBlock(input, metadataHolder, /* ignoreArtwork= */ false);

    assertThat(input.getPosition()).isGreaterThan(640);
    assertThat(input.getPeekPosition()).isEqualTo(input.getPosition());
  }

  @Test
  public void readMetadataBlock_nonStreamInfoBlockWithNullStreamMetadata_throwsException()
      throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    // Skip to seek table block.
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            FlacMetadataReader.readMetadataBlock(
                input,
                new FlacStreamMetadataHolder(/* flacStreamMetadata= */ null),
                /* ignoreArtwork= */ false));
  }

  @Test
  public void readSeekTableMetadataBlock_updatesPosition() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    // Skip to seek table block.
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE);
    int seekTableBlockSize = 598;
    ParsableByteArray scratch = new ParsableByteArray(seekTableBlockSize);
    input.read(scratch.getData(), 0, seekTableBlockSize);

    FlacMetadataReader.readSeekTableMetadataBlock(scratch);

    assertThat(scratch.getPosition()).isEqualTo(seekTableBlockSize);
  }

  @Test
  public void readSeekTableMetadataBlock_returnsCorrectSeekPoints() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    // Skip to seek table block.
    input.skipFully(FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE);
    int seekTableBlockSize = 598;
    ParsableByteArray scratch = new ParsableByteArray(seekTableBlockSize);
    input.read(scratch.getData(), 0, seekTableBlockSize);

    FlacStreamMetadata.SeekTable seekTable = FlacMetadataReader.readSeekTableMetadataBlock(scratch);

    assertThat(seekTable.pointOffsets[0]).isEqualTo(0);
    assertThat(seekTable.pointSampleNumbers[0]).isEqualTo(0);
    assertThat(seekTable.pointOffsets[31]).isEqualTo(160602);
    assertThat(seekTable.pointSampleNumbers[31]).isEqualTo(126976);
  }

  @Test
  public void readSeekTableMetadataBlock_ignoresPlaceholders() throws IOException {
    byte[] fileData =
        TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), "media/flac/bear.flac");
    ParsableByteArray scratch = new ParsableByteArray(fileData);
    // Skip to seek table block.
    scratch.skipBytes(FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE);

    FlacStreamMetadata.SeekTable seekTable = FlacMetadataReader.readSeekTableMetadataBlock(scratch);

    // Seek point at index 32 is a placeholder.
    assertThat(seekTable.pointSampleNumbers).hasLength(32);
  }

  @Test
  public void getFrameStartMarker_doesNotUpdateReadPositionAndAlignsPeekPosition()
      throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    int firstFramePosition = 8880;
    input.skipFully(firstFramePosition);
    // Advance the peek position after the frame start marker.
    input.advancePeekPosition(3);

    FlacMetadataReader.getFrameStartMarker(input);

    assertThat(input.getPosition()).isEqualTo(firstFramePosition);
    assertThat(input.getPeekPosition()).isEqualTo(input.getPosition());
  }

  @Test
  public void getFrameStartMarker_returnsCorrectFrameStartMarker() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");
    // Skip to first frame.
    input.skipFully(8880);

    int result = FlacMetadataReader.getFrameStartMarker(input);

    assertThat(result).isEqualTo(0xFFF8);
  }

  @Test
  public void getFrameStartMarker_invalidData_throwsException() throws Exception {
    ExtractorInput input = buildExtractorInput("media/flac/bear.flac");

    // Input position is incorrect.
    assertThrows(ParserException.class, () -> FlacMetadataReader.getFrameStartMarker(input));
  }

  @Test
  public void parseStreamMarkerAndInfoBlock_validData_returnsStreamMetadata() throws Exception {
    byte[] fileData =
        TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), "media/flac/bear.flac");

    FlacStreamMetadata metadata = FlacMetadataReader.parseStreamMarkerAndInfoBlock(fileData);

    assertThat(metadata).isNotNull();
    assertThat(metadata.maxFrameSize).isEqualTo(5776);
    assertThat(metadata.sampleRate).isEqualTo(48000);
    assertThat(metadata.channels).isEqualTo(2);
    assertThat(metadata.bitsPerSample).isEqualTo(16);
  }

  @Test
  public void parseStreamMarkerAndInfoBlock_exactLength_returnsMetadata() throws Exception {
    byte[] fileData =
        TestUtil.getByteArray(
            ApplicationProvider.getApplicationContext(), "media/flac/bear_one_metadata_block.flac");
    byte[] streamMarkerAndInfoBlock =
        Arrays.copyOf(
            fileData, FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE);

    FlacStreamMetadata metadata =
        FlacMetadataReader.parseStreamMarkerAndInfoBlock(streamMarkerAndInfoBlock);

    assertThat(metadata).isNotNull();
    assertThat(metadata.maxFrameSize).isEqualTo(5776);
  }

  @Test
  public void parseStreamMarkerAndInfoBlock_truncatedData_returnsNull() throws Exception {
    byte[] fileData =
        TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), "media/flac/bear.flac");
    byte[] truncated =
        Arrays.copyOf(
            fileData, FlacConstants.STREAM_MARKER_SIZE + FlacConstants.STREAM_INFO_BLOCK_SIZE - 1);

    FlacStreamMetadata metadata = FlacMetadataReader.parseStreamMarkerAndInfoBlock(truncated);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseStreamMarkerAndInfoBlock_invalidStreamMarker_returnsNull() throws Exception {
    byte[] fileData =
        TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), "media/flac/bear.flac");
    fileData[0] = 'X';

    FlacStreamMetadata metadata = FlacMetadataReader.parseStreamMarkerAndInfoBlock(fileData);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseStreamMarkerAndInfoBlock_nonStreamInfoBlock_returnsNull() throws Exception {
    byte[] fileData =
        TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), "media/flac/bear.flac");
    fileData[4] = (byte) FlacConstants.METADATA_TYPE_SEEK_TABLE;

    FlacStreamMetadata metadata = FlacMetadataReader.parseStreamMarkerAndInfoBlock(fileData);

    assertThat(metadata).isNull();
  }

  @Test
  public void parseStreamMarkerAndInfoBlock_unexpectedBlockSize_returnsNull() throws Exception {
    byte[] fileData =
        TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), "media/flac/bear.flac");
    fileData[7] = 33;

    FlacStreamMetadata metadata = FlacMetadataReader.parseStreamMarkerAndInfoBlock(fileData);

    assertThat(metadata).isNull();
  }

  private static ExtractorInput buildExtractorInput(String file) throws IOException {
    byte[] fileData = TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), file);
    return new FakeExtractorInput.Builder().setData(fileData).build();
  }

  private static FlacStreamMetadata buildStreamMetadata() {
    return new FlacStreamMetadata(
        /* minBlockSizeSamples= */ 10,
        /* maxBlockSizeSamples= */ 20,
        /* minFrameSize= */ 5,
        /* maxFrameSize= */ 10,
        /* sampleRate= */ 44100,
        /* channels= */ 2,
        /* bitsPerSample= */ 8,
        /* totalSamples= */ 1000,
        /* vorbisComments= */ new ArrayList<>(),
        /* pictureFrames= */ new ArrayList<>());
  }

  private static byte[] buildVorbisCommentBlock(String... comments) throws IOException {
    return buildVorbisCommentBlockWithTrailingBytes(/* trailingBytes= */ 0, comments);
  }

  private static byte[] buildVorbisCommentBlockWithTrailingBytes(
      int trailingBytes, String... comments) throws IOException {
    ByteArrayOutputStream payload = new ByteArrayOutputStream();
    byte[] vendorBytes = "vendor".getBytes(UTF_8);
    payload.write(
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(vendorBytes.length).array());
    payload.write(vendorBytes);
    payload.write(
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(comments.length).array());
    for (String comment : comments) {
      byte[] commentBytes = comment.getBytes(UTF_8);
      payload.write(
          ByteBuffer.allocate(4)
              .order(ByteOrder.LITTLE_ENDIAN)
              .putInt(commentBytes.length)
              .array());
      payload.write(commentBytes);
    }
    if (trailingBytes > 0) {
      payload.write(new byte[trailingBytes]);
    }
    byte[] payloadBytes = payload.toByteArray();
    int header =
        (1 << 31) | (FlacConstants.METADATA_TYPE_VORBIS_COMMENT << 24) | payloadBytes.length;
    ByteArrayOutputStream block = new ByteArrayOutputStream();
    block.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(header).array());
    block.write(payloadBytes);
    return block.toByteArray();
  }

  private static String buildBase64PictureBlock() {
    byte[] mimeTypeBytes = "image/png".getBytes(US_ASCII);
    byte[] descriptionBytes = "cover".getBytes(UTF_8);
    byte[] pictureData = new byte[] {1, 2, 3};
    ByteBuffer buffer =
        ByteBuffer.allocate(
                32 + mimeTypeBytes.length + descriptionBytes.length + pictureData.length)
            .order(ByteOrder.BIG_ENDIAN);
    buffer.putInt(3); // pictureType
    buffer.putInt(mimeTypeBytes.length);
    buffer.put(mimeTypeBytes);
    buffer.putInt(descriptionBytes.length);
    buffer.put(descriptionBytes);
    buffer.putInt(1); // width
    buffer.putInt(1); // height
    buffer.putInt(24); // depth
    buffer.putInt(0); // colors
    buffer.putInt(pictureData.length);
    buffer.put(pictureData);
    return Base64.encodeToString(buffer.array(), Base64.NO_WRAP);
  }
}
