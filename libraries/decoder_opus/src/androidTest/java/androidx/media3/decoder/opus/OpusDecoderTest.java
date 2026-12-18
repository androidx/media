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
  public void decode_withFirstSampleFlagAfterStreamOffset_removesSeekPreRoll()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long inputTimeUs = streamOffsetUs + 5_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ false);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = inputTimeUs;
    input.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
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
  public void decode_withResetAndFirstSampleFlagAfterStreamOffset_removesSeekPreRoll()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long inputTimeUs = streamOffsetUs + 5_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ false);
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = inputTimeUs;
    input.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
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
  public void decode_withResetAndSetStreamOffsetWithoutFirstSampleAtOffset_removesPreSkip()
      throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ false);
    // Same-stream seek back to the start does not set BUFFER_FLAG_FIRST_SAMPLE.
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = streamOffsetUs;
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = input.timeUs;

    @Nullable OpusDecoderException exception = decoder.decode(input, output, /* reset= */ true);
    int remainingBytes = output.data.remaining();

    assertThat(exception).isNull();
    assertThat(remainingBytes).isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_queuedOffset_appliesOnlyOnNextFirstSample() throws OpusDecoderException {
    long multiPacketPreSkipSamples = 1200; // 960 samples in packet 1 + 240 samples in packet 2.
    long seekPreRollSamples = 200;
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(
                HEADER,
                buildNativeOrderByteArray(sampleCountToNanoseconds(multiPacketPreSkipSamples)),
                buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples))),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);

    SimpleDecoderOutputBuffer firstStreamFirstOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);
    // Queue stream 2's offset while stream 1 still has pre-skip left to trim.
    decoder.queueOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer firstStreamTrailingOutput =
        decodeBuffer(decoder, firstStreamOffsetUs + 20_000L, /* isFirstSample= */ false);
    SimpleDecoderOutputBuffer secondStreamFirstOutput =
        decodeBuffer(decoder, secondStreamOffsetUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer secondStreamTrailingOutput =
        decodeBuffer(decoder, secondStreamOffsetUs + 20_000L, /* isFirstSample= */ false);

    assertThat(firstStreamFirstOutput.shouldBeSkipped).isTrue();
    // The rest of stream 1's pre-skip is trimmed against stream 1's offset, so the timestamp isn't
    // advanced as it would be if stream 2's offset were already applied.
    assertThat(firstStreamTrailingOutput.shouldBeSkipped).isFalse();
    assertThat(firstStreamTrailingOutput.timeUs).isEqualTo(firstStreamOffsetUs + 20_000L);
    assertThat(firstStreamTrailingOutput.data.remaining())
        .isEqualTo((DECODED_SAMPLE_COUNT - 240) * 4);
    // Stream 2's first sample consumes the queued offset and trims the full pre-skip again rather
    // than the seek pre-roll.
    assertThat(secondStreamFirstOutput.shouldBeSkipped).isTrue();
    assertThat(secondStreamTrailingOutput.shouldBeSkipped).isFalse();
    assertThat(secondStreamTrailingOutput.timeUs).isEqualTo(secondStreamOffsetUs + 20_000L);
    assertThat(secondStreamTrailingOutput.data.remaining())
        .isEqualTo((DECODED_SAMPLE_COUNT - 240) * 4);
  }

  @Test
  public void decode_replacedQueuedOffset_usesLatestOnNext() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long emptyStreamOffsetUs = 1_000_010_000_000L;
    long thirdStreamOffsetUs = 1_000_020_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer firstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);

    // Stream 2 transitioned without producing any buffers before stream 3 arrived.
    decoder.queueOutputStreamOffsetUs(emptyStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.replaceLastQueuedOutputStreamOffsetUs(
        thirdStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer thirdStreamOutput =
        decodeBuffer(decoder, thirdStreamOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    assertThat(thirdStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_replacedOffsetWithTwoQueued_replacesOnlyLast() throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    long emptyStreamOffsetUs = 1_000_020_000_000L;
    long thirdStreamOffsetUs = 1_000_030_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer firstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);

    decoder.queueOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.queueOutputStreamOffsetUs(emptyStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.replaceLastQueuedOutputStreamOffsetUs(
        thirdStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer secondStreamOutput =
        decodeBuffer(decoder, secondStreamOffsetUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer thirdStreamOutput =
        decodeBuffer(decoder, thirdStreamOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    // Stream 2 uses its own offset, so its timestamp isn't advanced past the trimmed pre-skip as it
    // would be against a later offset.
    assertThat(secondStreamOutput.timeUs).isEqualTo(secondStreamOffsetUs);
    assertThat(secondStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    assertThat(thirdStreamOutput.timeUs).isEqualTo(thirdStreamOffsetUs);
    assertThat(thirdStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_offsetQueuedBeforeFirst_appliesOnNextStream() throws OpusDecoderException {
    long multiPacketPreSkipSamples = 1200; // 960 samples in packet 1 + 240 samples in packet 2.
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(sampleCountToNanoseconds(multiPacketPreSkipSamples)),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    // Stream 2's offset is queued before the decoder decoded stream 1's first buffer.
    decoder.queueOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ false);

    SimpleDecoderOutputBuffer firstStreamFirstOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer firstStreamTrailingOutput =
        decodeBuffer(decoder, firstStreamOffsetUs + 20_000L, /* isFirstSample= */ false);
    SimpleDecoderOutputBuffer secondStreamFirstOutput =
        decodeBuffer(decoder, secondStreamOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamFirstOutput.shouldBeSkipped).isTrue();
    // The rest of stream 1's pre-skip is trimmed against stream 1's offset, so the timestamp isn't
    // advanced as it would be if stream 2's offset were already applied.
    assertThat(firstStreamTrailingOutput.timeUs).isEqualTo(firstStreamOffsetUs + 20_000L);
    assertThat(firstStreamTrailingOutput.data.remaining())
        .isEqualTo((DECODED_SAMPLE_COUNT - 240) * 4);
    assertThat(secondStreamFirstOutput.shouldBeSkipped).isTrue();
  }

  @Test
  public void decode_resetWithQueuedOffset_keepsQueuedOffset() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer firstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);
    decoder.queueOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ false);

    SimpleDecoderOutputBuffer resetOutput =
        decodeBuffer(
            decoder, firstStreamOffsetUs + 20_000L, /* isFirstSample= */ true, /* reset= */ true);
    SimpleDecoderOutputBuffer secondStreamOutput =
        decodeBuffer(decoder, secondStreamOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    // The reset buffer is after stream 1's offset, so the seek pre-roll is trimmed. Against stream
    // 2's offset, the pre-skip would be trimmed instead.
    assertThat(resetOutput.data.remaining()).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
    assertThat(secondStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_staleBufferAfterResetOffset_keepsQueuedOffset() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    long thirdStreamOffsetUs = 1_000_020_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer unusedFirstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);
    decoder.queueOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ false);
    // A seek within stream 1 flushes the decoder while stream 2's first buffer is still decoding.
    // After the seek, stream 3's offset is queued before that stale buffer finishes decoding.
    decoder.resetOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.queueOutputStreamOffsetUs(thirdStreamOffsetUs, /* isAtStreamStart= */ false);

    SimpleDecoderOutputBuffer unusedStaleOutput =
        decodeBuffer(decoder, secondStreamOffsetUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer seekOutput =
        decodeBuffer(
            decoder, firstStreamOffsetUs + 500_000L, /* isFirstSample= */ false, /* reset= */ true);
    SimpleDecoderOutputBuffer thirdStreamOutput =
        decodeBuffer(decoder, thirdStreamOffsetUs, /* isFirstSample= */ true);

    // The stale buffer didn't consume stream 3's offset, so the mid-stream seek trims the seek
    // pre-roll and stream 3 still trims the pre-skip.
    assertThat(seekOutput.data.remaining()).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
    assertThat(thirdStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_firstSamplePositiveAtStart_removesPreSkip() throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    // Stream 2 is read from its start, and its first packet starts 10 ms after its offset.
    long firstPacketTimeOffsetUs = 10_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.queueOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ true);

    SimpleDecoderOutputBuffer firstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer secondStreamOutput =
        decodeBuffer(
            decoder, secondStreamOffsetUs + firstPacketTimeOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    assertThat(secondStreamOutput.timeUs).isEqualTo(secondStreamOffsetUs + firstPacketTimeOffsetUs);
    assertThat(secondStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_resetToStartPositiveTime_removesPreSkip() throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long firstPacketTimeUs = streamOffsetUs + 10_000L;
    // The stream starts mid-stream, at its first packet.
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer unusedFirstOutput =
        decodeBuffer(decoder, firstPacketTimeUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer unusedSecondOutput =
        decodeBuffer(decoder, firstPacketTimeUs + 20_000L, /* isFirstSample= */ false);

    // Seek back to the start of the stream.
    decoder.resetOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ true);
    SimpleDecoderOutputBuffer output =
        decodeBuffer(decoder, firstPacketTimeUs, /* isFirstSample= */ false, /* reset= */ true);

    assertThat(output.timeUs).isEqualTo(firstPacketTimeUs);
    assertThat(output.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_firstSampleAfterOffsetLegacy_removesPreSkip() throws OpusDecoderException {
    // Without perStreamPreSkip (as in LibopusCodecAdapter), BUFFER_FLAG_FIRST_SAMPLE
    // is only set at the start of a stream, even if the packet is after the stream offset.
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long firstPacketTimeUs = streamOffsetUs + 10_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs);

    SimpleDecoderOutputBuffer output =
        decodeBuffer(decoder, firstPacketTimeUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer unusedSecondOutput =
        decodeBuffer(decoder, firstPacketTimeUs + 20_000L, /* isFirstSample= */ false);
    SimpleDecoderOutputBuffer resetOutput =
        decodeBuffer(decoder, firstPacketTimeUs, /* isFirstSample= */ true, /* reset= */ true);

    assertThat(output.timeUs).isEqualTo(firstPacketTimeUs);
    assertThat(output.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    assertThat(resetOutput.timeUs).isEqualTo(firstPacketTimeUs);
    assertThat(resetOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_initialAtStreamStartPositiveTime_removesPreSkip() throws OpusDecoderException {
    // A decoder recreated after a reset to the start of a stream whose first packet starts 10 ms
    // after the stream offset.
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long firstPacketTimeUs = streamOffsetUs + 10_000L;
    decoder.setOutputStartTimeUs(streamOffsetUs);
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ true);

    SimpleDecoderOutputBuffer output =
        decodeBuffer(decoder, firstPacketTimeUs, /* isFirstSample= */ false);

    assertThat(output.timeUs).isEqualTo(firstPacketTimeUs);
    assertThat(output.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_initialBeforeOutputStartAtOffset_removesPreSkip() throws OpusDecoderException {
    // A decoder recreated after a reset to 3 ms into a stream whose first packet is at the stream
    // offset minus the pre-skip (an MP4 edit list).
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long firstPacketTimeUs = streamOffsetUs - 6_500L;
    decoder.setOutputStartTimeUs(streamOffsetUs + 3_000L);
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ false);

    SimpleDecoderOutputBuffer output =
        decodeBuffer(decoder, firstPacketTimeUs, /* isFirstSample= */ false);

    // The pre-skip rather than the (longer) seek pre-roll is trimmed, advancing the timestamp to
    // the stream offset.
    assertThat(output.timeUs).isEqualTo(streamOffsetUs);
    assertThat(output.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_firstSampleWithUnsetOffset_removesPreSkip() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);

    SimpleDecoderOutputBuffer output =
        decodeBuffer(decoder, /* timeUs= */ 1_000_000_000_000L, /* isFirstSample= */ true);

    assertThat(output.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_replacedOffsetWithoutQueued_appliesOnNextStream() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer firstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);

    decoder.replaceLastQueuedOutputStreamOffsetUs(
        secondStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer secondStreamOutput =
        decodeBuffer(decoder, secondStreamOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    // Pre-skip rather than seek pre-roll, so the replaced offset was queued for the next stream.
    assertThat(secondStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_consecutiveEmptyStreams_usesLastReplacedOffset() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    long thirdStreamOffsetUs = 1_000_020_000_000L;
    long fourthStreamOffsetUs = 1_000_030_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer firstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);

    // Streams 2 and 3 transitioned without producing any buffers before stream 4 arrived.
    decoder.queueOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.replaceLastQueuedOutputStreamOffsetUs(
        thirdStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.replaceLastQueuedOutputStreamOffsetUs(
        fourthStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer fourthStreamOutput =
        decodeBuffer(decoder, fourthStreamOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    assertThat(fourthStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_setOffsetAfterQueuedOffset_discardsQueuedOffset() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long staleStreamOffsetUs = 1_000_010_000_000L;
    long newStreamOffsetUs = 1_000_020_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer firstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);

    decoder.queueOutputStreamOffsetUs(staleStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.setOutputStreamOffsetUs(newStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer newStreamOutput =
        decodeBuffer(decoder, newStreamOffsetUs, /* isFirstSample= */ true);

    assertThat(firstStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
    // With the stale offset still queued, this sample would be after the stream offset and only
    // the seek pre-roll would be trimmed.
    assertThat(newStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void decode_multiPacketPreSkip_propagatesFirstSample() throws OpusDecoderException {
    long multiPacketPreSkipSamples = 1200; // 960 samples in packet 1 + 240 samples in packet 2.
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(sampleCountToNanoseconds(multiPacketPreSkipSamples)),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ true);

    SimpleDecoderOutputBuffer firstOutput =
        decodeBuffer(decoder, streamOffsetUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer secondOutput =
        decodeBuffer(decoder, streamOffsetUs + 20_000L, /* isFirstSample= */ false);
    SimpleDecoderOutputBuffer thirdOutput =
        decodeBuffer(decoder, streamOffsetUs + 40_000L, /* isFirstSample= */ false);

    assertThat(firstOutput.shouldBeSkipped).isTrue();
    assertThat(secondOutput.shouldBeSkipped).isFalse();
    assertThat(secondOutput.isFirstSample()).isTrue();
    assertThat(thirdOutput.shouldBeSkipped).isFalse();
    assertThat(thirdOutput.isFirstSample()).isFalse();
  }

  @Test
  public void decode_skippedByOutputStartTime_propagatesFirstSample() throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    decoder.setOutputStartTimeUs(streamOffsetUs + 10_000L);
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ true);

    // First packet is below outputStartTimeUs (not skipped by skipSamples), so it is skipped by
    // SimpleDecoder and BUFFER_FLAG_FIRST_SAMPLE must propagate to the second packet.
    SimpleDecoderOutputBuffer firstOutput =
        decodeBuffer(decoder, streamOffsetUs, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer secondOutput =
        decodeBuffer(decoder, streamOffsetUs + 20_000L, /* isFirstSample= */ false);

    assertThat(firstOutput.timeUs).isEqualTo(streamOffsetUs);
    assertThat(secondOutput.shouldBeSkipped).isFalse();
    assertThat(secondOutput.isFirstSample()).isTrue();
  }

  @Test
  public void decode_skippedByDiscardPadding_propagatesFirstSample() throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ true);
    DecoderInputBuffer firstInput =
        createInputBuffer(
            decoder,
            ENCODED_DATA,
            /* supplementalData= */ buildNativeOrderByteArray(
                sampleCountToNanoseconds(DECODED_SAMPLE_COUNT)));
    firstInput.timeUs = streamOffsetUs;
    firstInput.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    SimpleDecoderOutputBuffer firstOutput = decoder.createOutputBuffer();
    firstOutput.timeUs = firstInput.timeUs;

    @Nullable OpusDecoderException firstException =
        decoder.decode(firstInput, firstOutput, /* reset= */ false);
    SimpleDecoderOutputBuffer secondOutput =
        decodeBuffer(decoder, streamOffsetUs + 20_000L, /* isFirstSample= */ false);

    assertThat(firstException).isNull();
    assertThat(firstOutput.shouldBeSkipped).isTrue();
    assertThat(secondOutput.shouldBeSkipped).isFalse();
    assertThat(secondOutput.isFirstSample()).isTrue();
  }

  @Test
  public void decode_resetAfterSkippedFirstSample_clearsPendingFlag() throws OpusDecoderException {
    long multiPacketPreSkipSamples = 1200;
    long seekPreRollSamples = 200;
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(
                HEADER,
                buildNativeOrderByteArray(sampleCountToNanoseconds(multiPacketPreSkipSamples)),
                buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples))),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ true);

    SimpleDecoderOutputBuffer skippedFirstOutput =
        decodeBuffer(decoder, streamOffsetUs, /* isFirstSample= */ true);
    decoder.resetOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer postResetOutput =
        decodeBuffer(
            decoder, streamOffsetUs + 100_000L, /* isFirstSample= */ false, /* reset= */ true);

    assertThat(skippedFirstOutput.shouldBeSkipped).isTrue();
    assertThat(postResetOutput.shouldBeSkipped).isFalse();
    assertThat(postResetOutput.isFirstSample()).isFalse();
  }

  @Test
  public void decode_initialAfterStreamOffset_removesSeekPreRoll() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    long seekPreRollDurationUs =
        Util.sampleCountToDurationUs(seekPreRollSamples, OpusDecoder.SAMPLE_RATE);
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long streamOffsetUs = 1_000_000_000_000L;
    long inputTimeUs = streamOffsetUs + 50_000L;
    decoder.setOutputStartTimeUs(streamOffsetUs);
    decoder.setOutputStreamOffsetUs(streamOffsetUs, /* isAtStreamStart= */ false);

    SimpleDecoderOutputBuffer output =
        decodeBuffer(decoder, inputTimeUs, /* isFirstSample= */ false);

    assertThat(output.timeUs).isEqualTo(inputTimeUs + seekPreRollDurationUs);
    assertThat(output.data.remaining()).isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
  }

  @Test
  public void decode_setOffsetAfterReset_preservesAwaitingReset() throws OpusDecoderException {
    long seekPreRollSamples = 200;
    byte[] seekPreRollBytes =
        buildNativeOrderByteArray(sampleCountToNanoseconds(seekPreRollSamples));
    OpusDecoder decoder =
        createDecoder(
            ImmutableList.of(HEADER, buildNativeOrderByteArray(PRE_SKIP_NANOS), seekPreRollBytes),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);
    long firstStreamOffsetUs = 1_000_000_000_000L;
    long secondStreamOffsetUs = 1_000_010_000_000L;
    long thirdStreamOffsetUs = 1_000_020_000_000L;
    decoder.setOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    SimpleDecoderOutputBuffer unusedFirstStreamOutput =
        decodeBuffer(decoder, firstStreamOffsetUs, /* isFirstSample= */ true);

    // Flush the decoder, then update the current offset (e.g. an empty stream change before any
    // post-flush sample is decoded) and queue a subsequent stream offset before a stale pre-flush
    // buffer finishes decoding.
    decoder.resetOutputStreamOffsetUs(firstStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.setOutputStreamOffsetUs(secondStreamOffsetUs, /* isAtStreamStart= */ false);
    decoder.queueOutputStreamOffsetUs(thirdStreamOffsetUs, /* isAtStreamStart= */ false);

    SimpleDecoderOutputBuffer unusedStaleOutput =
        decodeBuffer(decoder, firstStreamOffsetUs + 20_000L, /* isFirstSample= */ true);
    SimpleDecoderOutputBuffer postResetOutput =
        decodeBuffer(
            decoder,
            secondStreamOffsetUs + 500_000L,
            /* isFirstSample= */ false,
            /* reset= */ true);
    SimpleDecoderOutputBuffer thirdStreamOutput =
        decodeBuffer(decoder, thirdStreamOffsetUs, /* isFirstSample= */ true);

    // The stale pre-flush buffer must not consume stream 3's offset, so the post-reset mid-stream
    // sample is compared against stream 2's offset (trimming seek pre-roll) and stream 3 still
    // trims pre-skip.
    assertThat(postResetOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - seekPreRollSamples * 4);
    assertThat(thirdStreamOutput.data.remaining())
        .isEqualTo(DECODED_DATA_SIZE - nanosecondsToBytes(PRE_SKIP_NANOS));
  }

  @Test
  public void setOutputStreamOffsetUs_perStreamPreSkip_throws() throws OpusDecoderException {
    OpusDecoder decoder =
        createDecoder(
            createInitializationData(/* preSkipNanos= */ PRE_SKIP_NANOS),
            /* useFirstSampleFlagForPreSkip= */ true,
            /* perStreamPreSkip= */ true);

    assertThrows(
        IllegalStateException.class, () -> decoder.setOutputStreamOffsetUs(1_000_000_000_000L));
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

  /** Decodes a single {@link #ENCODED_DATA} input buffer without a reset. */
  private static SimpleDecoderOutputBuffer decodeBuffer(
      OpusDecoder decoder, long timeUs, boolean isFirstSample) throws OpusDecoderException {
    return decodeBuffer(decoder, timeUs, isFirstSample, /* reset= */ false);
  }

  /** Decodes a single {@link #ENCODED_DATA} input buffer. */
  private static SimpleDecoderOutputBuffer decodeBuffer(
      OpusDecoder decoder, long timeUs, boolean isFirstSample, boolean reset)
      throws OpusDecoderException {
    DecoderInputBuffer input =
        createInputBuffer(decoder, ENCODED_DATA, /* supplementalData= */ null);
    input.timeUs = timeUs;
    if (isFirstSample) {
      input.addFlag(C.BUFFER_FLAG_FIRST_SAMPLE);
    }
    SimpleDecoderOutputBuffer output = decoder.createOutputBuffer();
    output.timeUs = timeUs;
    @Nullable OpusDecoderException exception = decoder.decode(input, output, reset);
    if (exception != null) {
      throw exception;
    }
    return output;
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

  private OpusDecoder createDecoder(
      List<byte[]> initializationData,
      boolean useFirstSampleFlagForPreSkip,
      boolean perStreamPreSkip)
      throws OpusDecoderException {
    OpusDecoder decoder =
        new OpusDecoder(
            /* numInputBuffers= */ 0,
            /* numOutputBuffers= */ 0,
            /* initialInputBufferSize= */ 0,
            initializationData,
            /* cryptoConfig= */ null,
            /* outputFloat= */ false,
            useFirstSampleFlagForPreSkip,
            perStreamPreSkip);
    decodersToRelease.add(decoder);
    return decoder;
  }
}
