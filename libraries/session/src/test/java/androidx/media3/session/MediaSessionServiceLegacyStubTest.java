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
package androidx.media3.session;

import static androidx.media3.session.legacy.MediaBrowserProtocol.CLIENT_MSG_REGISTER_CALLBACK_MESSENGER;
import static androidx.media3.session.legacy.MediaBrowserProtocol.CLIENT_MSG_UNREGISTER_CALLBACK_MESSENGER;
import static androidx.media3.session.legacy.MediaBrowserProtocol.DATA_PACKAGE_NAME;
import static androidx.media3.session.legacy.MediaBrowserProtocol.EXTRA_CLIENT_VERSION;
import static androidx.media3.session.legacy.MediaBrowserProtocol.EXTRA_MESSENGER_BINDER;
import static androidx.media3.session.legacy.MediaSessionManager.RemoteUserInfo.UNKNOWN_PID;
import static androidx.test.core.app.ApplicationProvider.getApplicationContext;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import androidx.media3.common.Flags;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession.ControllerInfo;
import androidx.media3.session.legacy.MediaBrowserServiceCompat.BrowserRoot;
import androidx.media3.session.legacy.MediaSessionManager.RemoteUserInfo;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;

/** Unit tests for {@link MediaSessionServiceLegacyStub}. */
@RunWith(AndroidJUnit4.class)
public class MediaSessionServiceLegacyStubTest {

  private static final String CLIENT_PACKAGE_NAME = "com.example.browser";
  private static final int CLIENT_UID = 12345;
  private static final int CLIENT_PID = 1001;
  private static final int SECOND_CLIENT_PID = 1002;

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private final List<ControllerInfo> disconnectedControllers = new ArrayList<>();

  private ExoPlayer player;
  private MediaSession session;
  private MediaSessionServiceLegacyStub stub;

  @Before
  public void setUp() {
    ShadowBinder.setCallingUid(CLIENT_UID);
    ShadowBinder.setCallingPid(CLIENT_PID);
    Context context = getApplicationContext();
    player = new TestExoPlayerBuilder(context).build();
    session =
        new MediaSession.Builder(context, player)
            .setId("MediaSessionServiceLegacyStubTest")
            .setCallback(
                new MediaSession.Callback() {
                  @Override
                  public void onDisconnected(MediaSession session, ControllerInfo controller) {
                    disconnectedControllers.add(controller);
                  }
                })
            .build();
    checkNotNull(session.getImpl().getLegacyBrowserServiceBinder());
    stub = checkNotNull(session.getImpl().getLegacyBrowserService());
    shadowOf(Looper.getMainLooper()).idle();
  }

  @After
  public void tearDown() {
    session.release();
    player.release();
    shadowOf(Looper.getMainLooper()).idle();
  }

  @Test
  public void binderDied_singleBrowser_removesControllerAndCallsOnDisconnected() throws Exception {
    FakeBinder clientBinder = new FakeBinder();
    connectAndRegisterCompatBrowser(clientBinder, CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);
    IBinder.DeathRecipient deathRecipient = clientBinder.linkedDeathRecipients.get(0);

    deathRecipient.binderDied();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers()).isEmpty();
    assertThat(disconnectedControllers).containsExactly(controller);
  }

  @Test
  public void binderDied_firstOfTwoBrowsersSameUser_keepsControllerConnected() throws Exception {
    FakeBinder firstClientBinder = new FakeBinder();
    FakeBinder secondClientBinder = new FakeBinder();
    connectAndRegisterCompatBrowser(firstClientBinder, CLIENT_PID);
    connectAndRegisterCompatBrowser(secondClientBinder, CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);
    IBinder.DeathRecipient firstDeathRecipient = firstClientBinder.linkedDeathRecipients.get(0);

    firstDeathRecipient.binderDied();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers())
        .containsExactly(controller);
    assertThat(disconnectedControllers).isEmpty();
  }

  @Test
  public void binderDied_lastOfTwoBrowsersSameUser_callsOnDisconnected() throws Exception {
    FakeBinder firstClientBinder = new FakeBinder();
    FakeBinder secondClientBinder = new FakeBinder();
    connectAndRegisterCompatBrowser(firstClientBinder, CLIENT_PID);
    connectAndRegisterCompatBrowser(secondClientBinder, CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);
    firstClientBinder.linkedDeathRecipients.get(0).binderDied();
    shadowOf(Looper.getMainLooper()).idle();
    IBinder.DeathRecipient secondDeathRecipient = secondClientBinder.linkedDeathRecipients.get(0);

    secondDeathRecipient.binderDied();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers()).isEmpty();
    assertThat(disconnectedControllers).containsExactly(controller);
  }

  @Test
  public void unregisterCallbackMessenger_singleBrowser_removesControllerAndCallsOnDisconnected()
      throws Exception {
    FakeBinder clientBinder = new FakeBinder();
    Messenger serviceMessenger = connectAndRegisterCompatBrowser(clientBinder, CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);

    unregisterCompatBrowser(serviceMessenger, clientBinder, CLIENT_PID);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers()).isEmpty();
    assertThat(disconnectedControllers).containsExactly(controller);
  }

  @Test
  public void unregisterCallbackMessenger_secondNotRegistered_keepsController() throws Exception {
    FakeBinder firstClientBinder = new FakeBinder();
    Messenger serviceMessenger = connectAndRegisterCompatBrowser(firstClientBinder, CLIENT_PID);
    connectCompatBrowserWithoutRegistering(CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);

    unregisterCompatBrowser(serviceMessenger, firstClientBinder, CLIENT_PID);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers())
        .containsExactly(controller);
    assertThat(disconnectedControllers).isEmpty();
  }

  @Test
  public void unregisterCallbackMessenger_twoProcessesSamePackage_removesOnlyOne()
      throws Exception {
    FakeBinder firstProcessBinder = new FakeBinder();
    FakeBinder secondProcessBinder = new FakeBinder();
    Messenger firstServiceMessenger =
        connectAndRegisterCompatBrowser(firstProcessBinder, CLIENT_PID);
    connectAndRegisterCompatBrowser(secondProcessBinder, SECOND_CLIENT_PID);
    ImmutableList<ControllerInfo> connectedControllers =
        stub.getConnectedControllersManager().getConnectedControllers();
    assertThat(connectedControllers).hasSize(2);
    ControllerInfo firstProcessController = connectedControllers.get(0);
    ControllerInfo secondProcessController = connectedControllers.get(1);

    unregisterCompatBrowser(firstServiceMessenger, firstProcessBinder, CLIENT_PID);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers())
        .containsExactly(secondProcessController);
    assertThat(disconnectedControllers).containsExactly(firstProcessController);
  }

  @Test
  @Config(maxSdk = 27)
  public void unregisterCallbackMessenger_preApi28UnknownPid_removesController() throws Exception {
    FakeBinder clientBinder = new FakeBinder();
    Messenger serviceMessenger =
        connectAndRegisterCompatBrowser(clientBinder, UNKNOWN_PID, /* callingPid= */ CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);

    unregisterCompatBrowser(serviceMessenger, clientBinder, /* callingPid= */ CLIENT_PID);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers()).isEmpty();
    assertThat(disconnectedControllers).containsExactly(controller);
  }

  @Test
  public void onConnectionRemoved_uncountedController_keepsControllerConnected() {
    RemoteUserInfo browserInfo = new RemoteUserInfo(CLIENT_PACKAGE_NAME, CLIENT_PID, CLIENT_UID);
    ControllerInfo controller = stub.createControllerInfo(browserInfo, Bundle.EMPTY);
    stub.getConnectedControllersManager()
        .addController(browserInfo, controller, SessionCommands.EMPTY, Player.Commands.EMPTY);

    stub.onConnectionRemoved(browserInfo);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers())
        .containsExactly(controller);
    assertThat(disconnectedControllers).isEmpty();
  }

  @Test
  public void unregisterCallbackMessenger_flagDisabled_keepsControllerConnected() throws Exception {
    Flags.disableFlag(Flags.FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS);
    FakeBinder clientBinder = new FakeBinder();
    Messenger serviceMessenger = connectAndRegisterCompatBrowser(clientBinder, CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);

    unregisterCompatBrowser(serviceMessenger, clientBinder, CLIENT_PID);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers())
        .containsExactly(controller);
    assertThat(disconnectedControllers).isEmpty();
  }

  @Test
  public void binderDied_flagDisabled_keepsControllerConnected() throws Exception {
    Flags.disableFlag(Flags.FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS);
    FakeBinder clientBinder = new FakeBinder();
    connectAndRegisterCompatBrowser(clientBinder, CLIENT_PID);
    ControllerInfo controller =
        stub.getConnectedControllersManager().getConnectedControllers().get(0);
    IBinder.DeathRecipient deathRecipient = clientBinder.linkedDeathRecipients.get(0);

    deathRecipient.binderDied();
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(stub.getConnectedControllersManager().getConnectedControllers())
        .containsExactly(controller);
    assertThat(disconnectedControllers).isEmpty();
  }

  @CanIgnoreReturnValue
  private Messenger connectCompatBrowserWithoutRegistering(int clientPid) {
    Bundle rootHints = new Bundle();
    rootHints.putInt(EXTRA_CLIENT_VERSION, 1);
    BrowserRoot root =
        checkNotNull(
            stub.onGetRootForTesting(CLIENT_PACKAGE_NAME, clientPid, CLIENT_UID, rootHints));
    shadowOf(Looper.getMainLooper()).idle();
    return new Messenger(
        checkNotNull(checkNotNull(root.getExtras()).getBinder(EXTRA_MESSENGER_BINDER)));
  }

  @CanIgnoreReturnValue
  private Messenger connectAndRegisterCompatBrowser(FakeBinder clientBinder, int clientPid)
      throws Exception {
    return connectAndRegisterCompatBrowser(clientBinder, clientPid, /* callingPid= */ clientPid);
  }

  @CanIgnoreReturnValue
  private Messenger connectAndRegisterCompatBrowser(
      FakeBinder clientBinder, int clientPid, int callingPid) throws Exception {
    Messenger serviceMessenger = connectCompatBrowserWithoutRegistering(clientPid);
    ShadowBinder.setCallingPid(callingPid);
    Message registerMsg = Message.obtain(/* h= */ null, CLIENT_MSG_REGISTER_CALLBACK_MESSENGER);
    registerMsg.replyTo = new Messenger(clientBinder);
    Bundle data = new Bundle();
    data.putString(DATA_PACKAGE_NAME, CLIENT_PACKAGE_NAME);
    registerMsg.setData(data);
    serviceMessenger.send(registerMsg);
    shadowOf(Looper.getMainLooper()).idle();
    assertThat(clientBinder.linkedDeathRecipients).hasSize(1);
    return serviceMessenger;
  }

  private void unregisterCompatBrowser(
      Messenger serviceMessenger, FakeBinder clientBinder, int callingPid) throws Exception {
    ShadowBinder.setCallingPid(callingPid);
    Message unregisterMsg = Message.obtain(/* h= */ null, CLIENT_MSG_UNREGISTER_CALLBACK_MESSENGER);
    unregisterMsg.replyTo = new Messenger(clientBinder);
    serviceMessenger.send(unregisterMsg);
  }

  private static final class FakeBinder extends Binder {

    final List<DeathRecipient> linkedDeathRecipients = new ArrayList<>();

    @Override
    public @Nullable IInterface queryLocalInterface(String descriptor) {
      return null;
    }

    @Override
    public void linkToDeath(DeathRecipient recipient, int flags) {
      linkedDeathRecipients.add(recipient);
    }

    @Override
    public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
      return linkedDeathRecipients.remove(recipient);
    }
  }
}
