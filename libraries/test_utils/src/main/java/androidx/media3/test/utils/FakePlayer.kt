/*
 * Copyright 2025 The Android Open Source Project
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

package androidx.media3.test.utils

import android.os.Looper
import android.util.Pair
import androidx.media3.common.AdPlaybackState
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.CommandCheckingForwardingPlayer
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.SimpleBasePlayer.MediaItemData
import androidx.media3.common.SimpleBasePlayer.PeriodData
import androidx.media3.common.SimpleBasePlayer.PositionSupplier
import androidx.media3.common.SimpleBasePlayer.State
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.common.util.Util.getAvailableCommands
import androidx.media3.common.util.Util.msToUs
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.errorprone.annotations.CanIgnoreReturnValue
import kotlinx.coroutines.test.TestCoroutineScheduler

/**
 * A fake [Player] backed by [SimpleBasePlayer] to simulate realistic playback scenarios for
 * testing.
 */
@UnstableApi
class FakePlayer
private constructor(
  private val innerPlayer: InnerSimpleBasePlayer,
  throwWhenCommandUnavailable: Boolean,
) :
  ForwardingPlayer(
    if (throwWhenCommandUnavailable) CommandCheckingForwardingPlayer(innerPlayer) else innerPlayer
  ) {

  /** Creates a [FakePlayer] with default configuration. */
  constructor() : this(playbackState = Player.STATE_IDLE)

  /**
   * Creates a [FakePlayer].
   *
   * @param playbackState The initial playback state of the player.
   * @param playWhenReady Whether playback should start automatically when ready.
   * @param playlist The initial list of media items to play.
   * @param playbackSpeed The initial playback speed.
   * @param trackSelectionParameters The initial track selection parameters.
   * @param bufferingDelayMs The time spent in [Player.STATE_BUFFERING] when preparing or seeking,
   *   in milliseconds. A value of zero will result in the player transitioning directly to
   *   [Player.STATE_READY] without entering [Player.STATE_BUFFERING]. Must not be negative.
   * @param throwWhenCommandUnavailable Whether calling a command-gated player method (both mutators
   *   and `COMMAND_GET_*` getters) when its corresponding [Player.Command] is unavailable throws an
   *   [IllegalStateException] via [CommandCheckingForwardingPlayer].
   */
  constructor(
    playbackState: @Player.State Int = Player.STATE_IDLE,
    playWhenReady: Boolean = false,
    playlist: List<MediaItemData> = ImmutableList.of(),
    playbackSpeed: Float = 1f,
    trackSelectionParameters: TrackSelectionParameters = TrackSelectionParameters.DEFAULT,
    bufferingDelayMs: Long = 100,
    throwWhenCommandUnavailable: Boolean = false,
  ) : this(
    innerPlayer =
      InnerSimpleBasePlayer(
        playbackState = playbackState,
        playWhenReady = playWhenReady,
        playlist = playlist,
        playbackSpeed = playbackSpeed,
        trackSelectionParameters = trackSelectionParameters,
        bufferingDelayMs = bufferingDelayMs,
      ),
    throwWhenCommandUnavailable = throwWhenCommandUnavailable,
  )

  /**
   * A builder for [FakePlayer] instances, mirroring the constructor parameters for Java callers
   * where Kotlin default/named arguments are unavailable.
   */
  class Builder {
    private var playbackState: @Player.State Int = Player.STATE_IDLE
    private var playWhenReady: Boolean = false
    private var playlist: List<MediaItemData> = emptyList()
    private var playbackSpeed: Float = 1f
    private var trackSelectionParameters: TrackSelectionParameters =
      TrackSelectionParameters.DEFAULT
    private var bufferingDelayMs: Long = 100
    private var throwWhenCommandUnavailable: Boolean = false

    /** Sets the initial [Player.State] of the player. Default is [Player.STATE_IDLE]. */
    @CanIgnoreReturnValue
    fun setPlaybackState(playbackState: @Player.State Int): Builder {
      this.playbackState = playbackState
      return this
    }

    /** Sets whether playback should start automatically when ready. Default is `false`. */
    @CanIgnoreReturnValue
    fun setPlayWhenReady(playWhenReady: Boolean): Builder {
      this.playWhenReady = playWhenReady
      return this
    }

    /**
     * Sets the initial list of [MediaItemData] items in the playlist. Default is an empty list.
     *
     * All items in the playlist must have unique [MediaItemData.uid] values. If the playlist is
     * empty, the initial playback state must be either [Player.STATE_IDLE] or [Player.STATE_ENDED].
     */
    @CanIgnoreReturnValue
    fun setPlaylist(playlist: List<MediaItemData>): Builder {
      this.playlist = playlist.toList()
      return this
    }

    /** Sets the initial playback speed. Default is `1f`. Must be greater than `0`. */
    @CanIgnoreReturnValue
    fun setPlaybackSpeed(playbackSpeed: Float): Builder {
      require(playbackSpeed > 0)
      this.playbackSpeed = playbackSpeed
      return this
    }

    /**
     * Sets the initial [TrackSelectionParameters]. Default is [TrackSelectionParameters.DEFAULT].
     */
    @CanIgnoreReturnValue
    fun setTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters): Builder {
      this.trackSelectionParameters = trackSelectionParameters
      return this
    }

    /**
     * Sets the time spent in [Player.STATE_BUFFERING] when preparing or seeking, in milliseconds.
     * Default is `100`.
     *
     * A value of zero will result in the player transitioning directly to [Player.STATE_READY]
     * without entering [Player.STATE_BUFFERING]. Must not be negative.
     */
    @CanIgnoreReturnValue
    fun setBufferingDelayMs(bufferingDelayMs: Long): Builder {
      require(bufferingDelayMs >= 0)
      this.bufferingDelayMs = bufferingDelayMs
      return this
    }

    /**
     * Sets whether calling a command-gated player method (both mutators and `COMMAND_GET_*`
     * getters) when its corresponding [Player.Command] is unavailable throws an
     * [IllegalStateException] via [CommandCheckingForwardingPlayer]. Default is `false`.
     */
    @CanIgnoreReturnValue
    fun setThrowWhenCommandUnavailable(throwWhenCommandUnavailable: Boolean): Builder {
      this.throwWhenCommandUnavailable = throwWhenCommandUnavailable
      return this
    }

    /** Builds a [FakePlayer] with the configured properties. */
    fun build(): FakePlayer =
      FakePlayer(
        playbackState = playbackState,
        playWhenReady = playWhenReady,
        playlist = playlist,
        playbackSpeed = playbackSpeed,
        trackSelectionParameters = trackSelectionParameters,
        bufferingDelayMs = bufferingDelayMs,
        throwWhenCommandUnavailable = throwWhenCommandUnavailable,
      )
  }

  /** Whether the player is released */
  @JvmField var released: Boolean = false

  /** Current video output */
  val videoOutput: Any?
    get() = innerPlayer.videoOutput

  init {
    innerPlayer.onRelease = { released = true }
  }

  /**
   * Sets the {@linkplain Player.State state} of the player.
   *
   * If the playlist is empty, the state must be either [Player.STATE_IDLE] or [Player.STATE_ENDED].
   *
   * @param playbackState The [Player.State] of the player.
   */
  fun setPlaybackState(playbackState: @Player.State Int) {
    innerPlayer.setPlaybackState(playbackState)
  }

  /**
   * Sets the current content playback position in milliseconds.
   *
   * @param positionMs The current content playback position in milliseconds, or [C.TIME_UNSET] to
   *   indicate the default start position.
   */
  fun setPosition(positionMs: Long) {
    innerPlayer.setPosition(positionMs)
  }

  /**
   * Sets the current ad playback position in milliseconds.
   *
   * @param positionMs The current ad playback position in milliseconds. The value is unused if no
   *   ad is playing.
   */
  fun setAdPosition(positionMs: Long) {
    innerPlayer.setAdPosition(positionMs)
  }

  /**
   * Sets the [PositionSupplier] for the current content playback position using extrapolation.
   * Start and elapsed time are measured using the [TestCoroutineScheduler], and playback speed is
   * taken into account.
   *
   * Note, that this approach only works
   * * for a single media item (does not consider current item's duration and playlist length)
   * * assuming the Player is playing when it is set (the position stops advancing when playback
   *   stops and doesn't restart on resume; discontinuities are ignored)
   * * assuming the playback speed does not change after the supplier is set
   */
  fun setPositionSupplierDrivenBy(testScheduler: TestCoroutineScheduler) {
    innerPlayer.setPositionSupplierDrivenBy(testScheduler)
  }

  /**
   * Sets the buffered content playback position in milliseconds.
   *
   * @param bufferedPositionMs The buffered content playback position in milliseconds.
   */
  fun setBufferedPositionMs(bufferedPositionMs: Long) {
    innerPlayer.setBufferedPositionMs(bufferedPositionMs)
  }

  /**
   * Sets the current cues.
   *
   * @param cues The current cues.
   */
  fun setCurrentCues(cues: CueGroup) {
    innerPlayer.setCurrentCues(cues)
  }

  /**
   * Sets the duration of the media item in the playlist, in milliseconds.
   *
   * If the media item has a single explicit period (see [setOriginalDuration]), the period's
   * duration is updated accordingly while its original duration is kept.
   *
   * @param uid Unique id of the media item whose duration is being set, its single period's
   *   [androidx.media3.common.Timeline.getUidOfPeriod], or its [MediaItem.mediaId] if the item was
   *   added without an explicit [MediaItemData.uid].
   * @param durationMs The duration of the media item, in milliseconds, or [C.TIME_UNSET] if
   *   unknown.
   */
  fun setDuration(uid: Any, durationMs: Long) {
    innerPlayer.setDuration(uid, durationMs)
  }

  /**
   * Sets the original duration of the single period of the media item in the playlist, in
   * milliseconds, as reported by [androidx.media3.common.Timeline.Period.originalDurationUs].
   *
   * This models a media item that is played through a `ClippingMediaSource`: the duration of the
   * media item (see [setDuration]) is the clipped duration, whereas the original duration is the
   * duration of the whole underlying media before any clipping. The duration of the media item is
   * not changed by this method.
   *
   * @param uid Unique id of the media item whose original duration is being set, its single
   *   period's [androidx.media3.common.Timeline.getUidOfPeriod], or its [MediaItem.mediaId] if the
   *   item was added without an explicit [MediaItemData.uid].
   * @param originalDurationMs The original duration of the media item's single period before any
   *   clipping, in milliseconds, or [C.TIME_UNSET] if unknown.
   */
  fun setOriginalDuration(uid: Any, originalDurationMs: Long) {
    innerPlayer.setOriginalDuration(uid, originalDurationMs)
  }

  /**
   * Sets the [AdPlaybackState] of the single period of the media item in the playlist.
   *
   * @param uid Unique id of the media item whose ad playback state is being set, its single
   *   period's [androidx.media3.common.Timeline.getUidOfPeriod], or its [MediaItem.mediaId] if the
   *   item was added without an explicit [MediaItemData.uid].
   * @param adPlaybackState The [AdPlaybackState] to set on the single period.
   */
  fun setAdPlaybackState(uid: Any, adPlaybackState: AdPlaybackState) {
    innerPlayer.setAdPlaybackState(uid, adPlaybackState)
  }

  /**
   * Sets the current video size.
   *
   * @param videoSize The current video size.
   */
  fun setVideoSize(videoSize: VideoSize) {
    innerPlayer.setVideoSize(videoSize)
  }

  /**
   * Sets the [Player.seekBack] increment in milliseconds.
   *
   * @param seekBackIncrementMs The [Player.seekBack] increment in milliseconds.
   */
  fun setSeekBackIncrementMs(seekBackIncrementMs: Long) {
    innerPlayer.setSeekBackIncrementMs(seekBackIncrementMs)
  }

  /**
   * Sets the [Player.seekForward] increment in milliseconds.
   *
   * @param seekForwardIncrementMs The [Player.seekForward] increment in milliseconds.
   */
  fun setSeekForwardIncrementMs(seekForwardIncrementMs: Long) {
    innerPlayer.setSeekForwardIncrementMs(seekForwardIncrementMs)
  }

  /**
   * Sets the last error that caused playback to fail.
   *
   * Note that the player's state must be [Player.STATE_IDLE] when an error is set. If an error is
   * provided and the player is not currently in [Player.STATE_IDLE], this method will automatically
   * update the playback state to [Player.STATE_IDLE].
   *
   * @param playerError The last error that caused playback to fail, or null if there is no error.
   */
  fun setPlayerError(playerError: PlaybackException?) {
    innerPlayer.setPlayerError(playerError)
  }

  /**
   * Sets the playback suppression reason.
   *
   * @param playbackSuppressionReason The playback suppression reason.
   */
  fun setPlaybackSuppressionReason(
    playbackSuppressionReason: @Player.PlaybackSuppressionReason Int
  ) {
    innerPlayer.setPlaybackSuppressionReason(playbackSuppressionReason)
  }

  /**
   * Sets whether a frame has been rendered for the first time since setting the surface, a
   * rendering reset, or since the stream being rendered was changed.
   */
  fun renderFirstFrame(newlyRenderedFirstFrame: Boolean) {
    innerPlayer.renderFirstFrame(newlyRenderedFirstFrame)
  }

  /** Remove commands from those already available to the player. */
  fun removeCommands(vararg commands: @Player.Command Int) {
    innerPlayer.removeCommands(commands)
  }

  /** Add commands to those already available to the player. */
  fun addCommands(vararg commands: @Player.Command Int) {
    innerPlayer.addCommands(commands)
  }

  /**
   * Sets the [Tracks] of the current media item.
   *
   * @param tracks The [Tracks] to set.
   */
  fun setTracks(tracks: Tracks) {
    innerPlayer.setTracks(tracks)
  }

  /** Sets the [DeviceInfo] of the player. */
  fun setDeviceInfo(deviceInfo: DeviceInfo) {
    innerPlayer.setDeviceInfo(deviceInfo)
  }

  /**
   * Sets the current ad being played.
   *
   * @param adGroupIndex The index of the ad group being played, or [C.INDEX_UNSET] if no ad is
   *   playing.
   * @param adIndexInAdGroup The index of the ad within the ad group being played, or
   *   [C.INDEX_UNSET] if no ad is playing.
   * @param adPositionMs The current ad playback position in milliseconds. Unused if no ad is
   *   playing.
   */
  @JvmOverloads
  fun setCurrentAd(adGroupIndex: Int, adIndexInAdGroup: Int, adPositionMs: Long = 0L) {
    innerPlayer.setCurrentAd(adGroupIndex, adIndexInAdGroup, adPositionMs)
  }
}

private class InnerSimpleBasePlayer(
  playbackState: @Player.State Int,
  playWhenReady: Boolean,
  playlist: List<MediaItemData>,
  playbackSpeed: Float,
  trackSelectionParameters: TrackSelectionParameters,
  private val bufferingDelayMs: Long,
) : SimpleBasePlayer(Looper.myLooper()!!) {

  private val handler = Util.createHandlerForCurrentLooper()

  /**
   * The state returned by [getState]. Assigning a state that stops playback updates its content or
   * ad position to where playback stopped, as with a real player.
   */
  private var state: State =
    State.Builder()
      .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
      .setPlaybackState(playbackState)
      .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
      .setPlaylist(playlist)
      .setPlaybackParameters(PlaybackParameters(playbackSpeed))
      .setTrackSelectionParameters(trackSelectionParameters)
      .setDeviceInfo(DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_LOCAL).build())
      .build()
    set(value) {
      val freezeContent = field.isContentAdvancing && !value.isContentAdvancing
      val freezeAd = field.isAdAdvancing && !value.isAdAdvancing
      field =
        if (freezeContent || freezeAd) {
          value
            .buildUpon()
            .apply {
              if (freezeContent) {
                setContentPositionMs(value.contentPositionMsSupplier.get())
              }
              if (freezeAd) {
                setAdPositionMs(value.adPositionMsSupplier.get())
              }
            }
            .build()
        } else {
          value
        }
    }

  var videoOutput: Any? = null
    private set

  var onRelease: (() -> Unit)? = null

  init {
    require(bufferingDelayMs >= 0)
    updateAvailableSeekCommands()
    invalidateState()
  }

  fun setPlaybackState(playbackState: @Player.State Int) {
    setState { setPlaybackState(playbackState) }
  }

  fun setPosition(positionMs: Long) {
    setState { setContentPositionMs(positionMs) }
  }

  fun setAdPosition(positionMs: Long) {
    setState { setAdPositionMs(positionMs) }
  }

  fun setPositionSupplierDrivenBy(testScheduler: TestCoroutineScheduler) {
    check(state.playlist.size == 1) { "Playlist must contain exactly one item" }
    check(isPlaying) { "Player must be playing" }
    val startTime = testScheduler.timeSource.markNow()
    val currentPositionMs = currentPosition
    val positionSupplier = {
      val elapsedTime = testScheduler.timeSource.markNow().minus(startTime)
      currentPositionMs + (elapsedTime * playbackParameters.speed.toDouble()).inWholeMilliseconds
    }
    setState { setContentPositionMs(positionSupplier) }
  }

  fun setBufferedPositionMs(bufferedPositionMs: Long) {
    setState { setContentBufferedPositionMs { bufferedPositionMs } }
  }

  fun setCurrentCues(cues: CueGroup) {
    setState { setCurrentCues(cues) }
  }

  fun setDuration(uid: Any, durationMs: Long) {
    updateSinglePeriodMediaItemData(uid) { mediaItemData ->
      val durationUs = msToUs(durationMs)
      val builder = mediaItemData.buildUpon().setDurationUs(durationUs)
      if (mediaItemData.periods.size == 1) {
        val periodDurationUs =
          getPeriodDurationUs(mediaItemData.positionInFirstPeriodUs, durationUs)
        builder.setPeriods(
          listOf(mediaItemData.periods[0].buildUpon().setDurationUs(periodDurationUs).build())
        )
      }
      builder.build()
    }
  }

  fun setOriginalDuration(uid: Any, originalDurationMs: Long) {
    updateSinglePeriod(uid) { setOriginalDurationUs(msToUs(originalDurationMs)) }
  }

  fun setAdPlaybackState(uid: Any, adPlaybackState: AdPlaybackState) {
    updateSinglePeriod(uid) { setAdPlaybackState(adPlaybackState) }
  }

  fun setVideoSize(videoSize: VideoSize) {
    setState { setVideoSize(videoSize) }
  }

  fun setSeekBackIncrementMs(seekBackIncrementMs: Long) {
    setState { setSeekBackIncrementMs(seekBackIncrementMs) }
  }

  fun setSeekForwardIncrementMs(seekForwardIncrementMs: Long) {
    setState { setSeekForwardIncrementMs(seekForwardIncrementMs) }
  }

  fun setPlayerError(playerError: PlaybackException?) {
    setState {
      if (playerError != null) {
        setPlaybackState(Player.STATE_IDLE)
      }
      setPlayerError(playerError)
    }
  }

  fun setPlaybackSuppressionReason(
    playbackSuppressionReason: @Player.PlaybackSuppressionReason Int
  ) {
    setState { setPlaybackSuppressionReason(playbackSuppressionReason) }
  }

  fun renderFirstFrame(newlyRenderedFirstFrame: Boolean) {
    setState {
      setNewlyRenderedFirstFrame(newlyRenderedFirstFrame)
    } // flushes EVENT_RENDERED_FIRST_FRAME
    setState(invalidate = false) { setNewlyRenderedFirstFrame(false) }
  }

  fun removeCommands(commands: IntArray) {
    // It doesn't seem possible to propagate the @IntDef annotation through Kotlin's spread operator
    // in a way that lint understands.
    @Suppress("WrongConstant")
    setState {
      setAvailableCommands(state.availableCommands.buildUpon().removeAll(*commands).build())
    }
  }

  fun addCommands(commands: IntArray) {
    // It doesn't seem possible to propagate the @IntDef annotation through Kotlin's spread operator
    // in a way that lint understands.
    @Suppress("WrongConstant")
    setState { setAvailableCommands(state.availableCommands.buildUpon().addAll(*commands).build()) }
  }

  fun setTracks(tracks: Tracks) {
    val index = currentMediaItemIndex
    val playlist = state.playlist
    if (index < 0 || index >= playlist.size) {
      return
    }
    val modifiedPlaylist = playlist.toMutableList()
    modifiedPlaylist[index] = modifiedPlaylist[index].buildUpon().setTracks(tracks).build()
    setState { setPlaylist(modifiedPlaylist) }
  }

  fun setDeviceInfo(deviceInfo: DeviceInfo) {
    setState { setDeviceInfo(deviceInfo) }
  }

  fun setCurrentAd(adGroupIndex: Int, adIndexInAdGroup: Int, adPositionMs: Long) {
    updateState { setCurrentAd(adGroupIndex, adIndexInAdGroup).setAdPositionMs(adPositionMs) }
    if (state.availableCommands != availableCommands) {
      invalidateState()
    }
  }

  private fun updateSinglePeriod(uid: Any, update: PeriodData.Builder.() -> Unit) {
    updateSinglePeriodMediaItemData(uid) { mediaItemData ->
      val periodDurationUs =
        getPeriodDurationUs(mediaItemData.positionInFirstPeriodUs, mediaItemData.durationUs)
      val periodBuilder =
        mediaItemData.periods.singleOrNull()?.buildUpon()
          ?: PeriodData.Builder(mediaItemData.uid)
            .setDurationUs(periodDurationUs)
            .setIsPlaceholder(mediaItemData.isPlaceholder)
      mediaItemData.buildUpon().setPeriods(listOf(periodBuilder.apply(update).build())).build()
    }
  }

  private fun getPeriodDurationUs(positionInFirstPeriodUs: Long, durationUs: Long): Long =
    if (durationUs == C.TIME_UNSET) C.TIME_UNSET else positionInFirstPeriodUs + durationUs

  private fun updateSinglePeriodMediaItemData(uid: Any, update: (MediaItemData) -> MediaItemData) {
    val playlist = state.playlist
    val index =
      playlist
        .indexOfFirst {
          it.uid == uid || (it.periods.size == 1 && Pair.create(it.uid, it.periods[0].uid) == uid)
        }
        .takeIf { it != -1 } ?: playlist.indexOfFirst { it.mediaItem.mediaId == uid }
    if (index == -1) {
      throw IllegalArgumentException("Playlist does not contain item with uid: $uid")
    }
    val mediaItemData = playlist[index]
    require(mediaItemData.periods.size <= 1) {
      "Media item with uid $uid must have at most one period"
    }
    val modifiedPlaylist = playlist.toMutableList()
    modifiedPlaylist[index] = update(mediaItemData)
    setState { setPlaylist(modifiedPlaylist) }
  }

  private fun setState(invalidate: Boolean = true, block: State.Builder.() -> Unit) {
    state = state.buildUpon().apply(block).build()
    if (invalidate) {
      invalidateState()
    }
  }

  private fun updateState(block: State.Builder.() -> Unit) {
    state = state.buildUpon().apply(block).build()
    invalidateState() // propagate the change from `block` to SimpleBasePlayer.state
    updateAvailableSeekCommands() // operates on Player (SimpleBasePlayer.state), not local state
  }

  override fun getState(): State = state

  override fun handleSetPlayWhenReady(playWhenReady: Boolean) = handleStateUpdate {
    setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
  }

  override fun handlePrepare() = handleStateUpdate {
    val resultingState: @Player.State Int
    if (state.timeline.isEmpty) {
      resultingState = STATE_ENDED
    } else if (bufferingDelayMs > 0) {
      resultingState = STATE_BUFFERING
      handler.postDelayed({ updateState { setPlaybackState(STATE_READY) } }, bufferingDelayMs)
    } else {
      resultingState = STATE_READY
    }
    setPlayerError(null).setPlaybackState(resultingState)
  }

  override fun handleRelease(): ListenableFuture<*> {
    onRelease?.invoke()
    return Futures.immediateVoidFuture()
  }

  override fun handleStop() = handleStateUpdate {
    setPlaybackState(STATE_IDLE)
      .setTotalBufferedDurationMs(PositionSupplier.ZERO)
      .setAdBufferedPositionMs(state.adPositionMsSupplier)
      .setIsLoading(false)
  }

  override fun handleSetMediaItems(
    mediaItems: MutableList<MediaItem>,
    startIndex: Int,
    startPositionMs: Long,
  ) = handleStateUpdate {
    if (mediaItems.isEmpty() && playbackState != STATE_IDLE) {
      // We transition into ENDED because the player was not IDLE, and it's illegal
      // for the playlist to be empty while the state is not IDLE or ENDED.
      setPlaybackState(STATE_ENDED)
    }

    setPlaylist(mediaItems.map { MediaItemData.Builder(Any()).setMediaItem(it).build() })
      .setContentPositionMs(startPositionMs)
      .setCurrentMediaItemIndex(startIndex)
  }

  override fun handleReplaceMediaItems(
    fromIndex: Int,
    toIndex: Int,
    mediaItems: MutableList<MediaItem>,
  ) = handleStateUpdate {
    require(toIndex - fromIndex == mediaItems.size) {
      "FakePlayer only supports 1-to-1 item replacement."
    }
    val modifiedPlaylist = state.playlist.toMutableList()
    for (i in mediaItems.indices) {
      modifiedPlaylist[fromIndex + i] =
        modifiedPlaylist[fromIndex + i].buildUpon().setMediaItem(mediaItems[i]).build()
    }
    setPlaylist(modifiedPlaylist)
  }

  override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: @Player.Command Int) =
    handleStateUpdate {
      if (playbackState != STATE_IDLE) {
        val resultingState: @Player.State Int
        if (state.timeline.isEmpty) {
          resultingState = STATE_ENDED
        } else if (bufferingDelayMs > 0) {
          resultingState = STATE_BUFFERING
          handler.postDelayed({ updateState { setPlaybackState(STATE_READY) } }, bufferingDelayMs)
        } else {
          resultingState = STATE_READY
        }
        setPlaybackState(resultingState)
      }
      setCurrentMediaItemIndex(mediaItemIndex).setContentPositionMs(positionMs)
    }

  override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean) = handleStateUpdate {
    setShuffleModeEnabled(shuffleModeEnabled)
  }

  override fun handleSetRepeatMode(repeatMode: Int) = handleStateUpdate {
    setRepeatMode(repeatMode)
  }

  override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters) =
    handleStateUpdate {
      setPlaybackParameters(playbackParameters)
    }

  override fun handleSetTrackSelectionParameters(
    trackSelectionParameters: TrackSelectionParameters
  ) = handleStateUpdate { setTrackSelectionParameters(trackSelectionParameters) }

  override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
    this.videoOutput = videoOutput
    return Futures.immediateVoidFuture()
  }

  override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
    if (videoOutput == null || videoOutput == this.videoOutput) {
      this.videoOutput = null
    }
    return Futures.immediateVoidFuture()
  }

  override fun handleSetVolume(volume: Float, volumeOperationType: @C.VolumeOperationType Int) =
    handleStateUpdate {
      setVolume(volume)
    }

  override fun handleSetAudioAttributes(
    audioAttributes: AudioAttributes,
    handleAudioFocus: Boolean,
  ) = handleStateUpdate { setAudioAttributes(audioAttributes) }

  override fun handleSetPlaylistMetadata(playlistMetadata: MediaMetadata) = handleStateUpdate {
    setPlaylistMetadata(playlistMetadata)
  }

  private fun handleStateUpdate(stateUpdate: State.Builder.() -> Unit): ListenableFuture<*> {
    updateState(stateUpdate)
    return Futures.immediateVoidFuture()
  }

  /**
   * Potentially remove/add COMMAND_SEEK_* due to the nature of the current media or the location in
   * the playlist by delegating to `Util's getAvailableCommands`. Respect the existing non-seek
   * commands and don't rely on a set of always available commands to let the TestPlayer consumer
   * have more control when removing commands for good.
   */
  private fun updateAvailableSeekCommands() {
    state =
      state
        .buildUpon()
        .setAvailableCommands(
          state.availableCommands
            .buildUpon()
            .removeAll(*ALL_SEEK_COMMANDS)
            .addAll(
              getAvailableCommands(
                /* player= */ this,
                /* permanentAvailableCommands = */ Player.Commands.Builder().build(),
              )
            )
            .build()
        )
        .build()
  }
}

private val ALL_SEEK_COMMANDS =
  intArrayOf(
    Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
    Player.COMMAND_SEEK_BACK,
    Player.COMMAND_SEEK_FORWARD,
  )

private val State.isAdvancing: Boolean
  get() =
    playWhenReady &&
      playbackState == Player.STATE_READY &&
      playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

/** Whether [SimpleBasePlayer] extrapolates the content position in this state. */
private val State.isContentAdvancing: Boolean
  get() = isAdvancing && currentAdGroupIndex == C.INDEX_UNSET

/** Whether [SimpleBasePlayer] extrapolates the ad position in this state. */
private val State.isAdAdvancing: Boolean
  get() = isAdvancing && currentAdGroupIndex != C.INDEX_UNSET
