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
package androidx.media3.extractor.mkv;

import androidx.media3.common.C;
import androidx.media3.common.util.Util;
import androidx.media3.extractor.ExtractorInput;
import java.io.EOFException;
import java.io.IOException;

/** Locates the EBML header without consuming any input. */
/* package */ final class Sniffer {

  /** The number of bytes to search for the four-byte EBML ID. */
  private static final int SEARCH_LENGTH = 1024;

  private final byte[] scratch = new byte[8];

  /**
   * Returns the absolute position of the EBML header, or {@link C#INDEX_UNSET} if none is found.
   */
  public long findHeaderPosition(ExtractorInput input) throws IOException {
    int tag = 0;
    for (int i = 0; i < SEARCH_LENGTH; i++) {
      if (!input.peekFully(scratch, 0, 1, /* allowEndOfInput= */ true)) {
        break;
      }
      tag = (tag << 8) | (scratch[0] & 0xFF);
      if (tag == MatroskaExtractor.ID_EBML) {
        long positionAfterId = input.getPeekPosition();
        if (isValidHeader(input)) {
          return positionAfterId - Integer.BYTES;
        }
        // The header we just examined may contain the actual EBML ID.
        input.resetPeekPosition();
        input.advancePeekPosition((int) (positionAfterId - input.getPosition()));
      }
    }
    return C.INDEX_UNSET;
  }

  private boolean isValidHeader(ExtractorInput input) throws IOException {
    try {
      long headerSize = peekVarint(input, Long.MAX_VALUE, /* removeLengthMask= */ true);
      long headerEnd = input.getPeekPosition() + headerSize;
      long inputLength = input.getLength();
      if (headerSize == C.LENGTH_UNSET
          || (inputLength != C.LENGTH_UNSET && headerEnd >= inputLength)) {
        return false;
      }
      boolean hasDocType = false;
      while (input.getPeekPosition() < headerEnd) {
        long id = peekVarint(input, headerEnd, /* removeLengthMask= */ false);
        if (id == C.LENGTH_UNSET) {
          return false;
        }
        long size = peekVarint(input, headerEnd, /* removeLengthMask= */ true);
        if (size == C.LENGTH_UNSET
            || size > Integer.MAX_VALUE
            || size > headerEnd - input.getPeekPosition()) {
          return false;
        }
        if (id == MatroskaExtractor.ID_DOC_TYPE) {
          if (!peekSupportedDocType(input, (int) size)) {
            return false;
          }
          hasDocType = true;
        } else {
          input.advancePeekPosition((int) size);
        }
      }
      return hasDocType;
    } catch (EOFException e) {
      return false;
    }
  }

  /** Peeks the DocType value and its optional zero padding. */
  private boolean peekSupportedDocType(ExtractorInput input, int size) throws IOException {
    int prefixLength = Math.min(size, scratch.length);
    input.peekFully(scratch, 0, prefixLength);
    int docTypeLength = prefixLength;
    while (docTypeLength > 0 && scratch[docTypeLength - 1] == 0) {
      docTypeLength--;
    }
    if (!MatroskaExtractor.isSupportedDocType(Util.fromUtf8Bytes(scratch, 0, docTypeLength))) {
      return false;
    }
    for (int offset = prefixLength; offset < size; ) {
      int length = Math.min(size - offset, scratch.length);
      input.peekFully(scratch, 0, length);
      for (int i = 0; i < length; i++) {
        if (scratch[i] != 0) {
          return false;
        }
      }
      offset += length;
    }
    return true;
  }

  /** Peeks an EBML varint within the given limit, or returns {@link C#LENGTH_UNSET} if invalid. */
  private long peekVarint(ExtractorInput input, long limit, boolean removeLengthMask)
      throws IOException {
    if (input.getPeekPosition() >= limit) {
      return C.LENGTH_UNSET;
    }
    input.peekFully(scratch, 0, 1);
    int length = VarintReader.parseUnsignedVarintLength(scratch[0] & 0xFF);
    if (length == C.LENGTH_UNSET || length - 1 > limit - input.getPeekPosition()) {
      return C.LENGTH_UNSET;
    }
    input.peekFully(scratch, 1, length - 1);
    return VarintReader.assembleVarint(scratch, length, removeLengthMask);
  }
}
