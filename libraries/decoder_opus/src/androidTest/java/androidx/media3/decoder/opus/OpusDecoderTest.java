/*
 * Copyright (C) 2021 The Android Open Source Project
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
package androidx.media3.decoder.opus;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import androidx.media3.common.C;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Unit tests for {@link OpusDecoder}. */
@RunWith(AndroidJUnit4.class)
public final class OpusDecoderTest {

  private static final byte[] HEADER =
      new byte[] {79, 112, 117, 115, 72, 101, 97, 100, 0, 2, 1, 56, 0, 0, -69, -128, 0, 0, 0};

  private static final byte[] ENCODED_DATA = new byte[] {-4};
  private static final int DECODED_SAMPLE_COUNT = 960;
  private static final int DECODED_DATA_SIZE = 3840;

  private static final int HEADER_PRE_SKIP_SAMPLES = 14337;

  private static final int DEFAULT_SEEK_PRE_ROLL_SAMPLES = 3840;

  private static final int DISCARD_PADDING_NANOS = 166667;

  private static final ImmutableList<byte[]> HEADER_ONLY_INITIALIZATION_DATA =
      ImmutableList.of(HEADER);

  private static final long PRE_SKIP_NANOS = 6_500_000;
  private static final long CUSTOM_PRE_SKIP_SAMPLES = 28674;
  private static final byte[] CUSTOM_PRE_SKIP_BYTES =
      buildNativeOrderByteArray(sampleCountToNanoseconds(CUSTOM_PRE_SKIP_SAMPLES));

  private static final long CUSTOM_SEEK_PRE_ROLL_SAMPLES = 7680;
  private static final byte[] CUSTOM_SEEK_PRE_ROLL_BYTES =
      buildNativeOrderByteArray(sampleCountToNanoseconds(CUSTOM_SEEK_PRE_ROLL_SAMPLES));

  private static final ImmutableList<byte[]> FULL_INITIALIZATION_DATA =
      ImmutableList.of(HEADER, CUSTOM_PRE_SKIP_BYTES, CUSTOM_SEEK_PRE_ROLL_BYTES);

  private final List<OpusDecoder> decodersToRelease = new ArrayList<>();

  @Before
  public void setUp() {
    assertThat(OpusLibrary.isAvailable()).isTrue();
  }

  @After
  public void tearDown() {
    for (OpusDecoder decoder : decodersToRelease) {
      decoder.release();
    }
    decodersToRelease.clear();
  }

  @Test
  public void getChannelCount() {
    int channelCount = OpusDecoder.getChannelCount(HEADER);
    assertThat(channelCount).isEqualTo(2);
  }

  @Test
  public void getPreSkipSamples_fullInitializationData_returnsOverrideValue()
      throws OpusDecoderException {
    int preSkipSamples = OpusDecoder.getPreSkipSamples(FULL_INITIALIZATION_DATA);
    assertThat(preSkipSamples).isEqualTo(CUSTOM_PRE_SKIP_SAMPLES);
  }

  @Test
  public void getPreSkipSamples_headerOnlyInitializationData_returnsHeaderValue()
      throws OpusDecoderException {
    int preSkipSamples = OpusDecoder.getPreSkipSamples(HEADER_ONLY_INITIALIZATION_DATA);
    assertThat(preSkipSamples).isEqualTo(HEADER_PRE_SKIP_SAMPLES);
  }

  @Test
  public void getPreSkipSamples_negativeOrOverflowingDuration_throwsOpusDecoderException() {
    assertThrows(
        OpusDecoderException.class,
        () -> OpusDecoder.getPreSkipSamples(createInitializationData(/* preSkipNanos= */ -1L)));
    assertThrows(
        OpusDecoderException.class,
        () ->
            OpusDecoder.getPreSkipSamples(
                createInitializationData(/* preSkipNanos= */ Long.MIN_VALUE)));
    assertThrows(
        OpusDecoderException.class,
        () ->
            OpusDecoder.getPreSkipSamples(
                createInitializationData(/* preSkipNanos= */ Long.MAX_VALUE)));
  }

  @Test
  public void getSeekPreRollSamples_fullInitializationData_returnsInitializationDataValue()
      throws OpusDecoderException {
    int seekPreRollSamples = OpusDecoder.getSeekPreRollSamples(FULL_INITIALIZATION_DATA);
    assertThat(seekPreRollSamples).isEqualTo(CUSTOM_SEEK_PRE_ROLL_SAMPLES);
  }

  @Test
  public void getSeekPreRollSamples_withTruncatedNanoseconds_roundsHalfUp()
      throws OpusDecoderException {
    ImmutableList<byte[]> initData =
        ImmutableList.of(
            HEADER,
            CUSTOM_PRE_SKIP_BYTES,
            buildNativeOrderByteArray(sampleCountToNanoseconds(/* sampleCount= */ 200)));

    int seekPreRollSamples = OpusDecoder.getSeekPreRollSamples(initData);

    assertThat(seekPreRollSamples).isEqualTo(200);
  }

  @Test
  public void getSeekPreRollSamples_headerOnlyInitializationData_returnsDefaultValue()
      throws OpusDecoderException {
    int seekPreRollSamples = OpusDecoder.getSeekPreRollSamples(HEADER_ONLY_INITIALIZATION_DATA);
    assertThat(seekPreRollSamples).isEqualTo(DEFAULT_SEEK_PRE_ROLL_SAMPLES);
  }

  @Test
  public void getSeekPreRollSamples_negativeOrOverflowingDuration_throwsOpusDecoderException() {
    assertThrows(
        OpusDecoderException.class,
        () ->
            OpusDecoder.getSeekPreRollSamples(
                ImmutableList.of(
                    HEADER, CUSTOM_PRE_SKIP_BYTES, buildNativeOrderByteArray(/* value= */ -1L))));
    assertThrows(
        OpusDecoderException.class,
        () ->
            OpusDecoder.getSeekPreRollSamples(
                ImmutableList.of(
                    HEADER,
                    CUSTOM_PRE_SKIP_BYTES,
                    buildNativeOrderByteArray(/* value= */ Long.MIN_VALUE))));
    assertThrows(
        OpusDecoderException.class,
        () ->
            OpusDecoder.getSeekPreRollSamples(
                ImmutableList.of(
                    HEADER,
                    CUSTOM_PRE_SKIP_BYTES,
                    buildNativeOrderByteArray(/* value= */ Long.MAX_VALUE))));
  }

  @Test
  public void getDiscardPaddingSamples_positiveSampleLength_returnSampleLength() {
    int discardPaddingSamples =
        OpusDecoder.getDiscardPaddingSamples(createSupplementalData(DISCARD_PADDING_NANOS));
    assertThat(discardPaddingSamples).isEqualTo(nanosecondsToSampleCount(DISCARD_PADDING_NANOS));
  }

  @Test
  public void getDiscardPaddingSamples_negativeSampleLength_returnZero() {
    int discardPaddingSamples =
        OpusDecoder.getDiscardPaddingSamples(createSupplementalData(-DISCARD_PADDING_NANOS));
    assertThat(discardPaddingSamples).isEqualTo(0);
  }

  @Test
  public void getDiscardPaddingSamples_withTruncatedNanoseconds_roundsHalfUp() {
    ByteBuffer supplementalData =
        createSupplementalData(sampleCountToNanoseconds(/* sampleCount= */ 200));

    int discardPaddingSamples = OpusDecoder.getDiscardPaddingSamples(supplementalData);

    assertThat(discardPaddingSamples).isEqualTo(200);
  }

  @Test
  public void getDiscardPaddingSamples_withOverflowingDuration_saturatesToMaxInt() {
    ByteBuffer supplementalData = createSupplementalData(Long.MAX_VALUE);

    int discardPaddingSamples = OpusDecoder.getDiscardPaddingSamples(supplementalData);

    assertThat(discardPaddingSamples).isEqualTo(Integer.MAX_VALUE);
  }

  @Test
  public void constructor_withShortHeader_throwsOpusDecoderException() {
    ImmutableList<byte[]> shortHeaderInitData = ImmutableList.of(new byte[18]);

    assertThrows(
        OpusDecoderException.class,
        () ->
            new OpusDecoder(
                /* numInputBuffers= */ 0,
                /* numOutputBuffers= */ 0,
                /* initialInputBufferSize= */ 0,
                shortHeaderInitData,
                /* cryptoConfig= */ null,
                /* outputFloat= */ false));
  }

  @Test
  public void decode_removesPreSkipFromOutput() throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS));
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_withResetAndFirstSampleFlagAtNonZeroTime_removesPreSkipInsteadOfSeekPreRoll()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = 1_000_000_000_000L;
    input.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_resetAtNonZeroTimeWithoutFirstSample_removesSeekPreRoll()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = 1_000_005_000_000L;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_defaultPreSkipHandlingWithFirstSampleAtNonZeroTime_removesSeekPreRoll()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes));
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = 1_000_005_000_000L;
    input.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_initialNonZeroTimeBeforeOutputStartWithoutFirstSample_removesSeekPreRoll()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    decoder.setOutputStartTimeUs(1_000_005_080_000L);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = 1_000_005_000_000L;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_initialAtOutputStartTimeWithoutFirstSample_removesPreSkip()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    decoder.setOutputStartTimeUs(1_000_000_000_000L);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = 1_000_005_000_000L;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_initialAfterSetStreamOffsetWithoutFirstSample_removesSeekPreRoll()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long inputTimeUs = streamOffsetUs + 5_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = inputTimeUs;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    long outputTimeUs = output.timeUs;
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(outputTimeUs).isEqualTo(inputTimeUs + seekPreRollDurationUs);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_multiPacketPreSkipNegativeEditListStart_trimsAndAdvancesTimeUs()
      throws OpusDecoderException {
    long multiPacketPreSkipSamples = 1200; // 960 samples in packet 1 + 240 samples in packet 2.
    long multiPacketPreSkipNanos = sampleCountToNanoseconds(multiPacketPreSkipSamples);
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(multiPacketPreSkipNanos),
            /* useFirstSampleFlagForPreSkip= */ true);
    decoder.setOutputStartTimeUs(1_000_000_000_000L);
    decoder.setOutputStreamOffsetUs(1_000_000_000_000L);
    DecoderInputBuffer firstInput =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    firstInput.timeUs = 1_000_000_000_000L - 25_000L;
    firstInput.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer firstOutput = decoder.createOutputBuffer();
    firstOutput.timeUs = firstInput.timeUs;
    firstOutput.shouldBeSkipped = true;
    DecoderInputBuffer secondInput =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    secondInput.timeUs = 1_000_000_000_000L - 5_000L;
    SimpleDecoderOutputBuffer secondOutput = decoder.createOutputBuffer();
    secondOutput.timeUs = secondInput.timeUs;
    secondOutput.shouldBeSkipped = true;

    @Nullable OpusDecoderException firstException =
        decoder.decode(firstInput, firstOutput, /* reset= */ false);
    boolean firstOutputSkipped = firstOutput.shouldBeSkipped;
    @Nullable OpusDecoderException secondException =
        decoder.decode(secondInput, secondOutput, /* reset= */ false);
    boolean secondOutputSkipped = secondOutput.shouldBeSkipped;
    long secondOutputTimeUs = secondOutput.timeUs;
    int secondOutputRemainingBytes = secondOutput.data.remaining();

    assertThat(firstException).isNull();
    assertThat(secondException).isNull();
    assertThat(firstOutputSkipped).isTrue();
    assertThat(secondOutputSkipped).isFalse();
    assertThat(secondOutputTimeUs).isEqualTo(1_000_000_000_000L);
    assertThat(secondOutputRemainingBytes).isEqualTo((DECODED_SAMPLE_COUNT - 240) * 4);
  }

  @Test
  public void decode_withMultiPacketSeekPreRoll_trimsAcrossPacketsAndAdvancesTimeUs()
      throws OpusDecoderException {
    long multiPacketSeekPreRollSamples = 1200; // 960 samples in packet 1 + 240 samples in packet 2.
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(multiPacketSeekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    long firstPacketTimeUs = 1_000_000_000_000L;
    long secondPacketTimeUs = firstPacketTimeUs + 20_000L;
    DecoderInputBuffer firstInput =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    firstInput.timeUs = firstPacketTimeUs;
    SimpleDecoderOutputBuffer firstOutput = decoder.createOutputBuffer();
    firstOutput.timeUs = firstInput.timeUs;
    firstOutput.shouldBeSkipped = true;
    DecoderInputBuffer secondInput =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    secondInput.timeUs = secondPacketTimeUs;
    SimpleDecoderOutputBuffer secondOutput = decoder.createOutputBuffer();
    secondOutput.timeUs = secondInput.timeUs;
    secondOutput.shouldBeSkipped = true;

    @Nullable OpusDecoderException firstException =
        decoder.decode(firstInput, firstOutput, /* reset= */ true);
    boolean firstOutputSkipped = firstOutput.shouldBeSkipped;
    @Nullable OpusDecoderException secondException =
        decoder.decode(secondInput, secondOutput, /* reset= */ false);
    boolean secondOutputSkipped = secondOutput.shouldBeSkipped;
    long secondOutputTimeUs = secondOutput.timeUs;
    int secondOutputRemainingBytes = secondOutput.data.remaining();

    assertThat(firstException).isNull();
    assertThat(secondException).isNull();
    assertThat(firstOutputSkipped).isTrue();
    assertThat(secondOutputSkipped).isFalse();
    assertThat(secondOutputTimeUs)
        .isEqualTo(secondPacketTimeUs + Util.sampleCountToDurationUs(240, OpusDecoder.SAMPLE_RATE));
    assertThat(secondOutputRemainingBytes).isEqualTo((DECODED_SAMPLE_COUNT - 240) * 4);
  }

  @Test
  public void decode_smallOffsetOggStartWithFirstSample_keepsSkippedAndPreservesTimeUs()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs);
    decoder.setOutputStartTimeUs(streamOffsetUs + 5_000L);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = streamOffsetUs;
    input.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;
    output.shouldBeSkipped = true;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    boolean outputSkipped = output.shouldBeSkipped;
    long outputTimeUs = output.timeUs;

    assertThat(exception).isNull();
    assertThat(outputSkipped).isTrue();
    assertThat(outputTimeUs).isEqualTo(streamOffsetUs);
  }

  @Test
  public void decode_gaplessSecondItemMp4EditListStart_advancesTimeUsToSecondStreamOffset()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 2_000_000_000_000L;
    decoder.setOutputStartTimeUs(firstStreamOffsetUs);
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs);
    DecoderInputBuffer firstInput =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    firstInput.timeUs = firstStreamOffsetUs;
    firstInput.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer firstOutput = decoder.createOutputBuffer();
    firstOutput.timeUs = firstInput.timeUs;
    @Nullable OpusDecoderException firstException =
        decoder.decode(firstInput, firstOutput, /* reset= */ false);

    decoder.setOutputStreamOffsetUs(secondStreamOffsetUs);
    DecoderInputBuffer secondInput =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    secondInput.timeUs = secondStreamOffsetUs - 6_500L;
    secondInput.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer secondOutput = decoder.createOutputBuffer();
    secondOutput.timeUs = secondInput.timeUs;
    secondOutput.shouldBeSkipped = false;

    @Nullable OpusDecoderException secondException =
        decoder.decode(secondInput, secondOutput, /* reset= */ false);
    boolean outputSkipped = secondOutput.shouldBeSkipped;
    long outputTimeUs = secondOutput.timeUs;
    int remainingBytes = secondOutput.data.remaining();

    assertThat(firstException).isNull();
    assertThat(secondException).isNull();
    assertThat(outputSkipped).isFalse();
    assertThat(outputTimeUs).isEqualTo(secondStreamOffsetUs);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_seekPreRollFinishingAtOutputStartTime_advancesTimeUsAndClearsShouldBeSkipped()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    long inputTimeUs = 1_000_005_000_000L;
    long outputStartTimeUs = inputTimeUs + seekPreRollDurationUs;
    decoder.setOutputStartTimeUs(outputStartTimeUs);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = inputTimeUs;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;
    output.shouldBeSkipped = true;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    boolean outputSkipped = output.shouldBeSkipped;
    long outputTimeUs = output.timeUs;
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(outputSkipped).isFalse();
    assertThat(outputTimeUs).isEqualTo(outputStartTimeUs);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_seekPreRollBeforeOutputStartTime_advancesTimeUsAndKeepsSkipped()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    long inputTimeUs = 1_000_005_000_000L;
    decoder.setOutputStartTimeUs(inputTimeUs + seekPreRollDurationUs + 1_000L);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = inputTimeUs;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;
    output.shouldBeSkipped = true;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    boolean outputSkipped = output.shouldBeSkipped;
    long outputTimeUs = output.timeUs;
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(outputSkipped).isTrue();
    assertThat(outputTimeUs).isEqualTo(inputTimeUs + seekPreRollDurationUs);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_seekPreRollStartingAtOutputStartTime_advancesTimeUsAndKeepsOutputUnskipped()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    long inputTimeUs = 1_000_005_000_000L;
    decoder.setOutputStartTimeUs(inputTimeUs);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = inputTimeUs;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;
    output.shouldBeSkipped = false;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    boolean outputSkipped = output.shouldBeSkipped;
    long outputTimeUs = output.timeUs;
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(outputSkipped).isFalse();
    assertThat(outputTimeUs).isEqualTo(inputTimeUs + seekPreRollDurationUs);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_resetAtNonPositiveWithNegativeOffset_removesSeekPreRoll()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true);
    decoder.setOutputStreamOffsetUs(-1_000_000L);
    decoder.setOutputStartTimeUs(0L);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = -seekPreRollDurationUs;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;
    output.shouldBeSkipped = true;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    boolean outputSkipped = output.shouldBeSkipped;
    long outputTimeUs = output.timeUs;
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(outputSkipped).isFalse();
    assertThat(outputTimeUs).isEqualTo(0L);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_withResetAndUnsetStreamOffsetAtNegativeTime_removesPreSkipAndAdvancesTimeUs()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = -6_500L;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;
    output.shouldBeSkipped = false;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    boolean outputSkipped = output.shouldBeSkipped;
    long outputTimeUs = output.timeUs;
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(outputSkipped).isFalse();
    assertThat(outputTimeUs).isEqualTo(0L);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_withResetAndUnsetStreamOffsetAtZeroTime_removesPreSkipWithoutAdvancingTimeUs()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = 0L;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;
    output.shouldBeSkipped = false;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    boolean outputSkipped = output.shouldBeSkipped;
    long outputTimeUs = output.timeUs;
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(outputSkipped).isFalse();
    assertThat(outputTimeUs).isEqualTo(0L);
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_withPaddingInSupplementalData_removesPadding() throws OpusDecoderException {
    OpusDecoder decoder = createDecoder(createInitializationData(/* preSkipNanos= */ 0));
    DecoderInputBuffer input =
        createInputBuffer(
            decoder,
            ENCODED_DATA,
            /* supplementalData= */ buildNativeOrderByteArray(DISCARD_PADDING_NANOS));
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    int limitBytes = output.data.limit();

    assertThat(exception).isNull();
    assertThat(limitBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(DISCARD_PADDING_NANOS));
  }

  @Test
  public void decode_withNonZeroInputBufferPosition_decodesSlicedData()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS));
    DecoderInputBuffer input = decoder.createInputBuffer();
    int prefixBytes = 3;
    input.ensureSpaceForWrite(prefixBytes + ENCODED_DATA.length);
    input.data.put(new byte[prefixBytes]);
    input.data.put(ENCODED_DATA);
    input.data.position(prefixBytes).limit(prefixBytes + ENCODED_DATA.length);
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ false);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_withPreSkipAndPaddingInSupplementalData_removesBoth()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS));
    DecoderInputBuffer input =
        createInputBuffer(
            decoder,
            ENCODED_DATA,
            /* supplementalData= */ buildNativeOrderByteArray(DISCARD_PADDING_NANOS));
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    assertThat(decoder.decode(input, output, /* reset= */ false)).isNull();

    assertThat(output.data.position()).isEqualTo(nanosecondsToBytes(PRE_SKIP_NANOS));
    assertThat(output.data.limit())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(DISCARD_PADDING_NANOS));
    assertThat(output.data.remaining())
        .isEqualTo(
            DECODED_DATA_SIZE
                - nanosecondsToBytes(PRE_SKIP_NANOS)
                - nanosecondsToBytes(DISCARD_PADDING_NANOS));
  }

  @Test
  public void decode_withPreSkipAndPaddingExceedingRemainingOutput_skipsOutputBuffer()
      throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS));
    DecoderInputBuffer input =
        createInputBuffer(
            decoder,
            ENCODED_DATA,
            /* supplementalData= */ buildNativeOrderByteArray(
                sampleCountToNanoseconds(DECODED_SAMPLE_COUNT)));
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    assertThat(decoder.decode(input, output, /* reset= */ false)).isNull();

    assertThat(output.shouldBeSkipped).isTrue();
    assertThat(output.data.remaining()).isEqualTo(0);
  }

  // b/528791354
  @Test
  public void decode_concurrentDecoders_sizesOutputBufferPerInstance() throws OpusDecoderException {
    OpusDecoder decoderStereo = createDecoder(createInitializationData(/* preSkipNanos= */ 0));
    byte[] headerMono = HEADER.clone();
    headerMono[9] = 1;
    OpusDecoder unusedMonoDecoder =
        createDecoder(
            ImmutableList.of(headerMono, CUSTOM_PRE_SKIP_BYTES, CUSTOM_SEEK_PRE_ROLL_BYTES));
    DecoderInputBuffer input =
        createInputBuffer(decoderStereo, ENCODED_DATA, /* supplementalData= */ null);
    SimpleDecoderOutputBuffer output = decoderStereo.createOutputBuffer();

    assertThat(decoderStereo.decode(input, output, false)).isNull();
    assertThat(output.data.capacity()).isEqualTo(960 * 6 * 2 * 2);
  }

  @Test
  public void decode_invalidInputData_returnsDecoderException() throws OpusDecoderException {
    OpusDecoder decoder = createDecoder(createInitializationData(/* preSkipNanos= */ 0));
    // TOC byte 0x03 indicates code 3 (arbitrary frame count), which requires a second byte.
    DecoderInputBuffer input =
        createInputBuffer(decoder, new byte[] {0x03}, /* supplementalData= */ null);
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();

    OpusDecoderException exception = decoder.decode(input, output, false);

    assertThat(exception).isNotNull();
    assertThat(exception).hasMessageThat().contains("Decode error:");
  }

  private static long sampleCountToNanoseconds(long sampleCount) {
    return (sampleCount * C.NANOS_PER_SECOND) / OpusDecoder.SAMPLE_RATE;
  }

  private static long nanosecondsToSampleCount(long nanoseconds) {
    return (nanoseconds * OpusDecoder.SAMPLE_RATE) / C.NANOS_PER_SECOND;
  }

  private static long nanosecondsToBytes(long nanoseconds) {
    return nanosecondsToSampleCount(nanoseconds) * 4;
  }

  private static byte[] buildNativeOrderByteArray(long value) {
    return ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).array();
  }

  private static ImmutableList<byte[]> createInitializationData(long preSkipNanos) {
    byte[] preSkip = buildNativeOrderByteArray(preSkipNanos);
    return ImmutableList.of(HEADER, preSkip, CUSTOM_SEEK_PRE_ROLL_BYTES);
  }

  // The cast to ByteBuffer is required for Java 8 compatibility. See
  // https://issues.apache.org/jira/browse/MRESOLVER-85
  @SuppressWarnings("UnnecessaryCast")
  private static ByteBuffer createSupplementalData(long value) {
    return (ByteBuffer)
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).rewind();
  }

  private static DecoderInputBuffer createInputBuffer(
      OpusDecoder decoder, byte[] data, byte @Nullable [] supplementalData) {
    DecoderInputBuffer input = decoder.createInputBuffer();
    input.ensureSpaceForWrite(data.length);
    input.data.put(data);
    input.data.position(0).limit(data.length);
    if (supplementalData != null) {
      input.resetSupplementalData(supplementalData.length);
      input.supplementalData.put(supplementalData).rewind();
      input.addFlag(C.BUFFER_FLAG_HAS_SUPPLEMENTAL_DATA);
    }
    return input;
  }

  private OpusDecoder createDecoder(List<byte[]> initializationData) throws OpusDecoderException {
    OpusDecoder decoder =
        new OpusDecoder(
            /* numInputBuffers= */ 0,
            /* numOutputBuffers= */ 0,
            /* initialInputBufferSize= */ 0,
            initializationData,
            /* cryptoConfig= */ null,
            /* outputFloat= */ false);
    decodersToRelease.add(decoder);
    return decoder;
  }

  private OpusDecoder createDecoder(
      List<byte[]> initializationData, boolean useFirstSampleFlagForPreSkip)
      throws OpusDecoderException {
    OpusDecoder decoder =
        new OpusDecoder(
            /* numInputBuffers= */ 0,
            /* numOutputBuffers= */ 0,
            /* initialInputBufferSize= */ 0,
            initializationData,
            /* cryptoConfig= */ null,
            /* outputFloat= */ false,
            useFirstSampleFlagForPreSkip);
    decodersToRelease.add(decoder);
    return decoder;
  }
}
