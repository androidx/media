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

import android.app.Application;
import androidx.annotation.VisibleForTesting;
import com.google.common.collect.ImmutableSet;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.List;
import org.robolectric.TestLifecycleApplication;
import org.robolectric.shadows.ShadowCloseGuard;

/**
 * {@link TestLifecycleApplication} that fails Robolectric tests leaving {@code CloseGuard}-tracked
 * resources open after teardown.
 */
public final class CloseGuardTestApplication extends Application
    implements TestLifecycleApplication {

  private static final ImmutableSet<String> KNOWN_FALSE_POSITIVE_CLASSES =
      ImmutableSet.of(
          "android.view.DisplayEventReceiver",
          "okhttp3.internal.platform.Android10Platform",
          "org.robolectric.fakes.FakeMediaProvider");

  @Override
  public void beforeTest(Method method) {}

  @Override
  public void prepareTest(Object test) {}

  @Override
  public void afterTest(Method method) {
    assertNoUnclosedResources(method.getName());
  }

  @VisibleForTesting
  /* package */ static void assertNoUnclosedResources(String testName) {
    List<Throwable> errors;
    try {
      errors = ShadowCloseGuard.getErrors();
    } catch (ConcurrentModificationException e) {
      throw new AssertionError(
          "CloseGuard set modified during teardown of "
              + testName
              + "; a background thread may still be opening or closing resources",
          e);
    }
    List<Throwable> leaks = new ArrayList<>();
    for (Throwable error : errors) {
      if (!isKnownFalsePositive(error)) {
        leaks.add(error);
      }
    }
    if (!leaks.isEmpty()) {
      AssertionError failure =
          new AssertionError(
              leaks.size()
                  + " unclosed CloseGuard resource(s) after "
                  + testName
                  + " (see cause and suppressed exceptions for allocation sites)",
              leaks.get(0));
      for (int i = 1; i < leaks.size(); i++) {
        failure.addSuppressed(leaks.get(i));
      }
      throw failure;
    }
  }

  /**
   * Returns whether {@code error} originates from a known framework or third-party false positive.
   *
   * <p>The filtered false positives are:
   *
   * <ul>
   *   <li>{@code android.view.DisplayEventReceiver}: on API 30 and below, {@code Choreographer}
   *       allocates a {@code FrameDisplayEventReceiver} with no public {@code dispose()} API, and
   *       Robolectric's {@code ShadowDisplayEventReceiver} only closes its {@code CloseGuard}
   *       during finalization.
   *   <li>{@code okhttp3.internal.platform.Android10Platform}: on API 30 and above, OkHttp 4 opens
   *       a {@code CloseGuard} solely to capture an allocation stack trace and does not close it
   *       during normal {@code Response.close()}.
   *   <li>{@code org.robolectric.fakes.FakeMediaProvider}: on API 29 and above, Robolectric's fake
   *       {@code MediaStore} provider lazily calls {@code SQLiteDatabase.create(null)} on first
   *       access and {@code ShadowContentResolver.reset()} clears providers without invoking {@code
   *       shutdown()}.
   * </ul>
   */
  @VisibleForTesting
  /* package */ static boolean isKnownFalsePositive(Throwable error) {
    return Arrays.stream(error.getStackTrace())
        .map(StackTraceElement::getClassName)
        .anyMatch(KNOWN_FALSE_POSITIVE_CLASSES::contains);
  }
}
