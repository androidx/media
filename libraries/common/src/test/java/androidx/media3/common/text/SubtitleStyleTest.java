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
package androidx.media3.common.text;

import static com.google.common.truth.Truth.assertThat;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.accessibility.CaptioningManager;
import android.view.accessibility.CaptioningManager.CaptionStyle;
import androidx.test.core.app.ApplicationProvider;
import com.google.common.testing.EqualsTester;
import com.google.testing.junit.testparameterinjector.TestParameter;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/** Tests for {@link SubtitleStyle}. */
@RunWith(RobolectricTestParameterInjector.class)
public final class SubtitleStyleTest {

  private static final int COLOR_UNSPECIFIED = 0x00FFFFFF;

  @Test
  public void defaultStyle_unmodified_hasExpectedValues() {
    assertThat(SubtitleStyle.DEFAULT.foregroundColor).isEqualTo(Color.WHITE);
    assertThat(SubtitleStyle.DEFAULT.backgroundColor).isEqualTo(Color.BLACK);
    assertThat(SubtitleStyle.DEFAULT.windowColor).isEqualTo(Color.TRANSPARENT);
    assertThat(SubtitleStyle.DEFAULT.edgeType).isEqualTo(SubtitleStyle.EDGE_TYPE_NONE);
    assertThat(SubtitleStyle.DEFAULT.edgeColor).isEqualTo(Color.WHITE);
    assertThat(SubtitleStyle.DEFAULT.typeface).isNull();
  }

  @Test
  public void buildUpon_modifiedFields_preservesAllFields() {
    SubtitleStyle style =
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.YELLOW)
            .setBackgroundColor(Color.BLUE)
            .setWindowColor(Color.RED)
            .setEdgeType(SubtitleStyle.EDGE_TYPE_OUTLINE)
            .setEdgeColor(Color.GREEN)
            .setTypeface(Typeface.MONOSPACE)
            .build();

    SubtitleStyle rebuiltStyle = style.buildUpon().build();

    assertThat(rebuiltStyle).isEqualTo(style);
  }

  @Test
  public void fromCaptionStyle_withCustomValues_copiesAllSpecifiedFields() {
    Context context = ApplicationProvider.getApplicationContext();
    CaptioningManager captioningManager = context.getSystemService(CaptioningManager.class);
    shadowOf(captioningManager)
        .setUserStyle(
            /* foregroundColor= */ Color.YELLOW,
            /* backgroundColor= */ Color.BLUE,
            /* edgeType= */ CaptionStyle.EDGE_TYPE_OUTLINE,
            /* edgeColor= */ Color.GREEN,
            /* windowColor= */ Color.RED,
            /* typeface= */ "monospace");

    SubtitleStyle style = SubtitleStyle.fromCaptionStyle(captioningManager.getUserStyle());

    assertThat(style.foregroundColor).isEqualTo(Color.YELLOW);
    assertThat(style.backgroundColor).isEqualTo(Color.BLUE);
    assertThat(style.windowColor).isEqualTo(Color.RED);
    assertThat(style.edgeType).isEqualTo(SubtitleStyle.EDGE_TYPE_OUTLINE);
    assertThat(style.edgeColor).isEqualTo(Color.GREEN);
    assertThat(style.typeface).isEqualTo(Typeface.create("monospace", Typeface.NORMAL));
  }

  @Test
  public void fromCaptionStyle_withEdgeType_mapsToSubtitleStyleEdgeType(
      @TestParameter EdgeTypeCase testCase) {
    Context context = ApplicationProvider.getApplicationContext();
    CaptioningManager captioningManager = context.getSystemService(CaptioningManager.class);
    shadowOf(captioningManager)
        .setUserStyle(
            /* foregroundColor= */ COLOR_UNSPECIFIED,
            /* backgroundColor= */ COLOR_UNSPECIFIED,
            /* edgeType= */ testCase.captionStyleEdgeType,
            /* edgeColor= */ COLOR_UNSPECIFIED,
            /* windowColor= */ COLOR_UNSPECIFIED,
            /* typeface= */ null);

    SubtitleStyle style = SubtitleStyle.fromCaptionStyle(captioningManager.getUserStyle());

    assertThat(style.edgeType).isEqualTo(testCase.expectedSubtitleStyleEdgeType);
  }

  @Test
  public void fromCaptionStyle_withUnspecifiedValues_fallsBackToDefault() {
    Context context = ApplicationProvider.getApplicationContext();
    CaptioningManager captioningManager = context.getSystemService(CaptioningManager.class);
    shadowOf(captioningManager)
        .setUserStyle(
            /* foregroundColor= */ COLOR_UNSPECIFIED,
            /* backgroundColor= */ COLOR_UNSPECIFIED,
            /* edgeType= */ CaptionStyle.EDGE_TYPE_UNSPECIFIED,
            /* edgeColor= */ COLOR_UNSPECIFIED,
            /* windowColor= */ COLOR_UNSPECIFIED,
            /* typeface= */ null);

    SubtitleStyle style = SubtitleStyle.fromCaptionStyle(captioningManager.getUserStyle());

    assertThat(style).isEqualTo(SubtitleStyle.DEFAULT);
  }

  @Test
  public void equalsHashCode_multipleEqualityGroups_matchesContract() {
    new EqualsTester()
        .addEqualityGroup(
            new SubtitleStyle.Builder().build(),
            SubtitleStyle.DEFAULT.buildUpon().build(),
            SubtitleStyle.DEFAULT)
        // Different foreground color.
        .addEqualityGroup(new SubtitleStyle.Builder().setForegroundColor(Color.YELLOW).build())
        // Different background color.
        .addEqualityGroup(new SubtitleStyle.Builder().setBackgroundColor(Color.BLUE).build())
        // Different window color.
        .addEqualityGroup(new SubtitleStyle.Builder().setWindowColor(Color.RED).build())
        // Different edge type.
        .addEqualityGroup(
            new SubtitleStyle.Builder().setEdgeType(SubtitleStyle.EDGE_TYPE_OUTLINE).build())
        // Different edge color.
        .addEqualityGroup(new SubtitleStyle.Builder().setEdgeColor(Color.GREEN).build())
        // Different typeface.
        .addEqualityGroup(
            new SubtitleStyle.Builder().setTypeface(Typeface.MONOSPACE).build(),
            new SubtitleStyle.Builder().setTypeface(Typeface.MONOSPACE).build())
        .testEquals();
  }

  private enum EdgeTypeCase {
    NONE(CaptionStyle.EDGE_TYPE_NONE, SubtitleStyle.EDGE_TYPE_NONE),
    OUTLINE(CaptionStyle.EDGE_TYPE_OUTLINE, SubtitleStyle.EDGE_TYPE_OUTLINE),
    DROP_SHADOW(CaptionStyle.EDGE_TYPE_DROP_SHADOW, SubtitleStyle.EDGE_TYPE_DROP_SHADOW),
    RAISED(CaptionStyle.EDGE_TYPE_RAISED, SubtitleStyle.EDGE_TYPE_RAISED),
    DEPRESSED(CaptionStyle.EDGE_TYPE_DEPRESSED, SubtitleStyle.EDGE_TYPE_DEPRESSED);

    final int captionStyleEdgeType;
    final @SubtitleStyle.EdgeType int expectedSubtitleStyleEdgeType;

    EdgeTypeCase(
        int captionStyleEdgeType, @SubtitleStyle.EdgeType int expectedSubtitleStyleEdgeType) {
      this.captionStyleEdgeType = captionStyleEdgeType;
      this.expectedSubtitleStyleEdgeType = expectedSubtitleStyleEdgeType;
    }
  }
}
