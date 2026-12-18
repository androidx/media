/*
 * Copyright (C) 2016 The Android Open Source Project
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
package androidx.media3.ui;

import static com.google.common.base.Preconditions.checkNotNull;

import android.content.Context;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Paint.Join;
import android.graphics.Paint.Style;
import android.graphics.Rect;
import android.text.Layout.Alignment;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristic;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.CharacterStyle;
import android.text.style.ForegroundColorSpan;
import android.text.style.ReplacementSpan;
import android.util.DisplayMetrics;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueUtil;
import androidx.media3.common.text.SubtitleStyle;
import androidx.media3.common.util.Log;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;
import org.jspecify.annotations.Nullable;

/** Paints subtitle {@link Cue}s. */
/* package */ final class SubtitlePainter {

  private static final String TAG = "SubtitlePainter";

  /** Ratio of inner padding to font size. */
  private static final float INNER_PADDING_RATIO = 0.125f;

  // Styled dimensions.
  private final float outlineWidth;
  private final float shadowRadius;
  private final float shadowOffset;
  private final float spacingMult;
  private final float spacingAdd;

  private final TextPaint textPaint;
  private final Paint windowPaint;
  private final Paint bitmapPaint;

  // Previous input variables.
  private @Nullable CharSequence cueText;
  private @Nullable Alignment cueTextAlignment;
  private @Nullable Bitmap cueBitmap;
  private float cueLine;
  private @Cue.LineType int cueLineType;
  private @Cue.AnchorType int cueLineAnchor;
  private float cuePosition;
  private @Cue.AnchorType int cuePositionAnchor;
  private float cueSize;
  private float cueBitmapHeight;
  private int foregroundColor;
  private int backgroundColor;
  private int windowColor;
  private int edgeColor;
  private @SubtitleStyle.EdgeType int edgeType;
  private float defaultTextSizePx;
  private float cueTextSizePx;
  private float bottomPaddingFraction;
  private @Nullable TextDirectionHeuristic textDirectionHeuristic;
  private int parentLeft;
  private int parentTop;
  private int parentRight;
  private int parentBottom;

  // Derived drawing variables.
  private @Nullable StaticLayout textLayout;
  private @Nullable StaticLayout edgeLayout;
  private @Nullable StaticLayout backgroundLayout;
  private List<TextAlphaPass> textAlphaPasses = Collections.emptyList();
  private int textLeft;
  private int textTop;
  private int textPaddingX;
  private @Nullable Rect bitmapRect;

  @SuppressWarnings("ResourceType")
  public SubtitlePainter(Context context) {
    int[] viewAttr = {android.R.attr.lineSpacingExtra, android.R.attr.lineSpacingMultiplier};
    TypedArray styledAttributes = context.obtainStyledAttributes(null, viewAttr, 0, 0);
    spacingAdd = styledAttributes.getDimensionPixelSize(0, 0);
    spacingMult = styledAttributes.getFloat(1, 1);
    styledAttributes.recycle();

    Resources resources = context.getResources();
    DisplayMetrics displayMetrics = resources.getDisplayMetrics();
    int twoDpInPx = Math.round((2f * displayMetrics.densityDpi) / DisplayMetrics.DENSITY_DEFAULT);
    outlineWidth = twoDpInPx;
    shadowRadius = twoDpInPx;
    shadowOffset = twoDpInPx;

    textPaint = new TextPaint();
    // Needed for spans with sizes in dp, such as AbsoluteSizeSpan(size, /* dip= */ true), which
    // multiply their size by this density.
    textPaint.density = displayMetrics.density;
    textPaint.setAntiAlias(true);
    textPaint.setSubpixelText(true);

    windowPaint = new Paint();
    windowPaint.setAntiAlias(true);
    windowPaint.setStyle(Style.FILL);

    bitmapPaint = new Paint();
    bitmapPaint.setAntiAlias(true);
    bitmapPaint.setFilterBitmap(true);
  }

  /**
   * Lays out the provided {@link Cue} with the specified styling.
   *
   * <p>A call to this method is able to use cached results of calculations made during the previous
   * call, and so an instance of this class is able to optimize repeated calls to this method in
   * which the same parameters are passed.
   *
   * @param cue The cue to lay out.
   * @param style The style to use when laying out the cue text.
   * @param defaultTextSizePx The default text size to use when laying out the text, in pixels.
   * @param cueTextSizePx The embedded text size of this cue, in pixels.
   * @param bottomPaddingFraction The bottom padding fraction to apply when {@link Cue#line} is
   *     {@link Cue#DIMEN_UNSET}, as a fraction of the viewport height.
   * @param textDirectionHeuristic The {@link TextDirectionHeuristic} to use when wrapping
   *     bidirectional text.
   * @param cueBoxLeft The left position of the enclosing cue box.
   * @param cueBoxTop The top position of the enclosing cue box.
   * @param cueBoxRight The right position of the enclosing cue box.
   * @param cueBoxBottom The bottom position of the enclosing cue box.
   */
  public void layout(
      Cue cue,
      SubtitleStyle style,
      float defaultTextSizePx,
      float cueTextSizePx,
      float bottomPaddingFraction,
      TextDirectionHeuristic textDirectionHeuristic,
      int cueBoxLeft,
      int cueBoxTop,
      int cueBoxRight,
      int cueBoxBottom) {
    boolean isTextCue = cue.bitmap == null;
    int windowColor = Color.BLACK;
    if (isTextCue) {
      if (TextUtils.isEmpty(cue.text)) {
        // Nothing to draw.
        reset();
        return;
      }
      windowColor = cue.windowColorSet ? cue.windowColor : style.windowColor;
    }
    if (areCharSequencesEqual(this.cueText, cue.text)
        && Objects.equals(this.cueTextAlignment, cue.textAlignment)
        && this.cueBitmap == cue.bitmap
        && this.cueLine == cue.line
        && this.cueLineType == cue.lineType
        && Objects.equals(this.cueLineAnchor, cue.lineAnchor)
        && this.cuePosition == cue.position
        && Objects.equals(this.cuePositionAnchor, cue.positionAnchor)
        && this.cueSize == cue.size
        && this.cueBitmapHeight == cue.bitmapHeight
        && this.foregroundColor == style.foregroundColor
        && this.backgroundColor == style.backgroundColor
        && this.windowColor == windowColor
        && this.edgeType == style.edgeType
        && this.edgeColor == style.edgeColor
        && Objects.equals(this.textPaint.getTypeface(), style.typeface)
        && this.defaultTextSizePx == defaultTextSizePx
        && this.cueTextSizePx == cueTextSizePx
        && this.bottomPaddingFraction == bottomPaddingFraction
        && Objects.equals(this.textDirectionHeuristic, textDirectionHeuristic)
        && this.parentLeft == cueBoxLeft
        && this.parentTop == cueBoxTop
        && this.parentRight == cueBoxRight
        && this.parentBottom == cueBoxBottom) {
      // We can use the cached layout.
      return;
    }

    this.cueText = cue.text;
    this.cueTextAlignment = cue.textAlignment;
    this.cueBitmap = cue.bitmap;
    this.cueLine = cue.line;
    this.cueLineType = cue.lineType;
    this.cueLineAnchor = cue.lineAnchor;
    this.cuePosition = cue.position;
    this.cuePositionAnchor = cue.positionAnchor;
    this.cueSize = cue.size;
    this.cueBitmapHeight = cue.bitmapHeight;
    this.foregroundColor = style.foregroundColor;
    this.backgroundColor = style.backgroundColor;
    this.windowColor = windowColor;
    this.edgeType = style.edgeType;
    this.edgeColor = style.edgeColor;
    this.textPaint.setTypeface(style.typeface);
    this.defaultTextSizePx = defaultTextSizePx;
    this.cueTextSizePx = cueTextSizePx;
    this.bottomPaddingFraction = bottomPaddingFraction;
    this.textDirectionHeuristic = textDirectionHeuristic;
    this.parentLeft = cueBoxLeft;
    this.parentTop = cueBoxTop;
    this.parentRight = cueBoxRight;
    this.parentBottom = cueBoxBottom;
    this.textLayout = null;
    this.edgeLayout = null;
    this.backgroundLayout = null;
    this.textAlphaPasses = Collections.emptyList();
    this.bitmapRect = null;

    if (isTextCue) {
      checkNotNull(cueText);
      setupTextLayout();
    } else {
      checkNotNull(cueBitmap);
      setupBitmapLayout();
    }
  }

  /**
   * Populates {@code outBounds} with the bounding box of the last laid-out text cue, in canvas
   * coordinates.
   *
   * @param outBounds The {@link Rect} to populate if a non-empty text layout is available.
   * @return {@code true} if {@code outBounds} was populated, or {@code false} if the last cue was a
   *     bitmap cue or produced no text layout.
   */
  public boolean getTextBounds(Rect outBounds) {
    if (textLayout == null || textLayout.getWidth() <= 0 || textLayout.getHeight() <= 0) {
      return false;
    }
    outBounds.set(
        textLeft, textTop, textLeft + textLayout.getWidth(), textTop + textLayout.getHeight());
    return true;
  }

  /**
   * Draws the last laid-out {@link Cue} into {@code canvas}.
   *
   * @param canvas The canvas into which to draw.
   * @param textVerticalOffsetPx Additional vertical offset in pixels applied when drawing text
   *     cues, for example to avoid overlapping previously drawn cues. Ignored for bitmap cues.
   */
  public void draw(Canvas canvas, int textVerticalOffsetPx) {
    if (cueBitmap != null && bitmapRect != null) {
      drawBitmapLayout(canvas);
    } else {
      drawTextLayout(canvas, textVerticalOffsetPx);
    }
  }

  /** Releases cached references to the last rendered cue, bitmap, styling, and layouts. */
  public void reset() {
    cueText = null;
    cueTextAlignment = null;
    cueBitmap = null;
    textDirectionHeuristic = null;
    textPaint.setTypeface(null);
    textLayout = null;
    edgeLayout = null;
    backgroundLayout = null;
    textAlphaPasses = Collections.emptyList();
    bitmapRect = null;
  }

  @RequiresNonNull({"cueText", "textDirectionHeuristic"})
  private void setupTextLayout() {
    CharSequence cueTextInput = this.cueText;
    TextDirectionHeuristic textDirectionHeuristic = this.textDirectionHeuristic;
    CharSequence wrappedText =
        BidiUtils.containsRtl(cueTextInput)
            ? BidiUtils.wrapText(cueTextInput, textDirectionHeuristic)
            : cueTextInput;
    SpannableStringBuilder cueText =
        wrappedText != cueTextInput && wrappedText instanceof SpannableStringBuilder
            ? (SpannableStringBuilder) wrappedText
            : new SpannableStringBuilder(wrappedText);
    int parentWidth = parentRight - parentLeft;
    int parentHeight = parentBottom - parentTop;

    textPaint.setTextSize(defaultTextSizePx);
    int textPaddingX = (int) (defaultTextSizePx * INNER_PADDING_RATIO + 0.5f);

    int availableWidth = parentWidth - textPaddingX * 2;
    if (cueSize != Cue.DIMEN_UNSET) {
      availableWidth = (int) (availableWidth * cueSize);
    }
    if (availableWidth <= 0) {
      Log.w(TAG, "Skipped drawing subtitle cue (insufficient space)");
      return;
    }

    if (cueTextSizePx > 0) {
      // Use an AbsoluteSizeSpan encompassing the whole text to apply the default cueTextSizePx.
      cueText.setSpan(
          new AbsoluteSizeSpan((int) cueTextSizePx),
          /* start= */ 0,
          /* end= */ cueText.length(),
          Spanned.SPAN_PRIORITY);
    }

    // Remove embedded font color to not destroy edges, otherwise it overrides edge color.
    SpannableStringBuilder cueTextEdge = new SpannableStringBuilder(cueText);
    if (edgeType == SubtitleStyle.EDGE_TYPE_OUTLINE) {
      stripForegroundColorSpans(cueTextEdge);
    }

    int fgAlpha = Color.alpha(foregroundColor);
    int edgeAlpha = Color.alpha(edgeColor);
    boolean edgeUsesAlphaLayer =
        edgeType == SubtitleStyle.EDGE_TYPE_OUTLINE && edgeAlpha > 0 && edgeAlpha < 255;
    int[] effectiveForegroundColors = resolveEffectiveForegroundColors(cueText, foregroundColor);
    Set<Integer> textAlphas = collectTextAlphas(effectiveForegroundColors, fgAlpha);
    boolean textUsesAlphaLayer = false;
    for (int alpha : textAlphas) {
      if (alpha > 0 && alpha < 255) {
        textUsesAlphaLayer = true;
        break;
      }
    }

    // EDGE_TYPE_NONE & EDGE_TYPE_DROP_SHADOW both paint in one pass, they ignore cueTextEdge.
    // In other cases we use two painters and we need to apply the background in the first one only,
    // otherwise the background color gets drawn in front of the edge color
    // (https://github.com/google/ExoPlayer/pull/6724#issuecomment-564650572).
    if (Color.alpha(backgroundColor) > 0) {
      if (edgeType == SubtitleStyle.EDGE_TYPE_NONE
          || edgeType == SubtitleStyle.EDGE_TYPE_DROP_SHADOW) {
        cueText.setSpan(
            new BackgroundColorSpan(backgroundColor), 0, cueText.length(), Spanned.SPAN_PRIORITY);
      } else {
        cueTextEdge.setSpan(
            new BackgroundColorSpan(backgroundColor),
            0,
            cueTextEdge.length(),
            Spanned.SPAN_PRIORITY);
      }
    }

    SpannableStringBuilder cueTextBackground = null;
    if ((textUsesAlphaLayer || edgeUsesAlphaLayer)
        && cueTextHasBackground(cueText, cueTextEdge)) {
      // Draw backgrounds separately before any offscreen text/edge alpha layer so background
      // opacity is preserved regardless of text or edge opacity.
      cueTextBackground = new SpannableStringBuilder(cueText);
      if (Color.alpha(backgroundColor) > 0
          && edgeType != SubtitleStyle.EDGE_TYPE_NONE
          && edgeType != SubtitleStyle.EDGE_TYPE_DROP_SHADOW) {
        cueTextBackground.setSpan(
            new BackgroundColorSpan(backgroundColor),
            0,
            cueTextBackground.length(),
            Spanned.SPAN_PRIORITY);
      }
      stripForegroundColorSpans(cueTextBackground);
      disableReplacementSpanDrawing(cueTextBackground);
      stripSpans(cueText, BackgroundColorSpan.class);
      stripSpans(cueTextEdge, BackgroundColorSpan.class);
    }

    Alignment textAlignment = cueTextAlignment == null ? Alignment.ALIGN_CENTER : cueTextAlignment;
    StaticLayout textLayout = createStaticLayout(cueText, availableWidth, textAlignment);
    int textHeight = textLayout.getHeight();
    int textWidth = 0;
    int lineCount = textLayout.getLineCount();
    for (int i = 0; i < lineCount; i++) {
      textWidth = Math.max((int) Math.ceil(textLayout.getLineWidth(i)), textWidth);
    }
    if (cueSize != Cue.DIMEN_UNSET && textWidth < availableWidth) {
      textWidth = availableWidth;
    }
    textWidth += textPaddingX * 2;

    int textLeft;
    int textRight;
    if (cuePosition != Cue.DIMEN_UNSET) {
      textLeft =
          Math.round(
                  CueUtil.resolveAnchorOffset(
                      cuePosition, cuePositionAnchor, textWidth, parentWidth))
              + parentLeft;

      textLeft = Math.max(textLeft, parentLeft);
      textRight = Math.min(textLeft + textWidth, parentRight);
    } else {
      textLeft = (parentWidth - textWidth) / 2 + parentLeft;
      textRight = textLeft + textWidth;
    }

    textWidth = textRight - textLeft;
    if (textWidth <= 0) {
      Log.w(TAG, "Skipped drawing subtitle cue (invalid horizontal positioning)");
      return;
    }

    int textTop;
    if (cueLine != Cue.DIMEN_UNSET) {
      if (cueLineType == Cue.LINE_TYPE_FRACTION) {
        textTop =
            Math.round(
                    CueUtil.resolveAnchorOffset(cueLine, cueLineAnchor, textHeight, parentHeight))
                + parentTop;
      } else {
        // cueLineType == Cue.LINE_TYPE_NUMBER
        int firstLineHeight = textLayout.getLineBottom(0) - textLayout.getLineTop(0);
        if (cueLine >= 0) {
          textTop = Math.round(cueLine * firstLineHeight) + parentTop;
        } else {
          textTop = Math.round((cueLine + 1) * firstLineHeight) + parentBottom - textHeight;
        }
      }

      if (textTop + textHeight > parentBottom) {
        textTop = parentBottom - textHeight;
      } else if (textTop < parentTop) {
        textTop = parentTop;
      }
    } else {
      textTop = parentBottom - textHeight - (int) (parentHeight * bottomPaddingFraction);
    }

    // Update the derived drawing variables.
    this.backgroundLayout =
        cueTextBackground != null
            ? createStaticLayout(cueTextBackground, textWidth, textAlignment)
            : null;
    this.edgeLayout = createStaticLayout(cueTextEdge, textWidth, textAlignment);
    if (textUsesAlphaLayer) {
      int opaqueFgColor = foregroundColor | 0xFF000000;
      List<TextAlphaPass> passes = new ArrayList<>(textAlphas.size());
      for (int alpha : textAlphas) {
        if (alpha == 0) {
          continue;
        }
        SpannableStringBuilder passText =
            buildAlphaPassText(cueText, effectiveForegroundColors, foregroundColor, alpha);
        passes.add(
            new TextAlphaPass(
                alpha, opaqueFgColor, createStaticLayout(passText, textWidth, textAlignment)));
      }
      this.textAlphaPasses = passes;
      this.textLayout =
          passes.isEmpty()
              ? createStaticLayout(cueText, textWidth, textAlignment)
              : passes.get(0).layout;
    } else {
      this.textAlphaPasses = Collections.emptyList();
      this.textLayout = createStaticLayout(cueText, textWidth, textAlignment);
    }
    this.textLeft = textLeft;
    this.textTop = textTop;
    this.textPaddingX = textPaddingX;
  }

  private StaticLayout createStaticLayout(CharSequence text, int width, Alignment alignment) {
    return StaticLayout.Builder.obtain(
            text, /* start= */ 0, /* end= */ text.length(), textPaint, width)
        .setAlignment(alignment)
        .setLineSpacing(spacingAdd, spacingMult)
        .setIncludePad(true)
        .build();
  }

  @RequiresNonNull("cueBitmap")
  private void setupBitmapLayout() {
    Bitmap cueBitmap = this.cueBitmap;
    int parentWidth = parentRight - parentLeft;
    int parentHeight = parentBottom - parentTop;
    int width = Math.round(parentWidth * cueSize);
    int height =
        cueBitmapHeight != Cue.DIMEN_UNSET
            ? Math.round(parentHeight * cueBitmapHeight)
            : Math.round(width * ((float) cueBitmap.getHeight() / cueBitmap.getWidth()));
    int x =
        Math.round(
            parentLeft
                + CueUtil.resolveAnchorOffset(cuePosition, cuePositionAnchor, width, parentWidth));
    int y =
        Math.round(
            parentTop + CueUtil.resolveAnchorOffset(cueLine, cueLineAnchor, height, parentHeight));
    bitmapRect = new Rect(x, y, x + width, y + height);
  }

  private void drawTextLayout(Canvas canvas, int verticalOffsetPx) {
    StaticLayout textLayout = this.textLayout;
    StaticLayout edgeLayout = this.edgeLayout;
    StaticLayout backgroundLayout = this.backgroundLayout;
    if (textLayout == null || edgeLayout == null) {
      // Nothing to draw.
      return;
    }

    int saveCount = canvas.save();
    canvas.translate(textLeft, textTop + verticalOffsetPx);

    if (Color.alpha(windowColor) > 0) {
      windowPaint.setColor(windowColor);
      canvas.drawRect(
          -textPaddingX,
          0,
          textLayout.getWidth() + textPaddingX,
          textLayout.getHeight(),
          windowPaint);
    }

    if (backgroundLayout != null) {
      textPaint.setColor(Color.TRANSPARENT);
      textPaint.setStyle(Style.FILL);
      backgroundLayout.draw(canvas);
    }

    boolean raisedOrDepressed =
        edgeType == SubtitleStyle.EDGE_TYPE_RAISED
            || edgeType == SubtitleStyle.EDGE_TYPE_DEPRESSED;

    if (edgeType == SubtitleStyle.EDGE_TYPE_OUTLINE) {
      textPaint.setStrokeJoin(Join.ROUND);
      textPaint.setStrokeWidth(outlineWidth);
      textPaint.setStyle(Style.FILL_AND_STROKE);
      int edgeAlpha = Color.alpha(edgeColor);
      if (edgeAlpha > 0 && edgeAlpha < 255) {
        int edgeLayer = saveLayerAlphaForLayout(canvas, edgeLayout, edgeAlpha);
        textPaint.setColor(edgeColor | 0xFF000000);
        edgeLayout.draw(canvas);
        canvas.restoreToCount(edgeLayer);
      } else {
        textPaint.setColor(edgeColor);
        edgeLayout.draw(canvas);
      }
    } else if (edgeType == SubtitleStyle.EDGE_TYPE_DROP_SHADOW) {
      textPaint.setShadowLayer(shadowRadius, shadowOffset, shadowOffset, edgeColor);
    } else if (raisedOrDepressed) {
      boolean raised = edgeType == SubtitleStyle.EDGE_TYPE_RAISED;
      int colorUp = raised ? Color.WHITE : edgeColor;
      int colorDown = raised ? edgeColor : Color.WHITE;
      float offset = shadowRadius / 2f;
      if (!textAlphaPasses.isEmpty()) {
        drawBevelTextPasses(canvas, offset, colorUp, colorDown);
        textPaint.setShadowLayer(0, 0, 0, 0);
        canvas.restoreToCount(saveCount);
        return;
      }
      textPaint.setColor(foregroundColor);
      textPaint.setStyle(Style.FILL);
      textPaint.setShadowLayer(shadowRadius, -offset, -offset, colorUp);
      edgeLayout.draw(canvas);
      textPaint.setShadowLayer(shadowRadius, offset, offset, colorDown);
    }

    textPaint.setStyle(Style.FILL);
    drawTextPasses(canvas);
    textPaint.setShadowLayer(0, 0, 0, 0);

    canvas.restoreToCount(saveCount);
  }

  private void drawBevelTextPasses(Canvas canvas, float offset, int colorUp, int colorDown) {
    textPaint.setStyle(Style.FILL);
    for (int i = 0; i < textAlphaPasses.size(); i++) {
      TextAlphaPass pass = textAlphaPasses.get(i);
      int layer =
          pass.alpha < 255 ? saveLayerAlphaForLayout(canvas, pass.layout, pass.alpha) : -1;
      textPaint.setColor(pass.baseColor);
      textPaint.setShadowLayer(shadowRadius, -offset, -offset, colorUp);
      pass.layout.draw(canvas);
      textPaint.setShadowLayer(shadowRadius, offset, offset, colorDown);
      pass.layout.draw(canvas);
      if (layer != -1) {
        canvas.restoreToCount(layer);
      }
    }
  }

  private void drawTextPasses(Canvas canvas) {
    if (textAlphaPasses.isEmpty()) {
      textPaint.setColor(foregroundColor);
      checkNotNull(textLayout).draw(canvas);
      return;
    }
    for (int i = 0; i < textAlphaPasses.size(); i++) {
      TextAlphaPass pass = textAlphaPasses.get(i);
      int layer =
          pass.alpha < 255 ? saveLayerAlphaForLayout(canvas, pass.layout, pass.alpha) : -1;
      textPaint.setColor(pass.baseColor);
      pass.layout.draw(canvas);
      if (layer != -1) {
        canvas.restoreToCount(layer);
      }
    }
  }

  private int saveLayerAlphaForLayout(Canvas canvas, StaticLayout layout, int alpha) {
    float minLeft = 0f;
    float maxRight = layout.getWidth();
    for (int i = 0; i < layout.getLineCount(); i++) {
      minLeft = Math.min(minLeft, layout.getLineLeft(i));
      maxRight = Math.max(maxRight, layout.getLineRight(i));
    }
    float maxFontSizePx = Math.max(defaultTextSizePx, cueTextSizePx);
    float pad =
        Math.max(outlineWidth, shadowRadius + shadowOffset)
            + Math.max(textPaddingX, maxFontSizePx * 0.25f);
    return canvas.saveLayerAlpha(
        minLeft - pad, -pad, maxRight + pad, layout.getHeight() + pad, alpha);
  }

  private static <T> void stripSpans(SpannableStringBuilder builder, Class<T> spanType) {
    T[] spans = builder.getSpans(0, builder.length(), spanType);
    for (T span : spans) {
      builder.removeSpan(span);
    }
  }

  private static void stripForegroundColorSpans(SpannableStringBuilder builder) {
    CharacterStyle[] spans = builder.getSpans(0, builder.length(), CharacterStyle.class);
    for (CharacterStyle span : spans) {
      if (unwrapForegroundColorSpan(span) != null) {
        builder.removeSpan(span);
      }
    }
  }

  private static @Nullable ForegroundColorSpan unwrapForegroundColorSpan(CharacterStyle span) {
    CharacterStyle current = span;
    for (int i = 0; i < 8; i++) {
      if (current instanceof ForegroundColorSpan) {
        return (ForegroundColorSpan) current;
      }
      CharacterStyle next = current.getUnderlying();
      if (next == null || next == current) {
        return null;
      }
      current = next;
    }
    return null;
  }

  private static void disableReplacementSpanDrawing(SpannableStringBuilder builder) {
    ReplacementSpan[] spans = builder.getSpans(0, builder.length(), ReplacementSpan.class);
    for (ReplacementSpan span : spans) {
      int start = builder.getSpanStart(span);
      int end = builder.getSpanEnd(span);
      int flags = builder.getSpanFlags(span);
      builder.removeSpan(span);
      builder.setSpan(new NoOpDrawReplacementSpan(span), start, end, flags);
    }
  }

  private static boolean cueTextHasBackground(
      SpannableStringBuilder cueText, SpannableStringBuilder cueTextEdge) {
    return cueText.getSpans(0, cueText.length(), BackgroundColorSpan.class).length > 0
        || cueTextEdge.getSpans(0, cueTextEdge.length(), BackgroundColorSpan.class).length > 0;
  }

  private static int[] resolveEffectiveForegroundColors(
      SpannableStringBuilder cueText, int foregroundColor) {
    int length = cueText.length();
    int[] effectiveColors = new int[length];
    Arrays.fill(effectiveColors, foregroundColor);
    CharacterStyle[] spans = cueText.getSpans(0, length, CharacterStyle.class);
    for (CharacterStyle span : spans) {
      ForegroundColorSpan fgSpan = unwrapForegroundColorSpan(span);
      if (fgSpan == null) {
        continue;
      }
      int start = Math.max(0, cueText.getSpanStart(span));
      int end = Math.min(length, cueText.getSpanEnd(span));
      if (start < end) {
        Arrays.fill(effectiveColors, start, end, fgSpan.getForegroundColor());
      }
    }
    return effectiveColors;
  }

  private static Set<Integer> collectTextAlphas(int[] effectiveColors, int fgAlpha) {
    Set<Integer> alphas = new LinkedHashSet<>();
    if (effectiveColors.length == 0) {
      alphas.add(fgAlpha);
      return alphas;
    }
    for (int effectiveColor : effectiveColors) {
      alphas.add(Color.alpha(effectiveColor));
    }
    return alphas;
  }

  private static SpannableStringBuilder buildAlphaPassText(
      SpannableStringBuilder cueText,
      int[] effectiveColors,
      int foregroundColor,
      int targetAlpha) {
    SpannableStringBuilder passText = new SpannableStringBuilder(cueText);
    stripForegroundColorSpans(passText);
    int length = passText.length();
    int fgAlpha = Color.alpha(foregroundColor);
    int opaqueFgColor = foregroundColor | 0xFF000000;
    int idx = 0;
    while (idx < length && idx < effectiveColors.length) {
      int color = effectiveColors[idx];
      int runStart = idx;
      idx++;
      while (idx < length && idx < effectiveColors.length && effectiveColors[idx] == color) {
        idx++;
      }
      if (Color.alpha(color) != targetAlpha) {
        passText.setSpan(
            new ClearTextAndShadowSpan(), runStart, idx, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      } else {
        int opaqueColor = color | 0xFF000000;
        if (opaqueColor != opaqueFgColor) {
          passText.setSpan(
              new ForegroundColorSpan(opaqueColor),
              runStart,
              idx,
              Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
      }
    }
    ReplacementSpan[] replacementSpans = passText.getSpans(0, length, ReplacementSpan.class);
    for (ReplacementSpan span : replacementSpans) {
      int start = passText.getSpanStart(span);
      int end = passText.getSpanEnd(span);
      int flags = passText.getSpanFlags(span);
      int replacementAlpha =
          start >= 0 && start < effectiveColors.length
              ? Color.alpha(effectiveColors[start])
              : fgAlpha;
      if (replacementAlpha != targetAlpha) {
        passText.removeSpan(span);
        passText.setSpan(new NoOpDrawReplacementSpan(span), start, end, flags);
      }
    }
    return passText;
  }

  private static final class ClearTextAndShadowSpan extends CharacterStyle {
    @Override
    public void updateDrawState(TextPaint tp) {
      tp.setColor(Color.TRANSPARENT);
      tp.clearShadowLayer();
    }
  }

  private static final class NoOpDrawReplacementSpan extends ReplacementSpan {
    private final ReplacementSpan delegate;

    NoOpDrawReplacementSpan(ReplacementSpan delegate) {
      this.delegate = delegate;
    }

    @Override
    public int getSize(
        Paint paint, CharSequence text, int start, int end, Paint.@Nullable FontMetricsInt fm) {
      return delegate.getSize(paint, text, start, end, fm);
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
      // Metrics-only placeholder so backgroundLayout does not draw inline replacements twice.
    }
  }

  private static final class TextAlphaPass {
    final int alpha;
    final int baseColor;
    final StaticLayout layout;

    TextAlphaPass(int alpha, int baseColor, StaticLayout layout) {
      this.alpha = alpha;
      this.baseColor = baseColor;
      this.layout = layout;
    }
  }

  @RequiresNonNull({"cueBitmap", "bitmapRect"})
  private void drawBitmapLayout(Canvas canvas) {
    canvas.drawBitmap(cueBitmap, /* src= */ null, bitmapRect, bitmapPaint);
  }

  /**
   * This method is used instead of {@link TextUtils#equals(CharSequence, CharSequence)} because the
   * latter only checks the text of each sequence, and does not check for equality of styling that
   * may be embedded within the {@link CharSequence}s.
   */
  @SuppressWarnings("UndefinedEquals")
  private static boolean areCharSequencesEqual(
      @Nullable CharSequence first, @Nullable CharSequence second) {
    // Some CharSequence implementations don't perform a cheap referential equality check in their
    // equals methods, so we perform one explicitly here.
    return first == second || (first != null && first.equals(second));
  }
}
