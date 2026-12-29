/*
 * Copyright 2018 The Android Open Source Project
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

import static androidx.media3.test.session.common.CommonConstants.MOCK_MEDIA3_SESSION_SERVICE;
import static androidx.media3.test.session.common.TestUtils.NO_RESPONSE_TIMEOUT_MS;
import static androidx.media3.test.session.common.TestUtils.SERVICE_CONNECTION_TIMEOUT_MS;
import static androidx.media3.test.session.common.TestUtils.TIMEOUT_MS;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import android.os.RemoteException;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import androidx.media3.common.Flags;
import androidx.media3.common.MediaItem;
import androidx.media3.session.MediaLibraryService.LibraryParams;
import androidx.media3.session.MediaLibraryService.MediaLibrarySession;
import androidx.media3.session.MediaSession.ConnectionResult;
import androidx.media3.session.MediaSession.ControllerInfo;
import androidx.media3.test.session.common.HandlerThreadTestRule;
import androidx.media3.test.session.common.MediaSessionConstants;
import androidx.media3.test.session.common.TestHandler;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.RuleChain;
import org.junit.rules.TestRule;
import org.junit.runner.RunWith;

/** Tests for {@link MediaBrowserCompat} with {@link MediaSessionService}. */
@RunWith(AndroidJUnit4.class)
@LargeTest
@SuppressWarnings("deprecation") // Tests behavior of deprecated MediaBrowserCompat
public class MediaBrowserCompatWithMediaSessionServiceTest {

  private final HandlerThreadTestRule threadTestRule =
      new HandlerThreadTestRule("MediaBrowserCompatTestWithMediaSessionService");
  private final MediaControllerTestRule controllerTestRule =
      new MediaControllerTestRule(threadTestRule);

  @Rule
  public final TestRule chain = RuleChain.outerRule(threadTestRule).around(controllerTestRule);

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  Context context;
  TestHandler handler;
  @Nullable MediaBrowserCompat browserCompat;
  @Nullable MediaController serviceStartController;
  @Nullable MediaControllerCompat controllerCompat;
  TestConnectionCallback connectionCallback;
  List<PlaybackStateCompat> reportedPlaybackStatesCompat;
  List<RemoteMediaBrowserCompat> remoteBrowsers;
  List<MediaBrowserCompat> localBrowsers;
  @Nullable CountDownLatch firstPlaybackStateCompatReported;

  @Before
  public void setUp() {
    TestServiceRegistry.getInstance().cleanUp();
    context = ApplicationProvider.getApplicationContext();
    handler = threadTestRule.getHandler();
    connectionCallback = new TestConnectionCallback();
    firstPlaybackStateCompatReported = new CountDownLatch(1);
    reportedPlaybackStatesCompat = new ArrayList<>();
    remoteBrowsers = new ArrayList<>();
    localBrowsers = new ArrayList<>();
  }

  @After
  public void cleanUp() throws Exception {
    for (RemoteMediaBrowserCompat remoteBrowser : remoteBrowsers) {
      remoteBrowser.cleanUp();
    }
    remoteBrowsers.clear();
    for (MediaBrowserCompat localBrowser : localBrowsers) {
      localBrowser.disconnect();
    }
    localBrowsers.clear();
    if (browserCompat != null) {
      browserCompat.disconnect();
      browserCompat = null;
    }
    if (serviceStartController != null) {
      handler.postAndSync(() -> serviceStartController.release());
    }
    TestServiceRegistry.getInstance().cleanUp();
  }

  ComponentName getServiceComponent() {
    return MOCK_MEDIA3_SESSION_SERVICE;
  }

  ComponentName getLocalServiceComponent() {
    return new ComponentName(context, LocalMockMediaSessionService.class);
  }

  /**
   * Starts the service by connecting a Media3 controller and passing connection hints. The service
   * can then use the connection hints to build the session for instance with specific settings.
   *
   * <p>Note that a media1 {@link MediaBrowserCompat} can't send connection hints. The root hints of
   * the legacy browser end up in the {@link MediaLibraryService.LibraryParams} passed to {@link
   * MediaLibrarySession.Callback#onGetLibraryRoot(MediaLibraryService.MediaLibrarySession,
   * MediaSession.ControllerInfo, MediaLibraryService.LibraryParams)} as they aren't available
   * earlier.
   */
  void connectForServiceStartWithConnectionHints(Bundle connectionHints) throws Exception {
    CountDownLatch latch = new CountDownLatch(/* count= */ 1);
    handler.postAndSync(() -> {
      ListenableFuture<MediaController> future =
          new MediaController.Builder(
                  ApplicationProvider.getApplicationContext(),
                  new SessionToken(
                      ApplicationProvider.getApplicationContext(), getServiceComponent()))
              .setConnectionHints(connectionHints)
              .buildAsync();
      future.addListener(
          () -> {
            try {
              if (future.isDone()) {
                latch.countDown();
              }
              serviceStartController = future.get();
            } catch (ExecutionException | InterruptedException e) {
              throw new RuntimeException(e);
            }
          },
          MoreExecutors.directExecutor());
    });
    assertThat(latch.await(SERVICE_CONNECTION_TIMEOUT_MS, MILLISECONDS)).isTrue();
  }

  void connectAndWait(Bundle rootHints) throws Exception {
    handler.postAndSync(() -> {
      // Make browser's internal handler to be initialized with test thread.
      browserCompat =
          new MediaBrowserCompat(context, getServiceComponent(), connectionCallback, rootHints);
    });
    browserCompat.connect();
    assertThat(connectionCallback.connectedLatch.await(SERVICE_CONNECTION_TIMEOUT_MS, MILLISECONDS))
        .isTrue();
  }

  @Test
  public void connect() throws Exception {
    connectAndWait(/* rootHints= */ Bundle.EMPTY);
    assertThat(connectionCallback.failedLatch.getCount()).isNotEqualTo(0);
  }

  @Test
  public void getRoot_connectionAsync() throws Exception {
    Bundle rootHints = new Bundle();
    rootHints.putLong(MediaSessionConstants.CONNECTION_HINT_KEY_ASYNC_CONNECTION_DELAY_MS, 200L);
    rootHints.putString(MediaSessionConstants.KEY_CONTROLLER, "getRoot_connectionAsync");

    connectAndWait(rootHints);

    assertThat(connectionCallback.connectedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
  }

  @Test
  public void connect_asyncRejected() throws Exception {
    Bundle rootHints = new Bundle();
    rootHints.putLong(
        MediaSessionConstants.CONNECTION_HINT_KEY_ASYNC_CONNECTION_REJECT_DELAY_MS, 100L);

    handler.postAndSync(() -> {
      browserCompat =
          new MediaBrowserCompat(context, getServiceComponent(), connectionCallback, rootHints);
    });

    browserCompat.connect();

    assertThat(connectionCallback.failedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(connectionCallback.connectedLatch.getCount()).isNotEqualTo(0);
  }

  @Ignore("Create a session service whose onConnect() returns null.")
  @Test
  public void connect_rejected() throws InterruptedException {
    assertThat(connectionCallback.failedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(connectionCallback.connectedLatch.getCount()).isNotEqualTo(0);
  }

  @Test
  public void getSessionToken() throws Exception {
    connectAndWait(/* rootHints= */ Bundle.EMPTY);
    MediaControllerCompat controller =
        new MediaControllerCompat(context, browserCompat.getSessionToken());
    assertThat(controller.getPackageName())
        .isEqualTo(browserCompat.getServiceComponent().getPackageName());
  }

  @Test
  public void disconnect_callsOnDisconnected() throws Exception {
    RecordingLegacySessionCallback callback = new RecordingLegacySessionCallback();
    TestServiceRegistry.getInstance().setSessionCallback(callback);
    // Keep a Media3 controller bound so the service is not destroyed when the browser unbinds.
    connectLocalServiceForStart();
    RemoteMediaBrowserCompat remoteBrowser = createRemoteBrowser();
    remoteBrowser.connect(/* waitForConnection= */ true);
    ControllerInfo browserController = callback.connectedControllers.get(0);

    remoteBrowser.disconnect();

    assertThat(callback.awaitDisconnected(TIMEOUT_MS)).isTrue();
    assertThat(callback.disconnectedControllers).containsExactly(browserController);
  }

  @Test
  public void disconnect_flagDisabled_doesNotCallOnDisconnected() throws Exception {
    Flags.disableFlag(Flags.FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS);
    RecordingLegacySessionCallback callback = new RecordingLegacySessionCallback();
    TestServiceRegistry.getInstance().setSessionCallback(callback);
    connectLocalServiceForStart();
    RemoteMediaBrowserCompat remoteBrowser = createRemoteBrowser();
    remoteBrowser.connect(/* waitForConnection= */ true);

    remoteBrowser.disconnect();

    assertThat(callback.awaitDisconnected(NO_RESPONSE_TIMEOUT_MS)).isFalse();
    assertThat(callback.disconnectedControllers).isEmpty();
  }

  @Test
  public void disconnect_withMultipleBrowsersInSameProcess_callsOnDisconnectedWhenLastDisconnects()
      throws Exception {
    RecordingLegacySessionCallback callback = new RecordingLegacySessionCallback();
    TestServiceRegistry.getInstance().setSessionCallback(callback);
    connectLocalServiceForStart();
    RemoteMediaBrowserCompat remoteBrowser1 = createRemoteBrowser();
    RemoteMediaBrowserCompat remoteBrowser2 = createRemoteBrowser();
    remoteBrowser1.connect(/* waitForConnection= */ true);
    remoteBrowser2.connect(/* waitForConnection= */ true);
    ControllerInfo browserController = callback.connectedControllers.get(0);

    remoteBrowser1.disconnect();
    boolean disconnectedAfterFirstDisconnect = callback.awaitDisconnected(NO_RESPONSE_TIMEOUT_MS);
    remoteBrowser2.disconnect();

    assertThat(callback.connectedControllers).hasSize(2);
    assertThat(disconnectedAfterFirstDisconnect).isFalse();
    assertThat(callback.awaitDisconnected(TIMEOUT_MS)).isTrue();
    assertThat(callback.disconnectedControllers).containsExactly(browserController);
  }

  @Test
  public void connect_afterDisconnect_callsOnConnectAndOnDisconnectedAgain() throws Exception {
    RecordingLegacySessionCallback callback = new RecordingLegacySessionCallback();
    TestServiceRegistry.getInstance().setSessionCallback(callback);
    connectLocalServiceForStart();
    RemoteMediaBrowserCompat remoteBrowser = createRemoteBrowser();
    remoteBrowser.connect(/* waitForConnection= */ true);
    remoteBrowser.disconnect();
    assertThat(callback.awaitDisconnected(TIMEOUT_MS)).isTrue();
    callback.resetDisconnectedLatch();

    remoteBrowser.connect(/* waitForConnection= */ true);
    remoteBrowser.disconnect();

    assertThat(callback.awaitDisconnected(TIMEOUT_MS)).isTrue();
    assertThat(callback.connectedControllers).hasSize(2);
    assertThat(callback.disconnectedControllers)
        .containsExactlyElementsIn(callback.connectedControllers)
        .inOrder();
  }

  MediaBrowserCompat createLocalBrowser(
      MediaBrowserCompat.ConnectionCallback connectionCallback, Bundle rootHints) throws Exception {
    MediaBrowserCompat browser =
        handler.postAndSync(() ->
            new MediaBrowserCompat(
                context, getLocalServiceComponent(), connectionCallback, rootHints));
    localBrowsers.add(browser);
    return browser;
  }

  private RemoteMediaBrowserCompat createRemoteBrowser() throws RemoteException {
    RemoteMediaBrowserCompat remoteBrowser =
        new RemoteMediaBrowserCompat(context, getLocalServiceComponent());
    remoteBrowsers.add(remoteBrowser);
    return remoteBrowser;
  }

  void connectLocalServiceForStart() throws Exception {
    CountDownLatch latch = new CountDownLatch(/* count= */ 1);
    handler.postAndSync(() -> {
      ListenableFuture<MediaController> future =
          new MediaController.Builder(
                  context, new SessionToken(context, getLocalServiceComponent()))
              .buildAsync();
      future.addListener(
          () -> {
            try {
              serviceStartController = future.get();
              latch.countDown();
            } catch (ExecutionException | InterruptedException e) {
              throw new RuntimeException(e);
            }
          },
          MoreExecutors.directExecutor());
    });
    assertThat(latch.await(SERVICE_CONNECTION_TIMEOUT_MS, MILLISECONDS)).isTrue();
  }

  class TestConnectionCallback extends MediaBrowserCompat.ConnectionCallback {
    public final CountDownLatch connectedLatch = new CountDownLatch(1);
    public final CountDownLatch suspendedLatch = new CountDownLatch(1);
    public final CountDownLatch failedLatch = new CountDownLatch(1);

    MediaControllerCompat.@Nullable Callback controllerCompatCallback;

    TestConnectionCallback() {
      super();
    }

    @Override
    public void onConnected() {
      super.onConnected();
      controllerCompat = new MediaControllerCompat(context, browserCompat.getSessionToken());
      controllerCompatCallback =
          new MediaControllerCompat.Callback() {
            @Override
            public void onPlaybackStateChanged(PlaybackStateCompat state) {
              reportedPlaybackStatesCompat.add(state);
              firstPlaybackStateCompatReported.countDown();
            }
          };
      controllerCompat.registerCallback(controllerCompatCallback);
      connectedLatch.countDown();
    }

    @Override
    public void onConnectionSuspended() {
      super.onConnectionSuspended();
      unregisterControllerCallback();
      suspendedLatch.countDown();
    }

    @Override
    public void onConnectionFailed() {
      super.onConnectionFailed();
      unregisterControllerCallback();
      failedLatch.countDown();
    }

    private void unregisterControllerCallback() {
      if (controllerCompat != null && controllerCompatCallback != null) {
        controllerCompat.unregisterCallback(controllerCompatCallback);
      }
      controllerCompatCallback = null;
    }
  }

  static class RecordingLegacySessionCallback implements MediaLibrarySession.Callback {

    final List<ControllerInfo> connectedControllers = new CopyOnWriteArrayList<>();
    final List<ControllerInfo> disconnectedControllers = new CopyOnWriteArrayList<>();
    private final AtomicReference<@Nullable MediaSession> sessionRef = new AtomicReference<>();
    private final AtomicReference<@Nullable Looper> sessionLooperRef = new AtomicReference<>();
    private final AtomicReference<CountDownLatch> disconnectedLatchRef =
        new AtomicReference<>(new CountDownLatch(1));

    @Override
    public ListenableFuture<ConnectionResult> onConnectAsync(
        MediaSession session, ControllerInfo controller) {
      sessionRef.set(session);
      sessionLooperRef.set(session.getPlayer().getApplicationLooper());
      if (controller.getControllerVersion() == ControllerInfo.LEGACY_CONTROLLER_VERSION) {
        connectedControllers.add(controller);
      }
      return MediaLibrarySession.Callback.super.onConnectAsync(session, controller);
    }

    @Override
    public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(
        MediaLibrarySession session, ControllerInfo browser, @Nullable LibraryParams params) {
      return Futures.immediateFuture(
          LibraryResult.ofItem(MockMediaLibraryService.ROOT_ITEM, /* params= */ null));
    }

    @Override
    public void onDisconnected(MediaSession session, ControllerInfo controller) {
      if (controller.getControllerVersion() == ControllerInfo.LEGACY_CONTROLLER_VERSION) {
        disconnectedControllers.add(controller);
        disconnectedLatchRef.get().countDown();
      }
    }

    boolean awaitDisconnected(long timeoutMs) throws InterruptedException {
      return disconnectedLatchRef.get().await(timeoutMs, MILLISECONDS);
    }

    void resetDisconnectedLatch() {
      disconnectedLatchRef.set(new CountDownLatch(1));
    }

    boolean isControllerConnected(ControllerInfo controller) throws Exception {
      MediaSession session = checkNotNull(sessionRef.get());
      TestHandler sessionHandler = new TestHandler(checkNotNull(sessionLooperRef.get()));
      return sessionHandler.postAndSync(
          () -> session.getConnectedControllers().contains(controller));
    }
  }
}
