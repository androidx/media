/*
 * Copyright (C) 2019 The Android Open Source Project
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
package androidx.media3.exoplayer.metadata;

import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.END_OF_STREAM_ITEM;
import static androidx.media3.test.utils.FakeSampleStream.FakeSampleStreamItem.sample;
import static androidx.media3.test.utils.robolectric.TestPlayerRunHelper.advance;
import static com.google.common.truth.Truth.assertThat;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.os.Looper;
import androidx.media3.common.AdPlaybackState;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.HandlerWrapper;
import androidx.media3.datasource.TransferListener;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.FormatHolder;
import androidx.media3.exoplayer.NoSampleRenderer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.RendererConfiguration;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.DrmSessionEventListener;
import androidx.media3.exoplayer.drm.DrmSessionManager;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MediaSourceEventListener;
import androidx.media3.exoplayer.source.SampleStream;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.DefaultAllocator;
import androidx.media3.extractor.metadata.emsg.EventMessage;
import androidx.media3.extractor.metadata.emsg.EventMessageEncoder;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import androidx.media3.extractor.metadata.scte35.TimeSignalCommand;
import androidx.media3.test.utils.FakeClock;
import androidx.media3.test.utils.FakeMediaPeriod;
import androidx.media3.test.utils.FakeMediaSource;
import androidx.media3.test.utils.FakeSampleStream;
import androidx.media3.test.utils.FakeTimeline;
import androidx.media3.test.utils.Id3TestUtil;
import androidx.media3.test.utils.Media3FlagsRule;
import androidx.media3.test.utils.TestExoPlayerBuilder;
import androidx.media3.test.utils.TestUtil;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Range;
import com.google.common.primitives.Bytes;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Tests for {@link MetadataRenderer}. */
@RunWith(AndroidJUnit4.class)
public class MetadataRendererTest {

  @Rule public final Media3FlagsRule flagsRule = new Media3FlagsRule(this);

  private static final byte[] SCTE35_TIME_SIGNAL_BYTES =
      Bytes.concat(
          TestUtil.createByteArray(
              0, // table_id.
              0x80, // section_syntax_indicator, private_indicator, reserved, section_length(4).
              0x14, // section_length(8).
              0x00, // protocol_version.
              0x00), // encrypted_packet, encryption_algorithm, pts_adjustment(1).
          TestUtil.createByteArray(0x00, 0x00, 0x00, 0x00), // pts_adjustment(32).
          TestUtil.createByteArray(
              0x00, // cw_index.
              0x00, // tier(8).
              0x00, // tier(4), splice_command_length(4).
              0x05, // splice_command_length(8).
              0x06, // splice_command_type = time_signal.
              // Start of splice_time().
              0x80), // time_specified_flag, reserved, pts_time(1).
          TestUtil.createByteArray(
              0x52, 0x03, 0x02, 0x8f), // pts_time(32). PTS for a second after playback position.
          TestUtil.createByteArray(
              0x00, 0x00, 0x00, 0x00)); // CRC_32 (ignored, check happens at extraction).

  private static final Format EMSG_FORMAT =
      new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_EMSG).build();

  private static final Renderer.WakeupListener NO_OP_WAKEUP_LISTENER =
      new Renderer.WakeupListener() {
        @Override
        public void onSleep() {}

        @Override
        public void onWakeup() {}
      };

  private final EventMessageEncoder eventMessageEncoder = new EventMessageEncoder();

  @Test
  public void decodeMetadata() throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));

    List<Metadata> metadata = runRenderer(eventMessageEncoder.encode(emsg));

    assertThat(metadata).hasSize(1);
    assertThat(metadata.get(0).length()).isEqualTo(1);
    assertThat(metadata.get(0).get(0)).isEqualTo(emsg);
  }

  @Test
  public void decodeMetadata_handlesId3WrappedInEmsg() throws Exception {
    EventMessage emsg =
        new EventMessage(
            EventMessage.ID3_SCHEME_ID_AOM,
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            encodeTxxxId3Frame("Test description", "Test value"));

    List<Metadata> metadata = runRenderer(eventMessageEncoder.encode(emsg));

    assertThat(metadata).hasSize(1);
    assertThat(metadata.get(0).length()).isEqualTo(1);
    TextInformationFrame expectedId3Frame =
        new TextInformationFrame("TXXX", "Test description", ImmutableList.of("Test value"));
    assertThat(metadata.get(0).get(0)).isEqualTo(expectedId3Frame);
  }

  @Test
  public void decodeMetadata_handlesScte35WrappedInEmsg() throws Exception {

    EventMessage emsg =
        new EventMessage(
            EventMessage.SCTE35_SCHEME_ID,
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            SCTE35_TIME_SIGNAL_BYTES);

    List<Metadata> metadata = runRenderer(eventMessageEncoder.encode(emsg));

    assertThat(metadata).hasSize(1);
    assertThat(metadata.get(0).length()).isEqualTo(1);
    assertThat(metadata.get(0).get(0)).isInstanceOf(TimeSignalCommand.class);
  }

  @Test
  public void decodeMetadata_skipsMalformedWrappedMetadata() throws Exception {
    EventMessage emsg =
        new EventMessage(
            EventMessage.ID3_SCHEME_ID_AOM,
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Not a real ID3 tag".getBytes(ISO_8859_1));

    List<Metadata> metadata = runRenderer(eventMessageEncoder.encode(emsg));

    assertThat(metadata).isEmpty();
  }

  @Test
  public void renderMetadata_withTimelyOutput() throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    byte[] encodedEmsg = eventMessageEncoder.encode(emsg);
    List<Metadata> metadata = new ArrayList<>();
    MetadataRenderer renderer =
        new MetadataRenderer(/* output= */ metadata::add, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                sample(/* timeUs= */ 1_000_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 0L,
        new MediaSource.MediaPeriodId(new Object()));

    // Call render() twice, the first call is to read the format and the second call will read the
    // metadata.
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    renderer.render(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);

    assertThat(metadata).hasSize(1);
    assertThat(metadata.get(0).presentationTimeUs).isEqualTo(100_000);
  }

  @Test
  public void renderMetadata_withEarlyOutput() throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    byte[] encodedEmsg = eventMessageEncoder.encode(emsg);
    List<Metadata> metadata = new ArrayList<>();
    MetadataRenderer renderer =
        new MetadataRenderer(
            /* output= */ metadata::add,
            /* outputLooper= */ null,
            MetadataDecoderFactory.DEFAULT,
            /* outputMetadataEarly= */ true);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                sample(/* timeUs= */ 1_000_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 0L,
        new MediaSource.MediaPeriodId(new Object()));

    // Call render() twice, the first call is to read the format and the second call will read the
    // metadata.
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    renderer.render(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);

    // The renderer outputs metadata early.
    assertThat(metadata).hasSize(2);
    assertThat(metadata.get(0).presentationTimeUs).isEqualTo(100_000);
    assertThat(metadata.get(1).presentationTimeUs).isEqualTo(1_000_000);
  }

  @Test
  public void replaceStream_withIncreasingOffsetUs_updatesPendingMetadataPresentationTime()
      throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    byte[] encodedEmsg = eventMessageEncoder.encode(emsg);
    List<Metadata> metadataOutput = new ArrayList<>();
    MetadataRenderer renderer =
        new MetadataRenderer(
            /* output= */ metadataOutput::add,
            /* outputLooper= */ null,
            MetadataDecoderFactory.DEFAULT,
            /* outputMetadataEarly= */ false);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                sample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId = new MediaSource.MediaPeriodId(new Object());
    // Start of the first reading period.
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 0L,
        mediaPeriodId);
    // Read the format
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    // Read and render the first metadata. The second metadata is immediately read as pending.
    // The offset is added to timeUs of the samples when reading (100_000 and 200_000).
    renderer.render(/* positionUs= */ 99_999, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).isEmpty();
    renderer.render(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).hasSize(1);

    // Start of the 2nd reading period. Replace the stream with a different offset. This adjusts the
    // presentation time of the pending metadata.
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 100_000L,
        mediaPeriodId);
    renderer.render(/* positionUs= */ 199_999, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).hasSize(1);

    // Output second metadata.
    renderer.render(/* positionUs= */ 200_000, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).hasSize(2);
    assertThat(metadataOutput.get(0).presentationTimeUs).isEqualTo(100_000);
    assertThat(metadataOutput.get(1).presentationTimeUs).isEqualTo(100_000);
  }

  @Test
  public void replaceStream_withDecreasingOffsetUs_updatesPendingMetadataPresentationTime()
      throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    byte[] encodedEmsg = eventMessageEncoder.encode(emsg);
    List<Metadata> metadataOutput = new ArrayList<>();
    MetadataRenderer renderer =
        new MetadataRenderer(
            /* output= */ metadataOutput::add,
            /* outputLooper= */ null,
            MetadataDecoderFactory.DEFAULT,
            /* outputMetadataEarly= */ false);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                sample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId = new MediaSource.MediaPeriodId(new Object());
    // Start of the first reading period.
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 100_000L,
        mediaPeriodId);
    // Read the format
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    // Read and render the first metadata. The second metadata is immediately read as pending.
    // The offset of 0 is added to timeUs of the samples when reading (100_000 and 200_000).
    renderer.render(/* positionUs= */ 199_999, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).isEmpty();
    renderer.render(/* positionUs= */ 200_000, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).hasSize(1);

    // Start of the 2nd reading period. Replace the stream with a different offset and adjust the
    // presentation time of the pending metadata.
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 0L,
        mediaPeriodId);
    renderer.render(/* positionUs= */ 299_999, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).hasSize(1);

    // Output second metadata.
    renderer.render(/* positionUs= */ 300_000, /* elapsedRealtimeUs= */ 0);
    assertThat(metadataOutput).hasSize(2);
    assertThat(metadataOutput.get(0).presentationTimeUs).isEqualTo(100_000);
    assertThat(metadataOutput.get(1).presentationTimeUs).isEqualTo(300_000);
  }

  @Test
  public void renderMetadata_doesNotReadAheadTooFar() throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    byte[] encodedEmsg = eventMessageEncoder.encode(emsg);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                sample(/* timeUs= */ 450_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                FakeSampleStream.FakeSampleStreamItem.format(
                    EMSG_FORMAT.buildUpon().setId("2").build()),
                sample(/* timeUs= */ 2_000_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 123_000_000,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();

    // Render a few times to render as many samples as possible.
    for (int i = 0; i < 5; i++) {
      renderer.render(/* positionUs= */ 123_500_000, /* elapsedRealtimeUs= */ 0);
    }

    // Verify that the last sample (at 2_000_000) is NOT yet read.
    assertThat(renderer.getReadingPositionUs()).isEqualTo(123_450_000);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int result = fakeSampleStream.readData(new FormatHolder(), buffer, /* readFlags= */ 0);
    assertThat(result).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.timeUs).isEqualTo(2_000_000);
  }

  @Test
  public void renderMetadata_doesNotReadEndOfStreamTooEarly() throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    byte[] encodedEmsg = eventMessageEncoder.encode(emsg);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    Timeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(5_000_000)
                .setWindowPositionInFirstPeriodUs(0)
                .build());
    renderer.setTimeline(timeline);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 123_000_000,
        new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)));
    renderer.setCurrentStreamFinal();
    renderer.start();

    // Render a few times to render as many samples as possible.
    for (int i = 0; i < 5; i++) {
      renderer.render(/* positionUs= */ 123_500_000, /* elapsedRealtimeUs= */ 0);
    }

    // EOS shouldn't be read yet.
    assertThat(renderer.getReadingPositionUs()).isEqualTo(123_100_000);
    DecoderInputBuffer buffer =
        new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL);
    int result = fakeSampleStream.readData(new FormatHolder(), buffer, /* readFlags= */ 0);
    assertThat(result).isEqualTo(C.RESULT_BUFFER_READ);
    assertThat(buffer.isEndOfStream()).isTrue();
  }

  private static List<Metadata> runRenderer(byte[] input) throws ExoPlaybackException {
    List<Metadata> metadata = new ArrayList<>();
    MetadataRenderer renderer = new MetadataRenderer(metadata::add, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME, input), END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 0L,
        /* offsetUs= */ 0L,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0); // Read the format
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0); // Read the data

    return Collections.unmodifiableList(metadata);
  }

  private static FakeSampleStream createFakeSampleStream(
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> samples) {
    return createFakeSampleStream(EMSG_FORMAT, samples);
  }

  private static FakeSampleStream createFakeSampleStream(
      Format format, ImmutableList<FakeSampleStream.FakeSampleStreamItem> samples) {
    return new FakeSampleStream(
        new DefaultAllocator(/* trimOnReset= */ true, /* individualAllocationSize= */ 1024),
        /* mediaSourceEventDispatcher= */ null,
        DrmSessionManager.DRM_UNSUPPORTED,
        new DrmSessionEventListener.EventDispatcher(),
        format,
        samples);
  }

  /**
   * Builds an ID3v2 tag containing a single 'user defined text information frame' (id='TXXX') with
   * {@code description} and {@code value}.
   *
   * <ul>
   *   <li><a href="http://id3.org/id3v2.4.0-structure">ID3v2 overall structure</a>
   *   <li><a href="http://id3.org/id3v2.4.0-frames">'user defined text information frame' spec</a>
   *       (item 4.2.6)
   * </ul>
   */
  private static byte[] encodeTxxxId3Frame(String description, String value) {
    return Id3TestUtil.buildSingleFrameTag(
        "TXXX",
        Bytes.concat(
            TestUtil.createByteArray(0), // Character encoding = ISO-8859-1
            description.getBytes(ISO_8859_1),
            TestUtil.createByteArray(0), // String null terminator
            value.getBytes(ISO_8859_1),
            TestUtil.createByteArray(0))); // String null terminator
  }

  @Test
  public void renderMetadata_withNextAdGroup_doesReadEndOfStream() throws Exception {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    byte[] encodedEmsg = eventMessageEncoder.encode(emsg);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    long adGroupTimeUs = 2_000_000L;
    AdPlaybackState adPlaybackState =
        FakeTimeline.createAdPlaybackState(/* adsPerAdGroup= */ 1, adGroupTimeUs);
    Timeline timeline =
        new FakeTimeline(
            new FakeTimeline.TimelineWindowDefinition.Builder()
                .setDurationUs(5_000_000)
                .setWindowPositionInFirstPeriodUs(0)
                .setAdPlaybackStates(ImmutableList.of(adPlaybackState))
                .build());
    renderer.setTimeline(timeline);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    MediaSource.MediaPeriodId mediaPeriodId =
        new MediaSource.MediaPeriodId(
            timeline.getUidOfPeriod(0), /* windowSequenceNumber= */ 0, /* nextAdGroupIndex= */ 0);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 123_000_000,
        mediaPeriodId);
    renderer.setCurrentStreamFinal();
    renderer.start();

    renderer.render(/* positionUs= */ 123_500_000, /* elapsedRealtimeUs= */ 0);

    assertThat(renderer.getReadingPositionUs()).isEqualTo(123_100_000);

    renderer.render(/* positionUs= */ 124_500_000, /* elapsedRealtimeUs= */ 0);

    assertThat(renderer.getReadingPositionUs()).isEqualTo(C.TIME_END_OF_SOURCE);
    assertThat(renderer.isEnded()).isTrue();
  }

  @Test
  public void renderMetadata_withSubsampleOffsetUs_propagatesOffsetToDecoder() throws Exception {
    Format scte35Format1 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.APPLICATION_SCTE35)
            .setSubsampleOffsetUs(500_000)
            .build();
    Format scte35Format2 =
        new Format.Builder()
            .setSampleMimeType(MimeTypes.APPLICATION_SCTE35)
            .setSubsampleOffsetUs(800_000)
            .build();
    List<Metadata> metadata = new ArrayList<>();
    MetadataRenderer renderer = new MetadataRenderer(metadata::add, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(
            scte35Format1,
            ImmutableList.of(
                sample(/* timeUs= */ 2_000_000, C.BUFFER_FLAG_KEY_FRAME, SCTE35_TIME_SIGNAL_BYTES),
                FakeSampleStream.FakeSampleStreamItem.format(scte35Format2),
                sample(/* timeUs= */ 4_000_000, C.BUFFER_FLAG_KEY_FRAME, SCTE35_TIME_SIGNAL_BYTES),
                END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {scte35Format1},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 1_000_000,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.start();

    // First render peeks scte35Format1 and defers reading the sample at 3_000_000.
    renderer.render(/* positionUs= */ 1_000_000, /* elapsedRealtimeUs= */ 0);
    // Second render consumes the first sample, peeks scte35Format2, and defers the second sample.
    renderer.render(/* positionUs= */ 3_000_000, /* elapsedRealtimeUs= */ 0);
    // Third render consumes the second sample.
    renderer.render(/* positionUs= */ 5_000_000, /* elapsedRealtimeUs= */ 0);

    assertThat(metadata).hasSize(2);
    TimeSignalCommand timeSignalCommand1 = (TimeSignalCommand) metadata.get(0).get(0);
    assertThat(timeSignalCommand1.ptsTime).isEqualTo(0x5203028fL);
    // Expected playbackPositionUs is ptsToUs(0x5203028f) + subsampleOffsetUs (500_000) + offsetUs
    // (1_000_000) = 15_288_099_722 + 1_500_000 = 15_289_599_722.
    assertThat(timeSignalCommand1.playbackPositionUs).isEqualTo(15_289_599_722L);
    TimeSignalCommand timeSignalCommand2 = (TimeSignalCommand) metadata.get(1).get(0);
    assertThat(timeSignalCommand2.ptsTime).isEqualTo(0x5203028fL);
    // Expected playbackPositionUs is ptsToUs(0x5203028f) + subsampleOffsetUs (800_000) + offsetUs
    // (1_000_000) = 15_288_099_722 + 1_800_000 = 15_289_899_722.
    assertThat(timeSignalCommand2.playbackPositionUs).isEqualTo(15_289_899_722L);
  }

  @Test
  public void getDurationToProgressUs_withFlagDisabled_returnsDefaultDuration() throws Exception {
    Flags.disableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void getDurationToProgressUs_afterDisable_returnsDefaultDuration() throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    renderer.stop();
    renderer.disable();

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void
      getDurationToProgressUs_whenEnabledNotStartedWithPendingMetadata_returnsDefaultIdleDuration()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void
      getDurationToProgressUs_whenEnabledNotStartedWithUnreadSampleBeyondMaxReadAhead_returnsDefaultIdleDuration()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 2_000_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void
      getDurationToProgressUs_whenEnabledNotStartedWithEmptySource_returnsDefaultIdleDuration()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(renderer, EMSG_FORMAT, ImmutableList.of());
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void
      getDurationToProgressUs_whenEnabledNotStartedBeforeFirstRender_returnsDefaultDuration()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(renderer, EMSG_FORMAT, ImmutableList.of());

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void getDurationToProgressUs_withStopAfterRenderToEndOfStream_returnsDefaultIdleDuration()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    Timeline timeline = createSinglePeriodTimeline(/* durationUs= */ 5_000_000);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(END_OF_STREAM_ITEM),
        /* positionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        timeline);
    renderer.setCurrentStreamFinal();
    renderer.start();
    renderer.render(/* positionUs= */ 5_200_000, /* elapsedRealtimeUs= */ 0);
    renderer.stop();

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 5_200_000, /* elapsedRealtimeUs= */ 0);

    assertThat(renderer.isEnded()).isTrue();
    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void getDurationToProgressUs_beforeFirstRender_returnsDefaultDuration() throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.start();

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void getDurationToProgressUs_afterStopAndResetPosition_returnsDefaultDuration()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream =
        enableRenderer(
            renderer,
            EMSG_FORMAT,
            ImmutableList.of(
                sample(/* timeUs= */ 200_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    renderer.stop();
    fakeSampleStream.seekToUs(/* positionUs= */ 0, /* allowTimeBeyondBuffer= */ true);
    renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void getDurationToProgressUs_afterTimelineDurationResolved_returnsDefaultDuration()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    Timeline resolvedTimeline = createSinglePeriodTimeline(/* durationUs= */ 2_000_000);
    FakeSampleStream fakeSampleStream =
        createFakeSampleStream(EMSG_FORMAT, ImmutableList.of(END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.setTimeline(Timeline.EMPTY);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(resolvedTimeline.getUidOfPeriod(0)));
    renderer.setCurrentStreamFinal();
    renderer.start();
    renderer.render(/* positionUs= */ 1_200_000, /* elapsedRealtimeUs= */ 0);

    long durationBeforeTimelineResolvedUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 1_200_000, /* elapsedRealtimeUs= */ 0);
    renderer.setTimeline(resolvedTimeline);
    long durationAfterTimelineResolvedUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 1_200_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationBeforeTimelineResolvedUs)
        .isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
    assertThat(durationAfterTimelineResolvedUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void getDurationToProgressUs_withPendingMetadata_returnsDurationToMetadataTime()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM),
        /* positionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000);
    renderer.start();
    renderer.render(/* positionUs= */ 1_000_000, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 1_100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(400_000L);
  }

  @Test
  public void getDurationToProgressUs_withPendingMetadataDueNow_returnsZero() throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(0L);
  }

  @Test
  public void
      getDurationToProgressUs_withPendingMetadataAfterReplaceStream_usesAdjustedStreamOffset()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream =
        enableRenderer(
            renderer,
            EMSG_FORMAT,
            ImmutableList.of(
                sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM));
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    renderer.replaceStream(
        new Format[] {EMSG_FORMAT},
        fakeSampleStream,
        /* startPositionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        new MediaSource.MediaPeriodId(new Object()));

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(400_000L);
  }

  @Test
  public void getDurationToProgressUs_withPendingMetadataAndDoublePlaybackSpeed_scalesDuration()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.setPlaybackSpeed(/* currentPlaybackSpeed= */ 2.0f, /* targetPlaybackSpeed= */ 2.0f);
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 100_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(200_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withFractionalSpeedSubMillisecondDelta_roundsUpToOneMillisecond()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 501_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    renderer.setPlaybackSpeed(/* currentPlaybackSpeed= */ 1.5f, /* targetPlaybackSpeed= */ 1.5f);
    renderer.start();
    renderer.render(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(1_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withUnreadSampleBeyondMaxReadAhead_returnsDurationToReadAheadThreshold()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 3_000_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM),
        /* positionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000);
    renderer.start();
    renderer.render(/* positionUs= */ 1_000_000, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 1_400_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(1_600_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withOutputMetadataEarlyAndDeferredEndOfStream_outputsEarlyAndReturnsDurationToEosReadAhead()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    List<Metadata> metadataOutput = new ArrayList<>();
    MetadataRenderer renderer =
        new MetadataRenderer(
            /* output= */ metadataOutput::add,
            /* outputLooper= */ null,
            MetadataDecoderFactory.DEFAULT,
            /* outputMetadataEarly= */ true);
    Timeline timeline = createSinglePeriodTimeline(/* durationUs= */ 10_000_000);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 5_000_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM),
        /* positionUs= */ 0,
        /* offsetUs= */ 0,
        timeline);
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    assertThat(metadataOutput).hasSize(1);
    assertThat(metadataOutput.get(0).presentationTimeUs).isEqualTo(5_000_000L);
    assertThat(durationToProgressUs).isEqualTo(9_000_000L);
  }

  @Test
  public void
      getDurationToProgressUs_withIgnoredPreResetSample_returnsZeroThenDurationToNextSample()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    List<Metadata> metadataOutput = new ArrayList<>();
    MetadataRenderer renderer =
        new MetadataRenderer(/* output= */ metadataOutput::add, /* outputLooper= */ null);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            sample(/* timeUs= */ 800_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM),
        /* positionUs= */ 500_000,
        /* offsetUs= */ 0);
    renderer.start();

    renderer.render(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);
    long durationAfterPreResetSampleUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);
    renderer.render(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);
    long durationWithPendingMetadataUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 500_000, /* elapsedRealtimeUs= */ 0);

    assertThat(metadataOutput).isEmpty();
    assertThat(durationAfterPreResetSampleUs).isEqualTo(0L);
    assertThat(durationWithPendingMetadataUs).isEqualTo(300_000L);
  }

  @Test
  public void getDurationToProgressUs_withEmptySourceNotEnded_returnsDefaultDuration()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    enableRenderer(renderer, EMSG_FORMAT, ImmutableList.of());
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void
      getDurationToProgressUs_withDeferredEndOfStream_returnsDurationToEndOfStreamReadThreshold()
          throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    Timeline timeline = createSinglePeriodTimeline(/* durationUs= */ 5_000_000);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM),
        /* positionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        timeline);
    renderer.setCurrentStreamFinal();
    renderer.start();
    renderer.render(/* positionUs= */ 1_100_000, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 1_500_000, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(3_500_000L);
  }

  @Test
  public void getDurationToProgressUs_withNonFinalEndOfStream_returnsDefaultDuration()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    Timeline timeline = createSinglePeriodTimeline(/* durationUs= */ 5_000_000);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(END_OF_STREAM_ITEM),
        /* positionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        timeline);
    renderer.start();
    renderer.render(/* positionUs= */ 5_200_000, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 5_200_000, /* elapsedRealtimeUs= */ 0);

    assertThat(renderer.hasReadStreamToEnd()).isTrue();
    assertThat(renderer.isEnded()).isFalse();
    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void getDurationToProgressUs_afterEndOfStream_returnsDurationToStreamEnd()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    Timeline timeline = createSinglePeriodTimeline(/* durationUs= */ 5_000_000);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(END_OF_STREAM_ITEM),
        /* positionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        timeline);
    renderer.setCurrentStreamFinal();
    renderer.start();
    renderer.render(/* positionUs= */ 5_200_000, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 5_200_000, /* elapsedRealtimeUs= */ 0);

    assertThat(renderer.isEnded()).isTrue();
    assertThat(durationToProgressUs).isEqualTo(800_000L);
  }

  @Test
  public void getDurationToProgressUs_atStreamEndAfterEndOfStream_returnsDefaultIdleDuration()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    Timeline timeline = createSinglePeriodTimeline(/* durationUs= */ 5_000_000);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(END_OF_STREAM_ITEM),
        /* positionUs= */ 1_000_000,
        /* offsetUs= */ 1_000_000,
        timeline);
    renderer.setCurrentStreamFinal();
    renderer.start();
    renderer.render(/* positionUs= */ 5_200_000, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 6_000_000, /* elapsedRealtimeUs= */ 0);

    assertThat(renderer.isEnded()).isTrue();
    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void play_withDurationToProgressMultiPeriodAndFractionalSpeed_outputsAllMetadataToEnd()
      throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    EventMessage period1Emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "period1",
            /* durationMs= */ 1,
            /* id= */ 1,
            "data1".getBytes(UTF_8));
    EventMessage period2Emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "period2",
            /* durationMs= */ 1,
            /* id= */ 2,
            "data2".getBytes(UTF_8));
    FakeMediaSource firstMediaSource =
        new FakeMediaSource.Builder()
            .setTimeline(createSinglePeriodTimeline(/* durationUs= */ 2_000_000))
            .setFormats(EMSG_FORMAT)
            .setTrackDataFactory((unusedFormat, unusedMediaPeriodId) ->
                ImmutableList.of(
                    sample(
                        /* timeUs= */ 500_500,
                        C.BUFFER_FLAG_KEY_FRAME,
                        eventMessageEncoder.encode(period1Emsg)),
                    END_OF_STREAM_ITEM))
            .build();
    FakeMediaSource secondMediaSource =
        new FakeMediaSource.Builder()
            .setTimeline(createSinglePeriodTimeline(/* durationUs= */ 2_000_000))
            .setFormats(EMSG_FORMAT)
            .setTrackDataFactory((unusedFormat, unusedMediaPeriodId) ->
                ImmutableList.of(
                    sample(
                        /* timeUs= */ 0,
                        C.BUFFER_FLAG_KEY_FRAME,
                        eventMessageEncoder.encode(period2Emsg)),
                    END_OF_STREAM_ITEM))
            .build();
    List<Metadata.Entry> outputEntries = new ArrayList<>();
    AtomicInteger renderCount = new AtomicInteger();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setRenderersFactory(
                (eventHandler, videoListener, audioListener, textOutput, metadataOutput) ->
                    new Renderer[] {
                      new MetadataRenderer(metadataOutput, eventHandler.getLooper()),
                      createRenderCountingRenderer(renderCount)
                    })
            .build();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onMetadata(Metadata metadata) {
            for (int i = 0; i < metadata.length(); i++) {
              outputEntries.add(metadata.get(i));
            }
          }
        });
    player.setPlaybackParameters(new PlaybackParameters(/* speed= */ 1.5f));
    player.setMediaSources(ImmutableList.of(firstMediaSource, secondMediaSource));

    try {
      player.prepare();
      player.play();
      advance(player).untilState(Player.STATE_ENDED);
    } finally {
      player.release();
    }

    assertThat(outputEntries).containsExactly(period1Emsg, period2Emsg).inOrder();
    assertThat(renderCount.get()).isIn(Range.open(0, 50));
  }

  @Test
  public void getDurationToProgressUs_sampleWrittenAfterRequest_notifiesWakeup() throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    Renderer.WakeupListener wakeupListener = mock(Renderer.WakeupListener.class);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    FakeSampleStream fakeSampleStream = enableRenderer(renderer, EMSG_FORMAT, ImmutableList.of());
    renderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, wakeupListener);
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    fakeSampleStream.append(
        ImmutableList.of(
            sample(/* timeUs= */ 500_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
            END_OF_STREAM_ITEM));
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
    verify(wakeupListener).onWakeup();
  }

  @Test
  public void getDurationToProgressUs_flagDisabled_doesNotRequestNotification() throws Exception {
    Flags.disableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    AtomicReference<SampleStream.@Nullable Listener> registeredListener = new AtomicReference<>();
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {EMSG_FORMAT},
        createTrackingEmptySampleStream(registeredListener, /* registrationResult= */ true),
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, NO_OP_WAKEUP_LISTENER);
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
    assertThat(registeredListener.get()).isNull();
  }

  @Test
  public void getDurationToProgressUs_defaultSampleStream_returnsDefault() throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {EMSG_FORMAT},
        createCustomEmptySampleStreamWithoutNotifications(),
        /* positionUs= */ 0,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ 0,
        /* offsetUs= */ 0,
        new MediaSource.MediaPeriodId(new Object()));
    renderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, NO_OP_WAKEUP_LISTENER);
    renderer.start();
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    long durationToProgressUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);

    assertThat(durationToProgressUs).isEqualTo(Renderer.DEFAULT_DURATION_TO_PROGRESS_US);
  }

  @Test
  public void resetPosition_afterEndOfStream_requestsWakeupAndNotifiesListener() throws Exception {
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    byte[] encodedEmsg = createTestEncodedEmsg();
    Renderer.WakeupListener wakeupListener = mock(Renderer.WakeupListener.class);
    MetadataRenderer renderer = new MetadataRenderer(metadata -> {}, /* outputLooper= */ null);
    Timeline timeline = createSinglePeriodTimeline(/* durationUs= */ 5_000_000);
    FakeSampleStream fakeSampleStream =
        enableRenderer(
            renderer,
            EMSG_FORMAT,
            ImmutableList.of(
                sample(/* timeUs= */ 100_000, C.BUFFER_FLAG_KEY_FRAME, encodedEmsg),
                END_OF_STREAM_ITEM),
            /* positionUs= */ 0,
            /* offsetUs= */ 0,
            timeline);
    renderer.handleMessage(Renderer.MSG_SET_WAKEUP_LISTENER, wakeupListener);
    renderer.setCurrentStreamFinal();
    renderer.start();
    renderer.render(/* positionUs= */ 4_500_000, /* elapsedRealtimeUs= */ 0);
    boolean hasReadStreamToEndBeforeReset = renderer.hasReadStreamToEnd();

    fakeSampleStream.reset();
    renderer.resetPosition(/* positionUs= */ 0, /* sampleStreamIsResetToKeyFrame= */ true);
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    long durationAfterResetUs =
        renderer.getDurationToProgressUs(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);

    assertThat(hasReadStreamToEndBeforeReset).isTrue();
    assertThat(durationAfterResetUs).isEqualTo(Renderer.DEFAULT_IDLE_DURATION_TO_PROGRESS_US);
    verify(wakeupListener).onWakeup();
  }

  @Test
  public void play_emptyStreamAndDynamicScheduling_wakesAndOutputsLateSample() throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    EventMessage lateEmsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "late",
            /* durationMs= */ 1,
            /* id= */ 1,
            "late-data".getBytes(UTF_8));
    AtomicReference<FakeSampleStream> metadataStreamRef = new AtomicReference<>();
    FakeMediaSource mediaSource =
        new FakeMediaSource(createSinglePeriodTimeline(/* durationUs= */ 5_000_000), EMSG_FORMAT) {
          @Override
          protected FakeMediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            return new FakeMediaPeriod(
                trackGroupArray,
                allocator,
                (unusedFormat, unusedMediaPeriodId) -> ImmutableList.of(),
                mediaSourceEventDispatcher,
                drmSessionManager,
                drmEventDispatcher,
                /* deferOnPrepared= */ false) {
              @Override
              protected FakeSampleStream createSampleStream(
                  Allocator allocator,
                  MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                  DrmSessionManager drmSessionManager,
                  DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                  Format initialFormat,
                  List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
                FakeSampleStream stream =
                    super.createSampleStream(
                        allocator,
                        mediaSourceEventDispatcher,
                        drmSessionManager,
                        drmEventDispatcher,
                        initialFormat,
                        fakeSampleStreamItems);
                metadataStreamRef.set(stream);
                return stream;
              }

              @Override
              public long getBufferedPositionUs() {
                // Report buffered ahead of playback so DefaultLoadControl enters STATE_READY on a
                // single-track period whose metadata SampleQueue initially has no samples.
                return super.getBufferedPositionUs() == C.TIME_END_OF_SOURCE
                    ? C.TIME_END_OF_SOURCE
                    : 5_000_000L;
              }
            };
          }
        };
    List<Metadata.Entry> outputEntries = new ArrayList<>();
    AtomicLong injectionElapsedMs = new AtomicLong(C.TIME_UNSET);
    AtomicLong wakeupDelayMs = new AtomicLong(C.TIME_UNSET);
    AtomicInteger renderCount = new AtomicInteger();
    AtomicInteger renderCountAtSampleInjection = new AtomicInteger();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(clock)
            .setRenderersFactory(
                (eventHandler, videoListener, audioListener, textOutput, metadataOutput) ->
                    new Renderer[] {
                      new MetadataRenderer(metadataOutput, eventHandler.getLooper()),
                      createRenderCountingRenderer(
                          renderCount,
                          unusedPositionUs -> {
                            long injectedAtMs = injectionElapsedMs.get();
                            if (injectedAtMs != C.TIME_UNSET) {
                              wakeupDelayMs.compareAndSet(
                                  C.TIME_UNSET, clock.elapsedRealtime() - injectedAtMs);
                            }
                          })
                    })
            .build();
    player.addListener(
        new Player.Listener() {
          @Override
          public void onMetadata(Metadata metadata) {
            for (int i = 0; i < metadata.length(); i++) {
              outputEntries.add(metadata.get(i));
            }
          }
        });
    player.setMediaSource(mediaSource);

    try {
      player.prepare();
      player.play();
      advance(player).untilState(Player.STATE_READY);
      // Inject the sample on the playback looper at 2,200ms (mid-sleep between the ~2,010ms and
      // ~3,010ms idle wakeups) without sending a PlayerMessage that would wake doSomeWork().
      clock
          .createHandler(player.getPlaybackLooper(), /* callback= */ null)
          .postDelayed(
              () -> {
                renderCountAtSampleInjection.set(renderCount.get());
                injectionElapsedMs.set(clock.elapsedRealtime());
                FakeSampleStream stream = metadataStreamRef.get();
                stream.append(
                    ImmutableList.of(
                        sample(
                            /* timeUs= */ 2_300_000,
                            C.BUFFER_FLAG_KEY_FRAME,
                            eventMessageEncoder.encode(lateEmsg)),
                        END_OF_STREAM_ITEM));
                stream.writeData(/* startPositionUs= */ 0);
              },
              /* delayMs= */ 2_200);
      advance(player).untilState(Player.STATE_ENDED);
    } finally {
      player.release();
    }

    // Expects ~2 initial renders plus 2 one-second idle wakeups (versus ~220 with 10ms polling).
    assertThat(renderCountAtSampleInjection.get()).isIn(Range.open(0, 15));
    assertThat(wakeupDelayMs.get()).isIn(Range.closedOpen(0L, 100L));
    assertThat(outputEntries).containsExactly(lateEmsg);
  }

  @Test
  public void play_emptyStreamEndsLoadingAndDynamicScheduling_wakesPromptly() throws Exception {
    Flags.enableFlag(Flags.FLAG_DYNAMIC_SCHEDULING);
    Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS);
    FakeClock clock = new FakeClock(/* isAutoAdvancing= */ true);
    AtomicReference<FakeSampleStream> metadataStreamRef = new AtomicReference<>();
    AtomicReference<FakeMediaPeriod> mediaPeriodRef = new AtomicReference<>();
    AtomicReference<MediaPeriod.Callback> periodCallbackRef = new AtomicReference<>();
    FakeMediaSource mediaSource =
        new FakeMediaSource(createSinglePeriodTimeline(/* durationUs= */ 3_000_000), EMSG_FORMAT) {
          @Override
          protected FakeMediaPeriod createMediaPeriod(
              MediaPeriodId id,
              TrackGroupArray trackGroupArray,
              Allocator allocator,
              MediaSourceEventListener.EventDispatcher mediaSourceEventDispatcher,
              DrmSessionManager drmSessionManager,
              DrmSessionEventListener.EventDispatcher drmEventDispatcher,
              @Nullable TransferListener transferListener) {
            FakeMediaPeriod period =
                new FakeMediaPeriod(
                    trackGroupArray,
                    allocator,
                    (unusedFormat, unusedMediaPeriodId) -> ImmutableList.of(),
                    mediaSourceEventDispatcher,
                    drmSessionManager,
                    drmEventDispatcher,
                    /* deferOnPrepared= */ false) {
                  @Override
                  public synchronized void prepare(Callback callback, long positionUs) {
                    periodCallbackRef.set(callback);
                    super.prepare(callback, positionUs);
                  }

                  @Override
                  protected FakeSampleStream createSampleStream(
                      Allocator allocator,
                      MediaSourceEventListener.@Nullable EventDispatcher mediaSourceEventDispatcher,
                      DrmSessionManager drmSessionManager,
                      DrmSessionEventListener.EventDispatcher drmEventDispatcher,
                      Format initialFormat,
                      List<FakeSampleStream.FakeSampleStreamItem> fakeSampleStreamItems) {
                    FakeSampleStream stream =
                        super.createSampleStream(
                            allocator,
                            mediaSourceEventDispatcher,
                            drmSessionManager,
                            drmEventDispatcher,
                            initialFormat,
                            fakeSampleStreamItems);
                    metadataStreamRef.set(stream);
                    return stream;
                  }

                  @Override
                  public long getBufferedPositionUs() {
                    return super.getBufferedPositionUs() == C.TIME_END_OF_SOURCE
                        ? C.TIME_END_OF_SOURCE
                        : 3_000_000L;
                  }
                };
            mediaPeriodRef.set(period);
            return period;
          }
        };
    AtomicLong eosElapsedMs = new AtomicLong(C.TIME_UNSET);
    AtomicLong wakeupDelayMs = new AtomicLong(C.TIME_UNSET);
    AtomicInteger renderCount = new AtomicInteger();
    ExoPlayer player =
        new TestExoPlayerBuilder(ApplicationProvider.getApplicationContext())
            .setClock(clock)
            .setRenderersFactory(
                (eventHandler, videoListener, audioListener, textOutput, metadataOutput) ->
                    new Renderer[] {
                      new MetadataRenderer(metadataOutput, eventHandler.getLooper()),
                      createRenderCountingRenderer(
                          renderCount,
                          unusedPositionUs -> {
                            long eosAtMs = eosElapsedMs.get();
                            if (eosAtMs != C.TIME_UNSET) {
                              wakeupDelayMs.compareAndSet(
                                  C.TIME_UNSET, clock.elapsedRealtime() - eosAtMs);
                            }
                          })
                    })
            .build();
    player.setMediaSource(mediaSource);

    try {
      player.prepare();
      player.play();
      advance(player).untilState(Player.STATE_READY);
      // Finish loading with only EOS at 2,200ms (mid-sleep between the ~2,010ms and ~3,010ms
      // idle wakeups) and notify the player via onContinueLoadingRequested.
      clock
          .createHandler(player.getPlaybackLooper(), /* callback= */ null)
          .postDelayed(
              () -> {
                eosElapsedMs.set(clock.elapsedRealtime());
                FakeSampleStream stream = metadataStreamRef.get();
                stream.append(ImmutableList.of(END_OF_STREAM_ITEM));
                stream.writeData(/* startPositionUs= */ 0);
                periodCallbackRef.get().onContinueLoadingRequested(mediaPeriodRef.get());
              },
              /* delayMs= */ 2_200);
      advance(player).untilState(Player.STATE_ENDED);
    } finally {
      player.release();
    }

    assertThat(wakeupDelayMs.get()).isIn(Range.closedOpen(0L, 100L));
  }

  @Test
  public void render_afterInitWithFakeClock_outputsMetadataInClockOrder() throws Exception {
    FakeClock fakeClock = new FakeClock(/* isAutoAdvancing= */ true);
    HandlerWrapper clockHandler =
        fakeClock.createHandler(Looper.getMainLooper(), /* callback= */ null);
    List<String> events = new ArrayList<>();
    MetadataRenderer renderer =
        new MetadataRenderer(metadata -> events.add("metadata"), Looper.getMainLooper());
    renderer.init(/* index= */ 0, PlayerId.UNSET, fakeClock);
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME, createTestEncodedEmsg()),
            END_OF_STREAM_ITEM));
    renderer.start();

    clockHandler.post(() -> events.add("before"));
    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    clockHandler.post(() -> events.add("after"));
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(events).containsExactly("before", "metadata", "after").inOrder();
  }

  @Test
  public void render_withoutInit_dispatchesMetadataOnOutputLooper() throws Exception {
    List<Metadata> outputMetadata = new ArrayList<>();
    MetadataRenderer renderer = new MetadataRenderer(outputMetadata::add, Looper.getMainLooper());
    enableRenderer(
        renderer,
        EMSG_FORMAT,
        ImmutableList.of(
            sample(/* timeUs= */ 0, C.BUFFER_FLAG_KEY_FRAME, createTestEncodedEmsg()),
            END_OF_STREAM_ITEM));
    renderer.start();

    renderer.render(/* positionUs= */ 0, /* elapsedRealtimeUs= */ 0);
    ImmutableList<Metadata> outputMetadataBeforeIdle = ImmutableList.copyOf(outputMetadata);
    shadowOf(Looper.getMainLooper()).idle();

    assertThat(outputMetadataBeforeIdle).isEmpty();
    assertThat(outputMetadata).hasSize(1);
  }

  private static Renderer createRenderCountingRenderer(AtomicInteger renderCount) {
    return createRenderCountingRenderer(renderCount, /* onRender= */ positionUs -> {});
  }

  private static Renderer createRenderCountingRenderer(
      AtomicInteger renderCount, LongConsumer onRender) {
    return new NoSampleRenderer() {
      @Override
      public String getName() {
        return "RenderCountRenderer";
      }

      @Override
      public void render(long positionUs, long elapsedRealtimeUs) {
        renderCount.incrementAndGet();
        onRender.accept(positionUs);
      }

      @Override
      public long getDurationToProgressUs(long positionUs, long elapsedRealtimeUs) {
        return Long.MAX_VALUE;
      }
    };
  }

  private static SampleStream createCustomEmptySampleStreamWithoutNotifications() {
    return new SampleStream() {
      @Override
      public boolean isReady() {
        return false;
      }

      @Override
      public void maybeThrowError() {}

      @Override
      public int readData(
          FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
        return C.RESULT_NOTHING_READ;
      }

      @Override
      public int skipData(long positionUs) {
        return 0;
      }
    };
  }

  private static SampleStream createTrackingEmptySampleStream(
      AtomicReference<SampleStream.@Nullable Listener> registeredListener,
      boolean registrationResult) {
    return new SampleStream() {
      @Override
      public boolean isReady() {
        return false;
      }

      @Override
      public void maybeThrowError() {}

      @Override
      public int readData(
          FormatHolder formatHolder, DecoderInputBuffer buffer, @ReadFlags int readFlags) {
        return C.RESULT_NOTHING_READ;
      }

      @Override
      public int skipData(long positionUs) {
        return 0;
      }

      @Override
      public boolean requestSampleAvailableNotification(SampleStream.Listener listener) {
        registeredListener.set(listener);
        return registrationResult;
      }
    };
  }

  private static Timeline createSinglePeriodTimeline(long durationUs) {
    return new FakeTimeline(
        new FakeTimeline.TimelineWindowDefinition.Builder()
            .setDurationUs(durationUs)
            .setWindowPositionInFirstPeriodUs(0)
            .build());
  }

  @CanIgnoreReturnValue
  private static FakeSampleStream enableRenderer(
      MetadataRenderer renderer,
      Format format,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleItems)
      throws ExoPlaybackException {
    return enableRenderer(renderer, format, sampleItems, /* positionUs= */ 0, /* offsetUs= */ 0);
  }

  @CanIgnoreReturnValue
  private static FakeSampleStream enableRenderer(
      MetadataRenderer renderer,
      Format format,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleItems,
      long positionUs,
      long offsetUs)
      throws ExoPlaybackException {
    FakeSampleStream fakeSampleStream = createFakeSampleStream(format, sampleItems);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        positionUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ positionUs,
        offsetUs,
        new MediaSource.MediaPeriodId(new Object()));
    return fakeSampleStream;
  }

  @CanIgnoreReturnValue
  private static FakeSampleStream enableRenderer(
      MetadataRenderer renderer,
      Format format,
      ImmutableList<FakeSampleStream.FakeSampleStreamItem> sampleItems,
      long positionUs,
      long offsetUs,
      Timeline timeline)
      throws ExoPlaybackException {
    FakeSampleStream fakeSampleStream = createFakeSampleStream(format, sampleItems);
    fakeSampleStream.writeData(/* startPositionUs= */ 0);
    renderer.setTimeline(timeline);
    renderer.enable(
        RendererConfiguration.DEFAULT,
        new Format[] {format},
        fakeSampleStream,
        positionUs,
        /* joining= */ false,
        /* mayRenderStartOfStream= */ true,
        /* startPositionUs= */ positionUs,
        offsetUs,
        new MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)));
    return fakeSampleStream;
  }

  private byte[] createTestEncodedEmsg() {
    EventMessage emsg =
        new EventMessage(
            "urn:test-scheme-id",
            /* value= */ "",
            /* durationMs= */ 1,
            /* id= */ 0,
            "Test data".getBytes(UTF_8));
    return eventMessageEncoder.encode(emsg);
  }
}
