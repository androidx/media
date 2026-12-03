/*
 * Copyright 2024 The Android Open Source Project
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

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static java.lang.Math.min;

import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.UnstableApi;
import java.io.FileDescriptor;
import java.io.InterruptedIOException;
import org.jspecify.annotations.Nullable;

/**
 * A {@link DataSource} for reading from a {@link FileDescriptor}.
 *
 * <p>The provided file descriptor must be seekable. Reads are performed using positional I/O
 * ({@link Os#pread}) without modifying the file descriptor's offset, so multiple instances can
 * safely read from the same or duplicated file descriptors concurrently.
 *
 * <p>Unlike typical {@link DataSource} instances, each instance of this class can only read from a
 * single {@link FileDescriptor}. Additionally, the {@link DataSpec#uri} passed to {@link
 * #open(DataSpec)} is not actually used for reading data. Instead, the underlying {@link
 * FileDescriptor} is used for all read operations.
 */
@UnstableApi
public class FileDescriptorDataSource extends BaseDataSource {

  private final FileDescriptor fileDescriptor;
  private final long offset;
  private final long length;

  private @Nullable Uri uri;
  private long currentPosition;
  private long bytesRemaining;
  private boolean opened;

  /**
   * Creates a new instance.
   *
   * @param fileDescriptor The file descriptor from which to read.
   * @param offset The start offset of data to read.
   * @param length The length of data to read, or {@link C#LENGTH_UNSET} if not known.
   */
  public FileDescriptorDataSource(FileDescriptor fileDescriptor, long offset, long length) {
    super(/* isNetwork= */ false);
    this.fileDescriptor = checkNotNull(fileDescriptor);
    this.offset = offset;
    this.length = length;
  }

  @Override
  public long open(DataSpec dataSpec) throws DataSourceException {
    uri = dataSpec.uri;
    transferInitializing(dataSpec);

    if (offset < 0) {
      throw new DataSourceException(
          new IllegalArgumentException("offset must be non-negative: " + offset),
          PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
    }
    if ((length != C.LENGTH_UNSET && dataSpec.position > length)
        || dataSpec.position > Long.MAX_VALUE - offset) {
      throw new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
    }

    try {
      // Validate that the file descriptor is open and seekable without changing its file offset.
      Os.lseek(fileDescriptor, /* offset= */ 0, OsConstants.SEEK_CUR);

      long position = offset + dataSpec.position;
      long remaining;
      if (length == C.LENGTH_UNSET) {
        // The asset must extend to the end of the file. Resolve the length with Os.fstat().
        long fileSize = Os.fstat(fileDescriptor).st_size;
        if (fileSize == 0) {
          remaining = C.LENGTH_UNSET;
        } else {
          remaining = fileSize - position;
          if (remaining < 0) {
            throw new DataSourceException(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
          }
        }
      } else {
        remaining = length - dataSpec.position;
      }

      currentPosition = position;
      bytesRemaining = remaining;
    } catch (ErrnoException e) {
      throw new DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
    }

    if (dataSpec.length != C.LENGTH_UNSET) {
      bytesRemaining =
          bytesRemaining == C.LENGTH_UNSET ? dataSpec.length : min(bytesRemaining, dataSpec.length);
    }

    opened = true;
    transferStarted(dataSpec);
    return dataSpec.length != C.LENGTH_UNSET ? dataSpec.length : bytesRemaining;
  }

  @Override
  public int read(byte[] buffer, int offset, int length) throws DataSourceException {
    checkState(opened);
    checkNotNull(buffer);
    if (length == 0) {
      return 0;
    } else if (bytesRemaining == 0) {
      return C.RESULT_END_OF_INPUT;
    }

    int bytesToRead = bytesRemaining == C.LENGTH_UNSET ? length : (int) min(bytesRemaining, length);
    if (offset < 0 || bytesToRead < 0 || offset > buffer.length - bytesToRead) {
      throw new ArrayIndexOutOfBoundsException(
          "offset=" + offset + ", length=" + bytesToRead + ", buffer.length=" + buffer.length);
    }

    int bytesRead;
    try {
      bytesRead = Os.pread(fileDescriptor, buffer, offset, bytesToRead, currentPosition);
    } catch (ErrnoException | InterruptedIOException e) {
      throw new DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
    }
    if (bytesRead <= 0) {
      return C.RESULT_END_OF_INPUT;
    }
    currentPosition += bytesRead;
    if (bytesRemaining != C.LENGTH_UNSET) {
      bytesRemaining -= bytesRead;
    }
    bytesTransferred(bytesRead);
    return bytesRead;
  }

  @Override
  public @Nullable Uri getUri() {
    return uri;
  }

  @Override
  public void close() throws DataSourceException {
    uri = null;
    currentPosition = 0;
    bytesRemaining = 0;
    if (opened) {
      opened = false;
      transferEnded();
    }
  }
}
