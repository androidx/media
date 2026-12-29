/*
 * Copyright (C) 2026 The Android Open Source Project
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
package androidx.media3.exoplayer.ima;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import org.jspecify.annotations.Nullable;

/**
 * Invokes a callback when focus enters an ad {@link ViewGroup} from outside, scoped to window
 * attachment while registered.
 */
/* package */ final class AdViewFocusListener
    implements View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalFocusChangeListener {

  private @Nullable ViewGroup adViewGroup;
  private @Nullable Runnable onFocusEntered;
  private boolean isRegistered;
  private @Nullable ViewTreeObserver viewTreeObserver;

  public AdViewFocusListener(ViewGroup adViewGroup, Runnable onFocusEntered) {
    this.adViewGroup = adViewGroup;
    this.onFocusEntered = onFocusEntered;
  }

  /** Starts observing focus entry while the ad view group is attached to a window. */
  public void register() {
    @Nullable ViewGroup adViewGroup = this.adViewGroup;
    if (isRegistered || adViewGroup == null) {
      return;
    }
    isRegistered = true;
    adViewGroup.addOnAttachStateChangeListener(this);
    if (adViewGroup.isAttachedToWindow()) {
      registerGlobalFocusChangeListener(adViewGroup);
    }
  }

  /** Stops observing focus entry until {@link #register()} is called again. */
  public void unregister() {
    if (!isRegistered) {
      return;
    }
    isRegistered = false;
    @Nullable ViewGroup adViewGroup = this.adViewGroup;
    if (adViewGroup != null) {
      adViewGroup.removeOnAttachStateChangeListener(this);
    }
    unregisterGlobalFocusChangeListener(adViewGroup);
  }

  /** Unregisters listeners and clears references to the ad view group and callback. */
  public void release() {
    unregister();
    adViewGroup = null;
    onFocusEntered = null;
  }

  @Override
  public void onViewAttachedToWindow(View view) {
    if (isRegistered) {
      registerGlobalFocusChangeListener(view);
    }
  }

  @Override
  public void onViewDetachedFromWindow(View view) {
    unregisterGlobalFocusChangeListener(view);
  }

  @Override
  public void onGlobalFocusChanged(@Nullable View oldFocus, @Nullable View newFocus) {
    @Nullable ViewGroup adViewGroup = this.adViewGroup;
    @Nullable Runnable onFocusEntered = this.onFocusEntered;
    if (adViewGroup == null || onFocusEntered == null || newFocus == null) {
      return;
    }
    if (containsView(adViewGroup, newFocus)
        && (oldFocus == null || !containsView(adViewGroup, oldFocus))) {
      onFocusEntered.run();
    }
  }

  private void registerGlobalFocusChangeListener(View view) {
    ViewTreeObserver currentObserver = view.getViewTreeObserver();
    if (currentObserver.equals(viewTreeObserver) && currentObserver.isAlive()) {
      return;
    }
    unregisterGlobalFocusChangeListener(view);
    if (currentObserver.isAlive()) {
      currentObserver.addOnGlobalFocusChangeListener(this);
      viewTreeObserver = currentObserver;
    }
  }

  private void unregisterGlobalFocusChangeListener(@Nullable View view) {
    if (viewTreeObserver != null) {
      if (viewTreeObserver.isAlive()) {
        viewTreeObserver.removeOnGlobalFocusChangeListener(this);
      } else if (view != null) {
        ViewTreeObserver currentObserver = view.getViewTreeObserver();
        if (currentObserver.isAlive()) {
          currentObserver.removeOnGlobalFocusChangeListener(this);
        }
      }
      viewTreeObserver = null;
    }
  }

  private static boolean containsView(ViewGroup ancestor, View view) {
    if (ancestor.equals(view)) {
      return true;
    }
    @Nullable ViewParent parent = view.getParent();
    while (parent != null) {
      if (ancestor.equals(parent)) {
        return true;
      }
      parent = parent.getParent();
    }
    return false;
  }
}
