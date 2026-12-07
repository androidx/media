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

import androidx.media3.common.C;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import java.util.regex.Matcher;
import org.jspecify.annotations.Nullable;

/** Utility methods for parsing WebVTT data. */
@UnstableApi
public final class WebvttParserUtil {

  private static final String TAG = "WebvttParserUtil";
  private static final String WEBVTT_HEADER = "WEBVTT";
  private static final String STYLE_START = "STYLE";

  private WebvttParserUtil() {}

  /**
   * Reads and validates the first line of a WebVTT file.
   *
   * @param input The input from which the line should be read.
   * @throws ParserException If the line isn't the start of a valid WebVTT file.
   */
  public static void validateWebvttHeaderLine(ParsableByteArray input) throws ParserException {
    int startPosition = input.getPosition();
    if (!isWebvttHeaderLine(input)) {
      input.setPosition(startPosition);
      throw ParserException.createForMalformedContainer(
          "Expected WEBVTT. Got " + input.readLine(), /* cause= */ null);
    }
  }

  /**
   * Returns whether the given input is the first line of a WebVTT file.
   *
   * @param input The input from which the line should be read.
   */
  public static boolean isWebvttHeaderLine(ParsableByteArray input) {
    @Nullable String line = input.readLine();
    return line != null && line.startsWith(WEBVTT_HEADER);
  }

  /**
   * Parses a WebVTT timestamp.
   *
   * @param timestamp The timestamp string.
   * @return The parsed timestamp in microseconds.
   * @throws IllegalArgumentException If the timestamp could not be parsed.
   */
  public static long parseTimestampUs(String timestamp) {
    long value = 0;
    String[] parts = Util.splitAtFirst(timestamp, "\\.");
    String[] subparts = Util.split(parts[0], ":");
    for (String subpart : subparts) {
      value = (value * 60) + Long.parseLong(subpart);
    }
    value *= 1000;
    if (parts.length == 2) {
      String millis = parts[1].trim();
      if (millis.length() == 3) {
        value += Long.parseLong(millis);
      } else {
        throw new IllegalArgumentException("Expected 3 decimal places, got: " + millis);
      }
    }
    return value * 1000;
  }

  /**
   * Parses a percentage string.
   *
   * @param s The percentage string.
   * @return The parsed value, where 1.0 represents 100%.
   * @throws NumberFormatException If the percentage could not be parsed.
   */
  public static float parsePercentage(String s) throws NumberFormatException {
    if (!s.endsWith("%")) {
      throw new NumberFormatException("Percentages must end with %");
    }
    return Float.parseFloat(s.substring(0, s.length() - 1)) / 100;
  }

  /**
   * Reads lines up to and including the next WebVTT cue header.
   *
   * @param input The input from which lines should be read.
   * @return A {@link Matcher} for the WebVTT cue header, or null if the end of the input was
   *     reached without a cue header being found. In the case that a cue header is found, groups 1,
   *     2 and 3 of the returned matcher contain the start time, end time and settings list.
   */
  public static @Nullable Matcher findNextCueHeader(ParsableByteArray input) {
    @Nullable WebvttBlock block;
    while ((block = findNextBlock(input)) != null) {
      if (block.cueHeaderMatcher != null) {
        return block.cueHeaderMatcher;
      }
      skipToEndOfBlock(input);
    }
    return null;
  }

  /**
   * Advances {@code input} past empty lines, comments, and malformed blocks to the next cue or
   * {@code STYLE} block.
   *
   * <p>When a cue block is returned, {@code input} is positioned at the start of the cue payload
   * text. When a {@code STYLE} block is returned ({@link WebvttBlock#cueHeaderMatcher} is {@code
   * null}), {@code input} is positioned at the start of the CSS rules.
   */
  /* package */ static @Nullable WebvttBlock findNextBlock(ParsableByteArray input) {
    @Nullable String firstLine;
    while ((firstLine = input.readLine()) != null) {
      if (firstLine.isEmpty()) {
        continue;
      }
      if (firstLine.contains("-->")) {
        @Nullable WebvttBlock cueBlock = parseCueHeader(/* cueId= */ null, firstLine);
        if (cueBlock != null) {
          return cueBlock;
        }
        skipToEndOfBlock(input);
        continue;
      }
      int secondLinePosition = input.getPosition();
      @Nullable String secondLine = input.readLine();
      if (secondLine == null) {
        return null;
      }
      if (secondLine.isEmpty()) {
        continue;
      }
      if (secondLine.contains("-->")) {
        @Nullable WebvttBlock cueBlock = parseCueHeader(firstLine.trim(), secondLine);
        if (cueBlock != null) {
          return cueBlock;
        }
        skipToEndOfBlock(input);
      } else if (firstLine.startsWith(STYLE_START)
          && isWhitespace(firstLine, STYLE_START.length(), firstLine.length())) {
        // Rewind so the caller starts from secondLine (already read above to check for "-->").
        input.setPosition(secondLinePosition);
        return WebvttBlock.STYLE;
      } else {
        // Ignore comments (NOTE), REGION blocks, and other non-cue blocks.
        skipToEndOfBlock(input);
      }
    }
    return null;
  }

  /**
   * Reads lines from {@code input} until an empty line, end of input, or a line containing {@code
   * "-->"} is reached. In the last case, {@code input} is rewound to the start of the line
   * containing {@code "-->"} so the next block begins there.
   */
  /* package */ static void skipToEndOfBlock(ParsableByteArray input) {
    while (true) {
      int lineStartPosition = input.getPosition();
      @Nullable String line = input.readLine();
      if (line == null || line.isEmpty()) {
        return;
      }
      if (line.contains("-->")) {
        input.setPosition(lineStartPosition);
        return;
      }
    }
  }

  /**
   * Returns whether all characters in {@code s} from {@code startIndex} (inclusive) to {@code
   * endIndex} (exclusive) are ASCII whitespace as defined by WebVTT ({@code ' '}, {@code '\t'},
   * {@code '\n'}, {@code '\f'}, or {@code '\r'}).
   */
  /* package */ static boolean isWhitespace(String s, int startIndex, int endIndex) {
    for (int i = startIndex; i < endIndex; i++) {
      if (!isWhitespace(s.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /**
   * Returns whether {@code c} is ASCII whitespace as defined by WebVTT ({@code ' '}, {@code '\t'},
   * {@code '\n'}, {@code '\f'}, or {@code '\r'}).
   */
  /* package */ static boolean isWhitespace(char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\f' || c == '\r';
  }

  private static @Nullable WebvttBlock parseCueHeader(@Nullable String cueId, String line) {
    Matcher matcher = WebvttCueParser.CUE_HEADER_PATTERN.matcher(line);
    if (!matcher.matches()) {
      return null;
    }
    try {
      long startTimeUs = parseTimestampUs(checkNotNull(matcher.group(1)));
      long endTimeUs = parseTimestampUs(checkNotNull(matcher.group(2)));
      return new WebvttBlock(cueId, matcher, startTimeUs, endTimeUs);
    } catch (IllegalArgumentException e) {
      Log.w(TAG, "Skipping cue with bad header: " + matcher.group());
      return null;
    }
  }

  /** A parsed WebVTT block header returned by {@link #findNextBlock(ParsableByteArray)}. */
  /* package */ static final class WebvttBlock {

    private static final WebvttBlock STYLE =
        new WebvttBlock(
            /* cueId= */ null,
            /* cueHeaderMatcher= */ null,
            /* startTimeUs= */ C.TIME_UNSET,
            /* endTimeUs= */ C.TIME_UNSET);

    /* package */ final @Nullable String cueId;

    /** The matched cue header, or {@code null} if this block is a {@code STYLE} block. */
    /* package */ final @Nullable Matcher cueHeaderMatcher;

    /* package */ final long startTimeUs;
    /* package */ final long endTimeUs;

    private WebvttBlock(
        @Nullable String cueId,
        @Nullable Matcher cueHeaderMatcher,
        long startTimeUs,
        long endTimeUs) {
      this.cueId = cueId;
      this.cueHeaderMatcher = cueHeaderMatcher;
      this.startTimeUs = startTimeUs;
      this.endTimeUs = endTimeUs;
    }
  }
}
