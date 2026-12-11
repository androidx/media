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
package androidx.media3.exoplayer.video.spherical;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowGLSurfaceView;
import org.robolectric.util.ReflectionHelpers;

/** Tests for {@link SphericalGLSurfaceView}. */
@RunWith(AndroidJUnit4.class)
@Config(shadows = SphericalGLSurfaceViewTest.TestShadowGLSurfaceView.class)
public class SphericalGLSurfaceViewTest {

  private static final float EPSILON = 0.00001f;
  private static final float SQRT_3 = (float) Math.sqrt(3);

  private SphericalGLSurfaceView view;
  private TestShadowGLSurfaceView shadowView;
  private GLSurfaceView.Renderer renderer;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    view = new SphericalGLSurfaceView(context);
    shadowView = Shadow.extract(view);
    renderer = shadowView.renderer;
  }

  @Test
  public void onDrawFrame_uses90DegreesAlongTheLongerAxisByDefault() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 200, /* height= */ 100);
    assertFrameScale(/* horizontalScale= */ 1, /* verticalScale= */ 2);

    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 200);
    assertFrameScale(/* horizontalScale= */ 2, /* verticalScale= */ 1);
  }

  @Test
  public void setFieldOfView_updatesProjectionWithoutSurfaceResize() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 200, /* height= */ 100);
    assertFrameScale(/* horizontalScale= */ 1, /* verticalScale= */ 2);

    view.setFieldOfView(60);

    assertFrameScale(/* horizontalScale= */ SQRT_3, /* verticalScale= */ 2 * SQRT_3);
  }

  @Test
  public void setFieldOfView_requestsRender() {
    view.setFieldOfView(60);

    assertThat(shadowView.renderRequested).isTrue();
  }

  @Test
  public void setFieldOfView_beforeSurfaceCreation_appliesToFirstFrameAndSurvivesResize() {
    view.setFieldOfView(120);

    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 200);
    assertFrameScale(/* horizontalScale= */ 2 / SQRT_3, /* verticalScale= */ 1 / SQRT_3);

    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 200, /* height= */ 100);
    assertFrameScale(/* horizontalScale= */ 1 / SQRT_3, /* verticalScale= */ 2 / SQRT_3);
  }

  @Test
  public void setFieldOfView_inclusiveBounds_areApplied() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 100);

    view.setFieldOfView(1);
    float narrowScale = (float) (1 / Math.tan(Math.toRadians(0.5)));
    assertFrameScale(narrowScale, narrowScale);

    view.setFieldOfView(160);
    float wideScale = (float) (1 / Math.tan(Math.toRadians(80)));
    assertFrameScale(wideScale, wideScale);
  }

  @Test
  public void setFieldOfView_wideAngleKeepsSmallMeshVisibleNearEdge() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 100);
    view.setFieldOfView(160);
    renderer.onDrawFrame(/* gl= */ null);

    // This point on a small cube mesh is inside the field of view but closer than the default
    // near plane.
    float[] point = {0.25f, 0, -0.05f, 1};
    float[] clipPoint = new float[4];
    float[] matrix = ReflectionHelpers.getField(renderer, "viewProjectionMatrix");
    Matrix.multiplyMV(clipPoint, 0, matrix, 0, point, 0);
    assertThat(clipPoint[0]).isAtMost(clipPoint[3]);
    assertThat(clipPoint[2]).isAtLeast(-clipPoint[3]);
  }

  @Test
  public void setFieldOfView_outsideSupportedRange_throws() {
    for (float angle :
        new float[] {Float.NaN, Float.NEGATIVE_INFINITY, 0, 0.5f, 161, Float.POSITIVE_INFINITY}) {
      assertThrows(IllegalArgumentException.class, () -> view.setFieldOfView(angle));
    }
  }

  private void assertFrameScale(float horizontalScale, float verticalScale) {
    renderer.onDrawFrame(/* gl= */ null);
    float[] matrix = ReflectionHelpers.getField(renderer, "viewProjectionMatrix");
    assertThat(matrix[0]).isWithin(EPSILON).of(horizontalScale);
    assertThat(matrix[5]).isWithin(EPSILON).of(verticalScale);
  }

  /** Captures the installed renderer and lets tests drive its frames without a GL thread. */
  @Implements(GLSurfaceView.class)
  public static class TestShadowGLSurfaceView extends ShadowGLSurfaceView {
    private GLSurfaceView.Renderer renderer;
    private boolean renderRequested;

    @Implementation
    protected void setRenderer(GLSurfaceView.Renderer renderer) {
      this.renderer = renderer;
    }

    @Implementation
    protected void requestRender() {
      renderRequested = true;
    }
  }
}
