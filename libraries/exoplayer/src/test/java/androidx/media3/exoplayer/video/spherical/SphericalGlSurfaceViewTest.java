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

import static androidx.media3.exoplayer.video.spherical.SphericalGLSurfaceView.MAX_FIELD_OF_VIEW_DEGREES;
import static androidx.media3.exoplayer.video.spherical.SphericalGLSurfaceView.MIN_FIELD_OF_VIEW_DEGREES;
import static com.google.common.truth.Truth.assertThat;
import static java.lang.Math.nextDown;
import static java.lang.Math.nextUp;
import static java.lang.Math.sqrt;
import static java.lang.Math.tan;
import static java.lang.Math.toRadians;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.opengl.Matrix;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.collect.ImmutableList;
import com.google.testing.junit.testparameterinjector.TestParameter;
import com.google.testing.junit.testparameterinjector.TestParameterValuesProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;
import org.robolectric.util.ReflectionHelpers;

/** Tests for {@link SphericalGLSurfaceView}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class SphericalGlSurfaceViewTest {

  private static final float EPSILON = 0.00001f;
  private static final float SQRT_3 = (float) sqrt(3);

  private SphericalGLSurfaceView sphericalGlSurfaceView;
  private SphericalGLSurfaceView.Renderer renderer;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    sphericalGlSurfaceView = new SphericalGLSurfaceView(context);
    renderer = sphericalGlSurfaceView.new Renderer(new SceneRenderer());
  }

  @Test
  public void getFieldOfViewDegrees_byDefault_returns90Degrees() {
    assertThat(sphericalGlSurfaceView.getFieldOfViewDegrees()).isEqualTo(90);
  }

  @Test
  public void onDrawFrame_byDefault_uses90DegreesAlongLongerAxis() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 200, /* height= */ 100);
    assertFrameScale(/* horizontalScale= */ 1, /* verticalScale= */ 2);

    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 200);
    assertFrameScale(/* horizontalScale= */ 2, /* verticalScale= */ 1);
  }

  @Test
  public void setFieldOfViewDegrees_afterSurfaceChanged_updatesProjectionWithoutResize() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 200, /* height= */ 100);
    assertFrameScale(/* horizontalScale= */ 1, /* verticalScale= */ 2);

    sphericalGlSurfaceView.setFieldOfViewDegrees(60);

    assertThat(sphericalGlSurfaceView.getFieldOfViewDegrees()).isEqualTo(60);
    assertFrameScale(/* horizontalScale= */ SQRT_3, /* verticalScale= */ 2 * SQRT_3);
  }

  @Test
  public void setFieldOfViewDegrees_beforeSurfaceChanged_appliesAndSurvivesResize() {
    sphericalGlSurfaceView.setFieldOfViewDegrees(120);

    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 200);
    assertFrameScale(/* horizontalScale= */ 2 / SQRT_3, /* verticalScale= */ 1 / SQRT_3);

    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 200, /* height= */ 100);
    assertFrameScale(/* horizontalScale= */ 1 / SQRT_3, /* verticalScale= */ 2 / SQRT_3);
  }

  @Test
  public void setFieldOfViewDegrees_atInclusiveBounds_appliesProjection() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 100);

    sphericalGlSurfaceView.setFieldOfViewDegrees(MIN_FIELD_OF_VIEW_DEGREES);
    float narrowScale = (float) (1 / tan(toRadians(MIN_FIELD_OF_VIEW_DEGREES / 2)));
    assertThat(sphericalGlSurfaceView.getFieldOfViewDegrees()).isEqualTo(MIN_FIELD_OF_VIEW_DEGREES);
    assertFrameScale(narrowScale, narrowScale);

    sphericalGlSurfaceView.setFieldOfViewDegrees(MAX_FIELD_OF_VIEW_DEGREES);
    float wideScale = (float) (1 / tan(toRadians(MAX_FIELD_OF_VIEW_DEGREES / 2)));
    assertThat(sphericalGlSurfaceView.getFieldOfViewDegrees()).isEqualTo(MAX_FIELD_OF_VIEW_DEGREES);
    assertFrameScale(wideScale, wideScale);
  }

  @Test
  public void setFieldOfViewDegrees_atWideAngle_keepsSmallMeshVisibleNearEdge() {
    renderer.onSurfaceChanged(/* gl= */ null, /* width= */ 100, /* height= */ 100);
    sphericalGlSurfaceView.setFieldOfViewDegrees(MAX_FIELD_OF_VIEW_DEGREES);
    renderer.onDrawFrame(/* gl= */ null);

    // Point at atan2(0.25, 0.05) ~= 78.7 degrees (< 80-degree half-FOV) and closer than Z_NEAR
    // (0.1f), simulating a small cube mesh near the edge of the frustum.
    float[] point = {0.25f, 0, -0.05f, 1};
    float[] clipPoint = new float[4];
    float[] viewProjectionMatrix = ReflectionHelpers.getField(renderer, "viewProjectionMatrix");
    Matrix.multiplyMV(
        clipPoint,
        /* resultVecOffset= */ 0,
        viewProjectionMatrix,
        /* lhsMatOffset= */ 0,
        point,
        /* rhsVecOffset= */ 0);

    assertThat(clipPoint[0]).isAtMost(clipPoint[3]);
    assertThat(clipPoint[2]).isAtLeast(-clipPoint[3]);
  }

  @Test
  public void setFieldOfViewDegrees_outsideSupportedRange_throwsAndPreservesValue(
      @TestParameter(valuesProvider = InvalidFieldOfViewDegreesProvider.class)
          float invalidFieldOfViewDegrees) {
    sphericalGlSurfaceView.setFieldOfViewDegrees(60);

    assertThrows(
        IllegalArgumentException.class,
        () -> sphericalGlSurfaceView.setFieldOfViewDegrees(invalidFieldOfViewDegrees));

    assertThat(sphericalGlSurfaceView.getFieldOfViewDegrees()).isEqualTo(60);
  }

  private void assertFrameScale(float horizontalScale, float verticalScale) {
    renderer.onDrawFrame(/* gl= */ null);
    float[] viewProjectionMatrix = ReflectionHelpers.getField(renderer, "viewProjectionMatrix");
    assertThat(viewProjectionMatrix[0]).isWithin(EPSILON).of(horizontalScale);
    assertThat(viewProjectionMatrix[5]).isWithin(EPSILON).of(verticalScale);
  }

  private static final class InvalidFieldOfViewDegreesProvider extends TestParameterValuesProvider {
    @Override
    protected ImmutableList<?> provideValues(TestParameterValuesProvider.Context context) {
      return ImmutableList.of(
          value(Float.NaN).withName("NaN"),
          value(Float.NEGATIVE_INFINITY).withName("NEGATIVE_INFINITY"),
          value(-1f).withName("-1"),
          value(0f).withName("0"),
          value(nextDown(MIN_FIELD_OF_VIEW_DEGREES)).withName("justBelowMin"),
          value(nextUp(MAX_FIELD_OF_VIEW_DEGREES)).withName("justAboveMax"),
          value(Float.POSITIVE_INFINITY).withName("POSITIVE_INFINITY"));
    }
  }
}
