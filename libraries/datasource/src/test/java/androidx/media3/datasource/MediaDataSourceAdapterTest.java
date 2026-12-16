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

import android.media.MediaDataSource;
import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import java.util.function.LongSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link MediaDataSourceAdapter}. */
@RunWith(AndroidJUnit4.class)
public final class MediaDataSourceAdapterTest {

  @Test
  public void open_negativeSize_returnsLengthUnset() throws Exception {
    MediaDataSourceAdapter adapter =
        createAdapter(/* sizeSupplier= */ () -> -5, /* readAtResultForSize= */ size -> -1);

    long length = adapter.open(new DataSpec(Uri.EMPTY));

    assertThat(length).isEqualTo(C.LENGTH_UNSET);
    adapter.close();
  }

  @Test
  public void open_changingSize_callsGetSizeOnce() throws Exception {
    AtomicInteger getSizeCalls = new AtomicInteger();
    MediaDataSourceAdapter adapter =
        createAdapter(
            /* sizeSupplier= */ () -> getSizeCalls.getAndIncrement() == 0 ? 10 : -3_000_000_000L,
            /* readAtResultForSize= */ size -> -1);

    long length = adapter.open(new DataSpec(Uri.EMPTY));

    assertThat(length).isEqualTo(10);
    assertThat(getSizeCalls.get()).isEqualTo(1);
    adapter.close();
  }

  @Test
  public void read_readAtReturnsZero_returnsEndOfInput() throws Exception {
    MediaDataSourceAdapter adapter =
        createAdapter(/* sizeSupplier= */ () -> 100, /* readAtResultForSize= */ size -> 0);
    long unused = adapter.open(new DataSpec(Uri.EMPTY));

    int bytesRead = adapter.read(new byte[16], /* offset= */ 0, /* length= */ 16);

    assertThat(bytesRead).isEqualTo(C.RESULT_END_OF_INPUT);
    adapter.close();
  }

  @Test
  public void read_readAtReturnsNegativeError_throwsDataSourceException() throws Exception {
    MediaDataSourceAdapter adapter =
        createAdapter(/* sizeSupplier= */ () -> 100, /* readAtResultForSize= */ size -> -2);
    long unused = adapter.open(new DataSpec(Uri.EMPTY));

    DataSourceException exception =
        assertThrows(
            DataSourceException.class,
            () -> adapter.read(new byte[16], /* offset= */ 0, /* length= */ 16));

    assertThat(exception.reason).isEqualTo(PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
    adapter.close();
  }

  @Test
  public void read_readAtReturnsMoreThanRequested_throwsDataSourceException() throws Exception {
    MediaDataSourceAdapter adapter =
        createAdapter(/* sizeSupplier= */ () -> 10, /* readAtResultForSize= */ size -> size + 1);
    long unused = adapter.open(new DataSpec(Uri.EMPTY));

    DataSourceException exception =
        assertThrows(
            DataSourceException.class,
            () -> adapter.read(new byte[16], /* offset= */ 0, /* length= */ 16));

    assertThat(exception.reason).isEqualTo(PlaybackException.ERROR_CODE_IO_UNSPECIFIED);
    adapter.close();
  }

  private static MediaDataSourceAdapter createAdapter(
      LongSupplier sizeSupplier, IntUnaryOperator readAtResultForSize) {
    MediaDataSource mediaDataSource =
        new MediaDataSource() {
          @Override
          public int readAt(long position, byte[] buffer, int offset, int size) {
            return readAtResultForSize.applyAsInt(size);
          }

          @Override
          public long getSize() {
            return sizeSupplier.getAsLong();
          }

          @Override
          public void close() {}
        };
    return new MediaDataSourceAdapter(mediaDataSource, /* isNetwork= */ false);
  }
}
