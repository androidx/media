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
package androidx.media3.session.legacy;

import static androidx.media3.session.legacy.MediaBrowserProtocol.CLIENT_MSG_REGISTER_CALLBACK_MESSENGER;
import static androidx.media3.session.legacy.MediaBrowserProtocol.DATA_PACKAGE_NAME;
import static androidx.media3.session.legacy.MediaBrowserProtocol.EXTRA_CLIENT_VERSION;
import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.os.Binder;
import android.os.Bundle;
import android.os.DeadObjectException;
import android.os.Handler;
import android.os.IInterface;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import androidx.media3.session.legacy.MediaBrowserServiceCompat.BrowserRoot;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;

/** Unit tests for {@link MediaBrowserServiceCompat}. */
@RunWith(AndroidJUnit4.class)
public class MediaBrowserServiceCompatTest {

  @Test
  public void onDestroy_onMainThread_unlinksDeathRecipientsAndClearsConnections() {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    FakeBinder clientBinder = new FakeBinder();
    registerClient(service, clientBinder);
    service.pendingConnections.add(service.connectionFromFwk);

    service.onDestroy();

    assertThat(clientBinder.linkedDeathRecipients).isEmpty();
    assertThat(service.connections).isEmpty();
    assertThat(service.pendingConnections).isEmpty();
  }

  @Test
  public void onDestroy_fromBackgroundThread_unlinksDeathRecipientsAndClearsConnections()
      throws Exception {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    FakeBinder clientBinder = new FakeBinder();
    registerClient(service, clientBinder);
    service.pendingConnections.add(service.connectionFromFwk);

    runOnBackgroundThread(service::onDestroy);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(clientBinder.linkedDeathRecipients).isEmpty();
    assertThat(service.connections).isEmpty();
    assertThat(service.pendingConnections).isEmpty();
  }

  @Test
  public void onDestroy_fromBackgroundThread_dropsMessageQueuedBehindReleaseAndCleansUp()
      throws Exception {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    FakeBinder firstClientBinder = new FakeBinder();
    registerClient(service, firstClientBinder);
    FakeBinder secondClientBinder = new FakeBinder();

    runOnBackgroundThread(service::onDestroy);
    sendRegisterMessage(service, secondClientBinder);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(firstClientBinder.linkedDeathRecipients).isEmpty();
    assertThat(secondClientBinder.linkedDeathRecipients).isEmpty();
    assertThat(service.connections).isEmpty();
    assertThat(service.pendingConnections).isEmpty();
  }

  @Test
  public void onDestroy_fromBackgroundThread_ignoresMessageDispatchedBeforeReleaseRuns()
      throws Exception {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    FakeBinder clientBinder = new FakeBinder();
    Message registerMessage = createRegisterMessage(clientBinder);
    Handler handler = service.handler;

    runOnBackgroundThread(service::onDestroy);
    handler.sendMessageAtFrontOfQueue(registerMessage);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(clientBinder.linkToDeathCallCount).isEqualTo(0);
    assertThat(service.connections).isEmpty();
  }

  @Test
  public void onGetRoot_afterOnDestroy_returnsNullWithoutCallingService() {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    MediaBrowserServiceCompat.MediaBrowserServiceImplBase serviceImpl =
        service.new MediaBrowserServiceImplBase();
    service.onDestroy();

    @Nullable BrowserRoot root =
        serviceImpl.onGetRoot("com.example.browser", /* clientUid= */ 1, /* rootHints= */ null);

    assertThat(root).isNull();
    assertThat(service.onGetRootCallCount).isEqualTo(0);
  }

  @Test
  // On API 28+, getting the root requires a connection of the framework service to get the pid.
  @Config(maxSdk = 27)
  public void onGetRoot_onDestroyCalledWhileGettingRoot_returnsNullAndKeepsNoPendingConnection() {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    MediaBrowserServiceCompat.MediaBrowserServiceImplBase serviceImpl =
        service.new MediaBrowserServiceImplBase();
    service.destroyFromBackgroundThreadInOnGetRoot = true;
    Bundle rootHints = new Bundle();
    rootHints.putInt(EXTRA_CLIENT_VERSION, 1);

    @Nullable BrowserRoot root =
        serviceImpl.onGetRoot("com.example.browser", /* clientUid= */ 1, rootHints);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(root).isNull();
    assertThat(service.onGetRootCallCount).isEqualTo(1);
    assertThat(service.pendingConnections).isEmpty();
  }

  @Test
  public void registerCallbacks_linkToDeathThrows_removesConnection() {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    FakeBinder deadClientBinder = new FakeBinder(/* throwOnLinkToDeath= */ true);

    sendRegisterMessage(service, deadClientBinder);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(service.connections).isEmpty();
  }

  @Test
  public void registerCallbacks_secondClientLinkToDeathThrows_keepsFirstConnection() {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    FakeBinder firstClientBinder = new FakeBinder();
    registerClient(service, firstClientBinder);
    FakeBinder deadSecondClientBinder = new FakeBinder(/* throwOnLinkToDeath= */ true);

    sendRegisterMessage(service, deadSecondClientBinder);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(service.connections).hasSize(1);
    assertThat(firstClientBinder.linkedDeathRecipients).hasSize(1);
  }

  @Test
  public void registerCallbacks_sameBinderRegisteredAgain_unlinksPreviousDeathRecipient() {
    TestMediaBrowserServiceCompat service = new TestMediaBrowserServiceCompat();
    FakeBinder clientBinder = new FakeBinder();
    registerClient(service, clientBinder);

    sendRegisterMessage(service, clientBinder);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(service.connections).hasSize(1);
    assertThat(clientBinder.linkedDeathRecipients).hasSize(1);
  }

  private static void registerClient(TestMediaBrowserServiceCompat service, FakeBinder binder) {
    int previousSize = service.connections.size();
    sendRegisterMessage(service, binder);
    shadowOf(Looper.getMainLooper()).idle();
    assertThat(service.connections).hasSize(previousSize + 1);
    assertThat(binder.linkedDeathRecipients).hasSize(1);
  }

  private static Message createRegisterMessage(FakeBinder binder) {
    Message msg = Message.obtain(/* h= */ null, CLIENT_MSG_REGISTER_CALLBACK_MESSENGER);
    msg.replyTo = new Messenger(binder);
    Bundle data = new Bundle();
    data.putString(DATA_PACKAGE_NAME, "com.example.browser");
    msg.setData(data);
    return msg;
  }

  private static void sendRegisterMessage(
      TestMediaBrowserServiceCompat service, FakeBinder binder) {
    Handler handler = service.handler;
    handler.sendMessage(createRegisterMessage(binder));
  }

  private static void runOnBackgroundThread(Runnable runnable) throws InterruptedException {
    Thread thread = new Thread(runnable);
    thread.start();
    thread.join();
  }

  private static final class FakeBinder extends Binder {
    final List<DeathRecipient> linkedDeathRecipients = new ArrayList<>();
    int linkToDeathCallCount;
    private final boolean throwOnLinkToDeath;

    FakeBinder() {
      this(/* throwOnLinkToDeath= */ false);
    }

    FakeBinder(boolean throwOnLinkToDeath) {
      this.throwOnLinkToDeath = throwOnLinkToDeath;
    }

    @Override
    public @Nullable IInterface queryLocalInterface(String descriptor) {
      return null;
    }

    @Override
    public void linkToDeath(DeathRecipient recipient, int flags) {
      linkToDeathCallCount++;
      if (throwOnLinkToDeath) {
        sneakyThrow(new DeadObjectException());
      }
      linkedDeathRecipients.add(recipient);
    }

    @Override
    public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
      return linkedDeathRecipients.remove(recipient);
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(RemoteException e) throws E {
      throw (E) e;
    }
  }

  private static final class TestMediaBrowserServiceCompat extends MediaBrowserServiceCompat {
    int onGetRootCallCount;
    boolean destroyFromBackgroundThreadInOnGetRoot;

    @Override
    public @Nullable BrowserRoot onGetRoot(
        @Nullable String clientPackageName, int clientUid, @Nullable Bundle rootHints) {
      onGetRootCallCount++;
      if (destroyFromBackgroundThreadInOnGetRoot) {
        try {
          runOnBackgroundThread(this::onDestroy);
        } catch (InterruptedException e) {
          throw new IllegalStateException(e);
        }
      }
      return new BrowserRoot("root", /* extras= */ null);
    }

    @Override
    public void onLoadChildren(
        @Nullable String parentId, Result<List<MediaBrowserCompat.MediaItem>> result) {
      result.sendResult(/* result= */ null);
    }
  }
}
