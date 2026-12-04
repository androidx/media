/*
 * Copyright (C) 2025 The Android Open Source Project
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

import static android.os.Build.VERSION.SDK_INT;
import static androidx.media3.common.util.Util.constrainValue;
import static androidx.media3.common.util.Util.msToUs;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.MAX_PITCH;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.MAX_PLAYBACK_SPEED;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.MIN_PITCH;
import static androidx.media3.exoplayer.audio.DefaultAudioSink.MIN_PLAYBACK_SPEED;
import static com.google.common.base.Preconditions.checkNotNull;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

import android.media.AudioDeviceInfo;
import android.media.AudioRouting;
import android.media.AudioTrack;
import android.media.PlaybackParams;
import android.media.metrics.LogSessionId;
import android.os.Handler;
import androidx.annotation.GuardedBy;
import androidx.annotation.RequiresApi;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.C;
import androidx.media3.common.Flags;
import androidx.media3.common.MediaLibraryInfo;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.util.BackgroundExecutor;
import androidx.media3.common.util.Clock;
import androidx.media3.common.util.ListenerSet;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.audio.AudioOutputProvider.OutputConfig;
import androidx.media3.extractor.ExtractorUtil;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import org.jspecify.annotations.Nullable;

/** A default implementation of {@link AudioOutput} that wraps an {@link AudioTrack}. */
public final class AudioTrackAudioOutput implements AudioOutput {

  /** Listener for potential capability change events. */
  @UnstableApi
  public interface CapabilityChangeListener {

    /** The audio device routing changed. */
    void onRoutedDeviceChanged(AudioDeviceInfo routedDevice);

    /** A recoverable write error occurred. */
    void onRecoverableWriteError();
  }

  private static final String TAG = "AudioTrackAudioOutput";

  /**
   * Native error code equivalent of {@link AudioTrack#ERROR_DEAD_OBJECT} to workaround missing
   * error code translation on some devices.
   *
   * <p>On some devices, AudioTrack native error codes are not always converted to their SDK
   * equivalent.
   *
   * <p>For example: {@link AudioTrack#write(byte[], int, int)} can return -32 instead of {@link
   * AudioTrack#ERROR_DEAD_OBJECT}.
   */
  private static final int ERROR_NATIVE_DEAD_OBJECT = -32;

  /** The time it takes to ramp AudioTrack's volume up or down when pausing or starting to play. */
  private static final int AUDIO_TRACK_VOLUME_RAMP_TIME_MS = 20;

  private static final Object releaseExecutorLock = new Object();

  @SuppressWarnings("NonFinalStaticField") // Intentional statically shared mutable state
  @GuardedBy("releaseExecutorLock")
  private static @Nullable ScheduledExecutorService releaseExecutor;

  @GuardedBy("releaseExecutorLock")
  private static int pendingReleaseCount;

  private final AudioTrack audioTrack;
  private final OutputConfig config;
  private final float maxPlaybackSpeed;
  private final @Nullable CapabilityChangeListener capabilityChangeListener;
  private @Nullable OnRoutingChangedListener onRoutingChangedListener;
  private final AudioTrackPositionTracker audioTrackPositionTracker;
  private final boolean isOutputPcm;
  private final int pcmFrameSize;
  private final int volumeRampFrameCount;
  private final VolumeRampBuffer volumeRampBuffer;
  private final @Nullable StreamEventCallbackV29 offloadStreamEventCallbackV29;
  private final ListenerSet<Listener> listeners;

  private boolean hasBeenStopped;
  private long writtenPcmBytes;
  private long writtenEncodedFrames;
  private long lastTunnelingAvSyncPresentationTimeUs;
  private @Nullable ByteBuffer avSyncHeader;
  private int bytesUntilNextAvSync;
  private int framesPerEncodedSample;
  private int lastUnderrunCount;

  /**
   * @deprecated Use {@link
   *     #AudioTrackAudioOutput(AudioTrack,OutputConfig,CapabilityChangeListener,float,Clock)}
   *     instead.
   */
  @UnstableApi
  @Deprecated
  public AudioTrackAudioOutput(
      AudioTrack audioTrack,
      OutputConfig config,
      @Nullable CapabilityChangeListener capabilityChangeListener,
      Clock clock) {
    this(audioTrack, config, capabilityChangeListener, MAX_PLAYBACK_SPEED, clock);
  }

  /**
   * Creates a new instance.
   *
   * @param audioTrack The audio track to wrap.
   * @param config The output configuration.
   * @param capabilityChangeListener The {@link CapabilityChangeListener}.
   * @param maxPlaybackSpeed The maximum playback speed set on the track if {@link
   *     OutputConfig#usePlaybackParameters} is enabled.
   * @param clock The {@link Clock}.
   */
  @UnstableApi
  public AudioTrackAudioOutput(
      AudioTrack audioTrack,
      OutputConfig config,
      @Nullable CapabilityChangeListener capabilityChangeListener,
      float maxPlaybackSpeed,
      Clock clock) {
    this(
        audioTrack,
        config,
        capabilityChangeListener,
        maxPlaybackSpeed,
        clock,
        new VolumeRampBuffer());
  }

  @SuppressWarnings("WrongConstant") // For config encoding to pcm encoding.
  /* package */ AudioTrackAudioOutput(
      AudioTrack audioTrack,
      OutputConfig config,
      @Nullable CapabilityChangeListener capabilityChangeListener,
      float maxPlaybackSpeed,
      Clock clock,
      VolumeRampBuffer volumeRampBuffer) {
    this.audioTrack = audioTrack;
    this.config = config;
    this.maxPlaybackSpeed = maxPlaybackSpeed;
    this.capabilityChangeListener = capabilityChangeListener;
    this.volumeRampBuffer = volumeRampBuffer;
    listeners = new ListenerSet<>(Thread.currentThread());

    isOutputPcm = Util.isEncodingLinearPcm(config.encoding);
    if (isOutputPcm) {
      int channelCount = Integer.bitCount(config.channelMask);
      pcmFrameSize = Util.getPcmFrameSize(config.encoding, channelCount);
      volumeRampFrameCount =
          (int)
              Util.durationUsToSampleCount(
                  msToUs(AUDIO_TRACK_VOLUME_RAMP_TIME_MS), config.sampleRate);
    } else {
      pcmFrameSize = C.LENGTH_UNSET;
      volumeRampFrameCount = 0;
    }

    if (Flags.isEnabled(Flags.FLAG_PLAY_PAUSE_AUDIO_TRACK_ON_INIT)
        && isOutputPcm
        && !config.isOffload
        && !config.isTunneling) {
      // Prewarm the audio path to reduce startup latency on first playback (b/569902912).
      audioTrack.play();
      audioTrack.pause();
    }

    audioTrackPositionTracker =
        new AudioTrackPositionTracker(
            new PositionTrackerListener(),
            clock,
            audioTrack,
            config.encoding,
            pcmFrameSize,
            config.bufferSize);

    if (capabilityChangeListener != null) {
      onRoutingChangedListener = new OnRoutingChangedListener(audioTrack, capabilityChangeListener);
    }
    offloadStreamEventCallbackV29 = isOffloadedPlayback() ? new StreamEventCallbackV29() : null;
  }

  /** Returns the {@link AudioTrack} instance used for audio output. */
  public AudioTrack getAudioTrack() {
    return audioTrack;
  }

  @Override
  public void addListener(Listener listener) {
    listeners.add(listener);
  }

  @Override
  public void removeListener(Listener listener) {
    listeners.remove(listener);
  }

  @Override
  public boolean isOffloadedPlayback() {
    return SDK_INT >= 29 && audioTrack.isOffloadedPlayback();
  }

  @Override
  public int getAudioSessionId() {
    return audioTrack.getAudioSessionId();
  }

  @Override
  public int getSampleRate() {
    return audioTrack.getSampleRate();
  }

  @Override
  public long getBufferSizeInFrames() {
    return audioTrack.getBufferSizeInFrames();
  }

  @Override
  public long getPositionUs() {
    return audioTrackPositionTracker.getCurrentPositionUs(getWrittenFrames());
  }

  @Override
  public PlaybackParameters getPlaybackParameters() {
    PlaybackParams playbackParams = audioTrack.getPlaybackParams();
    return new PlaybackParameters(playbackParams.getSpeed(), playbackParams.getPitch());
  }

  @Override
  public void play() {
    audioTrackPositionTracker.start();
    if (!hasBeenStopped || isOffloadedPlayback()) {
      audioTrack.play();
    }
  }

  @Override
  public void pause() {
    audioTrackPositionTracker.pause();
    if (!hasBeenStopped || isOffloadedPlayback()) {
      audioTrack.pause();
    }
  }

  @Override
  public boolean write(ByteBuffer buffer, int encodedAccessUnitCount, long presentationTimeUs)
      throws WriteException {
    if (!isOutputPcm && framesPerEncodedSample == 0) {
      // If this is the first encoded sample, calculate the sample size in frames.
      framesPerEncodedSample =
          ExtractorUtil.getFramesPerEncodedSample(config.encoding, buffer, encodedAccessUnitCount);
    }
    maybeReportUnderrun();
    int initialPosition = buffer.position();
    int bytesRemaining = buffer.remaining();
    long writtenFrames = getWrittenFrames();
    boolean shouldRampVolume =
        isOutputPcm && bytesRemaining > 0 && writtenFrames < volumeRampFrameCount;
    ByteBuffer bufferToWrite;
    if (shouldRampVolume) {
      bufferToWrite =
          PcmAudioUtil.rampUpVolume(
              buffer,
              volumeRampBuffer.get(bytesRemaining),
              config.encoding,
              pcmFrameSize,
              (int) writtenFrames,
              volumeRampFrameCount);
      buffer.position(initialPosition);
    } else {
      bufferToWrite = buffer;
    }

    int bytesWrittenOrError;
    if (config.isTunneling) {
      if (presentationTimeUs == C.TIME_END_OF_SOURCE) {
        // Audio processors during tunneling are required to produce buffers immediately when
        // queuing, so we can assume the timestamp during draining at the end of the stream is
        // the same as the timestamp of the last sample we processed.
        presentationTimeUs = lastTunnelingAvSyncPresentationTimeUs;
      } else {
        lastTunnelingAvSyncPresentationTimeUs = presentationTimeUs;
      }
      bytesWrittenOrError = writeWithAvSync(audioTrack, bufferToWrite, presentationTimeUs);
    } else {
      bytesWrittenOrError =
          audioTrack.write(bufferToWrite, bufferToWrite.remaining(), AudioTrack.WRITE_NON_BLOCKING);
    }

    if (bytesWrittenOrError < 0) {
      int error = bytesWrittenOrError;
      boolean isRecoverable = isAudioTrackDeadObject(error);
      if (isRecoverable && capabilityChangeListener != null) {
        capabilityChangeListener.onRecoverableWriteError();
      }
      throw new WriteException(error, isRecoverable);
    }

    int bytesWritten = bytesWrittenOrError;
    if (shouldRampVolume) {
      buffer.position(initialPosition + bytesWritten);
    }
    boolean fullyHandled = bytesWritten == bytesRemaining;

    if (isOutputPcm) {
      writtenPcmBytes += bytesWritten;
    } else if (fullyHandled) {
      // For non-PCM we can only be sure about the number of written frames once the entire buffer
      // is submitted.
      writtenEncodedFrames += (long) framesPerEncodedSample * encodedAccessUnitCount;
    }
    return fullyHandled;
  }

  @Override
  public void flush() {
    avSyncHeader = null;
    bytesUntilNextAvSync = 0;
    writtenPcmBytes = 0;
    writtenEncodedFrames = 0;
    hasBeenStopped = false;
    framesPerEncodedSample = 0;
    audioTrack.flush();
    audioTrackPositionTracker.reset();
  }

  @Override
  public void stop() {
    if (hasBeenStopped) {
      return;
    }
    hasBeenStopped = true;
    audioTrackPositionTracker.handleEndOfStream(getWrittenFrames());
    audioTrack.stop();
    bytesUntilNextAvSync = 0;
  }

  @Override
  public void release() {
    if (audioTrackPositionTracker.isPlaying()) {
      audioTrack.pause();
    }
    if (SDK_INT >= 29 && isOffloadedPlayback()) {
      checkNotNull(offloadStreamEventCallbackV29).unregister();
    }
    if (onRoutingChangedListener != null) {
      onRoutingChangedListener.release();
      onRoutingChangedListener = null;
    }
    releaseAudioTrackAsync(audioTrack, listeners);
  }

  @Override
  public void setVolume(float volume) {
    audioTrack.setVolume(volume);
  }

  @Override
  public void setPlaybackParameters(PlaybackParameters playbackParameters) {
    PlaybackParams playbackParams =
        new PlaybackParams()
            .allowDefaults()
            .setSpeed(
                constrainValue(playbackParameters.speed, MIN_PLAYBACK_SPEED, maxPlaybackSpeed))
            .setPitch(constrainValue(playbackParameters.pitch, MIN_PITCH, MAX_PITCH))
            .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL);
    try {
      audioTrack.setPlaybackParams(playbackParams);
    } catch (IllegalArgumentException e) {
      Log.w(TAG, "Failed to set playback params", e);
    }
    audioTrackPositionTracker.setAudioTrackPlaybackSpeed(audioTrack.getPlaybackParams().getSpeed());
  }

  @Override
  public void setOffloadDelayPadding(int delayInFrames, int paddingInFrames) {
    if (SDK_INT < 29) {
      return;
    }

    audioTrack.setOffloadDelayPadding(delayInFrames, paddingInFrames);
  }

  @Override
  public void setOffloadEndOfStream() {
    if (SDK_INT < 29) {
      return;
    }
    if (audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
      // If the first track is very short (typically <1s), the offload AudioTrack might
      // not have started yet. Do not call setOffloadEndOfStream as it would throw.
      return;
    }
    audioTrack.setOffloadEndOfStream();
    audioTrackPositionTracker.expectRawPlaybackHeadReset();
  }

  @UnstableApi
  @Override
  public void setPlayerId(PlayerId playerId) {
    if (SDK_INT < 31) {
      return;
    }
    LogSessionId logSessionId = playerId.getLogSessionId();
    if (!logSessionId.equals(LogSessionId.LOG_SESSION_ID_NONE)) {
      audioTrack.setLogSessionId(logSessionId);
    }
  }

  @Override
  public void attachAuxEffect(int effectId) {
    audioTrack.attachAuxEffect(effectId);
  }

  @Override
  public void setAuxEffectSendLevel(float level) {
    audioTrack.setAuxEffectSendLevel(level);
  }

  @Override
  public void setPreferredDevice(@Nullable AudioDeviceInfo preferredDevice) {
    audioTrack.setPreferredDevice(preferredDevice);
  }

  @Override
  public boolean isStalled() {
    return audioTrackPositionTracker.isStalled(getWrittenFrames());
  }

  /** Returns whether there are any pending asynchronous releases. */
  /* package */ static boolean hasPendingReleases() {
    synchronized (releaseExecutorLock) {
      return pendingReleaseCount > 0;
    }
  }

  private long getWrittenFrames() {
    return isOutputPcm ? Util.ceilDivide(writtenPcmBytes, pcmFrameSize) : writtenEncodedFrames;
  }

  private int writeWithAvSync(AudioTrack audioTrack, ByteBuffer buffer, long presentationTimeUs) {
    int size = buffer.remaining();
    if (SDK_INT >= 26) {
      // The underlying platform AudioTrack writes AV sync headers directly.
      return audioTrack.write(
          buffer, size, AudioTrack.WRITE_NON_BLOCKING, presentationTimeUs * 1000);
    }
    if (avSyncHeader == null) {
      avSyncHeader = ByteBuffer.allocate(16);
      avSyncHeader.order(ByteOrder.BIG_ENDIAN);
      avSyncHeader.putInt(0x55550001);
    }
    if (bytesUntilNextAvSync == 0) {
      avSyncHeader.putInt(4, size);
      avSyncHeader.putLong(8, presentationTimeUs * 1000);
      avSyncHeader.position(0);
      bytesUntilNextAvSync = size;
    }
    int avSyncHeaderBytesRemaining = avSyncHeader.remaining();
    if (avSyncHeaderBytesRemaining > 0) {
      int result =
          audioTrack.write(avSyncHeader, avSyncHeaderBytesRemaining, AudioTrack.WRITE_NON_BLOCKING);
      if (result < 0) {
        bytesUntilNextAvSync = 0;
        return result;
      }
      if (result < avSyncHeaderBytesRemaining) {
        return 0;
      }
    }
    int result = audioTrack.write(buffer, size, AudioTrack.WRITE_NON_BLOCKING);
    if (result < 0) {
      bytesUntilNextAvSync = 0;
      return result;
    }
    bytesUntilNextAvSync -= result;
    return result;
  }

  private void maybeReportUnderrun() {
    if (listeners.isRunningOnCorrectThread() && hasPendingAudioTrackUnderruns()) {
      listeners.sendEvent(Listener::onUnderrun);
    }
  }

  private boolean hasPendingAudioTrackUnderruns() {
    int underrunCount = audioTrack.getUnderrunCount();
    boolean result = underrunCount > lastUnderrunCount;

    // If the AudioTrack unexpectedly resets the underrun count, we should update it silently.
    lastUnderrunCount = underrunCount;

    return result;
  }

  private static void releaseAudioTrackAsync(
      AudioTrack audioTrack, ListenerSet<Listener> listeners) {
    // AudioTrack.release can take some time, so we call it on a background thread. The background
    // thread is shared statically to avoid creating many threads when multiple players are released
    // at the same time.
    Handler audioTrackThreadHandler = Util.createHandlerForCurrentLooper();
    // Flush the audio track to avoid keeping state from previous playbacks (see b/22967293).
    // Offload tracks do not need flush before release and flushing them may clear buffers of a
    // subsequent track sharing the direct HAL stream (b/552739771). From API 29, AudioFlinger's
    // DirectOutputThread also unconditionally flushes the HAL stream when adding a new track even
    // if the previous track was already released (b/123082418).
    boolean skipFlush =
        SDK_INT >= 29
            && (Flags.isEnabled(Flags.FLAG_SKIP_AUDIO_TRACK_FLUSH_BEFORE_RELEASE)
                || audioTrack.isOffloadedPlayback());
    synchronized (releaseExecutorLock) {
      if (releaseExecutor == null) {
        releaseExecutor =
            Util.newSingleThreadScheduledExecutor("ExoPlayer:AudioTrackReleaseThread");
      }
      pendingReleaseCount++;
      Future<?> ignored =
          releaseExecutor.schedule(
              () -> {
                try {
                  if (!skipFlush) {
                    audioTrack.flush();
                  }
                  audioTrack.release();
                } finally {
                  if (audioTrackThreadHandler.getLooper().getThread().isAlive()) {
                    audioTrackThreadHandler.post(() -> {
                      if (listeners.isRunningOnCorrectThread()) {
                        listeners.sendEvent(Listener::onReleased);
                      }
                    });
                  }
                  synchronized (releaseExecutorLock) {
                    pendingReleaseCount--;
                    if (pendingReleaseCount == 0) {
                      checkNotNull(releaseExecutor).shutdown();
                      releaseExecutor = null;
                    }
                  }
                }
              },
              // We need to schedule the flush and release with a delay to ensure the audio system
              // can completely ramp down the audio output after the preceding pause.
              AUDIO_TRACK_VOLUME_RAMP_TIME_MS,
              MILLISECONDS);
    }
  }

  private static boolean isAudioTrackDeadObject(int status) {
    return status == AudioTrack.ERROR_DEAD_OBJECT || status == ERROR_NATIVE_DEAD_OBJECT;
  }

  private final class PositionTrackerListener implements AudioTrackPositionTracker.Listener {

    @Override
    public void onPositionFramesMismatch(
        long audioTimestampPositionFrames,
        long audioTimestampSystemTimeUs,
        long systemTimeUs,
        long playbackPositionUs) {
      String message =
          "Spurious audio timestamp (frame position mismatch): "
              + audioTimestampPositionFrames
              + ", "
              + audioTimestampSystemTimeUs
              + ", "
              + systemTimeUs
              + ", "
              + playbackPositionUs
              + ", "
              + getWrittenFrames();

      if (!MediaLibraryInfo.enableWorkarounds()) {
        throw new InvalidAudioTrackTimestampException(message);
      }
      Log.w(TAG, message);
    }

    @Override
    public void onSystemTimeUsMismatch(
        long audioTimestampPositionFrames,
        long audioTimestampSystemTimeUs,
        long systemTimeUs,
        long playbackPositionUs) {
      String message =
          "Spurious audio timestamp (system clock mismatch): "
              + audioTimestampPositionFrames
              + ", "
              + audioTimestampSystemTimeUs
              + ", "
              + systemTimeUs
              + ", "
              + playbackPositionUs
              + ", "
              + getWrittenFrames();

      if (!MediaLibraryInfo.enableWorkarounds()) {
        throw new InvalidAudioTrackTimestampException(message);
      }
      Log.w(TAG, message);
    }

    @Override
    public void onInvalidLatency(long latencyUs) {
      Log.w(TAG, "Ignoring impossibly large audio latency: " + latencyUs);
    }

    @Override
    public void onPositionAdvancing(long playoutStartSystemTimeMs) {
      if (listeners.isRunningOnCorrectThread()) {
        listeners.sendEvent(listener -> listener.onPositionAdvancing(playoutStartSystemTimeMs));
      }
    }
  }

  /**
   * Thrown when the audio track has provided a spurious timestamp, if {@link
   * MediaLibraryInfo#enableWorkarounds()} is false.
   */
  @UnstableApi
  public static final class InvalidAudioTrackTimestampException extends RuntimeException {

    /**
     * Creates a new invalid timestamp exception with the specified message.
     *
     * @param message The detail message for this exception.
     */
    private InvalidAudioTrackTimestampException(String message) {
      super(message);
    }
  }

  private static final class OnRoutingChangedListener {

    private final AudioTrack audioTrack;
    private final CapabilityChangeListener capabilityChangeListener;
    private final Handler playbackThreadHandler;

    private AudioRouting.@Nullable OnRoutingChangedListener listener;

    private OnRoutingChangedListener(
        AudioTrack audioTrack, CapabilityChangeListener capabilityChangeListener) {
      this.audioTrack = audioTrack;
      this.capabilityChangeListener = capabilityChangeListener;
      this.playbackThreadHandler = Util.createHandlerForCurrentLooper();
      this.listener = this::onRoutingChanged;
      audioTrack.addOnRoutingChangedListener(listener, playbackThreadHandler);
    }

    private void release() {
      audioTrack.removeOnRoutingChangedListener(checkNotNull(listener));
      listener = null;
    }

    private void onRoutingChanged(AudioRouting router) {
      if (listener == null) {
        // Stale event.
        return;
      }
      BackgroundExecutor.get()
          .execute(() -> {
            @Nullable AudioDeviceInfo routedDevice = router.getRoutedDevice();
            if (routedDevice != null) {
              playbackThreadHandler.post(() -> {
                if (listener == null) {
                  // Stale event.
                  return;
                }
                capabilityChangeListener.onRoutedDeviceChanged(routedDevice);
              });
            }
          });
    }
  }

  @RequiresApi(29)
  private final class StreamEventCallbackV29 {
    private final Handler handler;
    private final AudioTrack.StreamEventCallback callback;

    private StreamEventCallbackV29() {
      handler = Util.createHandlerForCurrentLooper();
      // Avoid StreamEventCallbackV29 inheriting directly from AudioTrack.StreamEventCallback as it
      // would cause a NoClassDefFoundError warning on load of DefaultAudioSink for SDK < 29.
      // See: https://github.com/google/ExoPlayer/issues/8058
      callback =
          new AudioTrack.StreamEventCallback() {
            @Override
            public void onDataRequest(AudioTrack track, int size) {
              listeners.sendEvent(Listener::onOffloadDataRequest);
            }

            @Override
            public void onPresentationEnded(AudioTrack track) {
              listeners.sendEvent(Listener::onOffloadPresentationEnded);
            }

            @Override
            public void onTearDown(AudioTrack track) {
              // The audio track was destroyed while in use. Thus a new AudioTrack needs to be
              // created and its buffer filled. Request this call explicitly in case ExoPlayer is
              // sleeping waiting for a data request.
              listeners.sendEvent(Listener::onOffloadDataRequest);
            }
          };
      audioTrack.registerStreamEventCallback(handler::post, callback);
    }

    private void unregister() {
      audioTrack.unregisterStreamEventCallback(callback);
      handler.removeCallbacksAndMessages(/* token= */ null);
    }
  }

  /* package */ static final class VolumeRampBuffer {
    private ByteBuffer buffer = AudioProcessor.EMPTY_BUFFER;

    public ByteBuffer get(int minCapacity) {
      if (buffer.capacity() < minCapacity) {
        buffer = ByteBuffer.allocateDirect(minCapacity).order(ByteOrder.nativeOrder());
      }
      return buffer;
    }

    public void release() {
      buffer = AudioProcessor.EMPTY_BUFFER;
    }

    @VisibleForTesting
    /* package */ ByteBuffer getBuffer() {
      return buffer;
    }
  }
}
