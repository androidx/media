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
package androidx.media3.extractor.text.webvtt;

import static com.google.common.base.Preconditions.checkNotNull;

import androidx.media3.common.Format;
import androidx.media3.common.Format.CueReplacementBehavior;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.LegacySubtitleUtil;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.text.webvtt.WebvttParserUtil.WebvttBlock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * A {@link SubtitleParser} for WebVTT.
 *
 * <p>See the <a href="http://dev.w3.org/html5/webvtt">WebVTT specification</a>.
 */
@UnstableApi
public final class WebvttParser implements SubtitleParser {

  /**
   * The {@link CueReplacementBehavior} for consecutive {@link CuesWithTiming} emitted by this
   * implementation.
   */
  public static final @CueReplacementBehavior int CUE_REPLACEMENT_BEHAVIOR =
      Format.CUE_REPLACEMENT_BEHAVIOR_MERGE;

  private final ParsableByteArray parsableWebvttData;
  private final WebvttCssParser cssParser;

  public WebvttParser() {
    parsableWebvttData = new ParsableByteArray();
    cssParser = new WebvttCssParser();
  }

  @Override
  public @CueReplacementBehavior int getCueReplacementBehavior() {
    return CUE_REPLACEMENT_BEHAVIOR;
  }

  @Override
  public void parse(
      byte[] data,
      int offset,
      int length,
      OutputOptions outputOptions,
      Consumer<CuesWithTiming> output) {
    parsableWebvttData.reset(data, /* limit= */ offset + length);
    parsableWebvttData.setPosition(offset);
    List<WebvttCssStyle> definedStyles = new ArrayList<>();

    // Validate the first line of the header, and skip the remainder.
    try {
      WebvttParserUtil.validateWebvttHeaderLine(parsableWebvttData);
    } catch (ParserException e) {
      throw new IllegalArgumentException(e);
    }
    WebvttParserUtil.skipToEndOfBlock(parsableWebvttData);

    List<WebvttCueInfo> cueInfos = new ArrayList<>();
    @Nullable WebvttBlock block;
    while ((block = WebvttParserUtil.findNextBlock(parsableWebvttData)) != null) {
      if (block.cueHeaderMatcher == null) {
        if (!cueInfos.isEmpty()) {
          throw new IllegalArgumentException("A style block was found after the first cue.");
        }
        definedStyles.addAll(cssParser.parseBlock(parsableWebvttData));
      } else {
        cueInfos.add(
            WebvttCueParser.parseCueBody(
                block.cueId,
                block.startTimeUs,
                block.endTimeUs,
                checkNotNull(block.cueHeaderMatcher.group(3)),
                parsableWebvttData,
                definedStyles));
      }
    }
    WebvttSubtitle subtitle = new WebvttSubtitle(cueInfos);
    LegacySubtitleUtil.toCuesWithTiming(subtitle, outputOptions, output);
  }
}
