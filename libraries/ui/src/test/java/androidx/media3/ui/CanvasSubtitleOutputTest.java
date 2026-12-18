/*
 * Copyright 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.ui;

import static com.google.common.truth.Truth.assertThat;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.text.Layout.Alignment;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextDirectionHeuristic;
import android.text.TextDirectionHeuristics;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.CharacterStyle;
import android.text.style.ForegroundColorSpan;
import android.text.style.ReplacementSpan;
import android.text.style.UnderlineSpan;
import android.view.View.MeasureSpec;
import androidx.media3.common.Flags;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.SubtitleStyle;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.testing.GcFinalization;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.jspecify.annotations.Nullable;
import org.robolectric.annotation.Config;

/**
 * Unit tests for {@link SubtitleView}, {@link CanvasSubtitleOutput}, and {@link SubtitlePainter}.
 */
@RunWith(AndroidJUnit4.class)
// Robolectric Canvas/Bitmap pixel rendering requires API 26+.
@Config(minSdk = 26)
public final class CanvasSubtitleOutputTest {

  private static final int VIEW_WIDTH = 400;
  private static final int VIEW_HEIGHT = 200;
  private static final SubtitleStyle WINDOW_ONLY_STYLE =
      new SubtitleStyle.Builder()
          .setForegroundColor(Color.TRANSPARENT)
          .setBackgroundColor(Color.TRANSPARENT)
          .build();

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  // Heap reachability is SDK-independent; run full-GC leak checks only on NEWEST_SDK.
  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void setCues_withNullAfterBitmapCue_releasesCachedBitmap() {
    SubtitleView subtitleView = createLaidOutSubtitleView();
    WeakReference<Bitmap> bitmapRef = drawNewBitmapCueOnSubtitleView(subtitleView);

    subtitleView.setCues(null);

    GcFinalization.awaitClear(bitmapRef);
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void update_withEmptyCuesAfterBitmapCue_releasesCachedBitmap() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    WeakReference<Bitmap> bitmapRef = drawNewBitmapCue(output);

    updateCues(output, ImmutableList.of());

    GcFinalization.awaitClear(bitmapRef);
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void update_withEmptyCuesAfterSpannedTextCue_releasesCachedTextLayouts() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    WeakReference<UnderlineSpan> spanRef = drawNewSpannedTextCue(output);

    updateCues(output, ImmutableList.of());

    GcFinalization.awaitClear(spanRef);
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void update_withFewerCues_releasesUnusedPainterLayouts() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Cue firstCue =
        createTopLeftBitmapCue(
            createSolidBitmap(/* width= */ 20, /* height= */ 20, /* color= */ Color.RED));
    WeakReference<UnderlineSpan> secondCueSpanRef = drawWithSecondSpannedTextCue(output, firstCue);

    updateCues(output, ImmutableList.of(firstCue));

    GcFinalization.awaitClear(secondCueSpanRef);
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void update_withEmptyCuesAfterCustomTextDirectionHeuristic_releasesCachedHeuristic() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    WeakReference<TextDirectionHeuristic> heuristicRef =
        drawRtlTextCueWithCustomTextDirectionHeuristic(output);

    updateCues(output, ImmutableList.of());

    GcFinalization.awaitClear(heuristicRef);
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void dispatchDraw_withEmptyTextCueAfterBitmapCue_releasesCachedBitmap() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    WeakReference<Bitmap> bitmapRef = drawNewBitmapCue(output);
    updateCues(output, ImmutableList.of(new Cue.Builder().setText("").build()));

    output.dispatchDraw(new Canvas(createTargetBitmap()));

    GcFinalization.awaitClear(bitmapRef);
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void dispatchDraw_withCollapsedBoundsAfterCueChange_releasesPreviousPainterBitmap() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    WeakReference<Bitmap> firstBitmapRef = drawNewBitmapCue(output);
    Cue replacementCue = new Cue.Builder().setText("Replacement subtitle").build();
    updateCues(output, ImmutableList.of(replacementCue));
    output.layout(0, 0, 0, 0);

    output.dispatchDraw(new Canvas(createTargetBitmap()));

    GcFinalization.awaitClear(firstBitmapRef);
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void dispatchDraw_withZeroTextSizeAfterCueChange_releasesPreviousPainterBitmap() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    WeakReference<Bitmap> firstBitmapRef = drawNewBitmapCue(output);
    Cue replacementCue = new Cue.Builder().setText("Replacement subtitle").build();
    output.update(
        ImmutableList.of(replacementCue),
        SubtitleStyle.DEFAULT,
        /* textSize= */ 0f,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_LTR);

    output.dispatchDraw(new Canvas(createTargetBitmap()));

    GcFinalization.awaitClear(firstBitmapRef);
  }

  @Test
  public void dispatchDraw_withSameBitmapCueAfterEmptyCues_rendersCueAgain() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap firstTarget = createTargetBitmap();
    Bitmap secondTarget = createTargetBitmap();
    Cue bitmapCue =
        createTopLeftBitmapCue(
            createSolidBitmap(/* width= */ 20, /* height= */ 20, /* color= */ Color.RED));
    updateCues(output, ImmutableList.of(bitmapCue));
    output.dispatchDraw(new Canvas(firstTarget));
    updateCues(output, ImmutableList.of());
    updateCues(output, ImmutableList.of(bitmapCue));

    output.dispatchDraw(new Canvas(secondTarget));

    assertThat(firstTarget.getPixel(10, 10)).isEqualTo(Color.RED);
    assertThat(secondTarget.getPixel(10, 10)).isEqualTo(Color.RED);
  }

  @Test
  @Config(qualifiers = "xhdpi") // Density 2.
  public void dispatchDraw_withDipAbsoluteSizeSpan_scalesSizeByDisplayDensity() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    updateWindowOnlyCues(
        output,
        ImmutableList.of(
            createSpannedTextCue(
                "Subtitle",
                new AbsoluteSizeSpan(/* size= */ 20, /* dip= */ true),
                /* lineFraction= */ 0f,
                /* windowColor= */ Color.BLUE)));
    Bitmap target = createTargetBitmap();

    output.dispatchDraw(new Canvas(target));

    // 20dp at density 2 is 40px text, so the window is at least 40px tall. If the density were
    // ignored, the text would be 20px and the window about 28px tall.
    assertThat(findColorBounds(target, Color.BLUE).height()).isAtLeast(40);
  }

  @Test
  public void dispatchDraw_withSameTextCueAfterEmptyCues_rendersCueAgain() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap firstTarget = createTargetBitmap();
    Bitmap secondTarget = createTargetBitmap();
    Cue textCue = createTopLeftTextCue("Subtitle", /* windowColor= */ Color.BLUE);
    updateCues(output, ImmutableList.of(textCue));
    output.dispatchDraw(new Canvas(firstTarget));
    updateCues(output, ImmutableList.of());
    updateCues(output, ImmutableList.of(textCue));

    output.dispatchDraw(new Canvas(secondTarget));

    assertThat(firstTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
    assertThat(secondTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
  }

  @Test
  public void dispatchDraw_withSameTextCueAfterCollapsedBounds_rendersCueWhenExpanded() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap firstTarget = createTargetBitmap();
    Bitmap expandedTarget = createTargetBitmap();
    Cue textCue = createTopLeftTextCue("Subtitle", /* windowColor= */ Color.BLUE);
    updateCues(output, ImmutableList.of(textCue));
    output.dispatchDraw(new Canvas(firstTarget));
    output.layout(0, 0, 0, 0);
    output.dispatchDraw(new Canvas(createTargetBitmap()));
    output.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT);

    output.dispatchDraw(new Canvas(expandedTarget));

    assertThat(firstTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
    assertThat(expandedTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
  }

  @Test
  public void dispatchDraw_withZeroSizeSameTextCueAfterTextCue_clearsPreviousTextLayout() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap firstTarget = createTargetBitmap();
    Bitmap zeroSizeTarget = createTargetBitmap();
    Cue textCue = createTopLeftTextCue("Subtitle", /* windowColor= */ Color.BLUE);
    Cue zeroSizeCue = textCue.buildUpon().setSize(0f).build();
    updateCues(output, ImmutableList.of(textCue));
    output.dispatchDraw(new Canvas(firstTarget));
    updateCues(output, ImmutableList.of(zeroSizeCue));

    output.dispatchDraw(new Canvas(zeroSizeTarget));

    assertThat(firstTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
    assertThat(zeroSizeTarget.getPixel(10, 8)).isEqualTo(Color.TRANSPARENT);
  }

  @Test
  public void dispatchDraw_withZeroHorizontalWidthCueAfterTextCue_clearsPreviousTextLayout() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap firstTarget = createTargetBitmap();
    Bitmap zeroWidthTarget = createTargetBitmap();
    Cue textCue = createTopLeftTextCue("Subtitle", /* windowColor= */ Color.BLUE);
    Cue offRightEdgeCue =
        textCue.buildUpon().setPosition(1f).setPositionAnchor(Cue.ANCHOR_TYPE_START).build();
    updateCues(output, ImmutableList.of(textCue));
    output.dispatchDraw(new Canvas(firstTarget));
    updateCues(output, ImmutableList.of(offRightEdgeCue));

    output.dispatchDraw(new Canvas(zeroWidthTarget));

    assertThat(firstTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
    assertThat(zeroWidthTarget.getPixel(10, 8)).isEqualTo(Color.TRANSPARENT);
  }

  @Test
  public void dispatchDraw_withRepeatedUnchangedVerticalCueUpdate_reusesCachedTextLayout() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap firstTarget = createTargetBitmap();
    Bitmap secondTarget = createTargetBitmap();
    AtomicInteger heuristicCallCount = new AtomicInteger();
    TextDirectionHeuristic countingHeuristic = createCountingHeuristic(heuristicCallCount);
    Cue verticalRtlCue =
        new Cue.Builder()
            .setText("שלום")
            .setTextAlignment(Alignment.ALIGN_NORMAL)
            .setVerticalType(Cue.VERTICAL_TYPE_RL)
            .setWindowColor(Color.BLUE)
            .setLine(1f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_END)
            .setSize(1f)
            .build();
    updateCuesWithHeuristic(output, ImmutableList.of(verticalRtlCue), countingHeuristic);
    output.dispatchDraw(new Canvas(firstTarget));
    int callCountAfterFirstDraw = heuristicCallCount.get();
    updateCuesWithHeuristic(output, ImmutableList.of(verticalRtlCue), countingHeuristic);

    output.dispatchDraw(new Canvas(secondTarget));

    assertThat(callCountAfterFirstDraw).isGreaterThan(0);
    assertThat(heuristicCallCount.get()).isEqualTo(callCountAfterFirstDraw);
    assertThat(firstTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
    assertThat(secondTarget.getPixel(10, 8)).isEqualTo(Color.BLUE);
  }

  @Test
  public void dispatchDraw_multiLineNegativeLines_stacksWithoutOverlap() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap target = createTargetBitmap();
    Cue firstCue =
        new Cue.Builder()
            .setText("Line 1\nLine 2")
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue secondCue =
        new Cue.Builder()
            .setText("Second cue")
            .setLine(-2f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(firstCue, secondCue));

    output.dispatchDraw(new Canvas(target));

    Rect firstBounds = findColorBounds(target, Color.RED);
    Rect secondBounds = findColorBounds(target, Color.BLUE);
    assertThat(firstBounds.isEmpty()).isFalse();
    assertThat(secondBounds.isEmpty()).isFalse();
    assertThat(firstBounds.bottom).isEqualTo(VIEW_HEIGHT);
    assertThat(secondBounds.bottom).isEqualTo(firstBounds.top);
  }

  @Test
  public void dispatchDraw_multiLinePositiveLines_stacksWithoutOverlap() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap target = createTargetBitmap();
    Cue firstCue =
        new Cue.Builder()
            .setText("Line 1\nLine 2")
            .setLine(0f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue secondCue =
        new Cue.Builder()
            .setText("Second cue")
            .setLine(1f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(firstCue, secondCue));

    output.dispatchDraw(new Canvas(target));

    Rect firstBounds = findColorBounds(target, Color.RED);
    Rect secondBounds = findColorBounds(target, Color.BLUE);
    assertThat(firstBounds.isEmpty()).isFalse();
    assertThat(secondBounds.isEmpty()).isFalse();
    assertThat(firstBounds.top).isEqualTo(0);
    assertThat(secondBounds.top).isEqualTo(firstBounds.bottom);
  }

  @Test
  public void dispatchDraw_unsetLineCuesWithBottomPadding_stacksWithoutOverlap() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue firstCue =
        new Cue.Builder().setText("Line 1\nLine 2\nLine 3").setWindowColor(Color.RED).build();
    Cue secondCue = new Cue.Builder().setText("Second cue").setWindowColor(Color.BLUE).build();
    output.update(
        ImmutableList.of(firstCue),
        WINDOW_ONLY_STYLE,
        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        /* bottomPaddingFraction= */ 0.2f,
        TextDirectionHeuristics.FIRSTSTRONG_LTR);
    output.dispatchDraw(new Canvas(soloTarget));
    output.update(
        ImmutableList.of(firstCue, secondCue),
        WINDOW_ONLY_STYLE,
        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        /* bottomPaddingFraction= */ 0.2f,
        TextDirectionHeuristics.FIRSTSTRONG_LTR);

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloFirstBounds = findColorBounds(soloTarget, Color.RED);
    Rect firstBounds = findColorBounds(combinedTarget, Color.RED);
    Rect secondBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloFirstBounds.isEmpty()).isFalse();
    assertThat(firstBounds).isEqualTo(soloFirstBounds);
    assertThat(secondBounds.isEmpty()).isFalse();
    assertThat(secondBounds.bottom).isEqualTo(firstBounds.top);
  }

  @Test
  public void dispatchDraw_sameLineSideBySideCues_staysOnSameLine() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap target = createTargetBitmap();
    Cue leftCue =
        new Cue.Builder()
            .setText("Left")
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setPosition(0.25f)
            .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setSize(0.4f)
            .setWindowColor(Color.RED)
            .build();
    Cue rightCue =
        new Cue.Builder()
            .setText("Right")
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setPosition(0.75f)
            .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setSize(0.4f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(leftCue, rightCue));

    output.dispatchDraw(new Canvas(target));

    Rect leftBounds = findColorBounds(target, Color.RED);
    Rect rightBounds = findColorBounds(target, Color.BLUE);
    assertThat(leftBounds.isEmpty()).isFalse();
    assertThat(rightBounds.isEmpty()).isFalse();
    assertThat(rightBounds.top).isEqualTo(leftBounds.top);
    assertThat(rightBounds.bottom).isEqualTo(leftBounds.bottom);
    assertThat(leftBounds.right).isAtMost(rightBounds.left);
  }

  @Test
  public void dispatchDraw_reverseOrderedCollidingNegativeLines_shiftsLaterCueAbove() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloFirstTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue firstCue =
        new Cue.Builder()
            .setText("First cue at line -3")
            .setLine(-3f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue secondCue =
        new Cue.Builder()
            .setText("Second cue top\nSecond cue bottom")
            .setLine(-2f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(firstCue));
    output.dispatchDraw(new Canvas(soloFirstTarget));
    updateWindowOnlyCues(output, ImmutableList.of(firstCue, secondCue));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloFirstBounds = findColorBounds(soloFirstTarget, Color.RED);
    Rect firstBounds = findColorBounds(combinedTarget, Color.RED);
    Rect secondBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloFirstBounds.isEmpty()).isFalse();
    assertThat(firstBounds).isEqualTo(soloFirstBounds);
    assertThat(secondBounds.isEmpty()).isFalse();
    assertThat(secondBounds.bottom).isEqualTo(firstBounds.top);
  }

  @Test
  public void dispatchDraw_lineNumberOverlappingFractionalCue_shiftsAboveFixedCue() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloFixedTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue fixedCue =
        new Cue.Builder()
            .setText("Fixed")
            .setLine(0.98f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_END)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue autoCue =
        new Cue.Builder()
            .setText("Auto")
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(fixedCue));
    output.dispatchDraw(new Canvas(soloFixedTarget));
    updateWindowOnlyCues(output, ImmutableList.of(fixedCue, autoCue));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloFixedBounds = findColorBounds(soloFixedTarget, Color.RED);
    Rect fixedBounds = findColorBounds(combinedTarget, Color.RED);
    Rect autoBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloFixedBounds.isEmpty()).isFalse();
    assertThat(fixedBounds).isEqualTo(soloFixedBounds);
    assertThat(autoBounds.isEmpty()).isFalse();
    assertThat(autoBounds.bottom).isEqualTo(fixedBounds.top);
  }

  @Test
  public void dispatchDraw_unsetLineBeforeFractionalCue_shiftsAboveFixedCue() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloFixedTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue movableCue = new Cue.Builder().setText("Movable").setWindowColor(Color.BLUE).build();
    Cue fixedCue =
        new Cue.Builder()
            .setText("Fixed")
            .setLine(0.92f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_END)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(fixedCue));
    output.dispatchDraw(new Canvas(soloFixedTarget));
    updateWindowOnlyCues(output, ImmutableList.of(movableCue, fixedCue));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloFixedBounds = findColorBounds(soloFixedTarget, Color.RED);
    Rect fixedBounds = findColorBounds(combinedTarget, Color.RED);
    Rect movableBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloFixedBounds.isEmpty()).isFalse();
    assertThat(fixedBounds).isEqualTo(soloFixedBounds);
    assertThat(movableBounds.isEmpty()).isFalse();
    assertThat(movableBounds.bottom).isEqualTo(fixedBounds.top);
  }

  @Test
  public void dispatchDraw_overlappingFractionalCues_keepsFixedPositions() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloFirstTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue firstCue =
        new Cue.Builder()
            .setText("First")
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue secondCue =
        new Cue.Builder()
            .setText("Second")
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(firstCue));
    output.dispatchDraw(new Canvas(soloFirstTarget));
    updateWindowOnlyCues(output, ImmutableList.of(firstCue, secondCue));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloFirstBounds = findColorBounds(soloFirstTarget, Color.RED);
    Rect secondBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloFirstBounds.isEmpty()).isFalse();
    assertThat(secondBounds).isEqualTo(soloFirstBounds);
  }

  @Test
  public void dispatchDraw_unsetLineTextOverlappingBitmap_neitherCueMoves() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloTextTarget = createTargetBitmap();
    Bitmap soloBitmapTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue textCue = new Cue.Builder().setText("Bottom text").setWindowColor(Color.BLUE).build();
    Cue bitmapCue =
        new Cue.Builder()
            .setBitmap(createSolidBitmap(/* width= */ 100, /* height= */ 60, Color.RED))
            .setLine(0.98f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_END)
            .setPosition(0.5f)
            .setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setSize(0.5f)
            .setBitmapHeight(0.3f)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(textCue));
    output.dispatchDraw(new Canvas(soloTextTarget));
    updateWindowOnlyCues(output, ImmutableList.of(bitmapCue));
    output.dispatchDraw(new Canvas(soloBitmapTarget));
    // Draw bitmap first so the overlapping text paints on top and both bounding boxes stay visible.
    updateWindowOnlyCues(output, ImmutableList.of(bitmapCue, textCue));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloTextBounds = findColorBounds(soloTextTarget, Color.BLUE);
    Rect soloBitmapBounds = findColorBounds(soloBitmapTarget, Color.RED);
    Rect combinedTextBounds = findColorBounds(combinedTarget, Color.BLUE);
    Rect combinedBitmapBounds = findColorBounds(combinedTarget, Color.RED);
    assertThat(soloTextBounds.isEmpty()).isFalse();
    assertThat(soloBitmapBounds.isEmpty()).isFalse();
    assertThat(Rect.intersects(soloTextBounds, soloBitmapBounds)).isTrue();
    assertThat(combinedTextBounds).isEqualTo(soloTextBounds);
    assertThat(combinedBitmapBounds).isEqualTo(soloBitmapBounds);
  }

  @Test
  public void dispatchDraw_shiftedCueFromEarlierCueChange_reusesCachedTextLayout() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap firstTarget = createTargetBitmap();
    Bitmap secondTarget = createTargetBitmap();
    AtomicInteger heuristicCallCount = new AtomicInteger();
    TextDirectionHeuristic countingHeuristic = createCountingHeuristic(heuristicCallCount);
    Cue shortFirstCue =
        new Cue.Builder()
            .setText("One line")
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue tallFirstCue = shortFirstCue.buildUpon().setText("Line 1\nLine 2\nLine 3").build();
    Cue secondRtlCue =
        new Cue.Builder()
            .setText("שלום")
            .setLine(-2f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    output.update(
        ImmutableList.of(shortFirstCue, secondRtlCue),
        WINDOW_ONLY_STYLE,
        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        countingHeuristic);
    output.dispatchDraw(new Canvas(firstTarget));
    int callCountAfterFirstDraw = heuristicCallCount.get();
    output.update(
        ImmutableList.of(tallFirstCue, secondRtlCue),
        WINDOW_ONLY_STYLE,
        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        countingHeuristic);

    output.dispatchDraw(new Canvas(secondTarget));

    Rect firstDrawSecondBounds = findColorBounds(firstTarget, Color.BLUE);
    Rect secondDrawSecondBounds = findColorBounds(secondTarget, Color.BLUE);
    Rect secondDrawFirstBounds = findColorBounds(secondTarget, Color.RED);
    assertThat(callCountAfterFirstDraw).isGreaterThan(0);
    assertThat(heuristicCallCount.get()).isEqualTo(callCountAfterFirstDraw);
    assertThat(secondDrawSecondBounds.top).isLessThan(firstDrawSecondBounds.top);
    assertThat(secondDrawSecondBounds.bottom).isEqualTo(secondDrawFirstBounds.top);
  }

  @Test
  public void dispatchDraw_cuesExceedingViewportHeight_keepsOriginalPosition() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloSecondTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    // Each 12-line cue exceeds half of VIEW_HEIGHT (200px), so neither shift direction fits.
    String tallText = "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n11\n12";
    Cue tallCue1 =
        new Cue.Builder()
            .setText(tallText)
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue tallCue2 =
        new Cue.Builder()
            .setText(tallText)
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(tallCue2));
    output.dispatchDraw(new Canvas(soloSecondTarget));
    updateWindowOnlyCues(output, ImmutableList.of(tallCue1, tallCue2));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloSecondBounds = findColorBounds(soloSecondTarget, Color.BLUE);
    Rect secondBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloSecondBounds.isEmpty()).isFalse();
    assertThat(soloSecondBounds.height() * 2).isGreaterThan(VIEW_HEIGHT);
    assertThat(secondBounds).isEqualTo(soloSecondBounds);
  }

  @Test
  public void dispatchDraw_withViewPadding_fallsBackWithinPaddedBounds() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    int paddingTop = 60;
    int paddingBottom = 40;
    output.setPadding(/* left= */ 0, paddingTop, /* right= */ 0, paddingBottom);
    Bitmap topFallbackTarget = createTargetBitmap();
    Bitmap bottomFallbackTarget = createTargetBitmap();
    Cue fixedTopCue =
        new Cue.Builder()
            .setText("Fixed top")
            .setLine(0f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue negativeCueNearTop =
        new Cue.Builder()
            .setText("Negative cue")
            .setLine(-4f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    Cue fixedBottomCue =
        new Cue.Builder()
            .setText("Fixed bottom")
            .setLine(1f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_END)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue positiveCueNearBottom =
        new Cue.Builder()
            .setText("Positive cue")
            .setLine(3f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    output.update(
        ImmutableList.of(fixedTopCue, negativeCueNearTop),
        WINDOW_ONLY_STYLE,
        /* textSize= */ 20f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_LTR);
    output.dispatchDraw(new Canvas(topFallbackTarget));
    output.update(
        ImmutableList.of(fixedBottomCue, positiveCueNearBottom),
        WINDOW_ONLY_STYLE,
        /* textSize= */ 20f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_LTR);

    output.dispatchDraw(new Canvas(bottomFallbackTarget));

    Rect topFixedBounds = findColorBounds(topFallbackTarget, Color.RED);
    Rect topMovableBounds = findColorBounds(topFallbackTarget, Color.BLUE);
    Rect bottomFixedBounds = findColorBounds(bottomFallbackTarget, Color.RED);
    Rect bottomMovableBounds = findColorBounds(bottomFallbackTarget, Color.BLUE);
    assertThat(topFixedBounds.top).isEqualTo(paddingTop);
    assertThat(topMovableBounds.top).isEqualTo(topFixedBounds.bottom);
    assertThat(bottomFixedBounds.bottom).isEqualTo(VIEW_HEIGHT - paddingBottom);
    assertThat(bottomMovableBounds.bottom).isEqualTo(bottomFixedBounds.top);
  }

  @Test
  public void dispatchDraw_overlapAvoidanceFlagDisabled_doesNotShiftOverlappingCues() {
    Flags.disableFlag(Flags.FLAG_AVOID_OVERLAPPING_SUBTITLE_CUES);
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloSecondTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue firstCue =
        new Cue.Builder()
            .setText("Line 1\nLine 2")
            .setLine(-1f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.RED)
            .build();
    Cue secondCue =
        new Cue.Builder()
            .setText("Second cue")
            .setLine(-2f, Cue.LINE_TYPE_NUMBER)
            .setSize(1f)
            .setWindowColor(Color.BLUE)
            .build();
    updateWindowOnlyCues(output, ImmutableList.of(secondCue));
    output.dispatchDraw(new Canvas(soloSecondTarget));
    updateWindowOnlyCues(output, ImmutableList.of(firstCue, secondCue));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloSecondBounds = findColorBounds(soloSecondTarget, Color.BLUE);
    Rect secondBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloSecondBounds.isEmpty()).isFalse();
    assertThat(secondBounds).isEqualTo(soloSecondBounds);
  }

  @Test
  public void dispatchDraw_translucentArabicText_doesNotDoubleBlendOverlappingJoins() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    int[] alphas = {51, 128, 179, 255};
    for (int alpha : alphas) {
      Bitmap target = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
      SubtitleStyle style =
          new SubtitleStyle.Builder()
              .setForegroundColor(Color.argb(alpha, 255, 255, 255))
              .setBackgroundColor(Color.TRANSPARENT)
              .setWindowColor(Color.TRANSPARENT)
              .build();
      Cue arabicCue =
          new Cue.Builder()
              .setText("ببب، في عيونك")
              .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
              .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
              .build();
      output.update(
          ImmutableList.of(arabicCue),
          style,
          /* textSize= */ 48f,
          Cue.TEXT_SIZE_TYPE_ABSOLUTE,
          SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
          TextDirectionHeuristics.FIRSTSTRONG_RTL);

      output.dispatchDraw(new Canvas(target));

      int maxChannel = 0;
      for (int y = 0; y < target.getHeight(); y++) {
        for (int x = 0; x < target.getWidth(); x++) {
          maxChannel = Math.max(maxChannel, Color.red(target.getPixel(x, y)));
        }
      }
      assertThat(maxChannel).isAtLeast(alpha - 4);
      assertThat(maxChannel).isAtMost(alpha + 2);
    }
  }

  @Test
  public void dispatchDraw_translucentSpannedWrappedText_doesNotDoubleBlendAndPreservesBitmapCue() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap target = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    SubtitleStyle style =
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 255, 255, 255))
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build();
    SpannableString spannedText = new SpannableString("ببب، في عيونك — تبقى الكلمات متصلة حتى وهي خافتة");
    spannedText.setSpan(
        new ForegroundColorSpan(Color.argb(128, 0, 255, 0)),
        0,
        "ببب، في عيونك".length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    Cue textCue =
        new Cue.Builder()
            .setText(spannedText)
            .setLine(0f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setSize(0.8f)
            .build();
    Bitmap cueBitmap = createSolidBitmap(/* width= */ 20, /* height= */ 20, Color.WHITE);
    Cue bitmapCue =
        new Cue.Builder()
            .setBitmap(cueBitmap)
            .setPosition(0f)
            .setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(0.75f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setSize(0.25f)
            .setBitmapHeight(0.2f)
            .build();
    output.update(
        ImmutableList.of(textCue, bitmapCue),
        style,
        /* textSize= */ 36f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);

    output.dispatchDraw(new Canvas(target));

    int maxPureGreen = 0;
    int maxGrayWhite = 0;
    for (int y = 0; y < VIEW_HEIGHT / 2; y++) {
      for (int x = 0; x < VIEW_WIDTH; x++) {
        int pixel = target.getPixel(x, y);
        int r = Color.red(pixel);
        int g = Color.green(pixel);
        int b = Color.blue(pixel);
        if (r == 0 && b == 0) {
          maxPureGreen = Math.max(maxPureGreen, g);
        }
        if (r == g && g == b) {
          maxGrayWhite = Math.max(maxGrayWhite, r);
        }
      }
    }
    assertThat(maxPureGreen).isGreaterThan(100);
    assertThat(maxPureGreen).isAtMost(130);
    assertThat(maxGrayWhite).isGreaterThan(100);
    assertThat(maxGrayWhite).isAtMost(130);
    Rect bitmapBounds = findColorBounds(target, Color.WHITE);
    assertThat(bitmapBounds.isEmpty()).isFalse();
  }

  @Test
  public void dispatchDraw_mixedAlphaForegroundSpans_preservesOpaqueAndTranslucentBucketsIndependently() {
    CanvasSubtitleOutput output = createLaidOutOutput();

    // Case 1: translucent base (128 white) + opaque red span (255).
    Bitmap target1 = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    SpannableString text1 = new SpannableString("ببب، في عيونك — تبقى");
    text1.setSpan(
        new ForegroundColorSpan(Color.RED),
        "ببب، في عيونك — ".length(),
        text1.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    Cue cue1 =
        new Cue.Builder()
            .setText(text1)
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .build();
    output.update(
        ImmutableList.of(cue1),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 255, 255, 255))
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 40f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    output.dispatchDraw(new Canvas(target1));

    int maxWhiteGray = 0;
    boolean hasOpaqueRed = false;
    for (int y = 0; y < target1.getHeight(); y++) {
      for (int x = 0; x < target1.getWidth(); x++) {
        int pixel = target1.getPixel(x, y);
        int r = Color.red(pixel);
        int g = Color.green(pixel);
        int b = Color.blue(pixel);
        if (r == g && g == b) {
          maxWhiteGray = Math.max(maxWhiteGray, r);
        }
        if (r == 255 && g == 0 && b == 0) {
          hasOpaqueRed = true;
        }
      }
    }
    assertThat(maxWhiteGray).isGreaterThan(100);
    assertThat(maxWhiteGray).isAtMost(130);
    assertThat(hasOpaqueRed).isTrue();

    // Case 2: opaque base (255 white) + translucent green span (128).
    Bitmap target2 = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    SpannableString text2 = new SpannableString("Hello ببب، في عيونك");
    text2.setSpan(
        new ForegroundColorSpan(Color.argb(128, 0, 255, 0)),
        "Hello ".length(),
        text2.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    Cue cue2 =
        new Cue.Builder()
            .setText(text2)
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .build();
    output.update(
        ImmutableList.of(cue2),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.WHITE)
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 40f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_LTR);
    output.dispatchDraw(new Canvas(target2));

    int maxPureGreen = 0;
    boolean hasOpaqueWhite = false;
    for (int y = 0; y < target2.getHeight(); y++) {
      for (int x = 0; x < target2.getWidth(); x++) {
        int pixel = target2.getPixel(x, y);
        int r = Color.red(pixel);
        int g = Color.green(pixel);
        int b = Color.blue(pixel);
        if (r == 0 && b == 0) {
          maxPureGreen = Math.max(maxPureGreen, g);
        }
        if (pixel == Color.WHITE) {
          hasOpaqueWhite = true;
        }
      }
    }
    assertThat(hasOpaqueWhite).isTrue();
    assertThat(maxPureGreen).isGreaterThan(100);
    assertThat(maxPureGreen).isAtMost(130);
  }

  @Test
  public void dispatchDraw_translucentTextWithBackgroundWindowAndOutline_preservesIndependentAlphas() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap target = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    SubtitleStyle style =
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 0, 0, 0))
            .setBackgroundColor(Color.argb(128, 0, 0, 255))
            .setWindowColor(Color.argb(128, 255, 0, 0))
            .setEdgeType(SubtitleStyle.EDGE_TYPE_OUTLINE)
            .setEdgeColor(Color.argb(128, 0, 255, 0))
            .build();
    SpannableString spanned = new SpannableString("ببب، في عيونك");
    spanned.setSpan(
        new BackgroundColorSpan(Color.argb(128, 0, 0, 255)),
        0,
        spanned.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    Cue cue =
        new Cue.Builder()
            .setText(spanned)
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .build();
    output.update(
        ImmutableList.of(cue),
        style,
        /* textSize= */ 36f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);

    output.dispatchDraw(new Canvas(target));

    // Window only (outside text background): 50% red over black = (128, 0, 0).
    assertThat(findColorBounds(target, Color.rgb(128, 0, 0)).isEmpty()).isFalse();
    // Text background (style + inline span, over window): blue ~128 without outline/text overlap.
    int maxPureWindowRed = 0;
    int maxBgBlue = 0;
    int maxOutlineGreen = 0;
    for (int y = 0; y < target.getHeight(); y++) {
      for (int x = 0; x < target.getWidth(); x++) {
        int pixel = target.getPixel(x, y);
        int r = Color.red(pixel);
        int g = Color.green(pixel);
        int b = Color.blue(pixel);
        if (g == 0 && b == 0) {
          maxPureWindowRed = Math.max(maxPureWindowRed, r);
        }
        if (g == 0 && b > 100) {
          maxBgBlue = Math.max(maxBgBlue, b);
        }
        if (g > 100 && r < 64 && b < 80) {
          maxOutlineGreen = Math.max(maxOutlineGreen, g);
        }
      }
    }
    assertThat(maxPureWindowRed).isIn(com.google.common.collect.Range.closed(126, 130));
    assertThat(maxBgBlue).isIn(com.google.common.collect.Range.closed(126, 134));
    assertThat(maxOutlineGreen).isIn(com.google.common.collect.Range.closed(120, 134));

    // Opaque black background still renders over blue target and keeps 50% white text <= 130.
    Bitmap targetOpaqueBg = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLUE);
    Cue plainCue =
        new Cue.Builder()
            .setText("ببب، في عيونك")
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .build();
    output.update(
        ImmutableList.of(plainCue),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 255, 255, 255))
            .setBackgroundColor(Color.BLACK)
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 36f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    output.dispatchDraw(new Canvas(targetOpaqueBg));
    assertThat(findColorBounds(targetOpaqueBg, Color.BLACK).isEmpty()).isFalse();
    int maxFgChannel = 0;
    for (int y = 0; y < targetOpaqueBg.getHeight(); y++) {
      for (int x = 0; x < targetOpaqueBg.getWidth(); x++) {
        int pixel = targetOpaqueBg.getPixel(x, y);
        if (Color.blue(pixel) == Color.red(pixel)) {
          maxFgChannel = Math.max(maxFgChannel, Color.red(pixel));
        }
      }
    }
    assertThat(maxFgChannel).isGreaterThan(100);
    assertThat(maxFgChannel).isAtMost(130);
  }

  @Test
  public void dispatchDraw_translucentDropShadowAndBevelText_doesNotDoubleBlendOverlappingJoins() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    for (int edgeType :
        new int[] {
          SubtitleStyle.EDGE_TYPE_DROP_SHADOW,
          SubtitleStyle.EDGE_TYPE_RAISED,
          SubtitleStyle.EDGE_TYPE_DEPRESSED
        }) {
      Bitmap target = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
      SpannableString spanned = new SpannableString("Hello ببب، في عيونك");
      spanned.setSpan(
          new ForegroundColorSpan(Color.argb(128, 0, 255, 0)),
          "Hello ".length(),
          spanned.length(),
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      Cue cue =
          new Cue.Builder()
              .setText(spanned)
              .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
              .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
              .build();
      output.update(
          ImmutableList.of(cue),
          new SubtitleStyle.Builder()
              .setForegroundColor(Color.WHITE)
              .setBackgroundColor(Color.TRANSPARENT)
              .setWindowColor(Color.TRANSPARENT)
              .setEdgeType(edgeType)
              .setEdgeColor(Color.BLUE)
              .build(),
          /* textSize= */ 40f,
          Cue.TEXT_SIZE_TYPE_ABSOLUTE,
          SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
          TextDirectionHeuristics.FIRSTSTRONG_LTR);

      output.dispatchDraw(new Canvas(target));

      int maxPureGreen = 0;
      int maxShadowBlue = 0;
      for (int y = 0; y < target.getHeight(); y++) {
        for (int x = 0; x < target.getWidth(); x++) {
          int pixel = target.getPixel(x, y);
          int r = Color.red(pixel);
          int g = Color.green(pixel);
          int b = Color.blue(pixel);
          if (r == 0 && b == 0) {
            maxPureGreen = Math.max(maxPureGreen, g);
          }
          if (r == 0 && g < 16) {
            maxShadowBlue = Math.max(maxShadowBlue, b);
          }
        }
      }
      assertThat(maxPureGreen).isGreaterThan(100);
      assertThat(maxPureGreen).isAtMost(130);
      assertThat(maxShadowBlue).isGreaterThan(20);
    }
  }

  @Test
  public void dispatchDraw_nestedForegroundSpansWithDropShadow_preservesShadowAndSingleAlpha() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap target = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    SpannableString spanned = new SpannableString("ببب في\n\nعيونك");
    spanned.setSpan(
        new ForegroundColorSpan(Color.WHITE), 0, spanned.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    spanned.setSpan(
        new ForegroundColorSpan(Color.argb(128, 0, 255, 0)),
        0,
        "ببب في".length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    Cue cue =
        new Cue.Builder()
            .setText(spanned)
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .build();
    output.update(
        ImmutableList.of(cue),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.WHITE)
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .setEdgeType(SubtitleStyle.EDGE_TYPE_DROP_SHADOW)
            .setEdgeColor(Color.BLUE)
            .build(),
        /* textSize= */ 36f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);

    output.dispatchDraw(new Canvas(target));

    int maxPureGreen = 0;
    int greenLeft = Integer.MAX_VALUE;
    int greenTop = Integer.MAX_VALUE;
    int greenRight = Integer.MIN_VALUE;
    int greenBottom = Integer.MIN_VALUE;
    int whiteLeft = Integer.MAX_VALUE;
    int whiteTop = Integer.MAX_VALUE;
    int whiteRight = Integer.MIN_VALUE;
    int whiteBottom = Integer.MIN_VALUE;
    for (int y = 0; y < target.getHeight(); y++) {
      for (int x = 0; x < target.getWidth(); x++) {
        int pixel = target.getPixel(x, y);
        int r = Color.red(pixel);
        int g = Color.green(pixel);
        int b = Color.blue(pixel);
        if (r == 0 && b == 0) {
          maxPureGreen = Math.max(maxPureGreen, g);
        }
        if (g > 40 && r < 20 && b < 20) {
          greenLeft = Math.min(greenLeft, x);
          greenTop = Math.min(greenTop, y);
          greenRight = Math.max(greenRight, x);
          greenBottom = Math.max(greenBottom, y);
        }
        if (r > 180 && g > 180) {
          whiteLeft = Math.min(whiteLeft, x);
          whiteTop = Math.min(whiteTop, y);
          whiteRight = Math.max(whiteRight, x);
          whiteBottom = Math.max(whiteBottom, y);
        }
      }
    }
    assertThat(greenLeft).isLessThan(Integer.MAX_VALUE);
    assertThat(whiteLeft).isLessThan(Integer.MAX_VALUE);
    assertThat(whiteTop).isGreaterThan(greenBottom + 16);

    int maxShadowBlueInInnerRegion = 0;
    int searchLeft = Math.max(0, greenLeft - 8);
    int searchRight = Math.min(target.getWidth() - 1, greenRight + 8);
    int searchTop = Math.max(0, greenTop - 8);
    int searchBottom = Math.min(whiteTop - 12, greenBottom + 8);
    assertThat(searchBottom).isAtLeast(searchTop);
    for (int y = searchTop; y <= searchBottom; y++) {
      for (int x = searchLeft; x <= searchRight; x++) {
        int pixel = target.getPixel(x, y);
        if (Color.red(pixel) == 0 && Color.green(pixel) == 0) {
          maxShadowBlueInInnerRegion = Math.max(maxShadowBlueInInnerRegion, Color.blue(pixel));
        }
      }
    }
    assertThat(maxPureGreen).isGreaterThan(100);
    assertThat(maxPureGreen).isAtMost(130);
    assertThat(maxShadowBlueInInnerRegion).isGreaterThan(50);
  }

  @Test
  public void dispatchDraw_wrappedForegroundSpan_matchesUnwrappedOpaqueRedAndPreservesOtherSpans() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    SubtitleStyle style =
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 255, 255, 255))
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build();

    String text = "ببب في";
    int spanStart = "ببب ".length();
    int spanEnd = text.length();

    android.text.SpannableStringBuilder unwrappedText = new android.text.SpannableStringBuilder(text);
    unwrappedText.setSpan(
        new ForegroundColorSpan(Color.RED), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    unwrappedText.setSpan(
        new UnderlineSpan(), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

    android.text.SpannableStringBuilder wrappedText = new android.text.SpannableStringBuilder(text);
    CharacterStyle wrappedRedSpan = CharacterStyle.wrap(new ForegroundColorSpan(Color.RED));
    UnderlineSpan underlineSpan = new UnderlineSpan();
    wrappedText.setSpan(wrappedRedSpan, spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    wrappedText.setSpan(underlineSpan, 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

    Bitmap unwrappedTarget = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    output.update(
        ImmutableList.of(
            new Cue.Builder()
                .setText(unwrappedText)
                .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
                .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .build()),
        style,
        /* textSize= */ 40f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    output.dispatchDraw(new Canvas(unwrappedTarget));

    Bitmap wrappedTarget = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    output.update(
        ImmutableList.of(
            new Cue.Builder()
                .setText(wrappedText)
                .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
                .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                .build()),
        style,
        /* textSize= */ 40f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    output.dispatchDraw(new Canvas(wrappedTarget));

    int maxPureRedUnwrapped = 0;
    int maxPureRedWrapped = 0;
    int maxWhiteBaseWrapped = 0;
    int differingPixels = 0;
    for (int y = 0; y < VIEW_HEIGHT; y++) {
      for (int x = 0; x < VIEW_WIDTH; x++) {
        int unwrappedPixel = unwrappedTarget.getPixel(x, y);
        int wrappedPixel = wrappedTarget.getPixel(x, y);
        if (unwrappedPixel != wrappedPixel) {
          differingPixels++;
        }
        if (Color.green(unwrappedPixel) == 0 && Color.blue(unwrappedPixel) == 0) {
          maxPureRedUnwrapped = Math.max(maxPureRedUnwrapped, Color.red(unwrappedPixel));
        }
        if (Color.green(wrappedPixel) == 0 && Color.blue(wrappedPixel) == 0) {
          maxPureRedWrapped = Math.max(maxPureRedWrapped, Color.red(wrappedPixel));
        }
        if (Color.red(wrappedPixel) == Color.green(wrappedPixel)
            && Color.green(wrappedPixel) == Color.blue(wrappedPixel)) {
          maxWhiteBaseWrapped = Math.max(maxWhiteBaseWrapped, Color.red(wrappedPixel));
        }
      }
    }
    assertThat(maxPureRedUnwrapped).isEqualTo(255);
    assertThat(maxPureRedWrapped).isEqualTo(255);
    assertThat(maxWhiteBaseWrapped).isIn(com.google.common.collect.Range.closed(124, 130));
    assertThat(differingPixels).isEqualTo(0);
    assertThat(wrappedText.getSpanStart(wrappedRedSpan)).isEqualTo(spanStart);
    assertThat(wrappedText.getSpanEnd(wrappedRedSpan)).isEqualTo(spanEnd);
    assertThat(wrappedText.getSpanStart(underlineSpan)).isEqualTo(0);
    assertThat(wrappedText.getSpanEnd(underlineSpan)).isEqualTo(text.length());
  }

  @Test
  public void dispatchDraw_translucentMultiAlphaTextWithReplacementSpan_drawsReplacementOnce() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap target = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    AtomicInteger replacementDrawCount = new AtomicInteger();
    SpannableString spanned = new SpannableString("\uFFFC ببب");
    spanned.setSpan(
        new ReplacementSpan() {
          @Override
          public int getSize(
              Paint paint,
              CharSequence text,
              int start,
              int end,
              Paint.@Nullable FontMetricsInt fm) {
            return 24;
          }

          @Override
          public void draw(
              Canvas canvas,
              CharSequence text,
              int start,
              int end,
              float x,
              int top,
              int y,
              int bottom,
              Paint paint) {
            replacementDrawCount.incrementAndGet();
          }
        },
        0,
        1,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    spanned.setSpan(
        new ForegroundColorSpan(Color.WHITE),
        2,
        spanned.length(),
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    Cue cue =
        new Cue.Builder()
            .setText(spanned)
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .build();
    output.update(
        ImmutableList.of(cue),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 255, 255, 255))
            .setBackgroundColor(Color.argb(128, 0, 0, 255))
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 36f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);

    output.dispatchDraw(new Canvas(target));

    assertThat(replacementDrawCount.get()).isEqualTo(1);
  }

  @Test
  public void dispatchDraw_opaqueText_skipsSaveLayerAlpha() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Cue arabicCue =
        new Cue.Builder()
            .setText("ببب، في عيونك")
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .build();
    output.update(
        ImmutableList.of(arabicCue),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.WHITE)
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 48f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    AtomicInteger saveLayerAlphaCount = new AtomicInteger();
    Canvas countingCanvas =
        new Canvas(createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK)) {
          @Override
          public int saveLayerAlpha(
              float left, float top, float right, float bottom, int alpha) {
            saveLayerAlphaCount.incrementAndGet();
            return super.saveLayerAlpha(left, top, right, bottom, alpha);
          }
        };

    output.dispatchDraw(countingCanvas);

    assertThat(saveLayerAlphaCount.get()).isEqualTo(0);

    output.update(
        ImmutableList.of(arabicCue),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 255, 255, 255))
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 48f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    saveLayerAlphaCount.set(0);

    output.dispatchDraw(countingCanvas);

    assertThat(saveLayerAlphaCount.get()).isEqualTo(1);
  }

  @Test
  public void dispatchDraw_largeWrappedTranslucentArabicTextWithDiacritics_doesNotClip() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    Cue wrappedCue =
        new Cue.Builder()
            .setText("ببب، جَمَالُكَ بُّ ترجمة عربية طويلة بالحركات تلتف")
            .setLine(0.5f, Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
            .setSize(0.9f)
            .build();

    Bitmap opaqueTarget = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    output.update(
        ImmutableList.of(wrappedCue),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.WHITE)
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 48f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    output.dispatchDraw(new Canvas(opaqueTarget));

    Bitmap translucentTarget = createSolidBitmap(VIEW_WIDTH, VIEW_HEIGHT, Color.BLACK);
    output.update(
        ImmutableList.of(wrappedCue),
        new SubtitleStyle.Builder()
            .setForegroundColor(Color.argb(128, 255, 255, 255))
            .setBackgroundColor(Color.TRANSPARENT)
            .setWindowColor(Color.TRANSPARENT)
            .build(),
        /* textSize= */ 48f,
        Cue.TEXT_SIZE_TYPE_ABSOLUTE,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    output.dispatchDraw(new Canvas(translucentTarget));

    Rect opaqueBounds = findNonBlackBounds(opaqueTarget);
    Rect translucentBounds = findNonBlackBounds(translucentTarget);
    assertThat(opaqueBounds.isEmpty()).isFalse();
    assertThat(translucentBounds.left).isAtMost(opaqueBounds.left + 2);
    assertThat(translucentBounds.top).isAtMost(opaqueBounds.top + 2);
    assertThat(translucentBounds.right).isAtLeast(opaqueBounds.right - 2);
    assertThat(translucentBounds.bottom).isAtLeast(opaqueBounds.bottom - 2);
  }

  private static Rect findNonBlackBounds(Bitmap bitmap) {
    int left = Integer.MAX_VALUE;
    int top = Integer.MAX_VALUE;
    int right = Integer.MIN_VALUE;
    int bottom = Integer.MIN_VALUE;
    for (int y = 0; y < bitmap.getHeight(); y++) {
      for (int x = 0; x < bitmap.getWidth(); x++) {
        int pixel = bitmap.getPixel(x, y);
        if (Color.red(pixel) > 4 || Color.green(pixel) > 4 || Color.blue(pixel) > 4) {
          left = Math.min(left, x);
          top = Math.min(top, y);
          right = Math.max(right, x + 1);
          bottom = Math.max(bottom, y + 1);
        }
      }
    }
    return left < right ? new Rect(left, top, right, bottom) : new Rect();
  }

  @Config(sdk = Config.NEWEST_SDK)
  @Test
  public void update_withEmptyCuesAfterTranslucentSpannedTextCue_releasesCachedLayouts() {
    CanvasSubtitleOutput output = createLaidOutOutput();
    WeakReference<ForegroundColorSpan> spanRef = drawNewTranslucentSpannedTextCue(output);

    updateCues(output, ImmutableList.of());

    GcFinalization.awaitClear(spanRef);
  }

  @Test
  public void dispatchDraw_canaryModeDisabled_doesNotShiftOverlappingCues() {
    Flags.setCanaryModeEnabled(false);
    CanvasSubtitleOutput output = createLaidOutOutput();
    Bitmap soloSecondTarget = createTargetBitmap();
    Bitmap combinedTarget = createTargetBitmap();
    Cue firstCue = new Cue.Builder().setText("First").setWindowColor(Color.RED).build();
    Cue secondCue = new Cue.Builder().setText("Second").setWindowColor(Color.BLUE).build();
    updateWindowOnlyCues(output, ImmutableList.of(secondCue));
    output.dispatchDraw(new Canvas(soloSecondTarget));
    updateWindowOnlyCues(output, ImmutableList.of(firstCue, secondCue));

    output.dispatchDraw(new Canvas(combinedTarget));

    Rect soloSecondBounds = findColorBounds(soloSecondTarget, Color.BLUE);
    Rect secondBounds = findColorBounds(combinedTarget, Color.BLUE);
    assertThat(soloSecondBounds.isEmpty()).isFalse();
    assertThat(secondBounds).isEqualTo(soloSecondBounds);
  }

  private static SubtitleView createLaidOutSubtitleView() {
    SubtitleView subtitleView = new SubtitleView(ApplicationProvider.getApplicationContext());
    subtitleView.measure(
        MeasureSpec.makeMeasureSpec(VIEW_WIDTH, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(VIEW_HEIGHT, MeasureSpec.EXACTLY));
    subtitleView.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT);
    return subtitleView;
  }

  private static CanvasSubtitleOutput createLaidOutOutput() {
    CanvasSubtitleOutput output =
        new CanvasSubtitleOutput(ApplicationProvider.getApplicationContext());
    output.layout(0, 0, VIEW_WIDTH, VIEW_HEIGHT);
    return output;
  }

  private static void updateCues(CanvasSubtitleOutput output, List<Cue> cues) {
    updateCuesWithHeuristic(output, cues, TextDirectionHeuristics.FIRSTSTRONG_LTR);
  }

  private static void updateWindowOnlyCues(CanvasSubtitleOutput output, List<Cue> cues) {
    output.update(
        cues,
        WINDOW_ONLY_STYLE,
        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_LTR);
  }

  private static void updateCuesWithHeuristic(
      CanvasSubtitleOutput output, List<Cue> cues, TextDirectionHeuristic heuristic) {
    output.update(
        cues,
        SubtitleStyle.DEFAULT,
        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        heuristic);
  }

  // Helper methods below create and draw victim objects in their own stack frame so local slots do
  // not retain strong roots when GcFinalization.awaitClear runs in the caller.

  private static WeakReference<Bitmap> drawNewBitmapCueOnSubtitleView(SubtitleView subtitleView) {
    Bitmap cueBitmap = createSolidBitmap(/* width= */ 20, /* height= */ 20, /* color= */ Color.RED);
    WeakReference<Bitmap> bitmapRef = new WeakReference<>(cueBitmap);
    subtitleView.setCues(ImmutableList.of(createTopLeftBitmapCue(cueBitmap)));
    subtitleView.draw(new Canvas(createTargetBitmap()));
    cueBitmap = null;
    return bitmapRef;
  }

  private static WeakReference<Bitmap> drawNewBitmapCue(CanvasSubtitleOutput output) {
    Bitmap cueBitmap = createSolidBitmap(/* width= */ 20, /* height= */ 20, /* color= */ Color.RED);
    WeakReference<Bitmap> bitmapRef = new WeakReference<>(cueBitmap);
    updateCues(output, ImmutableList.of(createTopLeftBitmapCue(cueBitmap)));
    output.dispatchDraw(new Canvas(createTargetBitmap()));
    cueBitmap = null;
    return bitmapRef;
  }

  private static WeakReference<UnderlineSpan> drawNewSpannedTextCue(CanvasSubtitleOutput output) {
    UnderlineSpan span = new UnderlineSpan();
    WeakReference<UnderlineSpan> spanRef = new WeakReference<>(span);
    Cue textCue =
        createSpannedTextCue(
            "Subtitle", span, /* lineFraction= */ 0f, /* windowColor= */ Color.BLUE);
    updateCues(output, ImmutableList.of(textCue));
    output.dispatchDraw(new Canvas(createTargetBitmap()));
    span = null;
    return spanRef;
  }

  private static WeakReference<ForegroundColorSpan> drawNewTranslucentSpannedTextCue(
      CanvasSubtitleOutput output) {
    ForegroundColorSpan span = new ForegroundColorSpan(Color.argb(128, 255, 214, 0));
    WeakReference<ForegroundColorSpan> spanRef = new WeakReference<>(span);
    Cue cue =
        createSpannedTextCue(
            "ببب، في عيونك", span, /* lineFraction= */ 0f, /* windowColor= */ Color.BLUE);
    output.update(
        ImmutableList.of(cue),
        new SubtitleStyle.Builder().setForegroundColor(Color.argb(128, 255, 255, 255)).build(),
        SubtitleView.DEFAULT_TEXT_SIZE_FRACTION,
        Cue.TEXT_SIZE_TYPE_FRACTIONAL,
        SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
        TextDirectionHeuristics.FIRSTSTRONG_RTL);
    output.dispatchDraw(new Canvas(createTargetBitmap()));
    span = null;
    return spanRef;
  }

  private static WeakReference<UnderlineSpan> drawWithSecondSpannedTextCue(
      CanvasSubtitleOutput output, Cue firstCue) {
    UnderlineSpan span = new UnderlineSpan();
    WeakReference<UnderlineSpan> spanRef = new WeakReference<>(span);
    Cue secondCue =
        createSpannedTextCue(
            "Second subtitle", span, /* lineFraction= */ 0.5f, /* windowColor= */ Color.BLUE);
    updateCues(output, ImmutableList.of(firstCue, secondCue));
    output.dispatchDraw(new Canvas(createTargetBitmap()));
    span = null;
    return spanRef;
  }

  private static WeakReference<TextDirectionHeuristic>
      drawRtlTextCueWithCustomTextDirectionHeuristic(CanvasSubtitleOutput output) {
    TextDirectionHeuristic customHeuristic =
        new TextDirectionHeuristic() {
          @Override
          public boolean isRtl(char[] array, int start, int count) {
            return true;
          }

          @Override
          public boolean isRtl(CharSequence cs, int start, int count) {
            return true;
          }
        };
    WeakReference<TextDirectionHeuristic> heuristicRef = new WeakReference<>(customHeuristic);
    Cue rtlCue = createTopLeftTextCue("שלום", /* windowColor= */ Color.BLUE);
    updateCuesWithHeuristic(output, ImmutableList.of(rtlCue), customHeuristic);
    output.dispatchDraw(new Canvas(createTargetBitmap()));
    customHeuristic = null;
    return heuristicRef;
  }

  private static TextDirectionHeuristic createCountingHeuristic(AtomicInteger callCount) {
    return new TextDirectionHeuristic() {
      @Override
      public boolean isRtl(char[] array, int start, int count) {
        callCount.incrementAndGet();
        return TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(array, start, count);
      }

      @Override
      public boolean isRtl(CharSequence cs, int start, int count) {
        callCount.incrementAndGet();
        return TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(cs, start, count);
      }
    };
  }

  private static Cue createTopLeftTextCue(CharSequence text, int windowColor) {
    return new Cue.Builder()
        .setText(text)
        .setWindowColor(windowColor)
        .setPosition(0f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(0f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .setSize(1f)
        .build();
  }

  private static Cue createSpannedTextCue(
      String text, Object span, float lineFraction, int windowColor) {
    SpannableString spannableText = new SpannableString(text);
    spannableText.setSpan(span, 0, spannableText.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    return new Cue.Builder()
        .setText(spannableText)
        .setWindowColor(windowColor)
        .setPosition(0f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(lineFraction, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .setSize(1f)
        .build();
  }

  private static Cue createTopLeftBitmapCue(Bitmap bitmap) {
    return new Cue.Builder()
        .setBitmap(bitmap)
        .setPosition(0f)
        .setPositionAnchor(Cue.ANCHOR_TYPE_START)
        .setLine(0f, Cue.LINE_TYPE_FRACTION)
        .setLineAnchor(Cue.ANCHOR_TYPE_START)
        .setSize(0.5f)
        .setBitmapHeight(0.5f)
        .build();
  }

  private static Bitmap createTargetBitmap() {
    return Bitmap.createBitmap(VIEW_WIDTH, VIEW_HEIGHT, Bitmap.Config.ARGB_8888);
  }

  private static Bitmap createSolidBitmap(int width, int height, int color) {
    Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(color);
    return bitmap;
  }

  private static Rect findColorBounds(Bitmap bitmap, int color) {
    int left = Integer.MAX_VALUE;
    int top = Integer.MAX_VALUE;
    int right = Integer.MIN_VALUE;
    int bottom = Integer.MIN_VALUE;
    for (int y = 0; y < bitmap.getHeight(); y++) {
      for (int x = 0; x < bitmap.getWidth(); x++) {
        if (bitmap.getPixel(x, y) == color) {
          left = Math.min(left, x);
          top = Math.min(top, y);
          right = Math.max(right, x + 1);
          bottom = Math.max(bottom, y + 1);
        }
      }
    }
    return left < right ? new Rect(left, top, right, bottom) : new Rect();
  }
}
