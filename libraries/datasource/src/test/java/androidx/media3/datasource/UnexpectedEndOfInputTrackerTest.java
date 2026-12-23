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
package androidx.media3.datasource;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.net.ProtocolException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link UnexpectedEndOfInputTracker}. */
@RunWith(AndroidJUnit4.class)
public class UnexpectedEndOfInputTrackerTest {

  private static final String TEST_TAG = "TestHttpDataSource";
  private static final String TEST_URL = "http://google.com/video/";

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  @Test
  public void onOpen_headRequest_setsExpectedTotalBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec =
        new DataSpec.Builder()
            .setUri(TEST_URL)
            .setHttpMethod(DataSpec.HTTP_METHOD_HEAD)
            .setLength(50)
            .build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_noContentResponse_setsExpectedTotalBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 204,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_resetContentResponse_setsExpectedTotalBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 205,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_withTransferEncoding_setsExpectedTotalBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ true);

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_invalidHeaderOrNegativeSkip_setsExpectedTotalBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).setLength(50).build();

    for (String header : new String[] {null, "", "abc", "-1", "-2", "-9223372036854775808"}) {
      tracker.onOpen(
          dataSpec,
          /* responseCode= */ 200,
          /* contentLengthHeader= */ header,
          /* bytesToSkip= */ 0,
          /* hasTransferEncoding= */ false);
      assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
    }

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ -1,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_unboundedRequest_setsContentLength() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(100);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 20,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(100);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 120,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(100);
  }

  @Test
  public void onOpen_boundedRequest_capsAtContentLength() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).setLength(50).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 206,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(50);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 206,
        /* contentLengthHeader= */ "40",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(40);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 70,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(100);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 20,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(70);

    DataSpec maxLengthSpec =
        new DataSpec.Builder().setUri(TEST_URL).setLength(Long.MAX_VALUE).build();
    tracker.onOpen(
        maxLengthSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 20,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(100);
  }

  @Test
  public void onOpen_trimmedContentLengthHeader_throwsOnShortRead() {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ " 42 ",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(10);

    ProtocolException exception = assertThrows(ProtocolException.class, tracker::onEndOfInput);

    assertThat(exception).hasMessageThat().contains("expectedBytes=42");
    assertThat(exception).hasMessageThat().contains("bytesRead=10");
  }

  @Test
  public void onOpen_zeroContentLengthHeader_doesNotThrow() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "0",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onBytesRead_negative_throwsIllegalArgumentException() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);

    assertThrows(IllegalArgumentException.class, () -> tracker.onBytesRead(-1));
  }

  @Test
  public void onEndOfInput_flagDisabled_clearsExpectedBytes() throws Exception {
    Flags.disableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(40);

    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onEndOfInput_shortRead_throwsProtocolExceptionOnce() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec =
        new DataSpec.Builder().setUri(TEST_URL).setPosition(20).setLength(70).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 20,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(20);
    tracker.onBytesRead(40);

    ProtocolException exception = assertThrows(ProtocolException.class, tracker::onEndOfInput);
    // Repeated EOF calls do not throw again.
    tracker.onEndOfInput();

    assertThat(exception)
        .hasMessageThat()
        .isEqualTo(
            "Unexpected end of input [responseCode=200, position=20, requestedLength=70,"
                + " contentLength=100, bytesToSkip=20, expectedBytes=70, bytesRead=40]");
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onEndOfInput_exactRead_doesNotThrow() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 20,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(20);
    tracker.onBytesRead(80);

    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onEndOfInput_missingContentLengthHeader_doesNotThrow() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 206,
        /* contentLengthHeader= */ null,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(40);

    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onEndOfInput_excludedResponses_doesNotThrow() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec getSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    DataSpec headSpec =
        new DataSpec.Builder().setUri(TEST_URL).setHttpMethod(DataSpec.HTTP_METHOD_HEAD).build();

    tracker.onOpen(
        headSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onEndOfInput();

    tracker.onOpen(
        getSpec,
        /* responseCode= */ 204,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onEndOfInput();

    tracker.onOpen(
        getSpec,
        /* responseCode= */ 205,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onEndOfInput();

    tracker.onOpen(
        getSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ true);
    tracker.onEndOfInput();
  }

  @Test
  public void onEndOfInput_duringSkipWithinContentLength_throwsProtocolException() {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).setPosition(500).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "1000",
        /* bytesToSkip= */ 500,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(200);

    ProtocolException exception = assertThrows(ProtocolException.class, tracker::onEndOfInput);

    assertThat(exception)
        .hasMessageThat()
        .isEqualTo(
            "Unexpected end of input during skip [responseCode=200, position=500,"
                + " requestedLength=-1, contentLength=1000, bytesToSkip=500, expectedBytes=500,"
                + " bytesSkipped=200]");
    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onEndOfInput_duringSkipPastContentLength_doesNotThrow() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).setPosition(1200).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "1000",
        /* bytesToSkip= */ 1200,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(1000);

    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "1000",
        /* bytesToSkip= */ 1200,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(200);

    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onEndOfInput_duringSkipFlagDisabled_doesNotThrow() throws Exception {
    Flags.disableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).setPosition(500).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "1000",
        /* bytesToSkip= */ 500,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(200);

    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_withoutReset_clearsPriorBytesRead() {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(80);
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(20);

    ProtocolException exception = assertThrows(ProtocolException.class, tracker::onEndOfInput);

    assertThat(exception).hasMessageThat().contains("bytesRead=20");
  }

  @Test
  public void reset_clearsExpectedBytes() throws Exception {
    Flags.enableFlag(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE);
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLengthHeader= */ "100",
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    tracker.onBytesRead(50);

    tracker.reset();
    tracker.onEndOfInput();

    assertThat(tracker.getExpectedTotalBytes()).isEqualTo(C.LENGTH_UNSET);
  }
}
