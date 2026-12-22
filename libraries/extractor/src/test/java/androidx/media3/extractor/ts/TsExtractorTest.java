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
package androidx.media3.extractor.ts;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.US_ASCII;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.Util;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.test.utils.ExtractorAsserts;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.ImmutableByteArray;
import androidx.media3.test.utils.TestUtil;
import com.google.common.base.CharMatcher;
import com.google.common.primitives.Bytes;
import com.google.testing.junit.testparameterinjector.TestParameter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestParameterInjector;

/**
 * Unit tests for {@link TsExtractor}.
 *
 * <p>For parameterized tests using {@link ExtractorAsserts}, see {@link TsExtractorAssertsTest}.
 */
@RunWith(RobolectricTestParameterInjector.class)
public final class TsExtractorTest {

  private static final int PMT_PID = 0x1000;
  private static final int AUDIO_PID = 0x0100;

  // Minimal PES header (14 bytes, PTS=0 so PesReader initializes its TimestampAdjuster) followed
  // by an MPEG-1 Layer 2 frame header (128 kbps, 48 kHz, stereo).
  private static final ImmutableByteArray MPEG_AUDIO_PES_PAYLOAD =
      ImmutableByteArray.concat(
          ImmutableByteArray.ofUnsigned(
              0x00, 0x00, 0x01, // packet_start_code_prefix
              0xC0, // stream_id (MPEG audio stream 0)
              0x00, 0x00, // PES_packet_length (unbounded)
              0x80, // marker bits and flags
              0x80, // PTS_DTS_flags = PTS only
              0x05, // PES_header_data_length = 5 bytes
              0x21, 0x00, 0x01, 0x00, 0x01), // PTS = 0
          ImmutableByteArray.ofUnsigned(0xFF, 0xFD, 0x84, 0x00)); // MPEG-1 Layer 2 frame header

  private enum EditorialClassificationTestCase {
    MAIN_AUDIO(/* editorialClassification= */ 0, /* expectedRoleFlags= */ 0),
    AUDIO_DESCRIPTION(/* editorialClassification= */ 1, C.ROLE_FLAG_DESCRIBES_VIDEO),
    CLEAN_AUDIO(/* editorialClassification= */ 2, C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY),
    SPOKEN_SUBTITLES(/* editorialClassification= */ 3, C.ROLE_FLAG_DESCRIBES_VIDEO);

    private final int editorialClassification;
    private final @C.RoleFlags int expectedRoleFlags;

    EditorialClassificationTestCase(
        int editorialClassification, @C.RoleFlags int expectedRoleFlags) {
      this.editorialClassification = editorialClassification;
      this.expectedRoleFlags = expectedRoleFlags;
    }
  }

  @Test
  public void read_supplementaryAudioEditorialClassification_setsRoleFlags(
      @TestParameter EditorialClassificationTestCase testCase) throws Exception {
    byte[] descriptor =
        createSupplementaryAudioDescriptor(testCase.editorialClassification, /* language= */ "eng");

    Format format = extractAudioFormat(descriptor);

    assertThat(format.roleFlags).isEqualTo(testCase.expectedRoleFlags);
    assertThat(format.language).isEqualTo("en");
  }

  @Test
  public void read_supplementaryAudioAndIso639Descriptors_prefersSupplementary(
      @TestParameter boolean supplementaryFirst) throws Exception {
    byte[] supplementaryDescriptor =
        createSupplementaryAudioDescriptor(/* editorialClassification= */ 1, /* language= */ "eng");
    byte[] iso639Descriptor = createIso639LanguageDescriptor("qks", /* audioType= */ 2);

    Format format =
        supplementaryFirst
            ? extractAudioFormat(supplementaryDescriptor, iso639Descriptor)
            : extractAudioFormat(iso639Descriptor, supplementaryDescriptor);

    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_DESCRIBES_VIDEO);
    assertThat(format.language).isEqualTo("en");
  }

  @Test
  public void read_supplementaryAudioWithoutLanguageCode_keepsIso639Language() throws Exception {
    byte[] iso639Descriptor = createIso639LanguageDescriptor("deu", /* audioType= */ 0);
    byte[] supplementaryDescriptor =
        createSupplementaryAudioDescriptor(/* editorialClassification= */ 1, /* language= */ null);

    Format format = extractAudioFormat(iso639Descriptor, supplementaryDescriptor);

    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_DESCRIBES_VIDEO);
    assertThat(format.language).isEqualTo("de");
  }

  @Test
  public void read_supplementaryAudioBlankLanguage_keepsIso639Language(
      @TestParameter({"   ", "\u0000\u0000\u0000"}) String blankLanguage) throws Exception {
    byte[] iso639Descriptor = createIso639LanguageDescriptor("deu", /* audioType= */ 0);
    byte[] supplementaryDescriptor =
        createSupplementaryAudioDescriptor(/* editorialClassification= */ 2, blankLanguage);

    Format format = extractAudioFormat(iso639Descriptor, supplementaryDescriptor);

    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY);
    assertThat(format.language).isEqualTo("de");
  }

  @Test
  public void read_supplementaryAudioFollowedByMainAudio_preservesAudioType() throws Exception {
    byte[] audioDescriptionDescriptor =
        createSupplementaryAudioDescriptor(/* editorialClassification= */ 1, /* language= */ "eng");
    byte[] mainAudioDescriptor =
        createSupplementaryAudioDescriptor(/* editorialClassification= */ 0, /* language= */ null);

    Format format = extractAudioFormat(audioDescriptionDescriptor, mainAudioDescriptor);

    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_DESCRIBES_VIDEO);
    assertThat(format.language).isEqualTo("en");
  }

  @Test
  public void read_unmappedSupplementaryAudio_keepsIso639RoleAndUsesLanguage() throws Exception {
    byte[] iso639Descriptor = createIso639LanguageDescriptor("deu", /* audioType= */ 2);
    byte[] supplementaryDescriptor =
        createSupplementaryAudioDescriptor(
            /* editorialClassification= */ 0x19, /* language= */ "eng");

    Format format = extractAudioFormat(iso639Descriptor, supplementaryDescriptor);

    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_ENHANCED_DIALOG_INTELLIGIBILITY);
    assertThat(format.language).isEqualTo("en");
  }

  @Test
  public void read_truncatedExtensionDescriptors_ignoresTruncatedFields() throws Exception {
    byte[] emptyExtensionDescriptor = new byte[] {0x7F, 0x00};
    // editorial_classification=1 and language_code_present=1 with only 2 language bytes.
    byte[] truncatedLanguageDescriptor = new byte[] {0x7F, 0x04, 0x06, (byte) 0x87, 'e', 'n'};
    byte[] tagOnlySupplementaryDescriptor = new byte[] {0x7F, 0x01, 0x06};
    byte[] iso639Descriptor = createIso639LanguageDescriptor("deu", /* audioType= */ 0);

    Format format =
        extractAudioFormat(
            emptyExtensionDescriptor,
            truncatedLanguageDescriptor,
            tagOnlySupplementaryDescriptor,
            iso639Descriptor);

    assertThat(format.roleFlags).isEqualTo(C.ROLE_FLAG_DESCRIBES_VIDEO);
    assertThat(format.language).isEqualTo("de");
  }

  private static Format extractAudioFormat(byte[]... esDescriptors) throws IOException {
    byte[] tsData =
        Bytes.concat(
            createTsPacket(/* pid= */ 0x0000, Bytes.concat(new byte[] {0x00}, createPatSection())),
            createTsPacket(
                PMT_PID,
                Bytes.concat(new byte[] {0x00}, createPmtSection(Bytes.concat(esDescriptors)))),
            createTsPacket(AUDIO_PID, MPEG_AUDIO_PES_PAYLOAD.toArray()));
    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new TsExtractor(SubtitleParser.Factory.UNSUPPORTED), tsData);
    return checkNotNull(output.trackOutputs.get(AUDIO_PID).lastFormat);
  }

  private static byte[] createSupplementaryAudioDescriptor(
      int editorialClassification, @Nullable String language) {
    int flags = 0x82 | ((editorialClassification & 0x1F) << 2) | (language != null ? 0x01 : 0x00);
    if (language != null) {
      byte[] langBytes = getThreeAsciiBytes(language);
      return new byte[] {0x7F, 0x05, 0x06, (byte) flags, langBytes[0], langBytes[1], langBytes[2]};
    }
    return new byte[] {0x7F, 0x02, 0x06, (byte) flags};
  }

  private static byte[] createIso639LanguageDescriptor(String language, int audioType) {
    byte[] langBytes = getThreeAsciiBytes(language);
    return new byte[] {0x0A, 0x04, langBytes[0], langBytes[1], langBytes[2], (byte) audioType};
  }

  private static byte[] getThreeAsciiBytes(String language) {
    checkArgument(language.length() == 3 && CharMatcher.ascii().matchesAllOf(language));
    return language.getBytes(US_ASCII);
  }

  private static byte[] createPatSection() {
    byte[] body =
        ByteBuffer.allocate(9)
            .putShort((short) 1) // transport_stream_id
            .put((byte) 0xC1) // reserved (2), version (5), current_next_indicator (1)
            .put((byte) 0) // section_number
            .put((byte) 0) // last_section_number
            .putShort((short) 1) // program_number
            .putShort((short) (0xE000 | PMT_PID)) // reserved (3), program_map_PID (13)
            .array();
    return wrapPsiSection(/* tableId= */ 0x00, body);
  }

  private static byte[] createPmtSection(byte[] esDescriptors) {
    byte[] body =
        ByteBuffer.allocate(14 + esDescriptors.length)
            .putShort((short) 1) // program_number
            .put((byte) 0xC1) // reserved (2), version (5), current_next_indicator (1)
            .put((byte) 0) // section_number
            .put((byte) 0) // last_section_number
            .putShort((short) (0xE000 | AUDIO_PID)) // reserved (3), PCR_PID (13)
            .putShort((short) 0xF000) // reserved (4), program_info_length (12) = 0
            .put((byte) TsExtractor.TS_STREAM_TYPE_MPA)
            .putShort((short) (0xE000 | AUDIO_PID)) // reserved (3), elementary_PID (13)
            .putShort((short) (0xF000 | esDescriptors.length)) // reserved (4), ES_info_length (12)
            .put(esDescriptors)
            .array();
    return wrapPsiSection(/* tableId= */ 0x02, body);
  }

  private static byte[] wrapPsiSection(int tableId, byte[] body) {
    int sectionLength = body.length + 4; // body + CRC32
    byte[] section =
        ByteBuffer.allocate(3 + sectionLength)
            .put((byte) tableId)
            .putShort((short) (0xB000 | sectionLength)) // section_syntax_indicator=1
            .put(body)
            .array();
    int crc = Util.crc32(section, /* start= */ 0, /* end= */ 3 + body.length, 0xFFFFFFFF);
    ByteBuffer.wrap(section, 3 + body.length, 4).putInt(crc);
    return section;
  }

  private static byte[] createTsPacket(int pid, byte[] payload) {
    byte[] packet = new byte[TsExtractor.TS_PACKET_SIZE];
    Arrays.fill(packet, (byte) 0xFF);
    packet[0] = TsExtractor.TS_SYNC_BYTE;
    packet[1] = (byte) (0x40 | ((pid >> 8) & 0x1F)); // payload_unit_start_indicator=1
    packet[2] = (byte) (pid & 0xFF);
    packet[3] = 0x10; // payload only, continuity_counter=0
    System.arraycopy(payload, 0, packet, 4, payload.length);
    return packet;
  }
}
