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
package androidx.media3.test.robolectric.config;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link CloseGuardTestApplication}. */
@RunWith(AndroidJUnit4.class)
public final class CloseGuardTestApplicationTest {

  private static final String TEST_NAME = "sampleTest";

  @Test
  public void application_configuredViaGlobalConfigProvider_isCloseGuardTestApplication() {
    Context context = ApplicationProvider.getApplicationContext();

    assertThat(context).isInstanceOf(CloseGuardTestApplication.class);
  }

  @Test
  public void assertNoUnclosedResources_noOpenCloseGuards_succeeds() {
    CloseGuardTestApplication.assertNoUnclosedResources(TEST_NAME);
  }

  @Test
  public void assertNoUnclosedResources_closedResource_succeeds() {
    try (SQLiteDatabase database = SQLiteDatabase.create(/* factory= */ null)) {
      assertThat(database.isOpen()).isTrue();
    }

    CloseGuardTestApplication.assertNoUnclosedResources(TEST_NAME);
  }

  @Test
  public void assertNoUnclosedResources_unclosedResource_throwsAssertionError() {
    try (SQLiteDatabase unused = SQLiteDatabase.create(/* factory= */ null)) {
      AssertionError error =
          assertThrows(
              AssertionError.class,
              () -> CloseGuardTestApplication.assertNoUnclosedResources(TEST_NAME));

      assertThat(error)
          .hasMessageThat()
          .contains("unclosed CloseGuard resource(s) after " + TEST_NAME);
      assertThat(error).hasCauseThat().isNotNull();
    }
  }

  @Test
  public void assertNoUnclosedResources_multipleUnclosedResources_attachesSuppressedExceptions() {
    try (SQLiteDatabase unused1 = SQLiteDatabase.create(/* factory= */ null);
        SQLiteDatabase unused2 = SQLiteDatabase.create(/* factory= */ null)) {
      AssertionError error =
          assertThrows(
              AssertionError.class,
              () -> CloseGuardTestApplication.assertNoUnclosedResources(TEST_NAME));

      assertThat(error).hasCauseThat().isNotNull();
      assertThat(error.getSuppressed()).isNotEmpty();
    }
  }

  @Test
  public void isKnownFalsePositive_displayEventReceiverFrame_returnsTrue() {
    Throwable error = new Throwable();
    error.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement(
              "android.view.DisplayEventReceiver", "<init>", "DisplayEventReceiver.java", 100)
        });

    boolean result = CloseGuardTestApplication.isKnownFalsePositive(error);

    assertThat(result).isTrue();
  }

  @Test
  public void isKnownFalsePositive_okHttpAndroid10PlatformFrame_returnsTrue() {
    Throwable error = new Throwable();
    error.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement(
              "okhttp3.internal.platform.Android10Platform",
              "getStackTraceForCloseable",
              "Android10Platform.kt",
              105)
        });

    boolean result = CloseGuardTestApplication.isKnownFalsePositive(error);

    assertThat(result).isTrue();
  }

  @Test
  public void isKnownFalsePositive_fakeMediaProviderFrame_returnsTrue() {
    Throwable error = new Throwable();
    error.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement(
              "org.robolectric.fakes.FakeMediaProvider",
              "lambda$onCreate$0",
              "FakeMediaProvider.java",
              107)
        });

    boolean result = CloseGuardTestApplication.isKnownFalsePositive(error);

    assertThat(result).isTrue();
  }

  @Test
  public void isKnownFalsePositive_media3Frame_returnsFalse() {
    Throwable error = new Throwable();
    error.setStackTrace(
        new StackTraceElement[] {
          new StackTraceElement(
              "androidx.media3.common.util.UtilTest", "testMethod", "UtilTest.java", 42)
        });

    boolean result = CloseGuardTestApplication.isKnownFalsePositive(error);

    assertThat(result).isFalse();
  }
}
