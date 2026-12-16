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

import androidx.media3.common.C;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link UnexpectedEndOfInputTracker}. */
@RunWith(AndroidJUnit4.class)
public class UnexpectedEndOfInputTrackerTest {

  private static final String TEST_TAG = "TestHttpDataSource";
  private static final String TEST_URL = "http://google.com/video/";

  @Test
  public void onOpen_headRequest_setsExpectedBytesUnset() {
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
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_noContentResponse_setsExpectedBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 204,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_resetContentResponse_setsExpectedBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 205,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_withTransferEncoding_setsExpectedBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ true);

    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_negativeContentLengthOrBytesToSkip_setsExpectedBytesUnset() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).setLength(50).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ C.LENGTH_UNSET,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ -2,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ Long.MIN_VALUE,
        /* bytesToSkip= */ 10,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ -1,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void onOpen_unboundedRequest_setsRemainingContentLength() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(100);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 20,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(80);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 120,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(0);
  }

  @Test
  public void onOpen_boundedRequest_capsAtRemainingContentLength() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).setLength(50).build();

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 206,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(50);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 206,
        /* contentLength= */ 40,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(40);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 70,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(30);

    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 20,
        /* hasTransferEncoding= */ false);
    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(50);
  }

  @Test
  public void onEndOfInput_clearsExpectedBytes() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    tracker.onEndOfInput(/* bytesRead= */ 40);

    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);
  }

  @Test
  public void reset_clearsExpectedBytes() {
    UnexpectedEndOfInputTracker tracker = new UnexpectedEndOfInputTracker(TEST_TAG);
    DataSpec dataSpec = new DataSpec.Builder().setUri(TEST_URL).build();
    tracker.onOpen(
        dataSpec,
        /* responseCode= */ 200,
        /* contentLength= */ 100,
        /* bytesToSkip= */ 0,
        /* hasTransferEncoding= */ false);

    tracker.reset();

    assertThat(tracker.getExpectedBytesToRead()).isEqualTo(C.LENGTH_UNSET);
  }
}
