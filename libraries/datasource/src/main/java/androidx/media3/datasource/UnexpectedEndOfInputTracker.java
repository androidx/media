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

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP;

import androidx.annotation.RestrictTo;
import androidx.annotation.Size;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Util;
import com.google.common.net.HttpHeaders;

/**
 * Per-{@link HttpDataSource} tracker that logs a warning if clean end-of-input is reached before
 * reading the expected response body length.
 */
@RestrictTo(LIBRARY_GROUP)
public final class UnexpectedEndOfInputTracker {

  @Size(max = 23)
  private final String tag;

  private int responseCode;
  private long startPosition;
  private long requestedLength;
  private long contentLength;
  private long bytesToSkip;
  private long expectedBytesToRead;

  /**
   * Creates an instance.
   *
   * @param tag The log tag identifying the owning {@link HttpDataSource}.
   */
  public UnexpectedEndOfInputTracker(@Size(max = 23) String tag) {
    this.tag = tag;
    reset();
  }

  /** Resets tracking state for a new request or after closing. */
  public void reset() {
    expectedBytesToRead = C.LENGTH_UNSET;
  }

  /**
   * Records response metadata for an opened response whose body is not transparently decompressed
   * relative to {@code contentLength}.
   *
   * <p>Expected byte count is left {@link C#LENGTH_UNSET} for {@link DataSpec#HTTP_METHOD_HEAD
   * HEAD} requests, {@code 204 No Content} and {@code 205 Reset Content} responses (which cannot
   * carry a message body per RFC 9110), responses with a {@link HttpHeaders#TRANSFER_ENCODING
   * Transfer-Encoding} header (which overrides {@code Content-Length} per RFC 9112), and negative
   * {@code contentLength} or {@code bytesToSkip} values.
   *
   * @param dataSpec The {@link DataSpec} for the request.
   * @param responseCode The HTTP response status code.
   * @param contentLength The declared response body length in bytes, or {@link C#LENGTH_UNSET} if
   *     unknown.
   * @param bytesToSkip The number of initial response bytes that will be skipped before returning
   *     data to the caller.
   * @param hasTransferEncoding Whether the response includes a {@link HttpHeaders#TRANSFER_ENCODING
   *     Transfer-Encoding} header.
   */
  public void onOpen(
      DataSpec dataSpec,
      int responseCode,
      long contentLength,
      long bytesToSkip,
      boolean hasTransferEncoding) {
    this.responseCode = responseCode;
    this.startPosition = dataSpec.position;
    this.requestedLength = dataSpec.length;
    this.contentLength = contentLength;
    this.bytesToSkip = bytesToSkip;
    this.expectedBytesToRead =
        computeExpectedBytesToRead(
            dataSpec, responseCode, contentLength, bytesToSkip, hasTransferEncoding);
  }

  /**
   * Logs a warning if end-of-input was reached before reading the expected number of bytes, then
   * clears the expected length so repeated end-of-input calls log at most once.
   *
   * @param bytesRead The number of bytes actually read before end-of-input.
   */
  public void onEndOfInput(long bytesRead) {
    if (expectedBytesToRead != C.LENGTH_UNSET && bytesRead < expectedBytesToRead) {
      Log.w(
          tag,
          "Unexpected end of input [responseCode="
              + responseCode
              + ", position="
              + startPosition
              + ", requestedLength="
              + requestedLength
              + ", contentLength="
              + contentLength
              + ", bytesToSkip="
              + bytesToSkip
              + ", expectedBytes="
              + expectedBytesToRead
              + ", bytesRead="
              + bytesRead
              + "]");
    }
    reset();
  }

  @VisibleForTesting
  /* package */ long getExpectedBytesToRead() {
    return expectedBytesToRead;
  }

  private static long computeExpectedBytesToRead(
      DataSpec dataSpec,
      int responseCode,
      long contentLength,
      long bytesToSkip,
      boolean hasTransferEncoding) {
    if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_HEAD
        || responseCode == 204
        || responseCode == 205
        || hasTransferEncoding
        || contentLength < 0
        || bytesToSkip < 0) {
      return C.LENGTH_UNSET;
    }
    long maxBytesToRead = dataSpec.length != C.LENGTH_UNSET ? dataSpec.length : Long.MAX_VALUE;
    return Util.constrainValue(contentLength - bytesToSkip, /* min= */ 0, maxBytesToRead);
  }
}
