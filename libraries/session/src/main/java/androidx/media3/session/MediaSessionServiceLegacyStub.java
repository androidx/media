/*
 * Copyright 2019 The Android Open Source Project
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
package androidx.media3.session;

import static androidx.media3.common.util.Util.postOrRun;
import static androidx.media3.session.LegacyConversions.extractMaxCommandsForMediaItemFromRootHints;

import android.os.Bundle;
import androidx.media3.common.Flags;
import androidx.media3.common.util.ConditionVariable;
import androidx.media3.common.util.Log;
import androidx.media3.session.MediaSession.ControllerInfo;
import androidx.media3.session.legacy.MediaBrowserCompat.MediaItem;
import androidx.media3.session.legacy.MediaBrowserServiceCompat;
import androidx.media3.session.legacy.MediaSessionCompat;
import androidx.media3.session.legacy.MediaSessionManager;
import androidx.media3.session.legacy.MediaSessionManager.RemoteUserInfo;
import com.google.common.collect.HashMultiset;
import com.google.common.collect.Multiset;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/**
 * Implementation of {@link MediaBrowserServiceCompat} for interoperability between {@link
 * MediaLibraryService} and {@code android.support.v4.media.MediaBrowserCompat}.
 */
/* package */ class MediaSessionServiceLegacyStub extends MediaBrowserServiceCompat {

  // Connection handling: All legacy browsers with an equal RemoteUserInfo (for example all browsers
  // of a client process) share a single controller in the ConnectedControllersManager. The
  // controller must be kept as long as at least one of these browsers is live, so the accepted
  // connections are counted per RemoteUserInfo:
  //
  // - The count is incremented for each onGetRoot() call that ends accepted.
  // - The count is decremented for each removed compat connection (see onConnectionRemoved()), and
  //   when the connection is rejected after having been counted (see removeAcceptedConnection()).
  // - The controller is removed, and MediaSession.Callback.onDisconnected called, when the count
  //   reaches zero.
  //
  // Only a MediaBrowserCompat that registered its callback messenger reports that it disconnected
  // or died. An accepted connection that never reports its removal is counted until release():
  //
  // - A platform android.media.browse.MediaBrowser never registers a callback messenger. The
  //   controller of its RemoteUserInfo is kept, as there is no signal that it disconnected.
  // - A MediaBrowserCompat that is accepted in onGetRoot() but goes away before it registers its
  //   callback messenger (for example because the client disconnects or dies in between) is never
  //   removed either. This is indistinguishable from a browser that is about to register, so the
  //   controller is kept and onDisconnected isn't called for its RemoteUserInfo, rather than
  //   removing the controller that a live browser may still use.

  private static final String TAG = "MSSLegacyStub";

  private final MediaSessionManager manager;
  private final MediaSessionImpl sessionImpl;
  private final ConnectedControllersManager<RemoteUserInfo> connectedControllersManager;

  /**
   * The accepted connections per {@link RemoteUserInfo} that haven't been removed yet. Uses the
   * same key equality as the {@link ConnectedControllersManager}. Must only be accessed on the
   * application handler.
   */
  private final Multiset<RemoteUserInfo> acceptedConnections;

  /** Creates a new instance. Caller must call {@link #initialize} to the instance. */
  public MediaSessionServiceLegacyStub(MediaSessionImpl sessionImpl) {
    super();
    manager = MediaSessionManager.getSessionManager(sessionImpl.getContext());
    this.sessionImpl = sessionImpl;
    connectedControllersManager = new ConnectedControllersManager<>(sessionImpl);
    acceptedConnections = HashMultiset.create();
  }

  private void postOrRunOnApplicationHandler(Runnable runnable) {
    postOrRun(sessionImpl.getApplicationHandler(), runnable);
  }

  public void initialize(MediaSessionCompat.Token token) {
    attachToBaseContext(sessionImpl.getContext());
    onCreate();
    setSessionToken(token);
  }

  @Override
  public @Nullable BrowserRoot onGetRoot(
      @Nullable String clientPackageName, int clientUid, @Nullable Bundle rootHints) {
    RemoteUserInfo info = getCurrentBrowserInfo();
    MediaSession.ControllerInfo controller =
        createControllerInfo(info, rootHints != null ? rootHints : Bundle.EMPTY);

    AtomicReference<MediaSession.ConnectionResult> resultReference = new AtomicReference<>();
    ConditionVariable haveResult = new ConditionVariable();
    postOrRunOnApplicationHandler(() -> {
      ListenableFuture<MediaSession.ConnectionResult> connectionResultFuture =
          sessionImpl.onConnectOnHandler(controller);
      Futures.addCallback(
          connectionResultFuture,
          new FutureCallback<MediaSession.ConnectionResult>() {
            @Override
            public void onSuccess(MediaSession.ConnectionResult result) {
              // Running on arbitrary future callback.
              resultReference.set(result);
              haveResult.open();
            }

            @Override
            public void onFailure(Throwable t) {
              // Running on arbitrary future callback.
              // Should not happen, onConnect should at least return a rejected result.
              resultReference.set(MediaSession.ConnectionResult.reject());
              haveResult.open();
            }
          },
          MoreExecutors.directExecutor());
    });
    try {
      haveResult.block();
    } catch (InterruptedException e) {
      Log.e(TAG, "Couldn't get a result from onConnect", e);
      return null;
    }
    MediaSession.ConnectionResult result = resultReference.get();
    if (result == null || !result.isAccepted) {
      return null;
    }
    postOrRunOnApplicationHandler(() -> {
      if (sessionImpl.isReleased()) {
        return;
      }
      connectedControllersManager.addController(
          info, controller, result.availableSessionCommands, result.availablePlayerCommands);
      acceptedConnections.add(info);
    });
    // No library root, but keep browser compat connected to allow getting session.
    return MediaUtils.defaultBrowserRoot;
  }

  @Override
  public void onLoadChildren(@Nullable String parentId, Result<List<MediaItem>> result) {
    result.sendResult(/* result= */ null);
  }

  @Override
  public void onConnectionRemoved(RemoteUserInfo browserInfo) {
    removeAcceptedConnection(browserInfo);
  }

  /**
   * Removes a connection that was accepted in {@link #onGetRoot}, and removes the controller if
   * this was the last accepted connection for the given {@link RemoteUserInfo}.
   *
   * <p>This method may be called from any thread.
   *
   * @param browserInfo The {@link RemoteUserInfo} of the connection.
   */
  /* package */ final void removeAcceptedConnection(RemoteUserInfo browserInfo) {
    if (!Flags.isEnabled(Flags.FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS)) {
      // Keep the controller until the session is released.
      return;
    }
    postOrRunOnApplicationHandler(() -> {
      if (sessionImpl.isReleased()) {
        return;
      }
      if (acceptedConnections.remove(browserInfo, /* occurrences= */ 1) == 1) {
        connectedControllersManager.removeController(browserInfo);
      }
    });
  }

  public void release() {
    connectedControllersManager.release();
    for (ControllerInfo controller : connectedControllersManager.getConnectedControllers()) {
      connectedControllersManager.removeController(controller);
    }
    onDestroy();
  }

  public ControllerInfo createControllerInfo(RemoteUserInfo info, Bundle rootHints) {
    return new ControllerInfo(
        info,
        ControllerInfo.LEGACY_CONTROLLER_VERSION,
        ControllerInfo.LEGACY_CONTROLLER_INTERFACE_VERSION,
        manager.isTrustedForMediaControl(info, /* isPackageNameVerified= */ true),
        /* cb= */ null,
        /* connectionHints= */ rootHints,
        extractMaxCommandsForMediaItemFromRootHints(rootHints),
        /* isPackageNameVerified= */ true);
  }

  public final MediaSessionManager getMediaSessionManager() {
    return manager;
  }

  public final ConnectedControllersManager<RemoteUserInfo> getConnectedControllersManager() {
    return connectedControllersManager;
  }
}
