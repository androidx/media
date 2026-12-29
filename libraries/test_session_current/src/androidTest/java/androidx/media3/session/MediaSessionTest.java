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

import static android.view.KeyEvent.KEYCODE_HEADSETHOOK;
import static android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
import static android.view.KeyEvent.KEYCODE_MEDIA_NEXT;
import static android.view.KeyEvent.KEYCODE_MEDIA_PAUSE;
import static android.view.KeyEvent.KEYCODE_MEDIA_PLAY;
import static android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
import static android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS;
import static android.view.KeyEvent.KEYCODE_MEDIA_REWIND;
import static android.view.KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD;
import static android.view.KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD;
import static android.view.KeyEvent.KEYCODE_MEDIA_STOP;
import static androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK;
import static androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED;
import static androidx.media3.common.Player.STATE_IDLE;
import static androidx.media3.common.Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED;
import static androidx.media3.test.session.common.TestUtils.LONG_TIMEOUT_MS;
import static androidx.media3.test.session.common.TestUtils.TIMEOUT_MS;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static com.google.common.util.concurrent.Futures.immediateFuture;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.Assert.assertThrows;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;
import androidx.media.MediaSessionManager;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaLibraryInfo;
import androidx.media3.common.Player;
import androidx.media3.common.Player.PositionInfo;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.Log;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.SilenceMediaSource;
import androidx.media3.session.MediaSession.ControllerInfo;
import androidx.media3.test.session.common.HandlerThreadTestRule;
import androidx.media3.test.session.common.MainLooperTestRule;
import androidx.media3.test.session.common.TestHandler;
import androidx.media3.test.utils.FakeTimeline;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Tests for {@link MediaSession}. */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class MediaSessionTest {

  private static final String TAG = "MediaSessionTest";

  @ClassRule public static MainLooperTestRule mainLooperTestRule = new MainLooperTestRule();

  @Rule public final HandlerThreadTestRule threadTestRule = new HandlerThreadTestRule(TAG);

  @Rule public final RemoteControllerTestRule controllerTestRule = new RemoteControllerTestRule();

  @Rule public final MediaSessionTestRule sessionTestRule = new MediaSessionTestRule();

  private Context context;
  private TestHandler handler;
  private MediaSession session;
  private MediaController controller;
  private @Nullable MediaController notificationController;
  private MockPlayer player;

  @Before
  public void setUp() throws Exception {
    context = ApplicationProvider.getApplicationContext();
    handler = threadTestRule.getHandler();
    player = new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build();
    session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setId(TAG)
                .setCallback(
                    new MediaSession.Callback() {
                      @Override
                      public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                          MediaSession session, ControllerInfo controller) {
                        if (TextUtils.equals(
                            context.getPackageName(), controller.getPackageName())) {
                          return MediaSession.Callback.super.onConnectAsync(session, controller);
                        }
                        return immediateFuture(MediaSession.ConnectionResult.reject());
                      }
                    })
                .build());

    controller =
        new MediaController.Builder(context, session.getToken())
            .setListener(new MediaController.Listener() {})
            .setApplicationLooper(threadTestRule.getHandler().getLooper())
            .buildAsync()
            .get(TIMEOUT_MS, MILLISECONDS);
  }

  @After
  public void tearDown() throws Exception {
    if (notificationController != null) {
      threadTestRule.getHandler().postAndSync(() -> notificationController.release());
      notificationController = null;
    }
    if ((controller != null)) {
      threadTestRule.getHandler().postAndSync(() -> controller.release());
    }
    if (session != null) {
      session.release();
    }
  }

  @SuppressLint("MissingPermission") // Testing without the required permission as this does not
  // create a MediaSession.
  @Test
  public void builder() {
    MediaSession.Builder builder;
    try {
      builder = new MediaSession.Builder(context, null);
      assertWithMessage("null player shouldn't be allowed").fail();
    } catch (NullPointerException e) {
      // expected. pass-through
    }
    try {
      builder = new MediaSession.Builder(context, controller);
      assertWithMessage("MediaController shouldn't be allowed").fail();
    } catch (IllegalArgumentException e) {
      // expected. pass-through
    }
    try {
      builder = new MediaSession.Builder(context, player);
      builder.setId(null);
      assertWithMessage("null id shouldn't be allowed").fail();
    } catch (NullPointerException e) {
      // expected. pass-through
    }
    try {
      builder = new MediaSession.Builder(context, player);
      builder.setExtras(null);
      assertWithMessage("null extras shouldn't be allowed").fail();
    } catch (NullPointerException e) {
      // expected. pass-through
    }

    // Empty string as ID is allowed.
    sessionTestRule.ensureReleaseAfterTest(
        new MediaSession.Builder(context, player).setId("").build());
  }

  @Test
  public void builderSetSessionActivity_activityIntent_accepted() throws Exception {
    PendingIntent pendingIntent =
        PendingIntent.getActivity(
            ApplicationProvider.getApplicationContext(),
            /* requestCode= */ 0,
            new Intent("action"),
            PendingIntent.FLAG_IMMUTABLE);

    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(
                    getApplicationContext(),
                    new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build())
                .setId("sessionActivity")
                .setSessionActivity(pendingIntent)
                .build());

    assertThat(handler.postAndSync(session::getSessionActivity)).isEqualTo(pendingIntent);
  }

  @Test
  public void setSessionActivity_activityIntent_accepted() throws Exception {
    PendingIntent pendingIntent =
        PendingIntent.getActivity(
            ApplicationProvider.getApplicationContext(),
            /* requestCode= */ 0,
            new Intent("action"),
            PendingIntent.FLAG_IMMUTABLE);

    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(
                    getApplicationContext(),
                    new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build())
                .setId("sessionActivity")
                .build());
    handler.postAndSync(() -> session.setSessionActivity(pendingIntent));

    assertThat(handler.postAndSync(session::getSessionActivity)).isEqualTo(pendingIntent);
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void builderSetSessionActivity_nonActivityIntent_throwsIllegalArgumentException() {
    PendingIntent pendingIntent =
        PendingIntent.getBroadcast(
            ApplicationProvider.getApplicationContext(),
            /* requestCode= */ 0,
            new Intent("action"),
            PendingIntent.FLAG_IMMUTABLE);

    MediaSession.Builder builder =
        new MediaSession.Builder(getApplicationContext(), new MockPlayer.Builder().build())
            .setId("sessionActivity");

    assertThrows(IllegalArgumentException.class, () -> builder.setSessionActivity(pendingIntent));
  }

  @Test
  @SdkSuppress(minSdkVersion = 31)
  public void setSessionActivity_nonActivityIntent_throwsIllegalArgumentException()
      throws Exception {
    PendingIntent pendingIntent =
        PendingIntent.getBroadcast(
            ApplicationProvider.getApplicationContext(),
            /* requestCode= */ 0,
            new Intent("action"),
            PendingIntent.FLAG_IMMUTABLE);

    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(
                    getApplicationContext(),
                    new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build())
                .setId("sessionActivity")
                .build());

    assertThrows(
        IllegalArgumentException.class,
        () -> handler.postAndSync(() -> session.setSessionActivity(pendingIntent)));
  }

  @SuppressLint("MissingPermission") // Testing without the permission required.
  @Test
  public void builderSetPackageNameOverride_nullPackageName_throwsIllegalArgumentException() {
    MediaSession.Builder builder =
        new MediaSession.Builder(getApplicationContext(), new MockPlayer.Builder().build());

    assertThrows(IllegalArgumentException.class, () -> builder.setPackageNameOverride(null));
  }

  @SuppressLint("MissingPermission") // Testing without the permission required.
  @Test
  public void builderSetPackageNameOverride_callerPackageName_throwsIllegalArgumentException() {
    String applicationPackageName = getApplicationContext().getPackageName();
    MediaSession.Builder builder =
        new MediaSession.Builder(getApplicationContext(), new MockPlayer.Builder().build());

    assertThrows(
        IllegalArgumentException.class,
        () -> builder.setPackageNameOverride(applicationPackageName));
  }

  @SuppressLint("MissingPermission") // Testing without the permission required.
  @Test
  public void setPackageNameOverride_withoutPermission_throwsSecurityException() {
    MediaSession.Builder sessionBuilder =
        new MediaSession.Builder(getApplicationContext(), new MockPlayer.Builder().build())
            .setId("overridePackageName")
            .setPackageNameOverride("com.test.app");

    assertThrows(SecurityException.class, sessionBuilder::build);
  }

  @SuppressLint("MissingPermission") // Required permission is granted via Instrumentation.
  @SdkSuppress(minSdkVersion = 37)
  @Test
  public void setPackageNameOverride_withPermission_createsSession() {
    InstrumentationRegistry.getInstrumentation()
        .getUiAutomation()
        .adoptShellPermissionIdentity("android.permission.OVERRIDE_MEDIA_SESSION_OWNER");
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, new MockPlayer.Builder().build())
                .setId("overridePackageName")
                .setPackageNameOverride("com.test.app")
                .build());

    assertThat(session.getToken().getPackageName()).isEqualTo("com.test.app");
  }

  @Test
  public void getPlayer() throws Exception {
    assertThat(handler.postAndSync(session::getPlayer)).isEqualTo(player);
  }

  @Test
  public void setPlayer_withNewPlayer_changesPlayer() throws Exception {
    MockPlayer player = new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build();
    handler.postAndSync(() -> session.setPlayer(player));
    assertThat(handler.postAndSync(session::getPlayer)).isEqualTo(player);
  }

  @Test
  public void setPlayer_withTheSamePlayer_doesNothing() throws Exception {
    handler.postAndSync(() -> session.setPlayer(player));
    assertThat(handler.postAndSync(session::getPlayer)).isEqualTo(player);
  }

  @Test
  public void setPlayer_withDifferentLooper_throwsIAE() throws Exception {
    MockPlayer player =
        new MockPlayer.Builder().setApplicationLooper(Looper.getMainLooper()).build();
    assertThrows(
        IllegalArgumentException.class, () -> handler.postAndSync(() -> session.setPlayer(player)));
  }

  @Test
  public void setPlayer_withMediaController_throwsIAE() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> handler.postAndSync(() -> session.setPlayer(controller)));
  }

  @Test
  public void setPlayer_fromDifferentLooper_throwsISE() throws Exception {
    MockPlayer player = new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build();
    assertThrows(IllegalStateException.class, () -> session.setPlayer(player));
  }

  /** Test potential deadlock for calls between controller and session. */
  @Test
  @LargeTest
  public void deadlock() throws Exception {
    handler.postAndSync(() -> {
      session.release();
      session = null;
    });

    HandlerThread testThread = new HandlerThread("deadlock");
    testThread.start();
    TestHandler testHandler = new TestHandler(testThread.getLooper());
    try {
      MockPlayer player =
          new MockPlayer.Builder().setApplicationLooper(testThread.getLooper()).build();
      handler.postAndSync(() -> {
        session = new MediaSession.Builder(context, player).setId("testDeadlock").build();
      });
      RemoteMediaController controller =
          controllerTestRule.createRemoteController(session.getToken());
      // This may hang if deadlock happens.
      testHandler.postAndSync(
          () -> {
            int state = STATE_IDLE;
            for (int i = 0; i < 100; i++) {
              Log.d(TAG, "testDeadlock for-loop started: index=" + i);
              long startTime = SystemClock.elapsedRealtime();

              // triggers call from session to controller.
              player.notifyPlaybackStateChanged(state);
              long endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "1) Time spent on API call(ms): " + (endTime - startTime));

              // triggers call from controller to session.
              startTime = endTime;
              controller.play();
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "2) Time spent on API call(ms): " + (endTime - startTime));

              // Repeat above
              startTime = endTime;
              player.notifyPlaybackStateChanged(state);
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "3) Time spent on API call(ms): " + (endTime - startTime));

              startTime = endTime;
              controller.pause();
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "4) Time spent on API call(ms): " + (endTime - startTime));

              startTime = endTime;
              player.notifyPlaybackStateChanged(state);
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "5) Time spent on API call(ms): " + (endTime - startTime));

              startTime = endTime;
              controller.seekTo(0);
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "6) Time spent on API call(ms): " + (endTime - startTime));

              startTime = endTime;
              player.notifyPlaybackStateChanged(state);
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "7) Time spent on API call(ms): " + (endTime - startTime));

              startTime = endTime;
              controller.seekToNextMediaItem();
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "8) Time spent on API call(ms): " + (endTime - startTime));

              startTime = endTime;
              player.notifyPlaybackStateChanged(state);
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "9) Time spent on API call(ms): " + (endTime - startTime));

              startTime = endTime;
              controller.seekToPreviousMediaItem();
              endTime = SystemClock.elapsedRealtime();
              Log.d(TAG, "10) Time spent on API call(ms): " + (endTime - startTime));
            }
          },
          LONG_TIMEOUT_MS);
    } finally {
      if (session != null) {
        handler.postAndSync(() -> {
          // Clean up here because sessionHandler will be removed afterwards.
          session.release();
          session = null;
        });
      }

      testThread.quitSafely();
    }
  }

  @Test
  public void creatingTwoSessionWithSameId() {
    String sessionId = "testSessionId";
    Player player = new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build();
    MediaSession session = new MediaSession.Builder(context, player).setId(sessionId).build();

    MediaSession.Builder builderWithSameId = new MediaSession.Builder(context, player);
    try {
      builderWithSameId.setId(sessionId).build();
      assertWithMessage(
              "Creating a new session with the same ID in a process should not be allowed")
          .fail();
    } catch (IllegalStateException e) {
      // expected. pass-through
    }

    session.release();
    // Creating a new session with ID of the closed session is okay.
    MediaSession sessionWithSameId =
        new MediaSession.Builder(context, player).setId(sessionId).build();
    sessionWithSameId.release();
  }

  @Test
  public void sendCustomCommand_onConnect() throws Exception {
    CountDownLatch latch = new CountDownLatch(1);
    SessionCommand testCommand = new SessionCommand("test", /* extras= */ Bundle.EMPTY);
    MediaSession.Callback testSessionCallback =
        new MediaSession.Callback() {
          @Override
          public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
              MediaSession session, ControllerInfo controller) {
            Future<SessionResult> result =
                session.sendCustomCommand(controller, testCommand, /* args= */ Bundle.EMPTY);
            try {
              // The controller is not connected yet.
              assertThat(result.get(TIMEOUT_MS, MILLISECONDS).resultCode)
                  .isEqualTo(SessionResult.RESULT_ERROR_SESSION_DISCONNECTED);
            } catch (ExecutionException | InterruptedException | TimeoutException e) {
              assertWithMessage("Fail to get result of the returned future.").fail();
            }
            return MediaSession.Callback.super.onConnectAsync(session, controller);
          }

          @Override
          public void onPostConnect(MediaSession session, ControllerInfo controller) {
            ListenableFuture<SessionResult> result =
                session.sendCustomCommand(controller, testCommand, /* args= */ Bundle.EMPTY);
            Futures.addCallback(
                result,
                new FutureCallback<SessionResult>() {
                  @Override
                  public void onSuccess(SessionResult sessionResult) {
                    try {
                      assertThat(sessionResult.resultCode)
                          .isEqualTo(SessionResult.RESULT_ERROR_NOT_SUPPORTED);
                    } finally {
                      latch.countDown();
                    }
                  }

                  @Override
                  public void onFailure(Throwable t) {
                    assertWithMessage("Fail to get result of the returned future.").fail();
                    latch.countDown();
                  }
                },
                directExecutor());
          }
        };
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player).setCallback(testSessionCallback).build());
    controllerTestRule.createRemoteController(session.getToken());
    assertThat(latch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
  }

  @Test
  public void getPlatformToken_returnsCompatibleWithPlatformMediaController() throws Exception {
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setId("getPlatformToken_returnsCompatibleWithPlatformMediaController")
                .setCallback(
                    new MediaSession.Callback() {
                      @Override
                      public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                          MediaSession session, ControllerInfo controller) {
                        if (TextUtils.equals(
                            context.getPackageName(), controller.getPackageName())) {
                          return MediaSession.Callback.super.onConnectAsync(session, controller);
                        }
                        return immediateFuture(MediaSession.ConnectionResult.reject());
                      }
                    })
                .build());
    android.media.session.MediaSession.Token token = session.getPlatformToken();
    android.media.session.MediaController platformController =
        new android.media.session.MediaController(context, token);

    long testSeekPositionMs = 1234;
    platformController.getTransportControls().seekTo(testSeekPositionMs);

    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO, TIMEOUT_MS);
    assertThat(player.seekPositionMs).isEqualTo(testSeekPositionMs);
  }

  @Test
  public void getPlatformToken_inApp_ensuresControllerInfoIsTrusted() throws Exception {
    AtomicBoolean controllerIsTrusted = new AtomicBoolean();
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setId("getPlatformToken_inApp_ensuresControllerInfoIsTrusted")
                .setCallback(
                    new MediaSession.Callback() {
                      @Override
                      public MediaSession.ConnectionResult onConnect(
                          MediaSession session, ControllerInfo controller) {
                        controllerIsTrusted.set(controller.isTrusted());
                        return MediaSession.Callback.super.onConnect(session, controller);
                      }
                    })
                .build());
    android.media.session.MediaSession.Token token = session.getPlatformToken();

    android.media.session.MediaController platformController =
        new android.media.session.MediaController(context, token);
    platformController.getTransportControls().seekTo(100);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO, TIMEOUT_MS);

    assertThat(controllerIsTrusted.get()).isTrue();
  }

  @Test
  public void getControllerVersion() throws Exception {
    CountDownLatch connectedLatch = new CountDownLatch(1);
    AtomicInteger controllerVersionRef = new AtomicInteger();
    MediaSession.Callback sessionCallback =
        new MediaSession.Callback() {
          @Override
          public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
              MediaSession session, ControllerInfo controller) {
            controllerVersionRef.set(controller.getControllerVersion());
            connectedLatch.countDown();
            return MediaSession.Callback.super.onConnectAsync(session, controller);
          }
        };

    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setId("getControllerVersion")
                .setCallback(sessionCallback)
                .build());
    controllerTestRule.createRemoteController(session.getToken());

    assertThat(connectedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    // TODO(b/199226670): The expected version should vary if the test runs with the previous
    //  version of remote controller.
    assertThat(controllerVersionRef.get()).isEqualTo(MediaLibraryInfo.VERSION_INT);
  }

  @Test
  public void setPeriodicPositionUpdateEnabled_periodicUpdatesEnabled_bufferedPositionMsUpdated()
      throws Exception {
    player.playWhenReady = true;
    player.playbackState = Player.STATE_READY;
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setPeriodicPositionUpdateEnabled(true)
                .setId(
                    "setPeriodicPositionUpdateEnabled_periodicUpdatesEnabled_bufferedPositionMsUpdated")
                .build());
    threadTestRule.getHandler().postAndSync(() -> session.setSessionPositionUpdateDelayMs(10L));
    MediaController controller =
        new MediaController.Builder(ApplicationProvider.getApplicationContext(), session.getToken())
            .buildAsync()
            .get();
    List<Long> bufferedPositionsMs = new ArrayList<>();
    TestHandler testHandler = new TestHandler(controller.getApplicationLooper());

    for (long bufferedPositionMs = 0; bufferedPositionMs < 5000; bufferedPositionMs += 1000) {
      long targetPosition = bufferedPositionMs;
      testHandler.postAndSync(() -> {
        player.bufferedPosition = targetPosition;
      });
      long startTimeMs = SystemClock.elapsedRealtime();
      long controllerBufferedPosition = testHandler.postAndSync(controller::getBufferedPosition);
      while (controllerBufferedPosition != targetPosition
          && SystemClock.elapsedRealtime() - startTimeMs < TIMEOUT_MS) {
        Thread.sleep(/* millis= */ 10);
        controllerBufferedPosition = testHandler.postAndSync(controller::getBufferedPosition);
      }
      bufferedPositionsMs.add(controllerBufferedPosition);
    }

    assertThat(bufferedPositionsMs).containsExactly(0L, 1000L, 2000L, 3000L, 4000L).inOrder();
  }

  @Test
  public void setPeriodicPositionUpdateEnabled_periodicUpdatesDisabled_bufferedPositionMsUnchanged()
      throws Exception {
    player.playWhenReady = true;
    player.playbackState = Player.STATE_READY;
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setPeriodicPositionUpdateEnabled(false)
                .setId(
                    "setPeriodicPositionUpdateEnabled_periodicUpdatesDisabled_bufferedPositionMsUnchanged")
                .build());
    threadTestRule.getHandler().postAndSync(() -> session.setSessionPositionUpdateDelayMs(10L));
    MediaController controller =
        new MediaController.Builder(ApplicationProvider.getApplicationContext(), session.getToken())
            .buildAsync()
            .get();
    List<Long> bufferedPositionsMs = new ArrayList<>();
    TestHandler testHandler = new TestHandler(controller.getApplicationLooper());

    for (long bufferedPositionMs = 0; bufferedPositionMs < 5000; bufferedPositionMs += 1000) {
      long targetPosition = bufferedPositionMs;
      testHandler.postAndSync(() -> {
        player.bufferedPosition = targetPosition;
      });
      // Sleep to ensure no periodic updates erroneously occur.
      Thread.sleep(/* millis= */ 50);
      bufferedPositionsMs.add(testHandler.postAndSync(controller::getBufferedPosition));
    }

    assertThat(bufferedPositionsMs).containsExactly(0L, 0L, 0L, 0L, 0L).inOrder();
  }

  @Test
  public void onMediaButtonEvent_allSupportedKeys_notificationControllerConnected_dispatchesEvent()
      throws Exception {
    AtomicReference<MediaSession> session = new AtomicReference<>();
    CallerCollectorPlayer callerCollectorPlayer = new CallerCollectorPlayer(player, session);
    session.set(
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, callerCollectorPlayer)
                .setId("onMediaButtonEvent")
                .setCallback(
                    new MediaSession.Callback() {
                      @Override
                      public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                          MediaSession session, ControllerInfo controller) {
                        if (TextUtils.equals(
                            context.getPackageName(), controller.getPackageName())) {
                          return MediaSession.Callback.super.onConnectAsync(session, controller);
                        }
                        return immediateFuture(MediaSession.ConnectionResult.reject());
                      }
                    })
                .build()));
    Bundle connectionHints = new Bundle();
    connectionHints.putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true);
    new MediaController.Builder(
            ApplicationProvider.getApplicationContext(), session.get().getToken())
        .setConnectionHints(connectionHints)
        .buildAsync()
        .get();

    threadTestRule
        .getHandler()
        .postAndSync(() -> {
          MediaSessionImpl impl = session.get().getImpl();
          ControllerInfo controllerInfo = createMediaButtonCaller();
          assertThat(
                  impl.onMediaButtonEvent(controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_PLAY)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_PAUSE)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_FAST_FORWARD)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_SKIP_FORWARD)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_REWIND)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_SKIP_BACKWARD)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_NEXT)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_PREVIOUS)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_STOP)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_PLAY_PAUSE)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_HEADSETHOOK)))
              .isTrue();
        });

    player.awaitMethodCalled(MockPlayer.METHOD_PLAY, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_PAUSE, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_FORWARD, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_BACK, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_NEXT, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_PREVIOUS, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_STOP, TIMEOUT_MS);
    assertThat(callerCollectorPlayer.callingControllers).hasSize(11);
    for (ControllerInfo controllerInfo : callerCollectorPlayer.callingControllers) {
      assertThat(session.get().isMediaNotificationController(controllerInfo)).isTrue();
    }
  }

  @Test
  public void onMediaButtonEvent_previousWithoutPlayerCommand_seeksToPreviousItem()
      throws Exception {
    connectMediaNotificationController();
    handler.postAndSync(() ->
        player.notifyAvailableCommandsChanged(
            new Player.Commands.Builder()
                .addAllCommands()
                .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                .build()));

    boolean isEventHandled =
        handler.postAndSync(() ->
            session
                .getImpl()
                .onMediaButtonEvent(
                    createMediaButtonCaller(), getMediaButtonIntent(KEYCODE_MEDIA_PREVIOUS)));

    assertThat(isEventHandled).isTrue();
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_PREVIOUS_MEDIA_ITEM, TIMEOUT_MS);
    assertThat(player.hasMethodBeenCalled(MockPlayer.METHOD_SEEK_TO_PREVIOUS)).isFalse();
  }

  @Test
  public void onMediaButtonEvent_previousWithoutControllerCommand_seeksToPreviousItem()
      throws Exception {
    connectMediaNotificationController();
    handler.postAndSync(() ->
        session.setAvailableCommands(
            checkNotNull(session.getMediaNotificationControllerInfo()),
            SessionCommands.EMPTY,
            MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                .buildUpon()
                .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                .build()));

    boolean isEventHandled =
        handler.postAndSync(() ->
            session
                .getImpl()
                .onMediaButtonEvent(
                    createMediaButtonCaller(), getMediaButtonIntent(KEYCODE_MEDIA_PREVIOUS)));

    assertThat(isEventHandled).isTrue();
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_PREVIOUS_MEDIA_ITEM, TIMEOUT_MS);
    assertThat(player.hasMethodBeenCalled(MockPlayer.METHOD_SEEK_TO_PREVIOUS)).isFalse();
  }

  @Test
  public void onMediaButtonEvent_nextWithoutPlayerCommand_seeksToNextItem() throws Exception {
    connectMediaNotificationController();
    handler.postAndSync(() ->
        player.notifyAvailableCommandsChanged(
            new Player.Commands.Builder()
                .addAllCommands()
                .remove(Player.COMMAND_SEEK_TO_NEXT)
                .build()));

    boolean isEventHandled =
        handler.postAndSync(() ->
            session
                .getImpl()
                .onMediaButtonEvent(
                    createMediaButtonCaller(), getMediaButtonIntent(KEYCODE_MEDIA_NEXT)));

    assertThat(isEventHandled).isTrue();
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_NEXT_MEDIA_ITEM, TIMEOUT_MS);
    assertThat(player.hasMethodBeenCalled(MockPlayer.METHOD_SEEK_TO_NEXT)).isFalse();
  }

  @Test
  public void onMediaButtonEvent_nextWithoutControllerCommand_seeksToNextItem() throws Exception {
    connectMediaNotificationController();
    handler.postAndSync(() ->
        session.setAvailableCommands(
            checkNotNull(session.getMediaNotificationControllerInfo()),
            SessionCommands.EMPTY,
            MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                .buildUpon()
                .remove(Player.COMMAND_SEEK_TO_NEXT)
                .build()));

    boolean isEventHandled =
        handler.postAndSync(() ->
            session
                .getImpl()
                .onMediaButtonEvent(
                    createMediaButtonCaller(), getMediaButtonIntent(KEYCODE_MEDIA_NEXT)));

    assertThat(isEventHandled).isTrue();
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_NEXT_MEDIA_ITEM, TIMEOUT_MS);
    assertThat(player.hasMethodBeenCalled(MockPlayer.METHOD_SEEK_TO_NEXT)).isFalse();
  }

  @Test
  public void onMediaButtonEvent_skipForward_seeksForward() throws Exception {
    connectMediaNotificationController();

    boolean isEventHandled =
        handler.postAndSync(() ->
            session
                .getImpl()
                .onMediaButtonEvent(
                    createMediaButtonCaller(), getMediaButtonIntent(KEYCODE_MEDIA_SKIP_FORWARD)));

    assertThat(isEventHandled).isTrue();
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_FORWARD, TIMEOUT_MS);
    assertThat(player.hasMethodBeenCalled(MockPlayer.METHOD_SEEK_TO_NEXT)).isFalse();
  }

  @Test
  public void onMediaButtonEvent_skipBackward_seeksBack() throws Exception {
    connectMediaNotificationController();

    boolean isEventHandled =
        handler.postAndSync(() ->
            session
                .getImpl()
                .onMediaButtonEvent(
                    createMediaButtonCaller(), getMediaButtonIntent(KEYCODE_MEDIA_SKIP_BACKWARD)));

    assertThat(isEventHandled).isTrue();
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_BACK, TIMEOUT_MS);
    assertThat(player.hasMethodBeenCalled(MockPlayer.METHOD_SEEK_TO_PREVIOUS)).isFalse();
  }

  @Test
  public void
      onMediaButtonEvent_allSupportedKeys_notificationControllerNotConnected_dispatchesEventThroughFrameworkFallback()
          throws Exception {
    AtomicReference<MediaSession> session = new AtomicReference<>();
    CallerCollectorPlayer callerCollectorPlayer = new CallerCollectorPlayer(player, session);
    session.set(
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, callerCollectorPlayer)
                .setId("onMediaButtonEvent")
                .setCallback(
                    new MediaSession.Callback() {
                      @Override
                      public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                          MediaSession session, ControllerInfo controller) {
                        if (TextUtils.equals(
                            context.getPackageName(), controller.getPackageName())) {
                          return MediaSession.Callback.super.onConnectAsync(session, controller);
                        }
                        return immediateFuture(MediaSession.ConnectionResult.reject());
                      }
                    })
                .build()));
    MediaSessionImpl impl = session.get().getImpl();
    ControllerInfo controllerInfo = createMediaButtonCaller();

    threadTestRule
        .getHandler()
        .postAndSync(() -> {
          assertThat(
                  impl.onMediaButtonEvent(controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_PLAY)))
              .isTrue();
        });
    player.awaitMethodCalled(MockPlayer.METHOD_PLAY, TIMEOUT_MS);
    threadTestRule
        .getHandler()
        .postAndSync(() -> {
          // Update state to allow pause event to be triggered.
          player.notifyPlaybackStateChanged(Player.STATE_READY);
          player.notifyPlayWhenReadyChanged(
              /* playWhenReady= */ true,
              Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
              Player.PLAYBACK_SUPPRESSION_REASON_NONE);

          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_PAUSE)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_FAST_FORWARD)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_SKIP_FORWARD)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_REWIND)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_SKIP_BACKWARD)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_NEXT)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(
                      controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_PREVIOUS)))
              .isTrue();
          assertThat(
                  impl.onMediaButtonEvent(controllerInfo, getMediaButtonIntent(KEYCODE_MEDIA_STOP)))
              .isTrue();
        });

    // Fallback through the framework session when media notification controller in disabled.
    player.awaitMethodCalled(MockPlayer.METHOD_PLAY, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_PAUSE, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_FORWARD, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_BACK, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_NEXT, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_PREVIOUS, TIMEOUT_MS);
    player.awaitMethodCalled(MockPlayer.METHOD_STOP, TIMEOUT_MS);
    assertThat(callerCollectorPlayer.calledMethods)
        .containsExactly(
            MockPlayer.METHOD_PLAY,
            MockPlayer.METHOD_PAUSE,
            MockPlayer.METHOD_SEEK_FORWARD,
            MockPlayer.METHOD_SEEK_FORWARD,
            MockPlayer.METHOD_SEEK_BACK,
            MockPlayer.METHOD_SEEK_BACK,
            MockPlayer.METHOD_SEEK_TO_NEXT,
            MockPlayer.METHOD_SEEK_TO_PREVIOUS,
            MockPlayer.METHOD_STOP)
        .inOrder();
    assertThat(callerCollectorPlayer.callingControllers).hasSize(9);
    for (ControllerInfo info : callerCollectorPlayer.callingControllers) {
      assertThat(session.get().isMediaNotificationController(info)).isFalse();
      assertThat(info.getControllerVersion()).isEqualTo(ControllerInfo.LEGACY_CONTROLLER_VERSION);
      assertThat(info.getPackageName()).isEqualTo(context.getPackageName());
    }
  }

  @Test
  public void
      onMediaButtonEvent_appOverridesCallback_notificationControllerNotConnected_callsWhatAppCalls()
          throws Exception {
    List<ControllerInfo> controllers = new ArrayList<>();
    CountDownLatch latch = new CountDownLatch(1);
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setId("onMediaButtonEvent")
                .setCallback(
                    new MediaSession.Callback() {
                      @Override
                      public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                          MediaSession session, ControllerInfo controller) {
                        if (TextUtils.equals(
                            context.getPackageName(), controller.getPackageName())) {
                          return MediaSession.Callback.super.onConnectAsync(session, controller);
                        }
                        return immediateFuture(MediaSession.ConnectionResult.reject());
                      }

                      @Override
                      public boolean onMediaButtonEvent(
                          MediaSession session, ControllerInfo controllerInfo, Intent intent) {
                        session.getPlayer().seekToNext();
                        controllers.add(controllerInfo);
                        latch.countDown();
                        return true;
                      }
                    })
                .build());
    MediaSessionImpl impl = session.getImpl();

    ControllerInfo controllerInfo = createMediaButtonCaller();
    threadTestRule
        .getHandler()
        .postAndSync(() -> {
          Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY_PAUSE);
          assertThat(impl.onMediaButtonEvent(controllerInfo, intent)).isTrue();
        });

    assertThat(latch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_TO_NEXT, TIMEOUT_MS);
    assertThat(controllers).hasSize(1);
    assertThat(session.isMediaNotificationController(controllers.get(0))).isFalse();
  }

  @Test
  public void
      onMediaButtonEvent_appOverridesCallback_notificationControllerConnected_callsWhatAppCalls()
          throws Exception {
    List<ControllerInfo> controllers = new ArrayList<>();
    MediaSession session =
        sessionTestRule.ensureReleaseAfterTest(
            new MediaSession.Builder(context, player)
                .setId("onMediaButtonEvent")
                .setCallback(
                    new MediaSession.Callback() {
                      @Override
                      public boolean onMediaButtonEvent(
                          MediaSession session, ControllerInfo controllerInfo, Intent intent) {
                        if (DefaultActionFactory.getKeyEvent(intent).getKeyCode()
                            == KEYCODE_MEDIA_PLAY) {
                          player.seekForward();
                          controllers.add(controllerInfo);
                          return true;
                        }
                        return MediaSession.Callback.super.onMediaButtonEvent(
                            session, controllerInfo, intent);
                      }
                    })
                .build());
    Bundle connectionHints = new Bundle();
    connectionHints.putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true);
    new MediaController.Builder(ApplicationProvider.getApplicationContext(), session.getToken())
        .setConnectionHints(connectionHints)
        .buildAsync()
        .get();

    boolean isEventHandled =
        threadTestRule
            .getHandler()
            .postAndSync(() ->
                session
                    .getImpl()
                    .onMediaButtonEvent(
                        session.getMediaNotificationControllerInfo(),
                        getMediaButtonIntent(KEYCODE_MEDIA_PLAY)));

    assertThat(isEventHandled).isTrue();
    // App changed default behaviour
    player.awaitMethodCalled(MockPlayer.METHOD_SEEK_FORWARD, TIMEOUT_MS);
    assertThat(controllers).hasSize(1);
    assertThat(session.isMediaNotificationController(controllers.get(0))).isTrue();
  }

  @Test
  public void onMediaButtonEvent_noKeyEvent_returnsFalse() {
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.removeExtra(Intent.EXTRA_KEY_EVENT);

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void onMediaButtonEvent_noKeyEvent_mediaNotificationControllerConnected_returnsFalse()
      throws Exception {
    Bundle connectionHints = new Bundle();
    connectionHints.putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true);
    new MediaController.Builder(ApplicationProvider.getApplicationContext(), session.getToken())
        .setConnectionHints(connectionHints)
        .buildAsync()
        .get();
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.removeExtra(Intent.EXTRA_KEY_EVENT);

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void onMediaButtonEvent_keyEventIsNull_returnsFalse() {
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.removeExtra(Intent.EXTRA_KEY_EVENT);

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void onMediaButtonEvent_keyEventIsNull_mediaNotificationControllerConnected_returnsFalse()
      throws Exception {
    Bundle connectionHints = new Bundle();
    connectionHints.putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true);
    new MediaController.Builder(ApplicationProvider.getApplicationContext(), session.getToken())
        .setConnectionHints(connectionHints)
        .buildAsync()
        .get();
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.removeExtra(Intent.EXTRA_KEY_EVENT);

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void onMediaButtonEvent_invalidAction_returnsFalse() {
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.setAction("notAMediaButtonAction");

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void onMediaButtonEvent_invalidAction_mediaNotificationControllerConnected_returnsFalse()
      throws Exception {
    Bundle connectionHints = new Bundle();
    connectionHints.putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true);
    new MediaController.Builder(ApplicationProvider.getApplicationContext(), session.getToken())
        .setConnectionHints(connectionHints)
        .buildAsync()
        .get();
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.setAction("notAMediaButtonAction");

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void onMediaButtonEvent_invalidComponent_returnsFalse() {
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.setComponent(new ComponentName("a.package", "a.class"));

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void
      onMediaButtonEvent_invalidComponent_mediaNotificationControllerConnected_returnsFalse()
          throws Exception {
    Bundle connectionHints = new Bundle();
    connectionHints.putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true);
    new MediaController.Builder(ApplicationProvider.getApplicationContext(), session.getToken())
        .setConnectionHints(connectionHints)
        .buildAsync()
        .get();
    Intent intent = getMediaButtonIntent(KEYCODE_MEDIA_PLAY);
    intent.setComponent(new ComponentName("a.package", "a.class"));

    boolean isEventHandled =
        session.getImpl().onMediaButtonEvent(createMediaButtonCaller(), intent);

    assertThat(isEventHandled).isFalse();
  }

  @Test
  public void builderSetExtras_doesNotKeepOriginalInstance() {
    Bundle extras = new Bundle();
    extras.putString("key", "value");

    MediaSession session = new MediaSession.Builder(context, player).setExtras(extras).build();
    extras.putString("key", "newValue");
    String sessionExtraValue = session.getToken().getExtras().getString("key");
    session.release();

    assertThat(sessionExtraValue).isEqualTo("value");
  }

  @Test
  public void builderSetSessionExtras_doesNotKeepOriginalInstance() throws Exception {
    Bundle extras = new Bundle();
    extras.putString("key", "value");

    MediaSession session =
        new MediaSession.Builder(context, player).setSessionExtras(extras).build();
    extras.putString("key", "newValue");
    String sessionExtraValue =
        handler.postAndSync(() -> session.getSessionExtras().getString("key"));
    session.release();

    assertThat(sessionExtraValue).isEqualTo("value");
  }

  @Test
  public void builder_defaultExtras_createsMutableInstance() throws Exception {
    MediaSession session = new MediaSession.Builder(context, player).build();

    handler.postAndSync(() -> session.getSessionExtras().putString("key", "value"));
    String sessionExtraValue =
        handler.postAndSync(() -> session.getSessionExtras().getString("key"));
    session.release();

    assertThat(sessionExtraValue).isEqualTo("value");
  }

  @Test
  public void setSessionExtras_doesNotKeepOriginalInstance() throws Exception {
    MediaSession session = new MediaSession.Builder(context, player).build();
    Bundle extras = new Bundle();
    extras.putString("key", "value");
    AtomicReference<String> sessionExtraValue = new AtomicReference<>();

    handler.postAndSync(() -> {
      session.setSessionExtras(extras);
      extras.putString("key", "newValue");
      sessionExtraValue.set(session.getSessionExtras().getString("key"));
      session.release();
    });

    assertThat(sessionExtraValue.get()).isEqualTo("value");
  }

  @Test
  public void setSessionExtras_fromNonApplicationLooper_postsToHandler() throws Exception {
    MediaSession session = new MediaSession.Builder(context, player).build();
    Bundle extras = new Bundle();
    extras.putString("key", "value");

    // Call from test thread (non-application looper)
    session.setSessionExtras(extras);

    // Verify state on the application looper (handler.postAndSync ensures enqueuing after setter)
    String sessionExtraValue =
        handler.postAndSync(() -> session.getSessionExtras().getString("key"));
    session.release();

    assertThat(sessionExtraValue).isEqualTo("value");
  }

  @Test
  public void getCurrentTimeline_commandGetTimelineNotAvailable_onGetTimelineNotCalled()
      throws Exception {
    CountDownLatch latch = new CountDownLatch(/* count= */ 1);
    List<Player.Commands> capturedCommands = new ArrayList<>();
    Player.Listener availableCommandsListener =
        new Player.Listener() {
          @Override
          public void onAvailableCommandsChanged(Player.Commands availableCommands) {
            capturedCommands.add(availableCommands);
            latch.countDown();
          }
        };
    controller.addListener(availableCommandsListener);

    threadTestRule
        .getHandler()
        .postAndSync(() -> {
          player.notifyAvailableCommandsChanged(
              new Player.Commands.Builder()
                  .addAllCommands()
                  .remove(Player.COMMAND_GET_TIMELINE)
                  .build());
        });

    assertThat(latch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(capturedCommands).hasSize(1);
    assertThat(capturedCommands.get(0).contains(Player.COMMAND_GET_TIMELINE)).isFalse();
    threadTestRule
        .getHandler()
        .postAndSync(() -> controller.removeListener(availableCommandsListener));
    List<Timeline> capturedTimelines = new ArrayList<>();
    CountDownLatch timelineLatch = new CountDownLatch(/* count= */ 1);
    Player.Listener timelineListener =
        new Player.Listener() {
          @Override
          public void onTimelineChanged(Timeline timeline, int reason) {
            capturedTimelines.add(timeline);
            timelineLatch.countDown();
          }
        };
    controller.addListener(timelineListener);
    player.closeConditionVariableForMethod(MockPlayer.METHOD_GET_CURRENT_TIMELINE);
    player.timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setLive(true)
                .setSeekable(true)
                .setPlaceholder(true)
                .build(),
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDynamic(true)
                .setLive(true)
                .setSeekable(true)
                .setPlaceholder(true)
                .build());

    threadTestRule
        .getHandler()
        .postAndSync(
            () -> player.notifyTimelineChanged(Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE));

    assertThat(timelineLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(player.hasMethodBeenCalled(MockPlayer.METHOD_GET_CURRENT_TIMELINE)).isFalse();
    assertThat(capturedTimelines).hasSize(1);
    assertThat(capturedTimelines.get(0).getWindowCount()).isEqualTo(1);
    assertThat(capturedTimelines.get(0).getWindow(0, new Timeline.Window()).isPlaceholder)
        .isFalse();
    assertThat(capturedTimelines.get(0).getWindow(0, new Timeline.Window()).isDynamic).isTrue();
    assertThat(capturedTimelines.get(0).getWindow(0, new Timeline.Window()).isLive()).isTrue();
  }

  @Test
  public void release_whenLooperThreadBlocked_completesViaEmergencyPath() throws Exception {
    MockPlayer testPlayer =
        new MockPlayer.Builder().setApplicationLooper(handler.getLooper()).build();
    MediaSession testSession =
        new MediaSession.Builder(context, testPlayer).setId("test_emergency_release").build();
    CountDownLatch disconnectedLatch = new CountDownLatch(1);
    MediaController testController =
        new MediaController.Builder(context, testSession.getToken())
            .setListener(
                new MediaController.Listener() {
                  @Override
                  public void onDisconnected(MediaController controller) {
                    disconnectedLatch.countDown();
                  }
                })
            .setApplicationLooper(handler.getLooper())
            .buildAsync()
            .get(TIMEOUT_MS, MILLISECONDS);
    assertThat(testController.isConnected()).isTrue();

    // Block the session looper thread.
    CountDownLatch looperBlockedLatch = new CountDownLatch(1);
    CountDownLatch blockLooperLatch = new CountDownLatch(1);
    handler.post(() -> {
      looperBlockedLatch.countDown();
      try {
        // Block for longer than RELEASE_TIMEOUT_MS (1_000 ms).
        blockLooperLatch.await(3_000, MILLISECONDS);
      } catch (InterruptedException e) {
        // Ignore
      }
    });

    // Wait until the looper is actually blocked.
    assertThat(looperBlockedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();

    try {
      // Release the session on the main thread. Since the looper thread is blocked, the 1-second
      // latch await in MediaSessionImpl.release() will timeout and force the emergency path.
      testSession.release();
    } finally {
      // Unblock the looper thread so it can exit and process queued tasks.
      blockLooperLatch.countDown();
    }

    // Verify that the controller receives the disconnect callback and is cleanly disconnected.
    assertThat(disconnectedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(testController.isConnected()).isFalse();
  }

  private static Intent getMediaButtonIntent(int keyCode) {
    Intent intent = new Intent(Intent.ACTION_MEDIA_BUTTON);
    intent.setComponent(
        new ComponentName(ApplicationProvider.getApplicationContext(), Object.class));
    intent.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
    return intent;
  }

  @Test
  public void testGetBitmapDimensionLimit() {
    int limit = MediaSessionImpl.getBitmapDimensionLimit(context);
    assertThat(limit).isGreaterThan(0);
    assertThat(limit).isAtMost(4096);
  }

  @Test
  public void setMediaItems_withMediaItemIndexNotZero_silentPositionUpdateOnTimelineChange()
      throws Exception {
    AtomicReference<ExoPlayer> player = new AtomicReference<>();
    try {
      player.set(
          new ExoPlayer.Builder(ApplicationProvider.getApplicationContext())
              .setLooper(handler.getLooper())
              .build());
      MediaSession testSession =
          sessionTestRule.ensureReleaseAfterTest(
              new MediaSession.Builder(context, player.get())
                  .setId("setMediaItems_withMediaItemIndexNotZero_")
                  .build());
      CountDownLatch disconnectedLatch = new CountDownLatch(1);
      MediaController testController =
          new MediaController.Builder(context, testSession.getToken())
              .setListener(
                  new MediaController.Listener() {
                    @Override
                    public void onDisconnected(MediaController controller) {
                      disconnectedLatch.countDown();
                    }
                  })
              .setApplicationLooper(handler.getLooper())
              .buildAsync()
              .get(TIMEOUT_MS, MILLISECONDS);
      assertThat(testController.isConnected()).isTrue();
      CountDownLatch timelineLatch = new CountDownLatch(/* count= */ 1);
      CountDownLatch discontinuityLatch = new CountDownLatch(/* count= */ 2);
      CountDownLatch expectedMediaItemTransitionLatch = new CountDownLatch(/* count= */ 1);
      AtomicBoolean unexpectedMediaItemTransitionCall = new AtomicBoolean(false);
      List<Integer> discontinuityMediaItemIndices = new ArrayList<>();
      List<Integer> discontinuityReasons = new ArrayList<>();
      List<Integer> transitionReasons = new ArrayList<>();
      handler.postAndSync(() -> {
        testController.addListener(
            new Player.Listener() {
              @Override
              public void onTimelineChanged(
                  Timeline timeline, @Player.TimelineChangeReason int reason) {
                if (reason == TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                  timelineLatch.countDown();
                }
              }

              @Override
              public void onMediaItemTransition(
                  @Nullable MediaItem mediaItem, @Player.MediaItemTransitionReason int reason) {
                transitionReasons.add(reason);
                if (reason == MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                  expectedMediaItemTransitionLatch.countDown();
                  return;
                }
                unexpectedMediaItemTransitionCall.set(true);
              }

              @Override
              public void onPositionDiscontinuity(
                  PositionInfo oldPosition,
                  PositionInfo newPosition,
                  @Player.DiscontinuityReason int reason) {
                discontinuityReasons.add(reason);
                discontinuityMediaItemIndices.add(oldPosition.mediaItemIndex);
                discontinuityMediaItemIndices.add(newPosition.mediaItemIndex);
                if (reason == DISCONTINUITY_REASON_SEEK) {
                  discontinuityLatch.countDown();
                }
              }
            });
      });
      // Set the media source with start position that triggers the initial events.
      handler.postAndSync(() -> {
        SilenceMediaSource silenceMediaSource1 =
            new SilenceMediaSource(/* durationUs= */ 10_000_000L);
        SilenceMediaSource silenceMediaSource2 =
            new SilenceMediaSource(/* durationUs= */ 20_000_000L);
        player
            .get()
            .setMediaSources(
                ImmutableList.of(silenceMediaSource1, silenceMediaSource2),
                /* startMediaItemIndex= */ 1,
                /* startPositionMs= */ C.TIME_UNSET);
      });
      assertThat(timelineLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
      assertThat(expectedMediaItemTransitionLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
      assertThat(discontinuityMediaItemIndices).isEmpty();
      assertThat(unexpectedMediaItemTransitionCall.get()).isFalse();

      // No media item transition because the media item index was silently updated.
      handler.postAndSync(() -> {
        player.get().seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 2_000L);
      });
      handler.postAndSync(() -> {
        player.get().seekTo(/* mediaItemIndex= */ 1, /* positionMs= */ 10_000_000L);
      });

      assertThat(discontinuityLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
      assertThat(unexpectedMediaItemTransitionCall.get()).isFalse();
      assertThat(transitionReasons).containsExactly(MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED);
      assertThat(discontinuityMediaItemIndices).containsExactly(1, 1, 1, 1);
      assertThat(discontinuityReasons)
          .containsExactly(DISCONTINUITY_REASON_SEEK, DISCONTINUITY_REASON_SEEK);
    } finally {
      threadTestRule.getHandler().postAndSync(() -> player.get().release());
    }
  }

  private void connectMediaNotificationController() throws Exception {
    Bundle connectionHints = new Bundle();
    connectionHints.putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true);
    notificationController =
        new MediaController.Builder(context, session.getToken())
            .setConnectionHints(connectionHints)
            .setApplicationLooper(handler.getLooper())
            .buildAsync()
            .get(TIMEOUT_MS, MILLISECONDS);
  }

  private static ControllerInfo createMediaButtonCaller() {
    return ControllerInfo.createTestOnlyControllerInfo(
        "RANDOM_MEDIA_BUTTON_CALLER_PACKAGE",
        MediaSessionManager.RemoteUserInfo.UNKNOWN_PID,
        MediaSessionManager.RemoteUserInfo.UNKNOWN_UID,
        MediaLibraryInfo.VERSION_INT,
        MediaLibraryInfo.INTERFACE_VERSION,
        /* trusted= */ false,
        /* connectionHints= */ Bundle.EMPTY,
        /* isPackageNameVerified= */ false);
  }

  private static class CallerCollectorPlayer extends ForwardingPlayer {
    private final List<ControllerInfo> callingControllers;
    private final List<Integer> calledMethods;
    private final AtomicReference<MediaSession> session;

    public CallerCollectorPlayer(Player player, AtomicReference<MediaSession> mediaSession) {
      super(player);
      this.session = mediaSession;
      callingControllers = new ArrayList<>();
      calledMethods = new ArrayList<>();
    }

    @Override
    public void play() {
      callingControllers.add(session.get().getControllerForCurrentRequest());
      calledMethods.add(MockPlayer.METHOD_PLAY);
      super.play();
    }

    @Override
    public void pause() {
      callingControllers.add(session.get().getControllerForCurrentRequest());
      calledMethods.add(MockPlayer.METHOD_PAUSE);
      super.pause();
    }

    @Override
    public void seekBack() {
      callingControllers.add(session.get().getControllerForCurrentRequest());
      calledMethods.add(MockPlayer.METHOD_SEEK_BACK);
      super.seekBack();
    }

    @Override
    public void seekForward() {
      callingControllers.add(session.get().getControllerForCurrentRequest());
      calledMethods.add(MockPlayer.METHOD_SEEK_FORWARD);
      super.seekForward();
    }

    @Override
    public void seekToNext() {
      callingControllers.add(session.get().getControllerForCurrentRequest());
      calledMethods.add(MockPlayer.METHOD_SEEK_TO_NEXT);
      super.seekToNext();
    }

    @Override
    public void seekToPrevious() {
      callingControllers.add(session.get().getControllerForCurrentRequest());
      calledMethods.add(MockPlayer.METHOD_SEEK_TO_PREVIOUS);
      super.seekToPrevious();
    }

    @Override
    public void stop() {
      callingControllers.add(session.get().getControllerForCurrentRequest());
      calledMethods.add(MockPlayer.METHOD_STOP);
      super.stop();
    }
  }
}
