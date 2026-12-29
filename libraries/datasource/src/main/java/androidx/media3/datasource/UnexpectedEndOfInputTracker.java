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
import static com.google.common.base.Preconditions.checkArgument;
import static java.lang.Math.min;

import androidx.annotation.RestrictTo;
import androidx.annotation.Size;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Util;
import com.google.common.net.HttpHeaders;
import com.google.common.primitives.Longs;
import java.net.ProtocolException;
import org.jspecify.annotations.Nullable;

/**
 * Per-{@link HttpDataSource} tracker that logs a warning or (when {@link
 * Flags#FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE} is enabled) throws a {@link
 * ProtocolException} if clean end-of-input is reached before consuming the expected response body
 * length declared by the {@code Content-Length} header.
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
  private long expectedTotalBytes;
  private long totalBytesRead;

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
    expectedTotalBytes = C.LENGTH_UNSET;
    totalBytesRead = 0;
  }

  /**
   * Records response metadata for an opened response whose body is not transparently decompressed
   * relative to {@code contentLengthHeader}.
   *
   * <p>Only the raw {@code Content-Length} header (and not {@code Content-Range}) is tracked,
   * avoiding false positives on transparently decompressed responses where the HTTP stack strips
   * {@code Content-Length} while leaving {@code Content-Range} intact.
   *
   * <p>Expected byte count is left {@link C#LENGTH_UNSET} for {@link DataSpec#HTTP_METHOD_HEAD
   * HEAD} requests, {@code 204 No Content} and {@code 205 Reset Content} responses (which cannot
   * carry a message body per RFC 9110), responses with a {@link HttpHeaders#TRANSFER_ENCODING
   * Transfer-Encoding} header (which overrides {@code Content-Length} per RFC 9112), and missing,
   * invalid, or negative {@code contentLengthHeader} or {@code bytesToSkip} values.
   *
   * @param dataSpec The {@link DataSpec} for the request.
   * @param responseCode The HTTP response status code.
   * @param contentLengthHeader The raw {@code Content-Length} response header value, or {@code
   *     null} if absent.
   * @param bytesToSkip The number of initial response bytes that will be skipped before returning
   *     data to the caller.
   * @param hasTransferEncoding Whether the response includes a {@link HttpHeaders#TRANSFER_ENCODING
   *     Transfer-Encoding} header.
   */
  public void onOpen(
      DataSpec dataSpec,
      int responseCode,
      @Nullable String contentLengthHeader,
      long bytesToSkip,
      boolean hasTransferEncoding) {
    long parsedContentLength = parseContentLength(contentLengthHeader);
    this.responseCode = responseCode;
    this.startPosition = dataSpec.position;
    this.requestedLength = dataSpec.length;
    this.contentLength = parsedContentLength;
    this.bytesToSkip = bytesToSkip;
    this.totalBytesRead = 0;
    this.expectedTotalBytes =
        computeExpectedTotalBytes(
            dataSpec, responseCode, parsedContentLength, bytesToSkip, hasTransferEncoding);
  }

  /**
   * Records bytes consumed from the response body, including initial bytes skipped while seeking to
   * {@code bytesToSkip} during {@link HttpDataSource#open}.
   *
   * @param bytesRead The number of bytes consumed. Must be non-negative.
   */
  public void onBytesRead(long bytesRead) {
    checkArgument(bytesRead >= 0);
    totalBytesRead += bytesRead;
  }

  /**
   * Checks whether end-of-input was reached before consuming the expected number of bytes declared
   * by the {@code Content-Length} header, throwing a {@link ProtocolException} when {@link
   * Flags#FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE} is enabled or logging a
   * warning otherwise.
   *
   * <p>Clears tracking state so subsequent calls for the same request are no-ops. Does nothing if
   * end-of-input occurred while skipping past {@code Content-Length}.
   *
   * @throws ProtocolException If {@link
   *     Flags#FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE} is enabled and the
   *     response ended before delivering the expected bytes declared by the {@code Content-Length}
   *     header.
   */
  public void onEndOfInput() throws ProtocolException {
    long expected = expectedTotalBytes;
    long actual = totalBytesRead;
    reset();
    if (expected == C.LENGTH_UNSET || actual >= expected) {
      return;
    }
    boolean duringSkip = actual < bytesToSkip;
    if (duringSkip && bytesToSkip > contentLength) {
      return;
    }
    String message =
        duringSkip
            ? formatMessage(/* duringSkip= */ true, bytesToSkip, actual)
            : formatMessage(
                /* duringSkip= */ false,
                /* expectedBytes= */ expected - bytesToSkip,
                /* actualBytes= */ actual - bytesToSkip);
    if (Flags.isEnabled(Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE)) {
      throw new ProtocolException(message);
    }
    Log.w(tag, message);
  }

  @VisibleForTesting
  /* package */ long getExpectedTotalBytes() {
    return expectedTotalBytes;
  }

  private String formatMessage(boolean duringSkip, long expectedBytes, long actualBytes) {
    return (duringSkip ? "Unexpected end of input during skip [" : "Unexpected end of input [")
        + "responseCode="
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
        + expectedBytes
        + (duringSkip ? ", bytesSkipped=" : ", bytesRead=")
        + actualBytes
        + "]";
  }

  private static long parseContentLength(@Nullable String contentLengthHeader) {
    if (contentLengthHeader == null) {
      return C.LENGTH_UNSET;
    }
    @Nullable Long parsed = Longs.tryParse(contentLengthHeader.trim());
    return parsed != null && parsed >= 0 ? parsed : C.LENGTH_UNSET;
  }

  private static long computeExpectedTotalBytes(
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
    if (dataSpec.length == C.LENGTH_UNSET) {
      return contentLength;
    }
    long requestedEnd =
        Util.addWithOverflowDefault(
            bytesToSkip, dataSpec.length, /* overflowResult= */ Long.MAX_VALUE);
    return min(contentLength, requestedEnd);
  }
}
