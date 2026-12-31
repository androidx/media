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
package androidx.media3.extractor.flv;

import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.UTF_8;

import androidx.media3.common.C;
import androidx.media3.common.util.ParsableByteArray;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Unit tests for {@link ScriptTagPayloadReader}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class ScriptTagPayloadReaderTest {

  private static final int AMF_TYPE_NUMBER = 0;
  private static final int AMF_TYPE_BOOLEAN = 1;
  private static final int AMF_TYPE_STRING = 2;
  private static final int AMF_TYPE_OBJECT = 3;
  private static final int AMF_TYPE_NULL = 5;
  private static final int AMF_TYPE_UNDEFINED = 6;
  private static final int AMF_TYPE_ECMA_ARRAY = 8;
  private static final int AMF_TYPE_END_MARKER = 9;
  private static final int AMF_TYPE_STRICT_ARRAY = 10;
  private static final int AMF_TYPE_DATE = 11;
  private static final int AMF_TYPE_LONG_STRING = 12;
  private static final int AMF_TYPE_UNSUPPORTED = 13;

  private enum AbortedMetadataCase {
    EMPTY_PAYLOAD,
    TRUNCATED_METADATA_NAME,
    TRUNCATED_ECMA_ARRAY_HEADER,
    NEGATIVE_ECMA_ARRAY_COUNT,
    NESTED_NEGATIVE_STRICT_ARRAY_COUNT,
    NESTED_NEGATIVE_ECMA_ARRAY_COUNT,
    UNSUPPORTED_MULTI_BYTE_TYPE;

    ParsableByteArray buildPayload() throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(bytes);
      switch (this) {
        case EMPTY_PAYLOAD:
          break;
        case TRUNCATED_METADATA_NAME:
          out.writeByte(AMF_TYPE_STRING);
          out.writeShort(50);
          out.writeBytes("onMeta");
          break;
        case TRUNCATED_ECMA_ARRAY_HEADER:
          out.writeByte(AMF_TYPE_STRING);
          writeAmfString(out, "onMetaData");
          out.writeByte(AMF_TYPE_ECMA_ARRAY);
          out.writeShort(0);
          break;
        case NEGATIVE_ECMA_ARRAY_COUNT:
          writeOnMetaDataHeader(out, /* entryCount= */ 0x80000001);
          writeAmfNumber(out, "duration", 10.0);
          break;
        case NESTED_NEGATIVE_STRICT_ARRAY_COUNT:
          writeOnMetaDataHeader(out, /* entryCount= */ 2);
          writeAmfString(out, "a");
          out.writeByte(AMF_TYPE_STRICT_ARRAY);
          out.writeInt(0xFFFFFFFF);
          writeAmfNumber(out, "duration", 10.0);
          break;
        case NESTED_NEGATIVE_ECMA_ARRAY_COUNT:
          writeOnMetaDataHeader(out, /* entryCount= */ 2);
          writeAmfString(out, "a");
          out.writeByte(AMF_TYPE_ECMA_ARRAY);
          out.writeInt(0x80000001);
          writeAmfNumber(out, "duration", 10.0);
          break;
        case UNSUPPORTED_MULTI_BYTE_TYPE:
          writeOnMetaDataHeader(out, /* entryCount= */ 3);
          writeAmfString(out, "long");
          out.writeByte(AMF_TYPE_LONG_STRING);
          // 4-byte length whose bytes would parse as key "x" + AMF_TYPE_NULL if not aborted.
          out.write(new byte[] {0x00, 0x01, 'x', AMF_TYPE_NULL});
          writeAmfNumber(out, "duration", 10.0);
          break;
      }
      return toPaddedParsableByteArray(bytes.toByteArray());
    }
  }

  private enum MalformedBodyCase {
    ECMA_COUNT_EXCEEDS_PAYLOAD,
    ECMA_TRUNCATED_END_MARKER,
    OBJECT_MISSING_END_MARKER,
    OBJECT_TRUNCATED_KEY,
    OBJECT_KEY_WITHOUT_TYPE,
    STRICT_ARRAY_TRUNCATED_HEADER,
    STRICT_ARRAY_EXCESSIVE_COUNT,
    TRUNCATED_NUMBER,
    TRUNCATED_BOOLEAN,
    TRUNCATED_STRING_LENGTH,
    TRUNCATED_STRING,
    TRUNCATED_DATE;

    ParsableByteArray buildPayload() throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(bytes);
      int entryCount =
          this == ECMA_COUNT_EXCEEDS_PAYLOAD
              ? Integer.MAX_VALUE
              : this == ECMA_TRUNCATED_END_MARKER ? 1 : 2;
      writeOnMetaDataHeader(out, entryCount);
      writeAmfNumber(out, "duration", 5.0);
      switch (this) {
        case ECMA_COUNT_EXCEEDS_PAYLOAD:
          break;
        case ECMA_TRUNCATED_END_MARKER:
          out.write(new byte[] {0x00, 0x00});
          break;
        case OBJECT_MISSING_END_MARKER:
          writeAmfString(out, "nested");
          out.writeByte(AMF_TYPE_OBJECT);
          writeAmfString(out, "k");
          out.writeByte(AMF_TYPE_STRING);
          writeAmfString(out, "v");
          break;
        case OBJECT_TRUNCATED_KEY:
          writeAmfString(out, "nested");
          out.writeByte(AMF_TYPE_OBJECT);
          out.writeByte(0); // Only 1 of 2 key-length bytes present.
          break;
        case OBJECT_KEY_WITHOUT_TYPE:
          writeAmfString(out, "nested");
          out.writeByte(AMF_TYPE_OBJECT);
          writeAmfString(out, "k");
          break;
        case STRICT_ARRAY_TRUNCATED_HEADER:
          writeAmfString(out, "a");
          out.write(new byte[] {AMF_TYPE_STRICT_ARRAY, 0, 1});
          break;
        case STRICT_ARRAY_EXCESSIVE_COUNT:
          writeAmfString(out, "a");
          out.writeByte(AMF_TYPE_STRICT_ARRAY);
          out.writeInt(Integer.MAX_VALUE);
          out.writeByte(AMF_TYPE_NUMBER);
          out.writeDouble(1.0);
          break;
        case TRUNCATED_NUMBER:
          writeAmfString(out, "n");
          out.write(new byte[] {AMF_TYPE_NUMBER, 1, 2, 3});
          break;
        case TRUNCATED_BOOLEAN:
          writeAmfString(out, "b");
          out.writeByte(AMF_TYPE_BOOLEAN);
          break;
        case TRUNCATED_STRING_LENGTH:
          writeAmfString(out, "s");
          out.write(new byte[] {AMF_TYPE_STRING, 0});
          break;
        case TRUNCATED_STRING:
          writeAmfString(out, "s");
          out.write(new byte[] {AMF_TYPE_STRING, 0, 50, 'a', 'b'});
          break;
        case TRUNCATED_DATE:
          writeAmfString(out, "d");
          out.write(new byte[] {AMF_TYPE_DATE, 0, 0, 0, 0, 0, 0, 0, 0, 1});
          break;
      }
      return toPaddedParsableByteArray(bytes.toByteArray());
    }
  }

  private enum NestedContainerType {
    OBJECT,
    ECMA_ARRAY,
    STRICT_ARRAY;

    ParsableByteArray buildPayloadWithDurationAfter(int nestingDepth) throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(bytes);
      writeOnMetaDataHeader(out, /* entryCount= */ 2);
      writeAmfString(out, "deep");
      for (int i = 0; i < nestingDepth; i++) {
        switch (this) {
          case OBJECT:
            out.writeByte(AMF_TYPE_OBJECT);
            writeAmfString(out, "k");
            break;
          case ECMA_ARRAY:
            out.writeByte(AMF_TYPE_ECMA_ARRAY);
            out.writeInt(1);
            writeAmfString(out, "k");
            break;
          case STRICT_ARRAY:
            out.writeByte(AMF_TYPE_STRICT_ARRAY);
            out.writeInt(1);
            break;
        }
      }
      out.writeByte(AMF_TYPE_NUMBER);
      out.writeDouble(1.0);
      if (this != STRICT_ARRAY) {
        for (int i = 0; i < nestingDepth; i++) {
          writeAmfEndMarker(out);
        }
      }
      writeAmfNumber(out, "duration", 5.0);
      writeAmfEndMarker(out);
      return new ParsableByteArray(bytes.toByteArray());
    }
  }

  private enum NestedEcmaArrayCase {
    EMPTY_COUNT,
    EXACT_COUNT,
    EXACT_COUNT_WITHOUT_END_MARKER,
    EARLY_END_MARKER_IN_OBJECT;

    ParsableByteArray buildPayload() throws IOException {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      DataOutputStream out = new DataOutputStream(bytes);
      switch (this) {
        case EMPTY_COUNT:
          writeOnMetaDataHeader(out, /* entryCount= */ 2);
          writeAmfString(out, "extra");
          out.writeByte(AMF_TYPE_ECMA_ARRAY);
          out.writeInt(0);
          writeAmfEndMarker(out);
          writeAmfNumber(out, "duration", 6.0);
          writeAmfEndMarker(out);
          break;
        case EXACT_COUNT:
          writeOnMetaDataHeader(out, /* entryCount= */ 3);
          writeAmfString(out, "extra");
          out.writeByte(AMF_TYPE_ECMA_ARRAY);
          out.writeInt(1);
          writeAmfString(out, "flag");
          out.writeByte(AMF_TYPE_BOOLEAN);
          out.writeByte(0);
          writeAmfEndMarker(out);
          writeAmfNumber(out, "width", 1280.0);
          writeAmfNumber(out, "duration", 6.0);
          writeAmfEndMarker(out);
          break;
        case EXACT_COUNT_WITHOUT_END_MARKER:
          writeOnMetaDataHeader(out, /* entryCount= */ 2);
          writeAmfString(out, "extra");
          out.writeByte(AMF_TYPE_ECMA_ARRAY);
          out.writeInt(1);
          writeAmfString(out, "flag");
          out.writeByte(AMF_TYPE_BOOLEAN);
          out.writeByte(0);
          writeAmfNumber(out, "duration", 6.0);
          writeAmfEndMarker(out);
          break;
        case EARLY_END_MARKER_IN_OBJECT:
          writeOnMetaDataHeader(out, /* entryCount= */ 2);
          writeAmfString(out, "wrapper");
          out.writeByte(AMF_TYPE_OBJECT);
          writeAmfString(out, "extra");
          out.writeByte(AMF_TYPE_ECMA_ARRAY);
          out.writeInt(5); // Over-declared count; actual array ends after 1 entry.
          writeAmfString(out, "flag");
          out.writeByte(AMF_TYPE_BOOLEAN);
          out.writeByte(0);
          writeAmfEndMarker(out);
          writeAmfEndMarker(out); // Ends "wrapper"; must not be consumed by "extra".
          writeAmfNumber(out, "duration", 6.0);
          writeAmfEndMarker(out);
          break;
      }
      return new ParsableByteArray(bytes.toByteArray());
    }
  }

  private enum MismatchedKeyFramesCase {
    FEWER_POSITIONS(ImmutableList.of(250.0), ImmutableList.of(1.0, 5.0)),
    FEWER_TIMES(ImmutableList.of(250.0, 500.0), ImmutableList.of(1.0));

    final ImmutableList<Double> positions;
    final ImmutableList<Double> times;

    MismatchedKeyFramesCase(ImmutableList<Double> positions, ImmutableList<Double> times) {
      this.positions = positions;
      this.times = times;
    }
  }

  private enum KeyFrameArrayField {
    TIMES,
    FILE_POSITIONS
  }

  private enum InvalidKeyFrameEntry {
    NULL,
    UNDEFINED,
    UNSUPPORTED,
    STRING;

    void writeTo(DataOutputStream out) throws IOException {
      switch (this) {
        case NULL:
          out.writeByte(AMF_TYPE_NULL);
          break;
        case UNDEFINED:
          out.writeByte(AMF_TYPE_UNDEFINED);
          break;
        case UNSUPPORTED:
          out.writeByte(AMF_TYPE_UNSUPPORTED);
          break;
        case STRING:
          out.writeByte(AMF_TYPE_STRING);
          writeAmfString(out, "invalid");
          break;
      }
    }
  }

  @Test
  public void consume_unparseableMetadata_ignoresMetadata(
      @TestParameter AbortedMetadataCase testCase) throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ParsableByteArray data = testCase.buildPayload();

    boolean sampleOutput = reader.consume(data, /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void consume_malformedBodyAfterDuration_preservesDuration(
      @TestParameter MalformedBodyCase testCase) throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ParsableByteArray data = testCase.buildPayload();

    boolean sampleOutput = reader.consume(data, /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(5_000_000L);
  }

  @Test
  public void consume_nestedContainersBelowRecursionLimit_parsesFollowingFields(
      @TestParameter NestedContainerType containerType) throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ParsableByteArray data = containerType.buildPayloadWithDurationAfter(/* nestingDepth= */ 14);

    boolean sampleOutput = reader.consume(data, /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(5_000_000L);
  }

  @Test
  public void consume_nestedContainersAtRecursionLimit_abortsParsing(
      @TestParameter NestedContainerType containerType) throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ParsableByteArray data = containerType.buildPayloadWithDurationAfter(/* nestingDepth= */ 15);

    boolean sampleOutput = reader.consume(data, /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(C.TIME_UNSET);
  }

  @Test
  public void consume_nestedEcmaArray_parsesFollowingFields(
      @TestParameter NestedEcmaArrayCase testCase) throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ParsableByteArray data = testCase.buildPayload();

    boolean sampleOutput = reader.consume(data, /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(6_000_000L);
  }

  @Test
  public void consume_mismatchedKeyFrameLengths_usesShorterLength(
      @TestParameter MismatchedKeyFramesCase testCase) throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    writeOnMetaDataHeader(out, /* entryCount= */ 2);
    writeAmfNumber(out, "duration", 10.0);
    writeAmfString(out, "keyframes");
    out.writeByte(AMF_TYPE_OBJECT);
    writeAmfString(out, "filepositions");
    writeAmfStrictDoubleArray(out, testCase.positions);
    writeAmfString(out, "times");
    writeAmfStrictDoubleArray(out, testCase.times);
    writeAmfEndMarker(out);
    writeAmfEndMarker(out);

    boolean sampleOutput =
        reader.consume(new ParsableByteArray(bytes.toByteArray()), /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(10_000_000L);
    assertThat(reader.getKeyFrameTagPositions()).asList().containsExactly(250L);
    assertThat(reader.getKeyFrameTimesUs()).asList().containsExactly(1_000_000L);
  }

  @Test
  public void consume_truncatedTrailingKeyFramePosition_preservesValidPrefix() throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    writeOnMetaDataHeader(out, /* entryCount= */ 2);
    writeAmfNumber(out, "duration", 10.0);
    writeAmfString(out, "keyframes");
    out.writeByte(AMF_TYPE_OBJECT);
    writeAmfString(out, "times");
    writeAmfStrictDoubleArray(out, ImmutableList.of(1.0, 5.0));
    writeAmfString(out, "filepositions");
    out.writeByte(AMF_TYPE_STRICT_ARRAY);
    out.writeInt(2);
    out.writeByte(AMF_TYPE_NUMBER);
    out.writeDouble(250.0);
    out.write(new byte[] {AMF_TYPE_NUMBER, 1, 2, 3});
    ParsableByteArray data = toPaddedParsableByteArray(bytes.toByteArray());

    boolean sampleOutput = reader.consume(data, /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(10_000_000L);
    assertThat(reader.getKeyFrameTagPositions()).asList().containsExactly(250L);
    assertThat(reader.getKeyFrameTimesUs()).asList().containsExactly(1_000_000L);
  }

  @Test
  public void consume_emptyStrictArray_parsesFollowingFields() throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    writeOnMetaDataHeader(out, /* entryCount= */ 2);
    writeAmfString(out, "empty");
    out.writeByte(AMF_TYPE_STRICT_ARRAY);
    out.writeInt(0);
    writeAmfNumber(out, "duration", 6.0);
    writeAmfEndMarker(out);

    boolean sampleOutput =
        reader.consume(new ParsableByteArray(bytes.toByteArray()), /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(6_000_000L);
  }

  @Test
  public void consume_validDate_parsesFollowingFields() throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    writeOnMetaDataHeader(out, /* entryCount= */ 2);
    writeAmfString(out, "creationdate");
    out.writeByte(AMF_TYPE_DATE);
    out.writeDouble(1_700_000_000_000.0);
    out.writeShort(0);
    writeAmfNumber(out, "duration", 6.0);
    writeAmfEndMarker(out);

    boolean sampleOutput =
        reader.consume(new ParsableByteArray(bytes.toByteArray()), /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(6_000_000L);
  }

  @Test
  public void consume_invalidKeyFrameEntry_ignoresKeyFrames(
      @TestParameter KeyFrameArrayField field, @TestParameter InvalidKeyFrameEntry invalidEntry)
      throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(bytes);
    writeOnMetaDataHeader(out, /* entryCount= */ 2);
    writeAmfString(out, "keyframes");
    out.writeByte(AMF_TYPE_OBJECT);
    writeAmfString(out, "times");
    if (field == KeyFrameArrayField.TIMES) {
      writeAmfStrictArrayWithInvalidMiddleEntry(out, 1.0, invalidEntry, 9.0);
    } else {
      writeAmfStrictDoubleArray(out, ImmutableList.of(1.0, 5.0, 9.0));
    }
    writeAmfString(out, "filepositions");
    if (field == KeyFrameArrayField.FILE_POSITIONS) {
      writeAmfStrictArrayWithInvalidMiddleEntry(out, 250.0, invalidEntry, 950.0);
    } else {
      writeAmfStrictDoubleArray(out, ImmutableList.of(250.0, 600.0, 950.0));
    }
    writeAmfEndMarker(out);
    writeAmfNumber(out, "duration", 10.0);
    writeAmfEndMarker(out);

    boolean sampleOutput =
        reader.consume(new ParsableByteArray(bytes.toByteArray()), /* timeUs= */ 0);

    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(10_000_000L);
    assertThat(reader.getKeyFrameTagPositions()).isEmpty();
    assertThat(reader.getKeyFrameTimesUs()).isEmpty();
  }

  @Test
  public void consume_invalidKeyFramesAfterValid_clearsKeyFrames() throws Exception {
    ScriptTagPayloadReader reader = new ScriptTagPayloadReader();
    ByteArrayOutputStream firstBytes = new ByteArrayOutputStream();
    DataOutputStream firstOut = new DataOutputStream(firstBytes);
    writeOnMetaDataHeader(firstOut, /* entryCount= */ 1);
    writeAmfString(firstOut, "keyframes");
    firstOut.writeByte(AMF_TYPE_OBJECT);
    writeAmfString(firstOut, "times");
    writeAmfStrictDoubleArray(firstOut, ImmutableList.of(1.0, 5.0));
    writeAmfString(firstOut, "filepositions");
    writeAmfStrictDoubleArray(firstOut, ImmutableList.of(250.0, 600.0));
    writeAmfEndMarker(firstOut);
    writeAmfEndMarker(firstOut);
    boolean firstSampleOutput =
        reader.consume(new ParsableByteArray(firstBytes.toByteArray()), /* timeUs= */ 0);
    ByteArrayOutputStream secondBytes = new ByteArrayOutputStream();
    DataOutputStream secondOut = new DataOutputStream(secondBytes);
    writeOnMetaDataHeader(secondOut, /* entryCount= */ 2);
    writeAmfString(secondOut, "keyframes");
    secondOut.writeByte(AMF_TYPE_OBJECT);
    writeAmfString(secondOut, "times");
    writeAmfStrictDoubleArray(secondOut, ImmutableList.of(1.0, 5.0, 9.0));
    writeAmfString(secondOut, "filepositions");
    writeAmfStrictArrayWithInvalidMiddleEntry(secondOut, 250.0, InvalidKeyFrameEntry.STRING, 950.0);
    writeAmfEndMarker(secondOut);
    writeAmfNumber(secondOut, "duration", 10.0);
    writeAmfEndMarker(secondOut);

    boolean sampleOutput =
        reader.consume(new ParsableByteArray(secondBytes.toByteArray()), /* timeUs= */ 0);

    assertThat(firstSampleOutput).isFalse();
    assertThat(sampleOutput).isFalse();
    assertThat(reader.getDurationUs()).isEqualTo(10_000_000L);
    assertThat(reader.getKeyFrameTagPositions()).isEmpty();
    assertThat(reader.getKeyFrameTimesUs()).isEmpty();
  }

  private static ParsableByteArray toPaddedParsableByteArray(byte[] payload) {
    // Pad backing buffer beyond limit with 0xFF like reused FlvExtractor.tagData buffers.
    byte[] padded = Arrays.copyOf(payload, payload.length + 32);
    Arrays.fill(padded, payload.length, padded.length, (byte) 0xFF);
    return new ParsableByteArray(padded, payload.length);
  }

  private static void writeOnMetaDataHeader(DataOutputStream out, int entryCount)
      throws IOException {
    out.writeByte(AMF_TYPE_STRING);
    writeAmfString(out, "onMetaData");
    out.writeByte(AMF_TYPE_ECMA_ARRAY);
    out.writeInt(entryCount);
  }

  private static void writeAmfString(DataOutputStream out, String value) throws IOException {
    byte[] utf8 = value.getBytes(UTF_8);
    out.writeShort(utf8.length);
    out.write(utf8);
  }

  private static void writeAmfNumber(DataOutputStream out, String key, double value)
      throws IOException {
    writeAmfString(out, key);
    out.writeByte(AMF_TYPE_NUMBER);
    out.writeDouble(value);
  }

  private static void writeAmfStrictDoubleArray(DataOutputStream out, List<Double> values)
      throws IOException {
    out.writeByte(AMF_TYPE_STRICT_ARRAY);
    out.writeInt(values.size());
    for (double value : values) {
      out.writeByte(AMF_TYPE_NUMBER);
      out.writeDouble(value);
    }
  }

  private static void writeAmfStrictArrayWithInvalidMiddleEntry(
      DataOutputStream out, double first, InvalidKeyFrameEntry middle, double last)
      throws IOException {
    out.writeByte(AMF_TYPE_STRICT_ARRAY);
    out.writeInt(3);
    out.writeByte(AMF_TYPE_NUMBER);
    out.writeDouble(first);
    middle.writeTo(out);
    out.writeByte(AMF_TYPE_NUMBER);
    out.writeDouble(last);
  }

  private static void writeAmfEndMarker(DataOutputStream out) throws IOException {
    out.writeShort(0);
    out.writeByte(AMF_TYPE_END_MARKER);
  }
}
