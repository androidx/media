/*
 * Copyright (C) 2026 The Android Open Source Project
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
package androidx.media3.exoplayer.audio;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.media.AudioFormat;
import android.media.AudioTrack;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Clock;
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig;
import androidx.test.core.app.ApplicationProvider;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Checks encoded frame accounting on both sides of the audio output boundary. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class DtsAudioClockTest {
  private static ByteBuffer packet() {
    ByteBuffer b = ByteBuffer.allocateDirect(160);
    b.putInt(0x7ffe8001).putShort((short) 0x003c).putShort((short) 0x07f0).put((byte) 0x34);
    b.position(128);
    b.putInt(0x64582025).put((byte) 0).putInt((11 << 21) | (31 << 5));
    b.position(140);
    b.putInt(0x41a29547);
    b.position(0);
    return b.order(ByteOrder.LITTLE_ENDIAN);
  }

  private static OutputConfig config(int rate) {
    return new OutputConfig.Builder()
        .setSampleRate(rate)
        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
        .setEncoding(C.ENCODING_DTS_HD)
        .setBufferSize(65536)
        .build();
  }

  private static AudioSink.AudioSinkConfig format(int rate) {
    return new AudioSink.AudioSinkConfig.Builder(
            new Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_DTS_HD)
                .setSampleRate(rate)
                .setChannelCount(2)
                .build())
        .build();
  }

  private static AudioTrack track(int rate, int limit) {
    AudioTrack track = mock(AudioTrack.class);
    when(track.getSampleRate()).thenReturn(rate);
    when(track.write(any(ByteBuffer.class), anyInt(), anyInt()))
        .thenAnswer(
            call -> {
              ByteBuffer data = call.getArgument(0);
              int n = Math.min(data.remaining(), limit);
              data.position(data.position() + n);
              return n;
            });
    return track;
  }

  private static AudioTrackAudioOutput output(AudioTrack track, int rate) {
    return new AudioTrackAudioOutput(
        track, config(rate), null, DefaultAudioSink.MAX_PLAYBACK_SPEED, Clock.DEFAULT);
  }

  @Test
  public void sink_seekThenNewRate_noSpuriousDiscontinuity() throws Exception {
    AudioOutputProvider provider = mock(AudioOutputProvider.class);
    when(provider.getOutputConfig(any()))
        .thenAnswer(
            call ->
                config(((AudioOutputProvider.FormatConfig) call.getArgument(0)).format.sampleRate));
    when(provider.getAudioOutput(any()))
        .thenAnswer(
            call -> {
              int rate = ((OutputConfig) call.getArgument(0)).sampleRate;
              return output(track(rate, 160), rate);
            });
    DefaultAudioSink sink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(provider)
            .build();
    AudioSink.Listener listener = mock(AudioSink.Listener.class);
    sink.setListener(listener);
    for (int rate : new int[] {96000, 48000}) {
      sink.configure(format(rate));
      for (long start : new long[] {0, 5000000}) {
        for (int i = 0; i < 80; i++) {
          assertThat(sink.handleBuffer(packet(), start + i * 512000000L / 48000, 1)).isTrue();
        }
        sink.flush();
      }
    }
    verify(listener, never())
        .onAudioSinkError(any(AudioSink.UnexpectedDiscontinuityException.class));
    sink.release();
  }

  @Test
  public void write_partialThenFlush_countsCompleteUnitsAtPlaybackHeadRate() throws Exception {
    AudioTrack track = track(96000, 80);
    AudioTrackAudioOutput output = output(track, 96000);
    ByteBuffer data = packet();
    assertThat(output.write(data, 1, 0)).isFalse();
    output.flush();
    data = packet();
    assertThat(output.write(data, 1, 0)).isFalse();
    assertThat(output.write(data, 1, 0)).isTrue();
    when(track.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(track.getPlaybackHeadPosition()).thenReturn(2048);
    output.play();
    assertThat(output.getPositionUs()).isEqualTo(10666L);
    output.release();
  }

  @Test
  public void write_sameTrackNewBlockCount_recalculatesWrittenFrames() throws Exception {
    AudioTrack track = track(96000, 160);
    AudioTrackAudioOutput output = output(track, 96000);
    assertThat(output.write(packet(), 1, 0)).isTrue();
    ByteBuffer longer = packet();
    longer.put(5, (byte) 0x7c);
    assertThat(output.write(longer, 1, 10666)).isTrue();
    when(track.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(track.getPlaybackHeadPosition()).thenReturn(4096);
    output.play();
    assertThat(output.getPositionUs()).isEqualTo(32000L);
    output.release();
  }

  @Test
  public void write_coreFallback_countsInLegacyUnits() throws Exception {
    AudioTrack track = track(48000, 160);
    OutputConfig fallback = config(48000).buildUpon().setEncoding(C.ENCODING_DTS).build();
    AudioTrackAudioOutput output =
        new AudioTrackAudioOutput(
            track, fallback, null, DefaultAudioSink.MAX_PLAYBACK_SPEED, Clock.DEFAULT);
    ByteBuffer core = packet();
    core.limit(128);
    assertThat(output.write(core, 1, 0)).isTrue();
    when(track.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(track.getPlaybackHeadPosition()).thenReturn(1024);
    output.play();
    assertThat(output.getPositionUs()).isEqualTo(10666L);
    output.release();
  }

  @Test
  public void configure_unsupportedHd_doesNotRetryAtCoreRate() throws Exception {
    AudioOutputProvider provider = mock(AudioOutputProvider.class);
    when(provider.getOutputConfig(any()))
        .thenThrow(new AudioOutputProvider.ConfigurationException("Unsupported"));
    DefaultAudioSink sink =
        new DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioOutputProvider(provider)
            .build();
    assertThrows(AudioSink.ConfigurationException.class, () -> sink.configure(format(96000)));
    verify(provider).getOutputConfig(any());
    verify(provider, never()).getAudioOutput(any());
    sink.release();
  }

  @Test
  public void write_outputClockDiffersFromTrackFormat_usesPlaybackHeadRate() throws Exception {
    AudioTrack track = track(48000, 160);
    AudioTrackAudioOutput output = output(track, 96000);
    assertThat(output.write(packet(), 1, 0)).isTrue();
    when(track.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(track.getPlaybackHeadPosition()).thenReturn(2048);
    output.play();
    assertThat(output.getPositionUs()).isEqualTo(10666L);
    output.release();
  }

  @Test
  public void write_offloadConfig_keepsExistingCount() throws Exception {
    AudioTrack track = track(96000, 160);
    OutputConfig offload = config(96000).buildUpon().setIsOffload(true).build();
    AudioTrackAudioOutput output =
        new AudioTrackAudioOutput(
            track, offload, null, DefaultAudioSink.MAX_PLAYBACK_SPEED, Clock.DEFAULT);
    assertThat(output.write(packet(), 1, 0)).isTrue();
    when(track.getPlayState()).thenReturn(AudioTrack.PLAYSTATE_PLAYING);
    when(track.getPlaybackHeadPosition()).thenReturn(2048);
    output.play();
    assertThat(output.getPositionUs()).isEqualTo(5333L);
    output.release();
  }
}
