/*
 * Copyright 2023 The Android Open Source Project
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

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.test.utils.robolectric.RobolectricUtil.runMainLooperUntil;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.truth.Truth.assertThat;
import static com.google.common.util.concurrent.Futures.immediateFuture;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.media.browse.MediaBrowser;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Process;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.view.KeyEvent;
import androidx.core.app.NotificationCompat;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaLibraryService.LibraryParams;
import androidx.media3.session.MediaLibraryService.MediaLibrarySession;
import androidx.media3.session.legacy.MediaBrowserServiceCompat;
import androidx.media3.session.legacy.MediaSessionManager.RemoteUserInfo;
import androidx.media3.test.utils.FakePlayer;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestParameterInjector.class)
public class MediaSessionServiceTest {

  private static final int TIMEOUT_MS = 500;

  private Context context;
  private NotificationManager notificationManager;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    notificationManager =
        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
  }

  @Test
  public void service_sessionIdleNoMedia_createsNoNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Give the service a chance to create a notification.
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_sessionIdleWithMedia_createsNoNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Add media and give the service a chance to create a notification.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_sessionIdleWithMediaShowAlways_createsNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Add media and give the service a chance to create a notification.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    service.setShowNotificationForIdlePlayer(
        MediaSessionService.SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS);
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNotNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_sessionIdleWithMediaShowNever_createsNoNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Add media and give the service a chance to create a notification.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    service.setShowNotificationForIdlePlayer(
        MediaSessionService.SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER);
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_sessionIdleAfterNonIdleWithMedia_createsNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Add media and give the service a chance to create a notification and then stop the player.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    ShadowLooper.idleMainLooper();
    player.stop();
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNotNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_sessionIdleAfterNonIdleWithMediaShowAlways_createsNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Add media and give the service a chance to create a notification and then stop the player.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    ShadowLooper.idleMainLooper();
    player.stop();
    service.setShowNotificationForIdlePlayer(
        MediaSessionService.SHOW_NOTIFICATION_FOR_IDLE_PLAYER_ALWAYS);
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNotNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_sessionIdleAfterNonIdleWithMediaShowNever_clearsNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Add media and give the service a chance to create a notification and then stop the player.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    ShadowLooper.idleMainLooper();
    player.stop();
    service.setShowNotificationForIdlePlayer(
        MediaSessionService.SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER);
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_sessionIdleAfterNonIdleWithoutMedia_clearsNotification() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);

    // Add media and give the service a chance to create a notification and then clear the playlist.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    ShadowLooper.idleMainLooper();
    player.stop();
    player.clearMediaItems();
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2000)).isNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void service_multipleSessionsOnMainThread_createsNotificationForEachSession() {
    ExoPlayer player1 = new TestExoPlayerBuilder(context).build();
    ExoPlayer player2 = new TestExoPlayerBuilder(context).build();
    MediaSession session1 = new MediaSession.Builder(context, player1).setId("1").build();
    MediaSession session2 = new MediaSession.Builder(context, player2).setId("2").build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            session -> 2000 + Integer.parseInt(session.getId()),
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));

    service.addSession(session1);
    service.addSession(session2);
    // Start the players so that we also create notifications for them.
    player1.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player1.prepare();
    player1.play();
    player2.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player2.prepare();
    player2.play();
    ShadowLooper.idleMainLooper();

    assertThat(getStatusBarNotification(2001)).isNotNull();
    assertThat(getStatusBarNotification(2002)).isNotNull();

    session1.release();
    session2.release();
    player1.release();
    player2.release();
    serviceController.destroy();
  }

  @Test
  public void service_multipleSessionsOnDifferentThreads_createsNotificationForEachSession()
      throws Exception {
    HandlerThread thread1 = new HandlerThread("player1");
    HandlerThread thread2 = new HandlerThread("player2");
    thread1.start();
    thread2.start();
    ExoPlayer player1 = new TestExoPlayerBuilder(context).setLooper(thread1.getLooper()).build();
    ExoPlayer player2 = new TestExoPlayerBuilder(context).setLooper(thread2.getLooper()).build();
    MediaSession session1 = new MediaSession.Builder(context, player1).setId("1").build();
    MediaSession session2 = new MediaSession.Builder(context, player2).setId("2").build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            session -> 2000 + Integer.parseInt(session.getId()),
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session1);
    service.addSession(session2);
    // Start the players so that we also create notifications for them.
    new Handler(thread1.getLooper())
        .post(() -> {
          player1.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
          player1.prepare();
          player1.play();
        });
    new Handler(thread2.getLooper())
        .post(() -> {
          player2.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
          player2.prepare();
          player2.play();
        });
    runMainLooperUntil(() -> notificationManager.getActiveNotifications().length == 2);

    assertThat(getStatusBarNotification(2001)).isNotNull();
    assertThat(getStatusBarNotification(2002)).isNotNull();

    session1.release();
    session2.release();
    new Handler(thread1.getLooper()).post(player1::release);
    new Handler(thread2.getLooper()).post(player2::release);
    thread1.quit();
    thread2.quit();
    serviceController.destroy();
  }

  @SuppressWarnings("deprecation") // Testing deprecated customLayout
  @Test
  public void mediaNotificationController_setCustomLayout_correctNotificationActions()
      throws TimeoutException {
    SessionCommand command1 = new SessionCommand("command1", Bundle.EMPTY);
    SessionCommand command2 = new SessionCommand("command2", Bundle.EMPTY);
    SessionCommand command3 = new SessionCommand("command3", Bundle.EMPTY);
    SessionCommand command4 = new SessionCommand("command4", Bundle.EMPTY);
    CommandButton button1 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction1")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command1)
            .build();
    CommandButton button2 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction2")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command2)
            .build();
    CommandButton button3 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction3")
            .setEnabled(false)
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command3)
            .build();
    CommandButton button4 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction4")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command4)
            .build();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session =
        new MediaSession.Builder(context, player)
            .setCustomLayout(ImmutableList.of(button1, button2, button3, button4))
            .setCallback(
                new MediaSession.Callback() {
                  @Override
                  public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                      MediaSession session, MediaSession.ControllerInfo controller) {
                    if (session.isMediaNotificationController(controller)) {
                      return immediateFuture(
                          new MediaSession.ConnectionResult.AcceptedResultBuilder(
                                  session, controller)
                              .setAvailableSessionCommands(
                                  MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                                      .buildUpon()
                                      .add(command1)
                                      .add(command2)
                                      .add(command3)
                                      .build())
                              .build());
                    }
                    return immediateFuture(
                        new MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                            .build());
                  }
                })
            .build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            mediaSession -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);
    // Play media to create a notification.
    player.setMediaItems(
        ImmutableList.of(
            MediaItem.fromUri("asset:///media/mp4/sample.mp4"),
            MediaItem.fromUri("asset:///media/mp4/sample.mp4")));
    player.prepare();
    player.play();
    runMainLooperUntil(() -> notificationManager.getActiveNotifications().length == 1);

    StatusBarNotification mediaNotification = getStatusBarNotification(2000);

    assertThat(mediaNotification.getNotification().actions).hasLength(5);
    assertThat(mediaNotification.getNotification().actions[0].title.toString())
        .isEqualTo("Seek to previous item");
    assertThat(mediaNotification.getNotification().actions[1].title.toString()).isEqualTo("Pause");
    assertThat(mediaNotification.getNotification().actions[2].title.toString())
        .isEqualTo("Seek to next item");
    assertThat(mediaNotification.getNotification().actions[3].title.toString())
        .isEqualTo("customAction1");
    assertThat(mediaNotification.getNotification().actions[4].title.toString())
        .isEqualTo("customAction2");

    player.pause();
    session.setCustomLayout(
        session.getMediaNotificationControllerInfo(), ImmutableList.of(button2));
    ShadowLooper.idleMainLooper();
    mediaNotification = getStatusBarNotification(2000);

    assertThat(mediaNotification.getNotification().actions).hasLength(4);
    assertThat(mediaNotification.getNotification().actions[0].title.toString())
        .isEqualTo("Seek to previous item");
    assertThat(mediaNotification.getNotification().actions[1].title.toString()).isEqualTo("Play");
    assertThat(mediaNotification.getNotification().actions[2].title.toString())
        .isEqualTo("Seek to next item");
    assertThat(mediaNotification.getNotification().actions[3].title.toString())
        .isEqualTo("customAction2");
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void mediaNotificationController_setMediaButtonPreferences_correctNotificationActions()
      throws TimeoutException {
    SessionCommand command1 = new SessionCommand("command1", Bundle.EMPTY);
    SessionCommand command2 = new SessionCommand("command2", Bundle.EMPTY);
    SessionCommand command3 = new SessionCommand("command3", Bundle.EMPTY);
    SessionCommand command4 = new SessionCommand("command4", Bundle.EMPTY);
    CommandButton button1 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction1")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command1)
            .build();
    CommandButton button2 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction2")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command2)
            .build();
    CommandButton button3 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction3")
            .setEnabled(false)
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command3)
            .build();
    CommandButton button4 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction4")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command4)
            .build();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session =
        new MediaSession.Builder(context, player)
            .setMediaButtonPreferences(ImmutableList.of(button1, button2, button3, button4))
            .setCallback(
                new MediaSession.Callback() {
                  @Override
                  public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                      MediaSession session, MediaSession.ControllerInfo controller) {
                    if (session.isMediaNotificationController(controller)) {
                      return immediateFuture(
                          new MediaSession.ConnectionResult.AcceptedResultBuilder(
                                  session, controller)
                              .setAvailableSessionCommands(
                                  MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                                      .buildUpon()
                                      .add(command1)
                                      .add(command2)
                                      .add(command3)
                                      .build())
                              .build());
                    }
                    return immediateFuture(
                        new MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                            .build());
                  }
                })
            .build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            mediaSession -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);
    // Play media to create a notification.
    player.setMediaItems(
        ImmutableList.of(
            MediaItem.fromUri("asset:///media/mp4/sample.mp4"),
            MediaItem.fromUri("asset:///media/mp4/sample.mp4")));
    player.prepare();
    player.play();
    runMainLooperUntil(() -> notificationManager.getActiveNotifications().length == 1);

    StatusBarNotification mediaNotification = getStatusBarNotification(2000);

    assertThat(mediaNotification.getNotification().actions).hasLength(5);
    assertThat(mediaNotification.getNotification().actions[0].title.toString())
        .isEqualTo("Seek to previous item");
    assertThat(mediaNotification.getNotification().actions[1].title.toString()).isEqualTo("Pause");
    assertThat(mediaNotification.getNotification().actions[2].title.toString())
        .isEqualTo("Seek to next item");
    assertThat(mediaNotification.getNotification().actions[3].title.toString())
        .isEqualTo("customAction1");
    assertThat(mediaNotification.getNotification().actions[4].title.toString())
        .isEqualTo("customAction2");

    player.pause();
    session.setMediaButtonPreferences(
        session.getMediaNotificationControllerInfo(), ImmutableList.of(button2));
    ShadowLooper.idleMainLooper();
    mediaNotification = getStatusBarNotification(2000);

    assertThat(mediaNotification.getNotification().actions).hasLength(4);
    assertThat(mediaNotification.getNotification().actions[0].title.toString())
        .isEqualTo("Seek to previous item");
    assertThat(mediaNotification.getNotification().actions[1].title.toString()).isEqualTo("Play");
    assertThat(mediaNotification.getNotification().actions[2].title.toString())
        .isEqualTo("Seek to next item");
    assertThat(mediaNotification.getNotification().actions[3].title.toString())
        .isEqualTo("customAction2");
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void mediaNotificationController_setAvailableCommands_correctNotificationActions()
      throws TimeoutException {
    SessionCommand command1 = new SessionCommand("command1", Bundle.EMPTY);
    SessionCommand command2 = new SessionCommand("command2", Bundle.EMPTY);
    CommandButton button1 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction1")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command1)
            .build();
    CommandButton button2 =
        new CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName("customAction2")
            .setCustomIconResId(R.drawable.media3_notification_small_icon)
            .setSessionCommand(command2)
            .build();
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session =
        new MediaSession.Builder(context, player)
            .setId("1")
            .setMediaButtonPreferences(ImmutableList.of(button1, button2))
            .setCallback(
                new MediaSession.Callback() {
                  @Override
                  public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                      MediaSession session, MediaSession.ControllerInfo controller) {
                    if (session.isMediaNotificationController(controller)) {
                      return immediateFuture(
                          new MediaSession.ConnectionResult.AcceptedResultBuilder(
                                  session, controller)
                              .setAvailableSessionCommands(
                                  MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                                      .buildUpon()
                                      .add(command2)
                                      .build())
                              .build());
                    }
                    return immediateFuture(
                        new MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                            .build());
                  }
                })
            .build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            mediaSession -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);
    // Start the players so that we also create notifications for them.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    player.play();
    runMainLooperUntil(() -> notificationManager.getActiveNotifications().length == 1);

    StatusBarNotification mediaNotification = getStatusBarNotification(2000);

    assertThat(mediaNotification.getNotification().actions[0].title.toString())
        .isEqualTo("Seek to previous item");
    assertThat(mediaNotification.getNotification().actions[1].title.toString()).isEqualTo("Pause");
    assertThat(mediaNotification.getNotification().actions[2].title.toString())
        .isEqualTo("customAction2");

    player.pause();
    session.setAvailableCommands(
        session.getMediaNotificationControllerInfo(),
        MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
            .buildUpon()
            .add(command1)
            .add(command2)
            .build(),
        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS);
    ShadowLooper.idleMainLooper();
    mediaNotification = getStatusBarNotification(2000);

    assertThat(mediaNotification.getNotification().actions).hasLength(4);
    assertThat(mediaNotification.getNotification().actions[0].title.toString())
        .isEqualTo("Seek to previous item");
    assertThat(mediaNotification.getNotification().actions[1].title.toString()).isEqualTo("Play");
    assertThat(mediaNotification.getNotification().actions[2].title.toString())
        .isEqualTo("customAction1");
    assertThat(mediaNotification.getNotification().actions[3].title.toString())
        .isEqualTo("customAction2");

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void setMediaNotificationProvider_afterSetForegroundServiceTimeoutMs_usesCustomProvider()
      throws TimeoutException {
    Context context = ApplicationProvider.getApplicationContext();
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();

    service.setForegroundServiceTimeoutMs(100);
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ mediaSession -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);
    // Start a player to trigger notification creation.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    player.play();
    runMainLooperUntil(() -> notificationManager.getActiveNotifications().length == 1);

    assertThat(getStatusBarNotification(/* notificationId= */ 2000)).isNotNull();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_mediaButtonEvent_pausedByMediaNotificationController()
      throws InterruptedException {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    AtomicReference<MediaSession> session = new AtomicReference<>();
    CountDownLatch latch = new CountDownLatch(1);
    ForwardingPlayer forwardingPlayer =
        new ForwardingPlayer(player) {
          @Override
          public void pause() {
            super.pause();
            if (session
                .get()
                .isMediaNotificationController(session.get().getControllerForCurrentRequest())) {
              latch.countDown();
            }
          }
        };
    session.set(new MediaSession.Builder(context, forwardingPlayer).build());
    Intent playIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
    playIntent.setData(session.get().getUri());
    playIntent.putExtra(
        Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE));
    ServiceController<TestService> serviceController =
        Robolectric.buildService(TestService.class, playIntent);
    TestService service = serviceController.create().get();
    service.addSession(session.get());
    player.setMediaItems(ImmutableList.of(MediaItem.fromUri("asset:///media/mp4/sample.mp4")));
    player.play();
    player.prepare();

    serviceController.startCommand(/* flags= */ 0, /* startId= */ 0);

    assertThat(latch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(player.getPlayWhenReady()).isFalse();
    session.get().release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_playbackResumption_calledByMediaNotificationController(
      @TestParameter PlayPauseEvent playPauseEvent)
      throws InterruptedException, ExecutionException, TimeoutException {
    Intent playIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
    playIntent.putExtra(
        Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_DOWN, playPauseEvent.keyCode));
    ServiceController<TestServiceWithPlaybackResumption> serviceController =
        Robolectric.buildService(TestServiceWithPlaybackResumption.class, playIntent);
    TestServiceWithPlaybackResumption service = serviceController.create().get();
    service.setMediaItems(
        ImmutableList.of(
            new MediaItem.Builder()
                .setMediaId("media-id-0")
                .setUri("asset:///media/mp4/sample.mp4")
                .build()));
    MediaController controller =
        new MediaController.Builder(context, service.session.getToken())
            .buildAsync()
            .get(TIMEOUT_MS, MILLISECONDS);
    CountDownLatch latch = new CountDownLatch(1);
    controller.addListener(
        new Player.Listener() {
          @Override
          public void onEvents(Player player, Player.Events events) {
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)
                && player.getMediaItemCount() == 1
                && player.getCurrentMediaItem().mediaId.equals("media-id-0")
                && events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                && player.getPlayWhenReady()
                && events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
                && player.getPlaybackState() == Player.STATE_BUFFERING) {
              latch.countDown();
            }
          }
        });

    serviceController.startCommand(/* flags= */ 0, /* startId= */ 0);

    assertThat(latch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    assertThat(service.callers).hasSize(1);
    assertThat(service.session.isMediaNotificationController(service.callers.get(0))).isTrue();
    controller.release();
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_customCommands_deliveredByMediaNotificationController()
      throws InterruptedException {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    AtomicReference<MediaSession> sessionRef = new AtomicReference<>();
    SessionCommand expectedCustomCommand = new SessionCommand("enable_shuffle", Bundle.EMPTY);
    CountDownLatch latch = new CountDownLatch(1);
    sessionRef.set(
        new MediaSession.Builder(context, player)
            .setCallback(
                new MediaSession.Callback() {
                  @Override
                  public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                      MediaSession session, MediaSession.ControllerInfo controller) {
                    if (session.getUri().equals(sessionRef.get().getUri())
                        && session.isMediaNotificationController(controller)) {
                      return immediateFuture(
                          new MediaSession.ConnectionResult.AcceptedResultBuilder(
                                  session, controller)
                              .setAvailableSessionCommands(
                                  new SessionCommands.Builder().add(expectedCustomCommand).build())
                              .build());
                    } else {
                      return immediateFuture(MediaSession.ConnectionResult.reject());
                    }
                  }

                  @Override
                  public ListenableFuture<SessionResult> onCustomCommand(
                      MediaSession session,
                      MediaSession.ControllerInfo controller,
                      SessionCommand customCommand,
                      Bundle args) {
                    if (session.getUri().equals(sessionRef.get().getUri())
                        && session.isMediaNotificationController(controller)
                        && customCommand.equals(expectedCustomCommand)
                        && customCommand
                            .customExtras
                            .getString("expectedKey", /* defaultValue= */ "")
                            .equals("expectedValue")
                        && args.getString("expectedKey", /* defaultValue= */ "")
                            .equals("expectedValue")) {
                      latch.countDown();
                    }
                    return immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
                  }
                })
            .build());
    MediaSession session = sessionRef.get();
    Intent customCommandIntent = new Intent("androidx.media3.session.CUSTOM_NOTIFICATION_ACTION");
    customCommandIntent.setData(session.getUri());
    customCommandIntent.putExtra(
        "androidx.media3.session.EXTRAS_KEY_CUSTOM_NOTIFICATION_ACTION", "enable_shuffle");
    Bundle extras = new Bundle();
    extras.putString("expectedKey", "expectedValue");
    customCommandIntent.putExtra(
        "androidx.media3.session.EXTRAS_KEY_CUSTOM_NOTIFICATION_ACTION_EXTRAS", extras);
    ServiceController<TestService> serviceController =
        Robolectric.buildService(TestService.class, customCommandIntent);
    TestService service = serviceController.create().get();
    service.addSession(session);

    serviceController.startCommand(/* flags= */ 0, /* startId= */ 0);

    assertThat(latch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void triggerNotificationUpdate_callsNotificationProvider() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    DefaultMediaNotificationProvider defaultProvider =
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID);
    AtomicInteger counter = new AtomicInteger();
    service.setMediaNotificationProvider(
        new MediaNotification.Provider() {
          @Override
          public MediaNotification createNotification(
              MediaSession mediaSession,
              ImmutableList<CommandButton> mediaButtonPreferences,
              MediaNotification.ActionFactory actionFactory,
              Callback onNotificationChangedCallback) {
            MediaNotification notification =
                defaultProvider.createNotification(
                    mediaSession,
                    mediaButtonPreferences,
                    actionFactory,
                    onNotificationChangedCallback);
            return new MediaNotification(
                notification.notificationId,
                new NotificationCompat.Builder(service, notification.notification)
                    .setTicker(Integer.toString(counter.incrementAndGet()))
                    .build());
          }

          @Override
          public boolean handleCustomCommand(MediaSession session, String action, Bundle extras) {
            return defaultProvider.handleCustomCommand(session, action, extras);
          }

          @Override
          public NotificationChannelInfo getNotificationChannelInfo() {
            return new NotificationChannelInfo(
                DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                context.getString(
                    DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
          }
        });
    service.addSession(session);
    // Add media and give the service a chance to create an initial notification.
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    ShadowLooper.idleMainLooper();

    String tickerBeforeTriggerNotificationUpdate =
        getStatusBarNotification(2000).getNotification().tickerText.toString();
    service.triggerNotificationUpdate();
    ShadowLooper.idleMainLooper();
    String tickerAfterTriggerNotificationUpdate =
        getStatusBarNotification(2000).getNotification().tickerText.toString();

    assertThat(tickerAfterTriggerNotificationUpdate)
        .isNotEqualTo(tickerBeforeTriggerNotificationUpdate);

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void
      triggerNotificationUpdate_beforeMediaNotificationControllerConnected_updatesNotificationOnceConnected() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    SettableFuture<MediaSession.ConnectionResult> connectionResultFuture = SettableFuture.create();
    MediaSession session =
        new MediaSession.Builder(context, player)
            .setCallback(
                new MediaSession.Callback() {
                  @Override
                  public ListenableFuture<MediaSession.ConnectionResult> onConnectAsync(
                      MediaSession session, MediaSession.ControllerInfo controller) {
                    if (session.isMediaNotificationController(controller)) {
                      return connectionResultFuture;
                    }
                    return immediateFuture(
                        new MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                            .build());
                  }
                })
            .build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setMediaNotificationProvider(
        new DefaultMediaNotificationProvider(
            service,
            /* notificationIdProvider= */ unused -> 2000,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
            DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID));
    service.addSession(session);
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    ShadowLooper.idleMainLooper();

    service.triggerNotificationUpdate();
    ShadowLooper.idleMainLooper();
    StatusBarNotification notificationBeforeConnected = getStatusBarNotification(2000);

    connectionResultFuture.set(
        MediaSession.ConnectionResult.accept(
            MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
            MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS));
    ShadowLooper.idleMainLooper();

    StatusBarNotification notificationAfterConnected = getStatusBarNotification(2000);
    assertThat(notificationBeforeConnected).isNull();
    assertThat(notificationAfterConnected).isNotNull();
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_nullIntent_addsSessionFromOnGetSessionAndConnectsNotification()
      throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.session = session;

    int startResult = service.onStartCommand(/* intent= */ null, /* flags= */ 0, /* startId= */ 1);
    ShadowLooper.idleMainLooper();
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    player.play();
    runMainLooperUntil(service::isPlaybackOngoing);

    assertThat(startResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(service.onGetSessionCallers).hasSize(1);
    MediaSession.ControllerInfo caller = service.onGetSessionCallers.get(0);
    assertThat(caller.getPackageName())
        .isEqualTo(MediaSession.ControllerInfo.FALLBACK_PACKAGE_NAME);
    assertThat(
            caller
                .getConnectionHints()
                .getString(MediaSessionService.CONNECTION_HINT_KEY_CONTROLLER_INFO_TYPE))
        .isEqualTo(MediaSession.ControllerInfo.TYPE_CRASH_RECOVERY);
    assertThat(
            caller
                .getConnectionHints()
                .containsKey(MediaSessionService.CONNECTION_HINT_KEY_INTENT_EXTRAS))
        .isFalse();
    assertThat(
            caller
                .getConnectionHints()
                .containsKey(MediaSessionService.CONNECTION_HINT_KEY_SESSION_ID))
        .isFalse();
    assertThat(service.getSessions()).containsExactly(session);
    assertThat(session.getMediaNotificationControllerInfo()).isNotNull();
    assertThat(service.isPlaybackOngoing()).isTrue();

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_nullIntentWithExistingSession_doesNotCallOnGetSession() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.session = session;
    service.addSession(session);

    int startResult = service.onStartCommand(/* intent= */ null, /* flags= */ 0, /* startId= */ 1);
    ShadowLooper.idleMainLooper();

    assertThat(startResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(service.onGetSessionCallers).isEmpty();
    assertThat(service.getSessions()).containsExactly(session);

    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_nullIntentWhenOnGetSessionReturnsNull_stopsService() {
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();

    int startResult = service.onStartCommand(/* intent= */ null, /* flags= */ 0, /* startId= */ 1);
    ShadowLooper.idleMainLooper();

    assertThat(startResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(service.onGetSessionCallers).hasSize(1);
    MediaSession.ControllerInfo caller = service.onGetSessionCallers.get(0);
    assertThat(caller.getPackageName())
        .isEqualTo(MediaSession.ControllerInfo.FALLBACK_PACKAGE_NAME);
    assertThat(
            caller
                .getConnectionHints()
                .getString(MediaSessionService.CONNECTION_HINT_KEY_CONTROLLER_INFO_TYPE))
        .isEqualTo(MediaSession.ControllerInfo.TYPE_CRASH_RECOVERY);
    assertThat(service.getSessions()).isEmpty();
    assertThat(Shadows.shadowOf(service).isStoppedBySelf()).isTrue();
    assertThat(Shadows.shadowOf(service).getStopSelfId()).isEqualTo(1);
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_mediaButtonRejected_stopsSelfWithStartId() {
    Intent mediaButtonIntent = new Intent(Intent.ACTION_MEDIA_BUTTON);
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();

    int firstStartResult =
        service.onStartCommand(mediaButtonIntent, /* flags= */ 0, /* startId= */ 3);
    int firstStopSelfId = Shadows.shadowOf(service).getStopSelfId();
    int secondStartResult =
        service.onStartCommand(mediaButtonIntent, /* flags= */ 0, /* startId= */ 4);

    assertThat(firstStartResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(secondStartResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(Shadows.shadowOf(service).isStoppedBySelf()).isTrue();
    assertThat(Shadows.shadowOf(service).isForegroundStopped()).isTrue();
    assertThat(firstStopSelfId).isEqualTo(3);
    assertThat(Shadows.shadowOf(service).getStopSelfId()).isEqualTo(4);
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_nullCustomAction_stopsSelfWithStartId() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    Intent customIntent = new Intent("androidx.media3.session.CUSTOM_NOTIFICATION_ACTION");
    customIntent.setData(session.getUri());
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.addSession(session);

    int startResult = service.onStartCommand(customIntent, /* flags= */ 0, /* startId= */ 5);

    assertThat(startResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(Shadows.shadowOf(service).isStoppedBySelf()).isTrue();
    assertThat(Shadows.shadowOf(service).isForegroundStopped()).isTrue();
    assertThat(Shadows.shadowOf(service).getStopSelfId()).isEqualTo(5);
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_staleSelfIntent_stopsSelfWithStartId() {
    Intent staleSelfIntent =
        new Intent().putExtra(MediaNotificationManager.SELF_INTENT_UID_KEY, "stale-uid");
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();

    int startResult = service.onStartCommand(staleSelfIntent, /* flags= */ 0, /* startId= */ 7);

    assertThat(startResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(Shadows.shadowOf(service).isStoppedBySelf()).isTrue();
    assertThat(Shadows.shadowOf(service).isForegroundStopped()).isTrue();
    assertThat(Shadows.shadowOf(service).getStopSelfId()).isEqualTo(7);
    serviceController.destroy();
  }

  @Test
  public void onStartCommand_rejectedThenPlaybackPaused_keepsForegroundServiceTimeout()
      throws Exception {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.setForegroundServiceTimeoutMs(10_000);
    int startResult =
        service.onStartCommand(
            new Intent(Intent.ACTION_MEDIA_BUTTON), /* flags= */ 0, /* startId= */ 1);
    service.addSession(session);
    player.setMediaItem(MediaItem.fromUri("asset:///media/mp4/sample.mp4"));
    player.prepare();
    player.play();
    runMainLooperUntil(service::isPlaybackOngoing);

    player.pause();
    ShadowLooper.idleMainLooper();

    assertThat(startResult).isEqualTo(MediaSessionService.START_STICKY);
    assertThat(Shadows.shadowOf(service).isForegroundStopped()).isFalse();
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void
      legacyStubCreateControllerInfo_unresolvableEnabledNotificationListener_isTrustedAndVerified(
          @TestParameter boolean isLibrarySession) {
    String notificationListenerPackage = "com.example.notificationlistener";
    int notificationListenerUid = Process.myUid() == 10101 ? 10111 : 10101;
    Settings.Secure.putString(
        context.getContentResolver(),
        "enabled_notification_listeners",
        new ComponentName(notificationListenerPackage, "ListenerService").flattenToString());
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = createSession(player, isLibrarySession);
    MediaSessionServiceLegacyStub legacyStub =
        session
            .getImpl()
            .createLegacyBrowserService(
                session.getImpl().getMediaSessionLegacyStub().getSessionCompat().getSessionToken());
    RemoteUserInfo remoteUserInfo =
        new RemoteUserInfo(notificationListenerPackage, /* pid= */ 1234, notificationListenerUid);

    MediaSession.ControllerInfo controllerInfo =
        legacyStub.createControllerInfo(remoteUserInfo, Bundle.EMPTY);

    assertThat(controllerInfo.getPackageName()).isEqualTo(notificationListenerPackage);
    assertThat(controllerInfo.isPackageNameVerified()).isTrue();
    assertThat(controllerInfo.isTrusted()).isTrue();
    legacyStub.onDestroy();
    session.release();
    player.release();
  }

  @Test
  public void
      legacyStubCreateControllerInfo_unresolvableEnabledNotificationListenerInDifferentUser_isUntrustedAndVerified(
          @TestParameter boolean isLibrarySession) {
    String notificationListenerPackage = "com.example.notificationlistener";
    int notificationListenerUid = Process.myUid() == 10101 ? 10111 : 10101;
    int otherUserUid = 10 * 100_000 + notificationListenerUid;
    Settings.Secure.putString(
        context.getContentResolver(),
        "enabled_notification_listeners",
        new ComponentName(notificationListenerPackage, "ListenerService").flattenToString());
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = createSession(player, isLibrarySession);
    MediaSessionServiceLegacyStub legacyStub =
        session
            .getImpl()
            .createLegacyBrowserService(
                session.getImpl().getMediaSessionLegacyStub().getSessionCompat().getSessionToken());
    RemoteUserInfo remoteUserInfo =
        new RemoteUserInfo(notificationListenerPackage, /* pid= */ 1234, otherUserUid);

    MediaSession.ControllerInfo controllerInfo =
        legacyStub.createControllerInfo(remoteUserInfo, Bundle.EMPTY);

    assertThat(controllerInfo.getPackageName()).isEqualTo(notificationListenerPackage);
    assertThat(controllerInfo.isPackageNameVerified()).isTrue();
    assertThat(controllerInfo.isTrusted()).isFalse();
    legacyStub.onDestroy();
    session.release();
    player.release();
  }

  @Test
  public void
      legacyStubCreateControllerInfo_unresolvableNonNotificationListener_isUntrustedAndVerified(
          @TestParameter boolean isLibrarySession) {
    int untrustedUid = Process.myUid() == 10303 ? 10304 : 10303;
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = createSession(player, isLibrarySession);
    MediaSessionServiceLegacyStub legacyStub =
        session
            .getImpl()
            .createLegacyBrowserService(
                session.getImpl().getMediaSessionLegacyStub().getSessionCompat().getSessionToken());
    RemoteUserInfo remoteUserInfo =
        new RemoteUserInfo(
            /* packageName= */ "com.example.untrusted", /* pid= */ 1234, untrustedUid);

    MediaSession.ControllerInfo controllerInfo =
        legacyStub.createControllerInfo(remoteUserInfo, Bundle.EMPTY);

    assertThat(controllerInfo.getPackageName()).isEqualTo("com.example.untrusted");
    assertThat(controllerInfo.isPackageNameVerified()).isTrue();
    assertThat(controllerInfo.isTrusted()).isFalse();
    legacyStub.onDestroy();
    session.release();
    player.release();
  }

  @Test
  public void serviceBinderConnect_fromEnabledNotificationListener_isTrustedAndVerified(
      @TestParameter boolean isLibrarySession, @TestParameter boolean isApplicationInfoResolvable)
      throws Exception {
    String notificationListenerPackage = "com.example.notificationlistener";
    int notificationListenerUid = Process.myUid() == 10101 ? 10111 : 10101;
    if (isApplicationInfoResolvable) {
      installPackage(notificationListenerPackage, notificationListenerUid);
    } else {
      shadowOf(context.getPackageManager())
          .setPackagesForUid(notificationListenerUid, notificationListenerPackage);
    }
    Settings.Secure.putString(
        context.getContentResolver(),
        "enabled_notification_listeners",
        new ComponentName(notificationListenerPackage, "ListenerService").flattenToString());
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = createSession(player, isLibrarySession);
    MediaController controller =
        new MediaController.Builder(context, session.getToken())
            .buildAsync()
            .get(TIMEOUT_MS, MILLISECONDS);
    IMediaController caller = controller.getBinder();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.session = session;
    IBinder serviceIbinder =
        checkNotNull(service.onBind(new Intent(MediaSessionService.SERVICE_INTERFACE)));
    IMediaSessionService serviceBinder = IMediaSessionService.Stub.asInterface(serviceIbinder);
    ShadowBinder.setCallingUid(notificationListenerUid);

    try {
      serviceBinder.connect(
          caller,
          new ConnectionRequest(
                  notificationListenerPackage,
                  /* pid= */ 1234,
                  /* connectionHints= */ Bundle.EMPTY,
                  /* maxCommandsForMediaItems= */ 0)
              .toBundle());
      ShadowLooper.idleMainLooper();
    } finally {
      ShadowBinder.reset();
    }

    assertThat(service.onGetSessionCallers).hasSize(1);
    MediaSession.ControllerInfo callerInfo = service.onGetSessionCallers.get(0);
    assertThat(callerInfo.getPackageName()).isEqualTo(notificationListenerPackage);
    assertThat(callerInfo.getUid()).isEqualTo(notificationListenerUid);
    assertThat(callerInfo.isPackageNameVerified()).isTrue();
    assertThat(callerInfo.isTrusted()).isTrue();
    controller.release();
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void
      serviceBinderConnect_fromEnabledNotificationListenerInDifferentUser_isUntrustedAndVerified(
          @TestParameter boolean isLibrarySession) throws Exception {
    String notificationListenerPackage = "com.example.notificationlistener";
    int notificationListenerUid = Process.myUid() == 10101 ? 10111 : 10101;
    int otherUserUid = 10 * 100_000 + notificationListenerUid;
    shadowOf(context.getPackageManager())
        .setPackagesForUid(otherUserUid, notificationListenerPackage);
    Settings.Secure.putString(
        context.getContentResolver(),
        "enabled_notification_listeners",
        new ComponentName(notificationListenerPackage, "ListenerService").flattenToString());
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = createSession(player, isLibrarySession);
    MediaController controller =
        new MediaController.Builder(context, session.getToken())
            .buildAsync()
            .get(TIMEOUT_MS, MILLISECONDS);
    IMediaController caller = controller.getBinder();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.session = session;
    IBinder serviceIbinder =
        checkNotNull(service.onBind(new Intent(MediaSessionService.SERVICE_INTERFACE)));
    IMediaSessionService serviceBinder = IMediaSessionService.Stub.asInterface(serviceIbinder);
    ShadowBinder.setCallingUid(otherUserUid);

    try {
      serviceBinder.connect(
          caller,
          new ConnectionRequest(
                  notificationListenerPackage,
                  /* pid= */ 1234,
                  /* connectionHints= */ Bundle.EMPTY,
                  /* maxCommandsForMediaItems= */ 0)
              .toBundle());
      ShadowLooper.idleMainLooper();
    } finally {
      ShadowBinder.reset();
    }

    assertThat(service.onGetSessionCallers).hasSize(1);
    MediaSession.ControllerInfo callerInfo = service.onGetSessionCallers.get(0);
    assertThat(callerInfo.getPackageName()).isEqualTo(notificationListenerPackage);
    assertThat(callerInfo.getUid()).isEqualTo(otherUserUid);
    assertThat(callerInfo.isPackageNameVerified()).isTrue();
    assertThat(callerInfo.isTrusted()).isFalse();
    controller.release();
    session.release();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void release_withBoundLegacyBrowserService_releasesLegacyBrowserService() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.session = session;
    service.onBind(new Intent(MediaBrowserServiceCompat.SERVICE_INTERFACE));
    MediaSessionServiceLegacyStub legacyBrowserService =
        session.getImpl().getLegacyBrowserService();
    assertThat(legacyBrowserService).isNotNull();
    assertThat(legacyBrowserService.isReleased()).isFalse();

    session.release();
    ShadowLooper.idleMainLooper();

    assertThat(legacyBrowserService.isReleased()).isTrue();
    player.release();
    serviceController.destroy();
  }

  @Test
  public void getLegacyBrowserServiceBinder_afterRelease_returnsNullWithoutCreatingStub() {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaSession session = new MediaSession.Builder(context, player).build();
    session.release();
    ShadowLooper.idleMainLooper();

    @Nullable IBinder binder = session.getLegacyBrowserServiceBinder();

    assertThat(binder).isNull();
    assertThat(session.getImpl().getLegacyBrowserService()).isNull();
    player.release();
  }

  @Test
  public void release_withConnectedLegacyBrowser_removesControllersAndReleasesFutures()
      throws Exception {
    AtomicBoolean onDisconnectedCalled = new AtomicBoolean();
    ConnectedLegacyBrowser fixture =
        connectLegacyBrowser(
            "release_withConnectedLegacyBrowser",
            new RootLibraryCallback() {
              @Override
              public void onDisconnected(
                  MediaSession session, MediaSession.ControllerInfo controller) {
                onDisconnectedCalled.set(true);
              }
            });
    MediaSessionServiceLegacyStub legacyBrowserService =
        fixture.session.getImpl().getLegacyBrowserService();
    assertThat(legacyBrowserService).isNotNull();
    ConnectedControllersManager<RemoteUserInfo> controllersManager =
        legacyBrowserService.getConnectedControllersManager();
    assertThat(controllersManager.getConnectedControllers()).hasSize(1);
    MediaSession.ControllerInfo controller = controllersManager.getConnectedControllers().get(0);
    SequencedFutureManager.SequencedFuture<SessionResult> pendingFuture =
        controllersManager
            .getSequencedFutureManager(controller)
            .createSequencedFuture(new SessionResult(SessionError.ERROR_SESSION_DISCONNECTED));
    assertThat(pendingFuture.isDone()).isFalse();

    fixture.session.release();
    ShadowLooper.idleMainLooper();

    assertThat(controllersManager.getConnectedControllers()).isEmpty();
    assertThat(pendingFuture.isDone()).isTrue();
    assertThat(pendingFuture.get().resultCode).isEqualTo(SessionError.ERROR_SESSION_DISCONNECTED);
    assertThat(onDisconnectedCalled.get()).isFalse();
    fixture.release();
  }

  @Test
  public void frameworkLoad_afterSessionRelease_returnsNullWithoutCallingLibraryCallback() {
    AtomicBoolean onGetChildrenCalled = new AtomicBoolean();
    AtomicBoolean onGetItemCalled = new AtomicBoolean();
    MediaItem mediaItem =
        new MediaItem.Builder()
            .setMediaId("child_id")
            .setMediaMetadata(
                new MediaMetadata.Builder().setIsBrowsable(false).setIsPlayable(true).build())
            .build();
    ConnectedLegacyBrowser fixture =
        connectLegacyBrowser(
            "frameworkLoad_afterSessionRelease",
            new RootLibraryCallback() {
              @Override
              public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetChildren(
                  MediaLibrarySession session,
                  MediaSession.ControllerInfo browser,
                  String parentId,
                  int page,
                  int pageSize,
                  @Nullable LibraryParams params) {
                onGetChildrenCalled.set(true);
                return immediateFuture(
                    LibraryResult.ofItemList(ImmutableList.of(mediaItem), params));
              }

              @Override
              public ListenableFuture<LibraryResult<MediaItem>> onGetItem(
                  MediaLibrarySession session,
                  MediaSession.ControllerInfo browser,
                  String mediaId) {
                onGetItemCalled.set(true);
                return immediateFuture(LibraryResult.ofItem(mediaItem, /* params= */ null));
              }
            });
    fixture.session.release();
    ShadowLooper.idleMainLooper();
    MediaBrowser.SubscriptionCallback subscriptionCallback =
        spy(new MediaBrowser.SubscriptionCallback() {});
    MediaBrowser.ItemCallback itemCallback = mock(MediaBrowser.ItemCallback.class);

    fixture.browser.subscribe("parent_id", subscriptionCallback);
    fixture.browser.getItem("item_id", itemCallback);
    ShadowLooper.idleMainLooper();

    assertThat(onGetChildrenCalled.get()).isFalse();
    assertThat(onGetItemCalled.get()).isFalse();
    verify(subscriptionCallback).onError("parent_id");
    verify(subscriptionCallback, never()).onChildrenLoaded(any(), any());
    if (SDK_INT >= 26) {
      verify(itemCallback).onItemLoaded(/* item= */ null);
      verify(itemCallback, never()).onError(any());
    } else {
      verify(itemCallback).onError("item_id");
      verify(itemCallback, never()).onItemLoaded(any());
    }
    fixture.release();
  }

  @Test
  public void release_whenApplicationThreadDead_removesLegacyBrowserControllers() throws Exception {
    HandlerThread applicationThread = new HandlerThread("test-app-thread");
    applicationThread.start();
    SimpleBasePlayer player =
        new SimpleBasePlayer(applicationThread.getLooper()) {
          @Override
          protected State getState() {
            return new State.Builder().build();
          }
        };
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    service.session = session;
    service.onBind(new Intent(MediaBrowserServiceCompat.SERVICE_INTERFACE));
    MediaSessionServiceLegacyStub legacyBrowserService =
        session.getImpl().getLegacyBrowserService();
    assertThat(legacyBrowserService).isNotNull();
    ConnectedControllersManager<RemoteUserInfo> controllersManager =
        legacyBrowserService.getConnectedControllersManager();
    RemoteUserInfo browserInfo =
        new RemoteUserInfo(context.getPackageName(), /* pid= */ 1234, /* uid= */ 5678);
    MediaSession.ControllerInfo controller =
        legacyBrowserService.createControllerInfo(browserInfo, Bundle.EMPTY);
    AtomicReference<SequencedFutureManager.SequencedFuture<SessionResult>> pendingFutureRef =
        new AtomicReference<>();
    CountDownLatch addedLatch = new CountDownLatch(1);
    new Handler(applicationThread.getLooper())
        .post(() -> {
          controllersManager.addController(
              browserInfo,
              controller,
              MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
              MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS);
          pendingFutureRef.set(
              controllersManager
                  .getSequencedFutureManager(controller)
                  .createSequencedFuture(
                      new SessionResult(SessionError.ERROR_SESSION_DISCONNECTED)));
          addedLatch.countDown();
        });
    assertThat(addedLatch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    applicationThread.quit();
    applicationThread.join(TIMEOUT_MS);
    assertThat(applicationThread.isAlive()).isFalse();

    session.release();
    ShadowLooper.idleMainLooper();

    assertThat(legacyBrowserService.isReleased()).isTrue();
    assertThat(controllersManager.getConnectedControllers()).isEmpty();
    assertThat(pendingFutureRef.get().isDone()).isTrue();
    serviceController.destroy();
  }

  @Test
  public void notification_playbackSuppressionChanges_updatesActionAndChronometer() {
    FakePlayer player =
        new FakePlayer.Builder()
            .setPlaylist(
                ImmutableList.of(new SimpleBasePlayer.MediaItemData.Builder("uid").build()))
            .setPlayWhenReady(true)
            .setPlaybackState(Player.STATE_READY)
            .build();
    player.removeCommands(Player.COMMAND_SEEK_TO_PREVIOUS);
    MediaSession session = new MediaSession.Builder(context, player).build();
    ServiceController<TestService> serviceController = Robolectric.buildService(TestService.class);
    TestService service = serviceController.create().get();
    String pauseTitle = context.getString(R.string.media3_controls_pause_description);
    String playTitle = context.getString(R.string.media3_controls_play_description);
    try {
      service.addSession(session);
      ShadowLooper.idleMainLooper();
      StatusBarNotification initialNotification =
          getStatusBarNotification(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID);
      checkState(initialNotification != null);
      checkState(
          getActionTitles(initialNotification.getNotification())
              .equals(ImmutableList.of(pauseTitle)));
      checkState(NotificationCompat.getUsesChronometer(initialNotification.getNotification()));

      player.setPlaybackSuppressionReason(
          Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS);
      ShadowLooper.idleMainLooper();
      StatusBarNotification suppressedNotification =
          getStatusBarNotification(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID);
      player.setPlaybackSuppressionReason(Player.PLAYBACK_SUPPRESSION_REASON_NONE);
      ShadowLooper.idleMainLooper();
      StatusBarNotification resumedNotification =
          getStatusBarNotification(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID);

      assertThat(suppressedNotification).isNotNull();
      assertThat(getActionTitles(suppressedNotification.getNotification()))
          .containsExactly(playTitle);
      assertThat(NotificationCompat.getUsesChronometer(suppressedNotification.getNotification()))
          .isFalse();
      assertThat(resumedNotification).isNotNull();
      assertThat(getActionTitles(resumedNotification.getNotification()))
          .containsExactly(pauseTitle);
      assertThat(NotificationCompat.getUsesChronometer(resumedNotification.getNotification()))
          .isTrue();
    } finally {
      session.release();
      serviceController.destroy();
    }
  }

  private static ImmutableList<String> getActionTitles(Notification notification) {
    ImmutableList.Builder<String> titles = ImmutableList.builder();
    if (notification.actions != null) {
      for (Notification.Action action : notification.actions) {
        titles.add(String.valueOf(action.title));
      }
    }
    return titles.build();
  }

  private void installPackage(String packageName, int uid) {
    ApplicationInfo applicationInfo = new ApplicationInfo();
    applicationInfo.packageName = packageName;
    applicationInfo.uid = uid;
    PackageInfo packageInfo = new PackageInfo();
    packageInfo.packageName = packageName;
    packageInfo.applicationInfo = applicationInfo;
    shadowOf(context.getPackageManager()).installPackage(packageInfo);
  }

  private MediaSession createSession(ExoPlayer player, boolean isLibrarySession) {
    return isLibrarySession
        ? new MediaLibraryService.MediaLibrarySession.Builder(
                context, player, new MediaLibraryService.MediaLibrarySession.Callback() {})
            .build()
        : new MediaSession.Builder(context, player).build();
  }

  private @Nullable StatusBarNotification getStatusBarNotification(int notificationId) {
    for (StatusBarNotification notification : notificationManager.getActiveNotifications()) {
      if (notification.getId() == notificationId) {
        return notification;
      }
    }
    return null;
  }

  private ConnectedLegacyBrowser connectLegacyBrowser(
      String sessionId, MediaLibrarySession.Callback callback) {
    ExoPlayer player = new TestExoPlayerBuilder(context).build();
    MediaLibrarySession session =
        new MediaLibrarySession.Builder(context, player, callback).setId(sessionId).build();
    ServiceController<TestLibraryService> serviceController =
        Robolectric.buildService(TestLibraryService.class);
    TestLibraryService service = serviceController.create().get();
    service.session = session;
    IBinder binder = service.onBind(new Intent(MediaBrowserServiceCompat.SERVICE_INTERFACE));
    ComponentName componentName = new ComponentName(context, TestLibraryService.class);
    Shadows.shadowOf((Application) context)
        .setComponentNameAndServiceForBindService(componentName, binder);
    AtomicBoolean browserConnected = new AtomicBoolean();
    MediaBrowser browser =
        new MediaBrowser(
            context,
            componentName,
            new MediaBrowser.ConnectionCallback() {
              @Override
              public void onConnected() {
                browserConnected.set(true);
              }
            },
            /* rootHints= */ null);
    browser.connect();
    ShadowLooper.idleMainLooper();
    assertThat(browserConnected.get()).isTrue();
    return new ConnectedLegacyBrowser(player, session, serviceController, browser);
  }

  private static class RootLibraryCallback implements MediaLibrarySession.Callback {
    private static final MediaItem ROOT_ITEM =
        new MediaItem.Builder()
            .setMediaId("root_id")
            .setMediaMetadata(
                new MediaMetadata.Builder().setIsBrowsable(true).setIsPlayable(false).build())
            .build();

    @Override
    public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(
        MediaLibrarySession session,
        MediaSession.ControllerInfo browser,
        @Nullable LibraryParams params) {
      return immediateFuture(LibraryResult.ofItem(ROOT_ITEM, params));
    }
  }

  private static final class ConnectedLegacyBrowser {
    private final ExoPlayer player;
    private final MediaLibrarySession session;
    private final ServiceController<TestLibraryService> serviceController;
    private final MediaBrowser browser;

    private ConnectedLegacyBrowser(
        ExoPlayer player,
        MediaLibrarySession session,
        ServiceController<TestLibraryService> serviceController,
        MediaBrowser browser) {
      this.player = player;
      this.session = session;
      this.serviceController = serviceController;
      this.browser = browser;
    }

    private void release() {
      browser.disconnect();
      player.release();
      serviceController.destroy();
    }
  }

  private static final class TestLibraryService extends MediaLibraryService {
    private @Nullable MediaLibrarySession session;

    @Override
    public @Nullable MediaLibrarySession onGetSession(MediaSession.ControllerInfo controllerInfo) {
      return session;
    }
  }

  private static final class TestService extends MediaSessionService {
    private final List<MediaSession.ControllerInfo> onGetSessionCallers = new ArrayList<>();
    private @Nullable MediaSession session;

    @Override
    public @Nullable MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
      onGetSessionCallers.add(controllerInfo);
      return session;
    }
  }

  private static final class TestServiceWithPlaybackResumption extends MediaSessionService {

    private final List<MediaSession.ControllerInfo> callers;

    private ImmutableList<MediaItem> mediaItems;
    private @Nullable MediaSession session;

    public TestServiceWithPlaybackResumption() {
      callers = new ArrayList<>();
      mediaItems = ImmutableList.of();
    }

    public void setMediaItems(List<MediaItem> mediaItems) {
      this.mediaItems = ImmutableList.copyOf(mediaItems);
    }

    @Override
    public void onCreate() {
      super.onCreate();
      Context context = ApplicationProvider.getApplicationContext();
      ExoPlayer player = new TestExoPlayerBuilder(context).build();
      ForwardingPlayer forwardingPlayer =
          new ForwardingPlayer(player) {
            @Override
            public void play() {
              callers.add(session.getControllerForCurrentRequest());
              super.play();
            }
          };
      session =
          new MediaSession.Builder(context, forwardingPlayer)
              .setCallback(
                  new MediaSession.Callback() {
                    @Override
                    public ListenableFuture<MediaSession.MediaItemsWithStartPosition>
                        onPlaybackResumption(
                            MediaSession mediaSession,
                            MediaSession.ControllerInfo controller,
                            boolean isForPlayback) {
                      // Automatic playback resumption is expected to be called only from the media
                      // notification controller. So we call it here only if the callback is
                      // actually called from the media notification controller (or a fake of it).
                      if (mediaSession.isMediaNotificationController(controller)) {
                        return immediateFuture(
                            new MediaSession.MediaItemsWithStartPosition(
                                mediaItems,
                                /* startIndex= */ 0,
                                /* startPositionMs= */ C.TIME_UNSET));
                      }
                      return Futures.immediateFailedFuture(new UnsupportedOperationException());
                    }
                  })
              .build();
    }

    @Override
    public @Nullable MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) {
      return session;
    }

    @Override
    public void onDestroy() {
      if (session != null) {
        session.getPlayer().stop();
        session.getPlayer().clearMediaItems();
        session.getPlayer().release();
        session.release();
        callers.clear();
        session = null;
      }
      super.onDestroy();
    }
  }

  private enum PlayPauseEvent {
    MEDIA_PLAY_PAUSE(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE),
    MEDIA_PLAY(KeyEvent.KEYCODE_MEDIA_PLAY),
    HEADSETHOOK(KeyEvent.KEYCODE_HEADSETHOOK);

    final int keyCode;

    PlayPauseEvent(int keyCode) {
      this.keyCode = keyCode;
    }
  }
}
