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

import static androidx.media3.test.session.common.CommonConstants.DEFAULT_TEST_NAME;
import static androidx.media3.test.session.common.TestUtils.TIMEOUT_MS;
import static com.google.common.truth.Truth.assertThat;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

import android.os.Looper;
import android.os.RemoteException;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import androidx.media3.common.Player;
import androidx.media3.test.session.common.MainLooperTestRule;
import androidx.media3.test.session.common.PollingCheck;
import androidx.media3.test.session.common.SurfaceActivity;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.CountDownLatch;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Tests for {@link MediaController#setVideoSurface(Surface)}. */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class MediaControllerSurfaceTest {
  private static final String TAG = "MC_SurfaceTest";

  private SurfaceActivity activity;
  private RemoteMediaSession remoteSession;

  @Rule
  public ActivityScenarioRule<SurfaceActivity> activityRule =
      new ActivityScenarioRule<>(SurfaceActivity.class);

  @Before
  public void setUp() throws Exception {
    activityRule.getScenario().onActivity(activity -> this.activity = activity);

    remoteSession =
        new RemoteMediaSession(
            DEFAULT_TEST_NAME, ApplicationProvider.getApplicationContext(), null);
  }

  @After
  public void cleanUp() throws RemoteException {
    remoteSession.cleanUp();
  }

  @Test
  public void setVideoSurface() throws Throwable {
    MediaController controller = createController();
    Surface testSurface = activity.getFirstSurfaceHolder().getSurface();

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurface(testSurface));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurface_withNull_clearsSurface() throws Throwable {
    MediaController controller = createController();
    Surface testSurface = activity.getFirstSurfaceHolder().getSurface();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurface(testSurface));

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurface(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurface_withTheSameSurface() throws Throwable {
    MediaController controller = createController();
    Surface testSurface = activity.getFirstSurfaceHolder().getSurface();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurface(testSurface));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoSurface(testSurface));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurface_withDifferentSurface_doesNothing() throws Throwable {
    MediaController controller = createController();
    Surface testSurface = activity.getFirstSurfaceHolder().getSurface();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurface(testSurface));
    Surface anotherSurface = activity.getSecondSurfaceHolder().getSurface();

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoSurface(anotherSurface));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurface_withNull_doesNothing() throws Throwable {
    MediaController controller = createController();
    Surface testSurface = activity.getFirstSurfaceHolder().getSurface();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurface(testSurface));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoSurface(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceHolder() throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceHolder_withNull_clearsSurfaceHolder() throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceHolder_whenSurfaceIsDestroyed_surfaceIsClearedFromPlayer()
      throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));

    MainLooperTestRule.runOnMainSync(() -> {
      SurfaceView firstSurfaceView = activity.getFirstSurfaceView();
      firstSurfaceView.setVisibility(View.GONE);
    });

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceHolder_whenSurfaceIsCreated_surfaceIsSetToPlayer() throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));
    MainLooperTestRule.runOnMainSync(() -> {
      SurfaceView firstSurfaceView = activity.getFirstSurfaceView();
      firstSurfaceView.setVisibility(View.GONE);
    });

    MainLooperTestRule.runOnMainSync(() -> {
      SurfaceView firstSurfaceView = activity.getFirstSurfaceView();
      firstSurfaceView.setVisibility(View.VISIBLE);
    });

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceHolder_withTheSameSurfaceHolder() throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoSurfaceHolder(testSurfaceHolder));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceHolder_withDifferentSurfaceHolder_doesNothing() throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));
    SurfaceHolder anotherTestSurfaceHolder = activity.getSecondSurfaceHolder();

    MainLooperTestRule.runOnMainSync(
        () -> controller.clearVideoSurfaceHolder(anotherTestSurfaceHolder));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceHolder_withNull_doesNothing() throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoSurfaceHolder(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceView() throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceView_withNull_clearsSurfaceView() throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceView_whenSurfaceIsDestroyed_surfaceIsClearedFromPlayer()
      throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));

    MainLooperTestRule.runOnMainSync(() -> testSurfaceView.setVisibility(View.GONE));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceView_whenSurfaceIsCreated_surfaceIsSetToPlayer() throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));
    MainLooperTestRule.runOnMainSync(() -> testSurfaceView.setVisibility(View.GONE));

    MainLooperTestRule.runOnMainSync(() -> testSurfaceView.setVisibility(View.VISIBLE));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceView_withTheSameSurfaceView() throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoSurfaceView(testSurfaceView));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceView_withDifferentSurfaceView_doesNothing() throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));
    SurfaceView anotherTestSurfaceView = activity.getSecondSurfaceView();

    MainLooperTestRule.runOnMainSync(
        () -> controller.clearVideoSurfaceView(anotherTestSurfaceView));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceView_withNull_doesNothing() throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoSurfaceView(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoTextureView() throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoTextureView_withNull_clearsTextureView() throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));

    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoTextureView_whenSurfaceTextureIsDestroyed_surfaceIsClearedFromPlayer()
      throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));

    MainLooperTestRule.runOnMainSync(() -> {
      ViewGroup rootViewGroup = activity.getRootViewGroup();
      TextureView firstTextureView = activity.getFirstTextureView();
      rootViewGroup.removeView(firstTextureView);
    });

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoTextureView_whenSurfaceTextureIsAvailable_surfaceIsSetToPlayer()
      throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));
    MainLooperTestRule.runOnMainSync(() -> {
      ViewGroup rootViewGroup = activity.getRootViewGroup();
      TextureView firstTextureView = activity.getFirstTextureView();
      rootViewGroup.removeView(firstTextureView);
    });

    MainLooperTestRule.runOnMainSync(() -> {
      ViewGroup rootViewGroup = activity.getRootViewGroup();
      TextureView firstTextureView = activity.getFirstTextureView();
      rootViewGroup.addView(firstTextureView);
    });

    PollingCheck.waitFor(TIMEOUT_MS, () -> remoteSession.getMockPlayer().surfaceExists());
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoTextureView_withTheSameTextureView() throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoTextureView(testTextureView));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoTextureView_withDifferentTextureView_doesNothing() throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));
    TextureView anotherTestTextureView = activity.getSecondTextureView();

    MainLooperTestRule.runOnMainSync(
        () -> controller.clearVideoTextureView(anotherTestTextureView));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoTextureView_withNull_doesNothing() throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));

    MainLooperTestRule.runOnMainSync(() -> controller.clearVideoTextureView(null));

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceWithNoArguments_afterSetVideoSurface() throws Throwable {
    MediaController controller = createController();
    Surface testSurface = activity.getFirstSurfaceHolder().getSurface();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurface(testSurface));

    MainLooperTestRule.runOnMainSync(controller::clearVideoSurface);

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceWithNoArguments_afterSetVideoSurfaceHolder() throws Throwable {
    MediaController controller = createController();
    SurfaceHolder testSurfaceHolder = activity.getFirstSurfaceHolder();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceHolder(testSurfaceHolder));

    MainLooperTestRule.runOnMainSync(controller::clearVideoSurface);

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceWithNoArguments_afterSetVideoSurfaceView() throws Throwable {
    MediaController controller = createController();
    SurfaceView testSurfaceView = activity.getFirstSurfaceView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoSurfaceView(testSurfaceView));

    MainLooperTestRule.runOnMainSync(controller::clearVideoSurface);

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void clearVideoSurfaceWithNoArguments_afterSetVideoTextureView() throws Throwable {
    MediaController controller = createController();
    TextureView testTextureView = activity.getFirstTextureView();
    MainLooperTestRule.runOnMainSync(() -> controller.setVideoTextureView(testTextureView));

    MainLooperTestRule.runOnMainSync(controller::clearVideoSurface);

    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();
    MainLooperTestRule.runOnMainSync(controller::release);
  }

  @Test
  public void setVideoSurfaceHolder_withSizeChange_propagatesToPlayerAndBackToController()
      throws Throwable {
    MediaController controller = createController();
    Surface testSurface = activity.getFirstSurfaceHolder().getSurface();
    MediaSessionStub.SurfaceHolderWithSize testHolder =
        new MediaSessionStub.SurfaceHolderWithSize(testSurface);
    int testWidth = 1920;
    int testHeight = 1080;
    CountDownLatch latch = new CountDownLatch(1);
    controller.addListener(
        new Player.Listener() {
          @Override
          public void onSurfaceSizeChanged(int width, int height) {
            if (latch.getCount() == 0) {
              return;
            }
            if (width == testWidth && height == testHeight) {
              latch.countDown();
            }
          }
        });
    assertThat(remoteSession.getMockPlayer().surfaceExists()).isFalse();

    InstrumentationRegistry.getInstrumentation()
        .runOnMainSync(() -> controller.setVideoSurfaceHolder(testHolder));
    InstrumentationRegistry.getInstrumentation()
        .runOnMainSync(() -> testHolder.setFixedSize(testWidth, testHeight));

    assertThat(latch.await(TIMEOUT_MS, MILLISECONDS)).isTrue();
    InstrumentationRegistry.getInstrumentation()
        .runOnMainSync(() -> {
          assertThat(controller.getSurfaceSize().getWidth()).isEqualTo(testWidth);
          assertThat(controller.getSurfaceSize().getHeight()).isEqualTo(testHeight);
        });
    assertThat(remoteSession.getMockPlayer().surfaceExists()).isTrue();
    assertThat(remoteSession.getMockPlayer().getSurfaceSize().getWidth()).isEqualTo(testWidth);
    assertThat(remoteSession.getMockPlayer().getSurfaceSize().getHeight()).isEqualTo(testHeight);

    MainLooperTestRule.runOnMainSync(controller::release);
  }

  private MediaController createController() throws Exception {
    return new MediaController.Builder(activity, remoteSession.getToken())
        .setApplicationLooper(Looper.getMainLooper())
        .buildAsync()
        .get();
  }
}
