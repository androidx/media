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

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import androidx.media3.common.C;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.io.Files;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

/** Unit tests for {@link FileDescriptorDataSource}. */
@RunWith(AndroidJUnit4.class)
public final class FileDescriptorDataSourceTest {

  private static final byte[] DATA = TestUtil.buildTestData(20);
  @Rule public final TemporaryFolder tempFolder = new TemporaryFolder();

  private static final String ASSET_PATH = "media/mp3/1024_incrementing_bytes.mp3";

  @Test
  public void testReadViaFileDescriptor() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ 0, DATA.length);

      TestUtil.assertDataSourceContent(
          dataSource, new DataSpec(Uri.EMPTY), DATA, /* expectKnownLength= */ true);
    }
  }

  @Test
  public void testReadViaFileDescriptorWithUnsetLength() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ 0, C.LENGTH_UNSET);

      TestUtil.assertDataSourceContent(
          dataSource, new DataSpec(Uri.EMPTY), DATA, /* expectKnownLength= */ true);
    }
  }

  @Test
  public void testReadViaFileDescriptorWithOffset() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ 0, DATA.length);
      DataSpec dataSpec = new DataSpec(Uri.EMPTY, /* position= */ 10, C.LENGTH_UNSET);
      byte[] expectedData = Arrays.copyOfRange(DATA, /* position= */ 10, DATA.length);

      TestUtil.assertDataSourceContent(
          dataSource, dataSpec, expectedData, /* expectKnownLength= */ true);
    }
  }

  @Test
  public void testReadViaAssetFileDescriptor() throws Exception {
    try (AssetFileDescriptor afd =
        ApplicationProvider.getApplicationContext().getAssets().openFd(ASSET_PATH)) {
      DataSource dataSource =
          new FileDescriptorDataSource(
              afd.getFileDescriptor(), afd.getStartOffset(), afd.getDeclaredLength());
      byte[] expectedData =
          TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), ASSET_PATH);

      TestUtil.assertDataSourceContent(
          dataSource, new DataSpec(Uri.EMPTY), expectedData, /* expectKnownLength= */ true);
    }
  }

  @Test
  public void testReadViaAssetFileDescriptorWithOffset() throws Exception {
    try (AssetFileDescriptor afd =
        ApplicationProvider.getApplicationContext().getAssets().openFd(ASSET_PATH)) {
      DataSource dataSource =
          new FileDescriptorDataSource(
              afd.getFileDescriptor(), afd.getStartOffset(), afd.getDeclaredLength());
      DataSpec dataSpec = new DataSpec(Uri.EMPTY, /* position= */ 100, C.LENGTH_UNSET);
      byte[] data = TestUtil.getByteArray(ApplicationProvider.getApplicationContext(), ASSET_PATH);
      byte[] expectedData = Arrays.copyOfRange(data, /* position= */ 100, data.length);

      TestUtil.assertDataSourceContent(
          dataSource, dataSpec, expectedData, /* expectKnownLength= */ true);
    }
  }

  @Test
  public void read_interleavedSameFileDescriptor_readsIndependently() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    byte[] buffer1 = new byte[DATA.length];
    byte[] buffer2 = new byte[DATA.length - 5];
    long fdPositionAfterReads;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      FileDescriptor fd = inputStream.getFD();
      Os.lseek(fd, /* offset= */ 7, OsConstants.SEEK_SET);
      DataSource dataSource1 = new FileDescriptorDataSource(fd, /* offset= */ 0, C.LENGTH_UNSET);
      DataSource dataSource2 = new FileDescriptorDataSource(fd, /* offset= */ 5, C.LENGTH_UNSET);
      try {
        dataSource1.open(new DataSpec(Uri.EMPTY));
        dataSource2.open(new DataSpec(Uri.EMPTY));
        readInterleaved(dataSource1, buffer1, dataSource2, buffer2, /* chunkSize= */ 3);
      } finally {
        dataSource1.close();
        dataSource2.close();
      }
      fdPositionAfterReads = Os.lseek(fd, /* offset= */ 0, OsConstants.SEEK_CUR);
    }

    assertThat(buffer1).isEqualTo(DATA);
    assertThat(buffer2).isEqualTo(Arrays.copyOfRange(DATA, /* from= */ 5, DATA.length));
    assertThat(fdPositionAfterReads).isEqualTo(7);
  }

  @Test
  public void read_interleavedDuplicatedFileDescriptors_readsIndependently() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    FileDescriptor dup1;
    FileDescriptor dup2;
    try (FileInputStream inputStream = new FileInputStream(file)) {
      FileDescriptor fd = inputStream.getFD();
      dup1 = Os.dup(fd);
      dup2 = Os.dup(fd);
    }
    byte[] buffer1 = new byte[DATA.length];
    byte[] buffer2 = new byte[DATA.length - 10];

    try {
      DataSource dataSource1 = new FileDescriptorDataSource(dup1, /* offset= */ 0, C.LENGTH_UNSET);
      DataSource dataSource2 = new FileDescriptorDataSource(dup2, /* offset= */ 0, C.LENGTH_UNSET);
      try {
        dataSource1.open(new DataSpec(Uri.EMPTY));
        dataSource2.open(new DataSpec(Uri.EMPTY, /* position= */ 10, C.LENGTH_UNSET));
        readInterleaved(dataSource1, buffer1, dataSource2, buffer2, /* chunkSize= */ 4);
      } finally {
        dataSource1.close();
        dataSource2.close();
      }
    } finally {
      Os.close(dup1);
      Os.close(dup2);
    }

    assertThat(buffer1).isEqualTo(DATA);
    assertThat(buffer2).isEqualTo(Arrays.copyOfRange(DATA, /* from= */ 10, DATA.length));
  }

  @Test
  public void open_nonSeekableFileDescriptor_throwsDataSourceException() throws Exception {
    FileDescriptor[] pipe = Os.pipe();
    DataSource dataSource =
        new FileDescriptorDataSource(pipe[0], /* offset= */ 0, /* length= */ 10);
    DataSourceException exception;

    try {
      exception =
          assertThrows(DataSourceException.class, () -> dataSource.open(new DataSpec(Uri.EMPTY)));
    } finally {
      dataSource.close();
      Os.close(pipe[0]);
      Os.close(pipe[1]);
    }

    assertThat(exception).hasCauseThat().isInstanceOf(ErrnoException.class);
    assertThat(((ErrnoException) exception.getCause()).errno).isEqualTo(OsConstants.ESPIPE);
  }

  @Test
  public void open_closedFileDescriptor_throwsDataSourceException() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    FileDescriptor closedFd;
    try (FileInputStream inputStream = new FileInputStream(file)) {
      closedFd = inputStream.getFD();
    }
    DataSource dataSource = new FileDescriptorDataSource(closedFd, /* offset= */ 0, DATA.length);

    DataSourceException exception =
        assertThrows(DataSourceException.class, () -> dataSource.open(new DataSpec(Uri.EMPTY)));
    dataSource.close();

    assertThat(exception).hasCauseThat().isInstanceOf(ErrnoException.class);
    assertThat(((ErrnoException) exception.getCause()).errno).isEqualTo(OsConstants.EBADF);
  }

  @Test
  public void open_lengthExceedingFileSize_clampsToFileSize() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    long openResult;
    byte[] result;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(
              inputStream.getFD(), /* offset= */ 0, /* length= */ Long.MAX_VALUE);
      try {
        openResult = dataSource.open(new DataSpec(Uri.EMPTY));
        result = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }
    }

    assertThat(openResult).isEqualTo(DATA.length);
    assertThat(result).isEqualTo(DATA);
  }

  @Test
  public void open_offsetWithOversizedLength_clampsToRemainingSize() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    long openResult;
    byte[] result;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(
              inputStream.getFD(), /* offset= */ 5, /* length= */ Long.MAX_VALUE);
      try {
        openResult = dataSource.open(new DataSpec(Uri.EMPTY, /* position= */ 3, C.LENGTH_UNSET));
        result = DataSourceUtil.readToEnd(dataSource);
      } finally {
        dataSource.close();
      }
    }

    assertThat(openResult).isEqualTo(DATA.length - 8);
    assertThat(result).isEqualTo(Arrays.copyOfRange(DATA, /* from= */ 8, DATA.length));
  }

  @Test
  public void open_positionBeyondFileSizeWithOversizedLength_throwsOutOfRange() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    DataSourceException exception;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(
              inputStream.getFD(), /* offset= */ 5, /* length= */ Long.MAX_VALUE);
      DataSpec dataSpec =
          new DataSpec(Uri.EMPTY, /* position= */ DATA.length - 5 + 1, C.LENGTH_UNSET);
      try {
        exception = assertThrows(DataSourceException.class, () -> dataSource.open(dataSpec));
      } finally {
        dataSource.close();
      }
    }

    assertThat(DataSourceException.isCausedByPositionOutOfRange(exception)).isTrue();
  }

  @Test
  public void open_offsetBeyondFileSizeWithOversizedLength_throwsOutOfRange() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    DataSourceException exception;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(
              inputStream.getFD(), /* offset= */ DATA.length + 1, /* length= */ Long.MAX_VALUE);
      try {
        exception =
            assertThrows(DataSourceException.class, () -> dataSource.open(new DataSpec(Uri.EMPTY)));
      } finally {
        dataSource.close();
      }
    }

    assertThat(DataSourceException.isCausedByPositionOutOfRange(exception)).isTrue();
  }

  @Test
  public void read_emptyFileWithUnsetLength_returnsEndOfInput() throws Exception {
    File file = tempFolder.newFile();
    long openResult;
    int readResult;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ 0, C.LENGTH_UNSET);
      try {
        openResult = dataSource.open(new DataSpec(Uri.EMPTY));
        readResult = dataSource.read(new byte[10], /* offset= */ 0, /* length= */ 10);
      } finally {
        dataSource.close();
      }
    }

    assertThat(openResult).isEqualTo(C.LENGTH_UNSET);
    assertThat(readResult).isEqualTo(C.RESULT_END_OF_INPUT);
  }

  @Test
  public void read_invalidBufferBounds_throwsArrayIndexOutOfBoundsException() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    byte[] buffer = new byte[10];

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ 0, C.LENGTH_UNSET);
      try {
        dataSource.open(new DataSpec(Uri.EMPTY));
        assertThrows(
            ArrayIndexOutOfBoundsException.class,
            () -> dataSource.read(buffer, /* offset= */ -1, /* length= */ 1));
        assertThrows(
            ArrayIndexOutOfBoundsException.class,
            () -> dataSource.read(buffer, /* offset= */ 0, /* length= */ -1));
        assertThrows(
            ArrayIndexOutOfBoundsException.class,
            () -> dataSource.read(buffer, /* offset= */ 8, /* length= */ 5));
        assertThrows(
            ArrayIndexOutOfBoundsException.class,
            () -> dataSource.read(buffer, /* offset= */ Integer.MAX_VALUE, /* length= */ 1));
      } finally {
        dataSource.close();
      }
    }
  }

  @Test
  public void read_beforeOpenOrAfterClose_throwsIllegalStateException() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    byte[] buffer = new byte[4];

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ 0, DATA.length);
      assertThrows(
          IllegalStateException.class,
          () -> dataSource.read(buffer, /* offset= */ 0, /* length= */ 1));
      dataSource.open(new DataSpec(Uri.EMPTY));
      assertThat(dataSource.read(buffer, /* offset= */ 0, /* length= */ 1)).isEqualTo(1);
      dataSource.close();
      assertThrows(
          IllegalStateException.class,
          () -> dataSource.read(buffer, /* offset= */ 0, /* length= */ 1));
    }
  }

  @Test
  public void open_negativeOffset_throwsDataSourceException() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    DataSourceException exception;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ -1, DATA.length);
      try {
        exception =
            assertThrows(DataSourceException.class, () -> dataSource.open(new DataSpec(Uri.EMPTY)));
      } finally {
        dataSource.close();
      }
    }

    assertThat(exception).hasCauseThat().isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  public void open_positionPlusOffsetOverflow_throwsPositionOutOfRange() throws Exception {
    File file = tempFolder.newFile();
    Files.write(DATA, file);
    DataSourceException exception;

    try (FileInputStream inputStream = new FileInputStream(file)) {
      DataSource dataSource =
          new FileDescriptorDataSource(inputStream.getFD(), /* offset= */ 10, C.LENGTH_UNSET);
      DataSpec dataSpec = new DataSpec(Uri.EMPTY, /* position= */ Long.MAX_VALUE, C.LENGTH_UNSET);
      try {
        exception = assertThrows(DataSourceException.class, () -> dataSource.open(dataSpec));
      } finally {
        dataSource.close();
      }
    }

    assertThat(DataSourceException.isCausedByPositionOutOfRange(exception)).isTrue();
  }

  private static void readInterleaved(
      DataSource dataSource1, byte[] buffer1, DataSource dataSource2, byte[] buffer2, int chunkSize)
      throws Exception {
    int offset1 = 0;
    int offset2 = 0;
    boolean done1 = false;
    boolean done2 = false;
    byte[] scratch = new byte[1];
    while (!done1 || !done2) {
      if (!done1) {
        if (offset1 == buffer1.length) {
          assertThat(dataSource1.read(scratch, /* offset= */ 0, /* length= */ 1))
              .isEqualTo(C.RESULT_END_OF_INPUT);
          done1 = true;
        } else {
          int bytesToRead = Math.min(chunkSize, buffer1.length - offset1);
          int bytesRead = dataSource1.read(buffer1, offset1, bytesToRead);
          assertThat(bytesRead).isGreaterThan(0);
          offset1 += bytesRead;
        }
      }
      if (!done2) {
        if (offset2 == buffer2.length) {
          assertThat(dataSource2.read(scratch, /* offset= */ 0, /* length= */ 1))
              .isEqualTo(C.RESULT_END_OF_INPUT);
          done2 = true;
        } else {
          int bytesToRead = Math.min(chunkSize, buffer2.length - offset2);
          int bytesRead = dataSource2.read(buffer2, offset2, bytesToRead);
          assertThat(bytesRead).isGreaterThan(0);
          offset2 += bytesRead;
        }
      }
    }
    assertThat(offset1).isEqualTo(buffer1.length);
    assertThat(offset2).isEqualTo(buffer2.length);
  }
}
