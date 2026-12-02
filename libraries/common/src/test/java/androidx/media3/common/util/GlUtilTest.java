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
package androidx.media3.common.util;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.video.SyncFenceWrapper;
import androidx.media3.test.utils.FakeHardwareBufferNativeHelpers;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link GlUtil}. */
@RunWith(AndroidJUnit4.class)
public final class GlUtilTest {

  @Test
  public void createSyncFences_withoutNativeFenceSupport_returnsEmptyList() throws Exception {
    // Returns an empty list in unit tests because Robolectric's shadow EGL does not provide a
    // current display or native fence extensions. The successful creation paths on supported
    // hardware are verified in GlUtilAndroidTest and HardwareBufferJniTest.
    ImmutableList<SyncFenceWrapper> syncFences =
        GlUtil.createSyncFences(/* count= */ 1, new FakeHardwareBufferNativeHelpers());

    assertThat(syncFences).isEmpty();
  }

  @Test
  public void createSyncFences_countZero_throwsIllegalArgumentException() throws Exception {
    FakeHardwareBufferNativeHelpers nativeHelpers = new FakeHardwareBufferNativeHelpers();
    assertThrows(
        IllegalArgumentException.class,
        () -> GlUtil.createSyncFences(/* count= */ 0, nativeHelpers));
  }
}
