# Release notes

### Unreleased changes

*   Common Library:
    *   Add `CommandCheckingForwardingPlayer`, a `ForwardingPlayer` subclass
        that throws `IllegalStateException` when a method is called without its
        required `Player.Command` available (including `COMMAND_GET_*` getters
        and distinguishing `COMMAND_SET_MEDIA_ITEM` from
        `COMMAND_CHANGE_MEDIA_ITEMS`).
    *   Remove `SimpleBasePlayer.setThrowWhenCommandUnavailable(boolean)`. Wrap
        the `Player` in `CommandCheckingForwardingPlayer` instead to enforce
        command availability for external callers.
    *   Validate RFC 3986 URI scheme syntax in `UriUtil.isAbsolute()` and
        `UriUtil.resolve()`, so relative references with colons that do not
        start with a valid scheme (such as `2026-12-02T15:35:47.ts`) are no
        longer misclassified as absolute URIs.
    *   Cap uncompressed output in `Util.inflate()` and `Util.maybeInflate()` to
        10 MiB to avoid excessive memory allocation on oversized zlib streams,
        and add a `Util.inflate()` overload accepting a custom maximum output
        size.
    *   Fix an issue where `StuckPlayerDetector.release()` could leave delayed
        timeout messages queued on the application `Looper` when pending player
        events were flushed during listener removal, retaining
        `StuckPlayerDetector` and the `Player` until the timeout elapsed.
    *   Add an `AudioBecomingNoisyManager` constructor taking a `Player` and a
        `release()` method so it automatically observes player state.
    *   Trigger `Player.Listener.onTracksChanged` on period transitions in
        `SimpleBasePlayer` even when the new period has equal non-empty
        `Tracks`, matching `ExoPlayer` and the documented `Player.Listener`
        contract.
    *   Fix an issue in `PlayerPool` where a yielded player could be dropped
        from the pool if a suspended `acquire()` is cancelled before resuming.
        Also prevent `acquire()` from returning an already-released player if
        `release()` is called before it resumes.
    *   Fix `IllegalArgumentException`s in `AdPlaybackState` and
        `AdPlaybackState.AdGroup` when skipping an ad group with an unset ad
        count via `withSkippedAdGroup()` or `withAllAdsSkipped()` after setting
        per-ad metadata (such as `SkipInfo`, a `MediaItem`, or an ad state), or
        when setting an ad ID via `withAdId()` at an index beyond the current ad
        count (for example, before calling `withAdCount()`).
*   ExoPlayer:
    *   Add support for dynamic scheduling in `TextRenderer` to better align
        scheduling work and CPU wake-cycles to when `CuesWithTiming` subtitle
        cues change or can be read. You can enable this using
        `Flags.enableFlag(Flags.FLAG_TEXT_RENDERER_DURATION_TO_PROGRESS)`.
    *   Fix an issue where the playback thread stops responding when an
        `ExternallyLoadedMediaSource` (for example an image loaded via
        `ExternalLoader`) is combined with other sources in a
        `MergingMediaSource` while the external load is pending or has failed.
    *   Add
        `DefaultPreloadManager.Builder.setRemoveCachedContentOnSourceRelease()`
        to allow retaining cached content when managed sources are released from
        `DefaultPreloadManager`.
    *   Fix an issue where `DefaultPreloadManager.release()` could drop pending
        pre-cache cleanup or cancellation tasks.
    *   Fix an issue where calling `Player.replaceMediaItem` (or
        `replaceMediaItems`) could revert `Player.getCurrentMediaItem()` and
        `Timeline.Window.mediaItem` back to the previous `MediaItem` when using
        `AdsMediaSource`, `MergingMediaSource`,
        `ServerSideAdInsertionMediaSource`, or `PreloadMediaSource`, or when
        reusing a `MediaSource` across multiple playlist items.
    *   Fix renderer error handling during per-stream read-ahead when
        `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is enabled, avoiding uncaught
        exceptions when disabling or resetting a failing renderer and avoiding a
        spurious automatic transition when a renderer fails on the currently
        playing period.
    *   Avoid disabling unaffected renderers on track reselections during
        per-stream read-ahead when `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is
        enabled.
    *   Limit per-stream early reading-period advancement to 3 seconds before
        the next period when `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is
        enabled.
    *   Fix an `IllegalArgumentException` in `ConcatenatingMediaSource2` when a
        non-first source with a non-zero first-period offset (for example, a
        clipped `MediaSource` in `CompositionPlayer`) finishes preparing while
        its placeholder period is already active. This is guarded by
        `Flags.FLAG_UPDATE_CONCATENATED_INITIAL_PERIOD_OFFSET`, which is enabled
        in canary mode.
    *   Fix an issue where skipping or failing to load an ad in a multi-ad group
        skipped all remaining ads in the group when
        `ExoPlayer.setEnforceAdPlaybackOnTimelineRefresh` is `false`
        ([#3603](https://github.com/androidx/media/issues/3603)).
    *   Avoid disabling unaffected renderers on in-period seeks during
        per-stream read-ahead when `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is
        enabled.
    *   Support dynamic runtime changes to `LoadControl` back buffer settings
        (`getBackBufferDurationUs(PlayerId)` and
        `retainBackBufferFromKeyframe(PlayerId)`)
        ([#3615](https://github.com/androidx/media/issues/3615)).
    *   Fix an issue where ExoPlayer with `setPauseAtEndOfMediaItems(true)`
        could read into the next media item before pausing when a media item
        ends with a period shorter than the renderer read-ahead distance
        ([#3583](https://github.com/androidx/media/issues/3583)).
    *   Fix race conditions in `DefaultPreloadManager` and `PreloadMediaSource`
        when stopping pre-caching, cancelling queued preloads across threads, or
        handing off a still-preparing `MediaPeriod` to the player, and stop
        active preloading or pre-caching when a media item is preempted by a
        higher-priority item during `invalidate()` (guarded by
        `Flags.FLAG_STOP_PREEMPTED_PRELOADING`, which is enabled in canary
        mode).
    *   Throw `IllegalStateException` if `BasePreloadManager` or
        `DefaultPreloadManager` state is modified re-entrantly from
        `TargetPreloadStatusControl.getTargetPreloadStatus()`.
    *   Fix an issue where a timeline refresh during a multi-ad group could
        abandon the remaining ads when
        `ExoPlayer.setEnforceAdPlaybackOnTimelineRefresh` is `false` and an
        earlier ad in the group had not yet been marked as played
        ([#3627](https://github.com/androidx/media/issues/3627)).
    *   Fix an issue on API 35+ where releasing or updating the audio session ID
        for a reclaimed or reconfigured audio `MediaCodec` could throw in
        `LoudnessCodecController`.
    *   Fix an issue on API 30 to 32 where releasing a reclaimed or errored
        `MediaCodec` could throw `IllegalStateException` from
        `MediaCodec.stop()`.
    *   Work around a memory leak on Fire TV Stick 4K 2nd gen (`AFTKM`) when
        switching from a `PlaceholderSurface` to a video `Surface`
        ([#3634](https://github.com/androidx/media/issues/3634)).
    *   Limit automatic audio becoming noisy handling to active, audible
        playback. This is guarded by
        `Flags.FLAG_HANDLE_AUDIO_BECOMING_NOISY_ONLY_WHEN_PLAYING`, which is
        enabled in canary mode.
    *   Keep tracks disabled by `ScrubbingModeParameters.disabledTrackTypes`
        logically selected in `Player.getCurrentTracks()` and avoid
        `Player.Listener.onTracksChanged` callbacks on scrubbing mode
        transitions. This is guarded by
        `Flags.FLAG_KEEP_TRACKS_SELECTED_DURING_SCRUBBING`, which is enabled in
        canary mode.
    *   Limit playlist preloading memory in
        `DefaultLoadControl.shouldContinuePreloading()` based on
        `targetBufferBytes` and available heap headroom, and release preloaded
        periods in `ExoPlayer` if active loading is blocked on memory with an
        empty buffer. This is guarded by
        `Flags.FLAG_LIMIT_PLAYLIST_PRELOAD_BUFFER_BYTES`, which is enabled in
        canary mode.
    *   Allow `BandwidthMeter.getBitrateEstimate()` to return `C.RATE_UNSET_INT`
        when no estimate is available (including for `BandwidthMeter.NO_OP`),
        and allow passing `BandwidthMeter.NO_OP` to `ExoPlayer.Builder`,
        `DefaultPreloadManager.Builder`, and `PreloadMediaSource.Factory`.
*   CompositionPlayer:
    *   Fix an issue where `EditedMediaItem.Builder.setFrameRate()` stops
        limiting the output video frame rate after a slower segment in a
        variable-speed `SpeedProvider`
        ([#3539](https://github.com/androidx/media/issues/3539)).
*   Transformer:
    *   Fix `IllegalArgumentException` in `EncoderUtil.getSupportedResolution`
        when clamping an unsupported width to a device encoder's supported range
        produces an unaligned width.
    *   Run all export work, including `AssetLoader.Factory.createAssetLoader`
        calls and creating the output, on an internal thread instead of the
        application thread. `Transformer.Listener` callbacks are still called on
        the application thread. Exceptions thrown by `AssetLoader.Factory` are
        now reported to `Transformer.Listener.onError` instead of being thrown
        from `Transformer.start`.
    *   Fix visual artifacts and unexpected downscaling when exporting
        backward-compatible Dolby Vision (such as Profile 8.4 HLG) videos on
        devices whose vendor Dolby Vision decoder applies display-targeted
        post-processing. This is guarded by
        `Flags.FLAG_PREFER_DOLBY_VISION_BASE_LAYER_DECODER_IN_TRANSFORMER`,
        which is enabled in canary mode.
    *   Fix an issue where `EditedMediaItem.Builder.setFrameRate()` stops
        limiting the output video frame rate after a slower segment in a
        variable-speed `SpeedProvider`
        ([#3539](https://github.com/androidx/media/issues/3539)).
*   Track Selection:
    *   Fix an issue in `AdaptiveTrackSelection` where zero-duration chunks
        (such as LL-HLS preload hints) caused bandwidth allocation to select the
        lowest quality when a time-to-first-byte estimate is available
        ([#3551](https://github.com/androidx/media/pull/3551)).
*   Extractors:
    *   ADTS: Update the constant-bitrate `SeekMap` end position to the last
        complete audio frame at end of input so trailing metadata (such as APEv2
        tags) does not inflate reported duration or seek ranges
        ([#3571](https://github.com/androidx/media/issues/3571)).
    *   MP4: Add support for QuickTime `in24`, `in32`, `fl32`, and `fl64` PCM
        audio sample entries
        ([#3599](https://github.com/androidx/media/issues/3599)).
    *   MP4: Fix `IllegalArgumentException` and prevent reading past box
        boundaries when parsing empty or truncated `chpl` chapter boxes
        ([#3632](https://github.com/androidx/media/issues/3632)).
    *   MP4: Validate `stsz`, `stz2`, `stco`/`co64`, and `stsc` box lengths and
        sample counts before allocating sample tables, throwing a
        `ParserException` instead of `OutOfMemoryError` on malformed containers
        ([#3622](https://github.com/androidx/media/issues/3622)).
    *   MP4: Validate parsed box sizes in `Mp4Extractor` and
        `FragmentedMp4Extractor` against the enclosing container (and for `long`
        overflow) before allocating box buffers, throwing a `ParserException` on
        malformed containers.
    *   MP4: Validate entry counts, child box sizes, and inner variable-length
        fields (`mdta`, `stsd`, `elst`, `iacb`, `esds`, and child box loops)
        before allocating in `BoxParser` and `MetadataUtil`, and guard `elst`
        edited sample count accumulation against negative spans and integer
        overflow. Malformed `mdta` metadata boxes are skipped rather than
        failing playback.
    *   MP4: Fix gapless audio playback for tracks whose `elst` edit list
        duration rounds slightly past the track duration due to a coarser `mvhd`
        movie timescale (for example, 1000 Hz), which previously caused leading
        audio samples to be dropped instead of trimmed via `encoderDelay`.
    *   MP4: Fix crash when seeking `Mp4Extractor` to the start of a file with
        auxiliary tracks (`Mp4Extractor.FLAG_READ_AUXILIARY_TRACKS`).
    *   MP4: Fix sample corruption and `ParserException` in
        `FragmentedMp4Extractor` when seeking to a `moof` that omits one or more
        tracks in a partially fragmented MP4
        ([#3548](https://github.com/androidx/media/issues/3548)).
    *   MP4: Fix `SeekParameters.NEXT_SYNC` and `CLOSEST_SYNC` seeking in
        `FragmentedMp4Extractor` when using `mfra` seek maps
        (`FLAG_READ_MFRA_FOR_SEEK_MAP`), ignore empty or out-of-order `tfra`
        entries, and extend short `moov` durations to cover indexed fragments.
    *   MP3: Add `Mp3Extractor.FLAG_DISABLE_CONSTANT_BITRATE_ASSUMPTION` to
        disable assuming a constant bitrate for streams without explicit seeking
        or bitrate metadata, allowing fallback to `FLAG_ENABLE_INDEX_SEEKING`
        for variable-bitrate MP3s lacking a VBR header
        ([#3492](https://github.com/androidx/media/issues/3492)).
    *   MP3: Use valid ID3 `TLEN` frames as the initial duration when
        constant-bitrate assumptions are not used or the stream length is
        unknown (and no seek-frame duration metadata is present), and ignore
        malformed non-integer or non-positive `TLEN` values instead of throwing
        `NumberFormatException`
        ([#3492](https://github.com/androidx/media/issues/3492)).
    *   MP3: Detect variable-bitrate streams without VBR headers when the
        initial audio frame headers have differing bitrates, avoiding inaccurate
        CBR duration and seek estimates. Such streams are now unseekable by
        default (with unknown duration unless ID3 `TLEN` is present), and fall
        back to `FLAG_ENABLE_INDEX_SEEKING` or
        `FLAG_ENABLE_CONSTANT_BITRATE_SEEKING` if set.
    *   Matroska: Set `Format.maxInputSize` for FLAC tracks from the maximum
        frame size in the `STREAMINFO` block, so that decoders are configured
        with an input buffer large enough for large frames, such as those of
        multichannel 24-bit audio
        ([#3586](https://github.com/androidx/media/pull/3586)).
    *   Matroska: Always use 48 kHz as the sample rate of Opus tracks, instead
        of the track's `SamplingFrequency`, which can hold the original input
        sample rate (e.g. 44.1 kHz) and cause decoders to reject the track
        ([#3613](https://github.com/androidx/media/issues/3613)).
    *   Matroska: Recognize `DX50`, `XVID`, and `FMP4` FourCCs as MPEG-4 Visual
        ([#3591](https://github.com/androidx/media/pull/3591)).
    *   Matroska: Add support for zlib-compressed subtitle tracks
        ([#2361](https://github.com/androidx/media/issues/2361)).
    *   Matroska: Add support for WebVTT subtitle and caption tracks
        (`D_WEBVTT/SUBTITLES` and `D_WEBVTT/CAPTIONS`) in WebM files
        ([#3594](https://github.com/androidx/media/pull/3594)).
    *   MPEG-TS: Read the DVB supplementary audio descriptor, so audio
        description and clean audio tracks get the right role flags and language
        ([#3574](https://github.com/androidx/media/issues/3574)).
*   Inspector:
    *   Fix `MediaExtractorCompat.setDataSource()` to throw `IOException`
        instead of `IllegalStateException` when a data source has already been
        set, and to close the `MediaDataSource` passed to that call, matching
        the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat` to throw `IllegalStateException` when a
        method is called after `release()`, matching the platform
        `MediaExtractor`.
    *   Fix `MediaExtractorCompat` to close the `MediaDataSource` passed to
        `setDataSource(MediaDataSource)` on `release()` or when setting the data
        source fails, matching the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat.readSampleData()` to throw
        `IllegalArgumentException` and leave the position and limit of the
        buffer unchanged when the buffer is too small for the sample, matching
        the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat.getCachedDuration()` to return `-1` (and
        `hasCacheReachedEndOfStream()` to return `true`) for non-network data
        sources, matching the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat.getTrackFormat()` to expose
        `MediaFormat.KEY_LANGUAGE` as a 3-letter ISO 639-2/T language code
        instead of a BCP 47 tag, matching the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat.getTrackFormat()` to report the codecs string,
        profile and level of the base layer for the backward-compatible track of
        Dolby Vision and MV-HEVC streams.
    *   Fix `MediaExtractorCompat.getTrackFormat()` to report
        `AVCProfileConstrainedBaseline` and `AVCProfileConstrainedHigh` for AVC
        streams that signal these profiles, matching the platform
        `MediaExtractor` on API 27 and above.
    *   Fix `MediaExtractorCompat.setDataSource()` to wrap unchecked exceptions
        and `OutOfMemoryError` from opening or initializing the input as an
        `IOException`, matching the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat.getTrackFormat()` to report
        `MediaFormat.KEY_PROFILE` and `MediaFormat.KEY_LEVEL` for MPEG-4 and
        H.263 video tracks, matching the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat.getTrackFormat()` to populate
        `MediaFormat.KEY_MPEGH_PROFILE_LEVEL_INDICATION` and
        `KEY_MPEGH_REFERENCE_CHANNEL_LAYOUT` for MPEG-H audio tracks, and to
        report compatible profile-level sets under `KEY_MPEGH_COMPATIBLE_SETS`
        instead of the `csd-1` key, matching the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat` to avoid leaking duplicated `FileDescriptor`
        instances when `release()` fails or is not called.
*   Inspector Frame:
    *   Fix an issue where `FrameExtractor` stopped responding and blocked
        subsequent requests when no supported video track was selected or when a
        video track reached end of stream without producing a frame.
    *   Support cancelling in-flight `FrameExtractor.getFrame()` and
        `FrameExtractor.getThumbnail()` requests via `ListenableFuture.cancel()`
        so subsequent requests are not blocked.
*   Audio:
    *   Fix an issue where video playback slows down after a shorter audio track
        ends before the video track on devices with non-zero audio output
        latency.
    *   Add `RendererCapabilities.AUDIO_OFFLOAD_PCM_SUPPORTED` to advertise PCM
        audio offload support. You can enable this using
        `Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)`. Note that when
        enabled, `RendererCapabilities.getAudioOffloadSupport()` returns a
        non-zero value (`AUDIO_OFFLOAD_PCM_SUPPORTED`) for supported audio
        formats (including PCM and decoded audio formats) when the audio sink
        supports PCM offload; callers checking specifically for encoded audio
        offload support should explicitly check for the
        `AUDIO_OFFLOAD_ENCODED_SUPPORTED` bit flag rather than
        `!= AUDIO_OFFLOAD_NOT_SUPPORTED`.
    *   Fix integer overflow in `SonicAudioProcessor` pitch detection that could
        cause audible fluttering when time-stretching or pitch-shifting loud
        16-bit PCM audio
        ([#3565](https://github.com/androidx/media/issues/3565)).
    *   Move initial PCM volume ramp-up from `DefaultAudioSink` to
        `AudioTrackAudioOutput` so custom `AudioOutput` implementations receive
        unmodified PCM samples after startup and flushes
        ([#3394](https://github.com/androidx/media/issues/3394)).
    *   Fix an issue in `DefaultAudioSink` where
        `AudioSink.Listener.onPositionDiscontinuity()` was called when queueing
        a discontinuous buffer instead of when playout reached it, which could
        temporarily freeze playback position after backwards timestamp jumps
        ([#3067](https://github.com/androidx/media/issues/3067)).
    *   Add `isOffload` to `AudioSink.InitializationException` and
        `AudioSink.WriteException` (the existing constructors default it to
        `false`). `MediaCodecAudioRenderer` now reports
        `PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED` and
        `ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED` only if the sink reports
        that the failure occurred in offload playback. Custom `AudioSink`
        implementations that support offload need to switch to the new
        constructors with `isOffload` set to `true` to keep these error codes.
    *   Add PCM audio offload playback, which is active when enabled using
        `Flags.enableFlag(Flags.FLAG_ENABLE_PCM_AUDIO_OFFLOAD)`. Enable offload
        and configure the preference between encoded and PCM audio offload paths
        for track selection using
        `AudioOffloadPreferences.Builder.setAudioOffloadMode()` and
        `setOffloadPathPreference()`. When track selection prefers the PCM
        offload path and the device supports PCM offload for the format, PCM
        audio from `MediaCodecAudioRenderer` (decoded audio or raw PCM input) is
        played through an offload `AudioTrack`.
*   Video:
    *   Consider HEVC profile compatibility flags when determining codec profile
        support from HEVC codec strings (for example `hvc1.0.4.H150.90`),
        allowing tracks that declare Main or Main 10 compatibility to be
        recognized as supported
        ([#3568](https://github.com/androidx/media/issues/3568)).
    *   Fix video joining timeout handling to stay in buffering until playback
        catches up instead of rendering a stale first frame when the joining
        deadline expires.
    *   Fix an infinite loop and crash in `ObuParser` when parsing AV1 samples
        with malformed LEB128 OBU sizes or metadata types, throwing
        `ParserException` from `ObuParser.split()` and
        `ObuParser.Metadata.parse()` on invalid encodings.
*   Text:
    *   WebVTT: Adjust explicit negative `line` numbers for cues with explicit
        line breaks so the first line aligns with the specified viewport line,
        matching the WebVTT specification.
    *   WebVTT: Support cue identifiers starting with `NOTE` or equal to `STYLE`
        when followed by a cue timing line
        ([#3594](https://github.com/androidx/media/pull/3594)).
*   Metadata:
    *   Fix issue in `Id3Decoder` where a malformed sub-frame with an invalid
        declared size could cause the enclosing `CHAP` or `CTOC` frame to be
        skipped.
*   Image:
*   DataSource:
    *   Reuse cacheable permanent (`301` and `308`) HTTP redirects by default
        across HTTP `DataSource` implementations (guarded by
        `Flags.FLAG_REUSE_PERMANENT_REDIRECTED_URI`).
    *   Add `setReuseRedirectedUri()` to `DefaultHttpDataSource.Factory`,
        `HttpEngineDataSource.Factory`, `CronetDataSource.Factory`, and
        `OkHttpDataSource.Factory` (and the `reuseRedirectedUri` parameter to
        `KtorDataSource.Factory`) so consecutive `GET` or `HEAD` requests on the
        same `DataSource` instance reuse a previously resolved redirected URI,
        clearing the cached URI on failure so subsequent retries use the
        original URI.
    *   Throw `HttpDataSourceException` with
        `ERROR_CODE_IO_NETWORK_CONNECTION_FAILED` from `HttpDataSource`
        implementations when a response ends before delivering the bytes
        declared by its `Content-Length` header. This is guarded by
        `Flags.FLAG_THROW_ON_UNEXPECTED_END_OF_INPUT_IN_HTTP_DATA_SOURCE`, which
        is enabled in canary mode.
    *   Allow concurrent reads from the same or duplicated `FileDescriptor` in
        `FileDescriptorDataSource`, fixing data corruption when multiple
        `MediaExtractorCompat` instances read interleaved from a shared
        `FileDescriptor`.
    *   Clamp the `length` parameter of `FileDescriptorDataSource` to the
        remaining file size, and throw `DataSourceException` with
        `PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE` from
        `open()` when the start position exceeds the file size (even when an
        explicit `length` is provided).
    *   Handle invalid `MediaDataSource.readAt()` return values and negative or
        changing `MediaDataSource.getSize()` values in `MediaDataSourceAdapter`,
        matching the platform `MediaExtractor`.
    *   Limit the error response body read into
        `HttpDataSource.InvalidResponseCodeException.responseBody` in
        `HttpDataSource` implementations to 64 KiB.
    *   Fix `RawResourceDataSource` to accept negative integer resource IDs in
        `android.resource://` URIs, such as resources in dynamic feature modules
        ([#3628](https://github.com/androidx/media/issues/3628)).
    *   Fix `CronetDataSource.open()` and `HttpEngineDataSource.open()` to throw
        `OpenException` (`TYPE_OPEN`) instead of an `HttpDataSourceException`
        with `TYPE_READ` when a read error or timeout occurs while skipping to a
        requested position.
*   DRM:
    *   Add `MediaItem.DrmConfiguration.Builder.setForceSoftwareCrypto(boolean)`
        and `DefaultDrmSessionManager.Builder.setForceSoftwareCrypto(boolean)`
        to force the Widevine CDM to use the L3 software library on devices that
        default to the L1 hardware library. Other DRM schemes ignore this
        setting.
*   Effect:
    *   Fix a `GlException` (`GL_INVALID_FRAMEBUFFER_OPERATION`) when reusing
        `FrameDropEffect.createDefaultFrameDropEffect` across multiple input
        streams or flushes, such as in multi-item `Transformer` exports
        ([#3534](https://github.com/androidx/media/issues/3534)).
    *   Fix a GL sync object leak in `MultipleInputVideoGraph` that could cause
        long multi-sequence `Composition` exports to fail with "Too many open
        files" ([#3519](https://github.com/androidx/media/issues/3519),
        [#3523](https://github.com/androidx/media/pull/3523)).
*   Effect Lottie:
*   Effect Play services:
*   Muxers:
    *   Add `Mp4Muxer.TRACK_REFERENCE_TYPE_RNDR` to link a metadata track to the
        track whose rendering it modifies. With the default last sample duration
        behavior, a track with this reference and no end of stream sample lasts
        until the referenced track ends.
    *   Add `FragmentedMp4Muxer.Builder.setFragmentsMustStartWithKeyFrame` to
        control whether fragments must start at video key frames
        ([#3450](https://github.com/androidx/media/pull/3450)).
*   IMA extension:
    *   Fix an issue in `ImaAdsLoader` on Android TV where moving D-pad focus
        back into the ad view group from outside during an active ad focused the
        outer ad `WebView` instead of the skip button when
        `setFocusSkipButtonWhenAvailable(true)` is enabled.
    *   Fix an issue in `ImaServerSideAdInsertionMediaSource` where calling
        `Player.replaceMediaItem` (or `replaceMediaItems`) could fail to
        preserve `Timeline.Window.tag` on timeline refreshes or prevent content
        progress from being reported to the IMA SDK before the stream loads.
*   Session:
    *   Fix a `RemoteServiceException` crash when `MediaSessionService` receives
        multiple `startForegroundService()` intents in quick succession and
        rejects creating a session in `onGetSession()`.
    *   Stop sending `BrowserRoot.EXTRA_RECENT`, `BrowserRoot.EXTRA_OFFLINE` and
        `BrowserRoot.EXTRA_SUGGESTED` root hints set to `false` when a
        `MediaBrowser` connects to a legacy `MediaBrowserServiceCompat`, as some
        legacy services only check for the presence of these keys. Similarly,
        remove these keys from `LibraryParams.extras` if they are `false` when a
        legacy `MediaBrowserCompat` connects to a `MediaLibraryService`.
    *   Clean up the legacy browser service when a `MediaSession` is released. A
        released session no longer sends updates to connected legacy
        `MediaBrowserCompat` clients.
    *   Trigger `Player.Listener.onTracksChanged` on period transitions in
        `MediaController` even when the new period has equal non-empty `Tracks`,
        matching `ExoPlayer` and the documented `Player.Listener` contract.
    *   Fix an issue where `MediaSession.Callback.onDisconnected` was not called
        when a legacy `MediaBrowserCompat` disconnected from a
        `MediaSessionService` or `MediaLibraryService`, and where the controller
        remained in `MediaLibrarySession.getConnectedControllers()`. The
        callback is called when the last `MediaBrowserCompat` of a client
        process (or client package below API 28) disconnects. It is not called
        for a process that also connected a platform `MediaBrowser`, or whose
        `MediaBrowserCompat` disconnected before its connection completed
        ([#3514](https://github.com/androidx/media/issues/3514)). This is
        guarded by `Flags.FLAG_REMOVE_DISCONNECTED_LEGACY_BROWSER_CONTROLLERS`,
        which is enabled in canary mode.
    *   Fix an `IllegalArgumentException` in `SizeLimitedBitmapLoader` and
        `BitmapProcessor` when downscaling bitmaps with extreme aspect ratios
        whose shorter dimension would round down to 0 pixels.
    *   Fall back to `Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM` and
        `Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM` on next/previous media button
        key events and controller-restricted legacy skip actions when
        `Player.COMMAND_SEEK_TO_PREVIOUS` or `Player.COMMAND_SEEK_TO_NEXT` is
        unavailable.
    *   Map `KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD` and
        `KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD` to `Player.seekForward()` and
        `Player.seekBack()` instead of `Player.seekToNext()` and
        `Player.seekToPrevious()`.
*   UI:
    *   Fix `SubtitleView` drawing text sizes in dp, such as TTML `px` font
        sizes, as pixels, which made them too small on most screens.
    *   `media3-ui-compose`, `media3-ui-compose-material3` and `media3-cast` now
        require compile SDK 37.1 or later, due to a dependency on the
        `2026.11.01` Compose BOM (Compose 1.13.0 and Material3 1.5.0). Compose
        ships Java 11 bytecode since version 1.12, so app Kotlin code that calls
        inline Compose APIs, such as `remember`, needs a JVM target of 11 or
        higher.
    *   Fix an issue where the default content descriptions of `SeekBackButton`
        and `SeekForwardButton` in `media3-ui-compose-material3` contained a
        literal `%d` instead of the seek amount
        ([#3577](https://github.com/androidx/media/issues/3577)).
    *   Prevent overlapping text cues with unset or line-number positioning from
        drawing on top of earlier cues in `SubtitleView`
        ([#2237](https://github.com/androidx/media/issues/2237)). This is
        guarded by `Flags.FLAG_AVOID_OVERLAPPING_SUBTITLE_CUES`, which is
        enabled in canary mode.
    *   Fix overlapping text cues with unset or line-number positioning in the
        subtitles of the `Player` composable in `media3-ui-compose-material3`
        ([#2237](https://github.com/androidx/media/issues/2237)).
    *   Stack simultaneous auto-positioned text cues in document order (first
        cue on top) in `SubtitleView`, the `Player` composable in
        `media3-ui-compose-material3` and the WebVTT parser, instead of in
        reverse order
        ([#3618](https://github.com/androidx/media/issues/3618)). This is
        guarded by `Flags.FLAG_AVOID_OVERLAPPING_SUBTITLE_CUES`, which is
        enabled in canary mode.
    *   Update the subtitles of the `Player` composable in
        `media3-ui-compose-material3` when the user changes the system caption
        style or font scale, using the new `CaptioningState` and
        `rememberCaptioningState()` in `media3-ui-compose`.
    *   Add `thumb` and `track` parameters to `ProgressSlider`. The defaults,
        `ProgressSliderDefaults.Thumb` and `ProgressSliderDefaults.Track`, show
        the seek position above the thumb while seeking and the buffered
        position on the track, which no longer has a gap around the thumb.
    *   Add `ProgressSliderColors`, created with
        `ProgressSliderDefaults.colors()`, to set the colors of the thumb,
        track, buffered position and seek position label of `ProgressSlider` in
        one place. It replaces the `SliderColors` parameter of `ProgressSlider`
        and is used by `ProgressSliderDefaults.Thumb` and
        `ProgressSliderDefaults.Track`.
    *   Show markers for ad groups that still have ads to play on the default
        track of `ProgressSlider`, using the new
        `ProgressStateWithTickCount.unplayedAdGroupPositionsMs` and
        `ProgressStateWithTickCount.playedAdGroupPositionsMs`. Their colors are
        set with `ProgressSliderColors`, which hides played ad markers by
        default.
    *   Fix an issue in `media3-ui-compose-material3` where moving D-pad focus
        horizontally onto `ProgressSlider` triggered an unintended seek.
    *   Fix an issue in
        `WearUnsuitableOutputPlaybackSuppressionResolverListener` where playback
        paused by audio becoming noisy right before audio output became
        unsuitable would not auto-resume when a suitable output reconnected.
    *   Add `AdOverlay` for displaying ad UI overlays from an `AdViewProvider`,
        and an `ads` slot on `Player`.
    *   Fix a memory leak where `PlayerSurface` and `ContentFrame` left their
        `SurfaceView` or `TextureView` attached to the `Player` after leaving
        composition, keeping the closed `Activity` alive when the `Player`
        outlived the UI
        ([#3640](https://github.com/androidx/media/issues/3640)).
    *   Handle `KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD` and
        `KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD` in `PlayerControlView` and
        `LegacyPlayerControlView` by calling `Player.seekForward()` and
        `Player.seekBack()`.
*   Downloads:
*   Ktor extension:
*   OkHttp extension:
*   Cronet extension:
*   RTMP extension:
*   HLS extension:
    *   Fix parsing of `#EXT-X-DATERANGE` interstitial client-defined attributes
        whose name is a suffix of an earlier `X-*` attribute on the same tag,
        and throw `ParserException` instead of `StringIndexOutOfBoundsException`
        or `NumberFormatException` for malformed empty or decimal client-defined
        attribute values.
    *   Fix an issue where live `Window.windowStartTimeMs` could become stale
        and playback across discontinuities could fail after
        `#EXT-X-PROGRAM-DATE-TIME` tags scroll out of sliding-window playlists
        ([#3067](https://github.com/androidx/media/issues/3067)).
    *   Fix an issue in LL-HLS live playback where seeking backward within the
        back buffer while an unpublished preload part is buffered could stall
        playback until the next playlist reload
        ([#3616](https://github.com/androidx/media/issues/3616)).
    *   Add `HlsInterstitialsAdsLoader.setWithSkippedAdGroup(int, long)` to
        allow specifying a content resume offset when skipping an ad group
        ([#3642](https://github.com/androidx/media/pull/3642)).
*   DASH extension:
    *   Fix off-by-one millisecond errors when parsing `xs:duration` attributes
        with fractional seconds (such as `Period@start`)
        ([#3538](https://github.com/androidx/media/pull/3538)).
    *   Exclude incomplete low-latency segment loads from bandwidth estimation
        when using `SegmentTimeline` or `SegmentList` with a positive
        `availabilityTimeOffset`
        ([#3556](https://github.com/androidx/media/issues/3556)).
    *   Fix period matching across dynamic manifest updates when periods share
        or shift start times, such as in multi-period SSAI streams
        ([#3550](https://github.com/androidx/media/issues/3550)).
*   Smooth Streaming extension:
*   RTSP extension:
    *   Fix an off-by-one error in RTP sequence number wrap-around handling that
        dropped packet `0` after `65535` and could corrupt fragmented H.265
        units across wrap-around
        ([#3621](https://github.com/androidx/media/issues/3621)).
    *   Fix H.264/H.265 parameter set parsing and H.264 `codecs` derivation when
        SDP `fmtp` parameter sets include leading Annex B start codes or an
        invalid `profile-level-id`
        ([#3639](https://github.com/androidx/media/issues/3639)).
    *   Fix `ParserException` (`Malformed SDP line: s=`) when the session
        description has `s= ` (a single space) as the session name, which some
        servers such as MediaMTX send for streams without a name
        ([#3585](https://github.com/androidx/media/pull/3585)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   AV1 extension: Fix a native memory leak of one decoded frame each time
        `Libdav1dVideoRenderer` releases its decoder in surface output mode.
    *   AV1: Fix missing frames at the end of stream and improve multi-threaded
        decoding throughput in `Libdav1dVideoRenderer` when `maxFrameDelay > 1`.
    *   AV1: Fix rendering failures in `Libdav1dVideoRenderer` after a
        `SurfaceView` recreates its underlying native surface, and stop
        retaining a native reference to the `Surface` between rendered frames.
*   MIDI extension:
    *   Move Sonivox wavetable data from `assets/` to `res/raw/` so that Android
        resource shrinking strips the wavetable resource when MIDI playback is
        unused.
*   Leanback extension:
*   Cast extension:
    *   Add `Cast.startSession(Intent)` to join an existing Cast session via
        [intent to join](https://developers.google.com/cast/docs/android_sender/intent_to_join),
        automatically deferring session startup if `Cast` initialization is
        still in progress.
    *   Fix an issue where `RemoteCastPlayer` retained a disconnected
        `CastSession` when `SessionManagerListener.onSessionStartFailed()` or
        `onSessionResumeFailed()` was called for an active session, preventing
        `CastPlayer` from transferring playback back to the local player
        ([#3580](https://github.com/androidx/media/issues/3580)).
    *   Fix an issue where calling `play()`, `pause()`, or `setRepeatMode()`
        immediately after `setMediaItems()` could target the previous media
        session on the receiver or flicker during loads
        ([#3557](https://github.com/androidx/media/issues/3557)).
*   Test Utilities:
    *   Add `HttpDataSourceContractTest` extending `DataSourceContractTest` with
        HTTP-specific contract tests for `HttpDataSource` implementations.
    *   Update `FakePlayer` to extend `ForwardingPlayer` instead of
        `SimpleBasePlayer`, delegating `throwWhenCommandUnavailable = true`
        enforcement to `CommandCheckingForwardingPlayer`.
*   Demo app:
*   Remove deprecated symbols:
    *   Remove `AdPlaybackState.withAvailableAdUri(int, int, Uri)`. Use
        `AdPlaybackState.withAvailableAdMediaItem(int, int, MediaItem)` instead.
    *   Remove `AnalyticsListener.onLoadingChanged(EventTime, boolean)`. Use
        `AnalyticsListener.onIsLoadingChanged(EventTime, boolean)` instead.
    *   Remove `androidx.media3.exoplayer.SimpleExoPlayer` and
        `androidx.media3.exoplayer.SimpleExoPlayer.Builder`. Use
        `androidx.media3.exoplayer.ExoPlayer` and
        `androidx.media3.exoplayer.ExoPlayer.Builder` instead.
    *   Remove `androidx.media3.session.BitmapLoader`. Use
        `androidx.media3.common.util.BitmapLoader` instead.
    *   Remove `AudioCapabilities.isPassthroughPlaybackSupported(Format)`. Use
        `AudioCapabilities.isPassthroughPlaybackSupported(Format,
        AudioAttributes)` instead.
    *   Remove `AudioCapabilitiesReceiver(Context, Listener)`. Use
        `AudioCapabilitiesReceiver(Context, Listener, AudioAttributes,
        AudioDeviceInfo)` instead.
    *   Remove `AviExtractor()`. Use `AviExtractor(int, SubtitleParser.Factory)`
        instead.
    *   Remove `BaseMediaSource.createEventDispatcher(MediaPeriodId, long)`. Use
        `BaseMediaSource.createEventDispatcher(MediaPeriodId)` instead.
    *   Remove `CommandButton.fromBundle(Bundle)`. Use
        `CommandButton.fromBundle(Bundle, int)` instead.
    *   Remove `Cue.toBundle()`. Use `Cue.toSerializableBundle()` or
        `Cue.toBinderBasedBundle()` instead.
    *   Remove `DefaultDrmSessionManagerProvider.setDrmUserAgent(String)`. Pass
        a custom `DataSource.Factory` to
        `setDrmHttpDataSourceFactory(DataSource.Factory)` instead.
    *   Remove `DefaultMediaSourceFactory.AdsLoaderProvider`. Use
        `AdsLoader.Provider` instead.
    *   Remove
        `DefaultMediaSourceFactory.setAdsLoaderProvider(AdsLoader.Provider)`.
        Use
        `DefaultMediaSourceFactory.setLocalAdInsertionComponents(AdsLoader.Provider,
        AdViewProvider)` instead.
    *   Remove `DefaultMediaSourceFactory.setAdViewProvider(AdViewProvider)`.
        Use
        `DefaultMediaSourceFactory.setLocalAdInsertionComponents(AdsLoader.Provider,
        AdViewProvider)` instead.
    *   Remove `DefaultMuxer.Factory(long)`. Use
        `DefaultMuxer.Factory.setVideoDurationUs(long)` instead.
    *   Remove
        `DefaultTrackSelector.Parameters.Builder.clearSelectionOverride(int,
        TrackGroupArray)` and
        `DefaultTrackSelector.ParametersBuilder.clearSelectionOverride(int,
        TrackGroupArray)`. Use
        `TrackSelectionParameters.Builder.clearOverride(TrackGroup)` instead.
    *   Remove `DefaultTrackSelector.Parameters.hasSelectionOverride(int,
        TrackGroupArray)`. Use `TrackSelectionParameters.overrides` instead.
    *   Remove `DefaultVideoFrameProcessor.setInputDefaultBufferSize(int, int)`.
        Use
        `VideoFrameProcessor.INPUT_TYPE_SURFACE_AUTOMATIC_FRAME_REGISTRATION`
        instead.
    *   Remove `FakeExoMediaDrm()`. Use `FakeExoMediaDrm.Builder` instead.
    *   Remove `FakeExoMediaDrm(int)`. Use `FakeExoMediaDrm.Builder` instead.
    *   Remove `HttpDataSource.HttpDataSourceException(DataSpec, int)`. Use
        `HttpDataSource.HttpDataSourceException(DataSpec, int, int)` instead.
    *   Remove
        `HttpDataSource.HttpDataSourceException(IOException, DataSpec, int)`.
        Use `HttpDataSource.HttpDataSourceException(IOException, DataSpec, int,
        int)` instead.
    *   Remove `HttpDataSource.HttpDataSourceException(String, DataSpec, int)`.
        Use `HttpDataSource.HttpDataSourceException(String, DataSpec, int, int)`
        instead.
    *   Remove `HttpDataSource.HttpDataSourceException(String, IOException,
        DataSpec, int)`. Use `HttpDataSource.HttpDataSourceException(String,
        IOException, DataSpec, int, int)` instead.
    *   Remove `HttpDataSourceTestEnv.getNonexistentUrl()`. Use
        `HttpDataSourceTestEnv.getNotFoundResources()` instead.
    *   Remove `LoadControl.getBackBufferDurationUs()`. Use
        `LoadControl.getBackBufferDurationUs(PlayerId)` instead.
    *   Remove `LoadControl.onPrepared()`. Use
        `LoadControl.onPrepared(PlayerId)` instead.
    *   Remove `LoadControl.onStopped()`. Use `LoadControl.onStopped(PlayerId)`
        instead.
    *   Remove `MediaItem.Builder.setDrmForceDefaultLicenseUri(boolean)`. Use
        `MediaItem.Builder.setDrmConfiguration(DrmConfiguration)` and
        `MediaItem.DrmConfiguration.Builder.setForceDefaultLicenseUri(boolean)`
        instead.
    *   Remove `MediaItem.Builder.setLiveMaxPlaybackSpeed(float)`. Use
        `MediaItem.Builder.setLiveConfiguration(LiveConfiguration)` and
        `MediaItem.LiveConfiguration.Builder.setMaxPlaybackSpeed(float)`
        instead.
    *   Remove `MediaItem.Builder.setLiveMinPlaybackSpeed(float)`. Use
        `MediaItem.Builder.setLiveConfiguration(LiveConfiguration)` and
        `MediaItem.LiveConfiguration.Builder.setMinPlaybackSpeed(float)`
        instead.
    *   Remove
        `MediaItem.DrmConfiguration.Builder.forceSessionsForAudioAndVideoTracks(boolean)`.
        Use
        `MediaItem.DrmConfiguration.Builder.setForceSessionsForAudioAndVideoTracks(boolean)`
        instead.
    *   Remove
        `MediaSourceEventListener.EventDispatcher.loadStarted(LoadEventInfo,
        MediaLoadData)`. Use
        `MediaSourceEventListener.EventDispatcher.loadStarted(LoadEventInfo,
        MediaLoadData, int)` instead.
    *   Remove `NalUnitUtil.isNalUnitSei(String, byte)`. Use
        `NalUnitUtil.isNalUnitSei(Format, byte[], int)` instead.
    *   Remove `NalUnitUtil.NAL_UNIT_TYPE_IDR`. Use
        `NalUnitUtil.H264_NAL_UNIT_TYPE_IDR` instead.
    *   Remove `NalUnitUtil.NAL_UNIT_TYPE_NON_IDR`. Use
        `NalUnitUtil.H264_NAL_UNIT_TYPE_NON_IDR` instead.
    *   Remove `Player.getNextWindowIndex()`. Use
        `Player.getNextMediaItemIndex()` instead.
    *   Remove `PlayerControlView.OnFullScreenModeChangedListener`,
        `PlayerControlView.setOnFullScreenModeChangedListener(OnFullScreenModeChangedListener)`,
        and
        `PlayerView.setControllerOnFullScreenModeChangedListener(PlayerControlView.OnFullScreenModeChangedListener)`.
        Use `PlayerView.FullscreenButtonClickListener` and
        `PlayerView.setFullscreenButtonClickListener(FullscreenButtonClickListener)`
        instead.
    *   Remove `PlayerView.getUseArtwork()`. Use
        `PlayerView.getArtworkDisplayMode()` instead.
    *   Remove `PlayerView.setUseArtwork(boolean)`. Use
        `PlayerView.setArtworkDisplayMode(int)` instead.
    *   Remove `RawResourceDataSource.RawResourceDataSourceException(String)`.
        Use `RawResourceDataSource.RawResourceDataSourceException(String,
        Throwable, int)` instead.
    *   Remove
        `SinglePeriodTimeline(long, boolean, boolean, boolean, Object, Object)`.
        Use `SinglePeriodTimeline(long, boolean, boolean, boolean, Object,
        MediaItem)` instead.
    *   Remove `SinglePeriodTimeline(long, long, long, long, boolean, boolean,
        boolean, Object, Object)`. Use `SinglePeriodTimeline(long, long, long,
        long, boolean, boolean, boolean, Object, MediaItem)` instead.
    *   Remove `SinglePeriodTimeline(long, long, long, long, long, long, long,
        boolean, boolean, boolean, Object, Object)`. Use
        `SinglePeriodTimeline(long, long, long, long, long, long, long, boolean,
        boolean, boolean, Object, MediaItem, MediaItem.LiveConfiguration)`
        instead.
    *   Remove `Timeline.getPeriodPosition(Window, Period, int, long)`. Use
        `Timeline.getPeriodPositionUs(Window, Period, int, long)` instead.
    *   Remove `Tracks.isTypeSupportedOrEmpty(int)`. Use
        `Tracks.containsType(int)` and `Tracks.isTypeSupported(int)` instead.
    *   Remove `TsExtractor()`. Use `TsExtractor(SubtitleParser.Factory)`
        instead.
    *   Remove `TsExtractor(int)`. Use `TsExtractor(int, int,
        SubtitleParser.Factory, TimestampAdjuster, TsPayloadReader.Factory,
        int)` instead.
    *   Remove `TsExtractor(int, int, int)`. Use `TsExtractor(int, int,
        SubtitleParser.Factory, TimestampAdjuster, TsPayloadReader.Factory,
        int)` instead.
    *   Remove `TsExtractor(int, TimestampAdjuster, TsPayloadReader.Factory)`.
        Use `TsExtractor(int, int, SubtitleParser.Factory, TimestampAdjuster,
        TsPayloadReader.Factory, int)` instead.
    *   Remove
        `TsExtractor(int, TimestampAdjuster, TsPayloadReader.Factory, int)`. Use
        `TsExtractor(int, int, SubtitleParser.Factory, TimestampAdjuster,
        TsPayloadReader.Factory, int)` instead.
    *   Remove `UnrecognizedInputFormatException(String, Uri)`. Use
        `UnrecognizedInputFormatException(String, Uri, List)` instead.
*   Build:
    *   Compile all libraries with Java 11 source and target compatibility, in
        line with other AndroidX libraries. The libraries now contain Java 11
        bytecode (class file version 55)
        ([#1891](https://github.com/androidx/media/issues/1891)).
    *   Upgrade Kotlin from 2.2.0 to 2.3.21.

## 1.12

### 1.12.0 (2027-01-06)

This release includes the following changes since the
[1.11.1 release](#1111-2026-09-10):

*   Common Library:
    *   Add `C.COLOR_SPACE_DISPLAY_P3` and support Display P3 color space in
        `MediaFormatUtil` and `ColorInfo` ISO color mappings.
    *   Add a central `Flags` registry to manage experimental feature flags and
        staged rollout (`Flags.setCanaryModeEnabled`). Migrated many existing
        `@ExperimentalApi` methods to use the new flags API.
    *   Add `MediaMetadata.playlistId`,
        `MediaMetadata.Builder.setPlaylistId(String)`,
        `MediaMetadata.categories`, and
        `MediaMetadata.Builder.setCategories(List<String>)`.
    *   Reduce `C.DEFAULT_BUFFER_SEGMENT_SIZE` from `65536` to `65520` so each
        buffer allocation (including its `byte[]` object header) fits in whole
        OS pages in ART's large object space, reducing sample buffer memory
        usage by ~6% on 4 KiB-page devices and ~20% on 16 KiB-page devices.
    *   Replace `androidx.media3.common.util.NonNullApi` with JSpecify
        `org.jspecify.annotations.NullMarked`.
    *   Replace `androidx.media3.common.util.NullableType` with JSpecify
        `org.jspecify.annotations.Nullable`.
    *   Remove `androidx.media3.common.util.UnknownNull` in favor of JSpecify
        nullness annotations. Kotlin subclasses of `RunnableFutureTask` with a
        nullable result type (such as `Void?`) must specify a nullable type
        argument (e.g., `RunnableFutureTask<Void?, Exception>`).
    *   Add `AdViewProvider.getAdVideoView()` to provide the video container
        `View` that can be resized during ad playback.
    *   Map the `mlpa` RFC 6381 codec string to `MimeTypes.AUDIO_TRUEHD` in
        `MimeTypes.getMediaMimeType`, fixing missing muxed Dolby TrueHD audio
        tracks during HLS chunkless preparation
        ([#3485](https://github.com/androidx/media/issues/3485)).
    *   Fix `AdPlaybackState.withAdDurationsUs` to copy the passed array and
        `AdPlaybackState.fromAdPlaybackState` to copy all array fields of the ad
        groups, so that an instance can no longer be modified through retained
        or shared arrays.
    *   Fix `IllegalStateException` ("Player is accessed on the wrong thread.")
        when `Player.listen` or `Player.listenTo` is cancelled from a thread
        other than the player's application thread (for example, during Compose
        UI test teardown)
        ([#3005](https://github.com/androidx/media/issues/3005)).
*   ExoPlayer:
    *   Fix an issue where DASH multi-period playback gets stuck when the next
        period's first chunk fails to load
        ([#3396](https://github.com/androidx/media/issues/3396)).
    *   Report `wasCanceled = true` in `AnalyticsListener.onLoadError` and
        `MediaSourceEventListener.onLoadError` when load retries are exhausted.
    *   Support registering multiple `VideoFrameMetadataListener` instances
        using `ExoPlayer.addVideoFrameMetadataListener` and
        `ExoPlayer.removeVideoFrameMetadataListener`, deprecating
        `ExoPlayer.setVideoFrameMetadataListener` and
        `ExoPlayer.clearVideoFrameMetadataListener`.
    *   Add support for ads in multi-period content (e.g., DASH) by splitting
        and offsetting the `AdPlaybackState` for each period.
    *   Fix race condition in `PreCacheHelper` where canceling an ongoing
        preparation request could still start background downloads.
    *   Limit `setLoadOnlySelectedTracks(true)` on `ProgressiveMediaSource` and
        `DefaultMediaSourceFactory` to only filter out unselected video and
        image tracks. Audio and text tracks are always loaded to allow seamless
        track switching without re-buffering.
    *   Enable `setLoadOnlySelectedTracks(true)` by default on
        `ProgressiveMediaSource` and `DefaultMediaSourceFactory`. This saves
        memory and allows `DefaultLoadControl` buffer allocation calculations to
        work more accurately when not all tracks are selected. Note that this
        may cause additional buffering if unselected video or image tracks are
        newly enabled mid-playback.
    *   Fix an issue where `Player.getCurrentPosition()` could return stale
        values (updating only a few times per second) when dynamic scheduling is
        enabled ([#3286](https://github.com/androidx/media/issues/3286)).
    *   Fix an issue where an unexpected decrease or reset in the `AudioTrack`
        playback head position could be incorrectly treated as an integer
        overflow, causing playback to stall in buffering
        ([#3407](https://github.com/androidx/media/issues/3407)).
    *   Remove experimental
        `DefaultMediaCodecAdapterFactory.setAsyncCryptoSynchronizationEnabled(boolean)`.
    *   Avoid unnecessary renderer re-enables and glitches when returning from
        interstitials or ads into content clipped at the end
        ([#3371](https://github.com/androidx/media/issues/3371)).
    *   Fix an issue where a renderer error on an upcoming playlist item could
        prematurely interrupt current playback when
        `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is enabled.
    *   Fix a `NullPointerException` that could occur if `ExoPlayer`
        transitioned renderers to an unprepared media period when
        `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is enabled.
    *   Fix an issue where video frames could be unexpectedly skipped or dropped
        during dynamic scheduling when
        `Flags.FLAG_VIDEO_RENDERER_DURATION_TO_PROGRESS` is enabled.
    *   Fix an `ArrayIndexOutOfBoundsException` in analytics listeners when
        stopping playback during an ad on a livestream
        ([#3423](https://github.com/androidx/media/issues/3423)).
    *   Fix an issue where `PreloadMediaSource` could unexpectedly post preload
        event when `preload()` is never called
        ([#3408](https://github.com/androidx/media/issues/3408)).
    *   Fix an issue where `Format.subsampleOffsetUs` was ignored for metadata
        tracks, causing incorrect playback timestamps in decoded SCTE-35 splice
        commands ([#3413](https://github.com/androidx/media/issues/3413)).
    *   Fix a memory leak in `PreloadMediaSource` and `DefaultPreloadManager`
        when `preload()` is called multiple times on the same source
        ([#3445](https://github.com/androidx/media/issues/3445)).
    *   Fix a `NullPointerException` when releasing `AdsMediaSource` while a
        content timeline refresh is pending
        ([#3442](https://github.com/androidx/media/issues/3442)).
    *   Fix an issue where playback of progressive media could jump to the wrong
        position when a load after a seek (or when starting playback at a
        non-zero position) failed and was retried
        ([#3440](https://github.com/androidx/media/issues/3440)).
    *   Add workaround for the Xiaomi TV Stick 4K (MiTV-AYFR0) H.264 decoder
        freezing on seamless resolution changes
        ([#3457](https://github.com/androidx/media/issues/3457)).
    *   Fix a `NullPointerException` in `SteeringManifestTracker` when the
        tracker is stopped before a posted load completion or error callback is
        executed ([#3443](https://github.com/androidx/media/issues/3443)).
    *   Support HAGC (ST 2094-50) timed metadata playback from `mebx` boxed
        metadata tracks in MP4 files.
    *   Fix an issue where slow-preparing media periods in a playlist could be
        skipped.
    *   Fix an issue where a renderer enabled early for an upcoming media period
        could start rendering before playback transitions to that period.
    *   Kotlin subclasses of `CompositeMediaSource` that use nullable child
        source IDs (such as `Void?`) must specify a nullable type argument
        (e.g., `CompositeMediaSource<Void?>`).
    *   Verify in `AdsMediaSource` that `AdPlaybackState.removedAdGroupCount`
        does not decrease across `AdPlaybackState` updates.
    *   Fix an issue where transitioning between media periods that use
        different renderers could prematurely enable the incoming renderer
        before the outgoing renderer finished rendering (for example, throwing
        `IllegalStateException` ("Multiple renderer media clocks enabled."))
        when `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is enabled.
    *   Fix an issue where transitioning to an ad at a custom playback speed
        could delay advancing all renderers to the ad period when
        `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is enabled.
    *   Fix issues with pre-warming renderers during media period transitions
        and track reselections.
    *   Add `MediaPeriod.supportsStreamPrerollFlags()` (defaulting to `false`)
        so that custom `MediaPeriod` implementations can opt in to reporting
        initial discontinuities using `SampleStream.getFlags()`, falling back to
        `MediaPeriod.readDiscontinuity()` when not supported and
        `Flags.FLAG_PER_STREAM_MEDIA_PROGRESSION` is enabled.
    *   Fix an issue where skipping an ad followed by another ad in the same ad
        group was reported with `DISCONTINUITY_REASON_AUTO_TRANSITION` instead
        of `DISCONTINUITY_REASON_SKIP`, or not reported at all when
        `AdsMediaSource` uses lazy content source preparation.
    *   `SampleStream.FLAG_OMIT_SAMPLE_DATA` now ensures that
        `DecoderInputBuffer.cryptoInfo` is populated for encrypted samples.
        Custom `SampleStream` implementations must be updated to adhere to this
        contract.
    *   Fix `CryptoInfo.numBytesOfEncryptedData` over-reporting the encrypted
        payload size for full-sample encrypted samples with supplemental data
        (such as encrypted WebM/Matroska streams with block additions).
    *   Fix an issue where calling `seekTo` while an ad is playing could freeze
        `getCurrentPosition()` if another player operation (such as
        `setPlayWhenReady`) was still pending on the playback thread
        ([#3512](https://github.com/androidx/media/issues/3512)).
    *   Add support for dynamic scheduling in `MetadataRenderer` to better align
        scheduling work and CPU wake-cycles to when metadata samples can be read
        or output. You can enable this using
        `Flags.enableFlag(Flags.FLAG_METADATA_RENDERER_DURATION_TO_PROGRESS)`.
    *   Fix issue where `ExoPlayer.isLoading()` remains `true` when playback
        transitions to `STATE_ENDED` or `STATE_IDLE`, causing an
        `IllegalArgumentException` in `ForwardingSimpleBasePlayer`
        ([#3467](https://github.com/androidx/media/issues/3467)).
    *   Immediately wake up the playback loop to handle asynchronous
        `MediaCodec` errors instead of waiting for the next scheduled rendering
        iteration.
    *   Fix an issue where `Player.getCurrentPosition()` could freeze during
        audio offload playback
        ([#3546](https://github.com/androidx/media/issues/3546)).
*   CompositionPlayer:
    *   Support configuring the frame rate of video frame aggregation using
        `Composition.Builder.setVideoFrameAggregationParameters` for playback
        workflows.
    *   Fix frame drops in multi-sequence compositions caused by timestamp
        quantization or rounding mismatches, by selecting the frame with the
        closest timestamp during frame aggregation. This is enabled from API 29
        only, as it requires holding one additional frame in flight per video
        sequence.
*   Transformer:
    *   Support configuring the frame rate of video frame aggregation using
        `Composition.Builder.setVideoFrameAggregationParameters` for export
        workflows.
    *   Fix frame drops in multi-sequence compositions caused by timestamp
        quantization or rounding mismatches, by selecting the frame with the
        closest timestamp during frame aggregation. This is enabled from API 29
        only, as it requires holding one additional frame in flight per video
        sequence.
    *   Respect `Transformer#setAudioMimeType(AUDIO_RAW)` when `AudioProcessors`
        are used. Prior to this fix, requesting `MimeTypes.AUDIO_RAW` and
        applying an `AudioProcessor` resulted in compressed output.
    *   Add CodecDB (`androidx.media3.transformer.codecdb`), which recommends
        video encoder configurations (codec, encoder settings and bitrate) for
        the current device from measured encoder quality data.
*   Track Selection:
    *   Fix an issue where an SDR track was incorrectly preferred over a
        supported Dolby Vision track on some devices
        ([#3135](https://github.com/androidx/media/issues/3135)).
*   Extractors:
    *   Mp4Extractor: Fix `dOps` box parsing for Opus in MP4 where `PreSkip`,
        `InputSampleRate`, and `OutputGain` were not converted from big-endian
        to little-endian, causing the first ~299 ms of audio to be dropped when
        no edit list is present
        ([#3431](https://github.com/androidx/media/issues/3431)).
    *   Remove `Mp4Extractor.FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES`,
        `Mp4Extractor.FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES_H265`,
        `FragmentedMp4Extractor.FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES`, and
        `FragmentedMp4Extractor.FLAG_READ_WITHIN_GOP_SAMPLE_DEPENDENCIES_H265`
        as within-GOP sample dependency parsing for H.264 and H.265 is enabled
        by default.
    *   Mp4Extractor: Fix location metadata parsing from `xyz` boxes containing
        altitude coordinates to populate `Mp4LocationData`.
    *   Add `ExtractorUtil.getFramesPerEncodedSample` to calculate the number of
        audio frames per sample for encoded audio formats
        ([#3367](https://github.com/androidx/media/issues/3367)).
    *   Add `FLAG_READ_XMP_METADATA` to `Mp4Extractor` to extract XMP metadata
        from top-level UUID boxes.
    *   Fix corrupted AC-3, DTS and LPCM audio when playing DVD-style MPEG-PS
        content, by stripping the `private_stream_1` sub-stream header from each
        PES packet in `PsExtractor` before the payload is passed to the audio
        reader ([#3327](https://github.com/androidx/media/issues/3327)).
    *   Fix failure in `FragmentedMp4Extractor` when a version 1 `tfdt` box
        encodes a negative `baseMediaDecodeTime`
        ([#3412](https://github.com/androidx/media/issues/3412)).
    *   MPEG-TS: Support parsing H.264 and H.265 frame packing arrangement SEI
        messages to populate `Format.stereoMode`
        ([#3419](https://github.com/androidx/media/issues/3419)).
    *   Parse Dolby Vision Profile 20 configuration data and reject unsupported
        Dolby Vision profiles instead of playing back as standard HEVC with
        incorrect colors ([#3427](https://github.com/androidx/media/pull/3427)).
    *   MP3: Revert LAME/Xing encoder delay & padding metadata adjustment
        because it's incompatible with many `MediaCodec` MP3 decoders
        ([#3425](https://github.com/androidx/media/issues/3425)).
    *   Matroska: Fix `NullPointerException` when parsing nested `ChapterAtom`
        elements ([#3438](https://github.com/androidx/media/issues/3438)).
    *   Ogg: Fix bug where a packet whose size is a multiple of 255 bytes and
        ends at a page boundary is merged with the following packet.
    *   MP4: Parse `mebx` boxed timed metadata tracks in `Mp4Extractor` and
        `FragmentedMp4Extractor`. Tracks carrying an `it35` key are exposed as
        `MimeTypes.APPLICATION_ITUT_T35` (enabling HAGC playback). Other `mebx`
        tracks are ignored unless `FLAG_EMIT_RAW_MEBX_DATA` is set, in which
        case all `mebx` tracks are emitted as raw `MimeTypes.APPLICATION_MEBX`.
    *   Ogg: Support extracting Opus end-padding for gapless playback
        ([#2576](https://github.com/androidx/media/issues/2576)), and fix sample
        timestamps after seeking to a page that starts with a continued packet.
    *   Ogg: Fix decode errors and ~1s timestamp jumps in chained Ogg Opus
        streams by ignoring mid-stream Opus ID and comment header packets.
    *   ADTS: Fix `AdtsExtractor` deriving the audio format from a false sync
        word in the payload of a partial first frame, which could cause playback
        of live AAC streams joined mid-frame to fail or stall
        ([#3464](https://github.com/androidx/media/issues/3464)).
    *   Fix `ArrayIndexOutOfBoundsException` in `FragmentedMp4Extractor` when a
        fragment contains a `trun` box with no samples
        ([#3471](https://github.com/androidx/media/issues/3471)).
    *   ADTS: Add `FLAG_DISABLE_ID3_METADATA` to `AdtsExtractor` to stop ID3
        data in the stream from being output as an `application/id3` track.
    *   MP4: Fix gapless playback of AAC tracks whose muxer (such as FFmpeg)
        shortens the last `stts` entry to exclude the encoder padding, which
        caused the padding to be derived as 0 from the `elst` edit list and the
        end of the last frame to be played
        ([#3489](https://github.com/androidx/media/issues/3489)).
    *   Fix large upfront peek buffer allocations and `OutOfMemoryError` when
        sniffing corrupt or non-media files that start with `ID3`
        ([#3502](https://github.com/androidx/media/issues/3502)).
    *   Matroska: Fix `ParserException` when parsing files with a non-standard
        `0x80` element outside `ChapterAtom`, such as `MuxingApp` written by
        `libmkv` 0.6.4 / HandBrake 0.9.4
        ([#3562](https://github.com/androidx/media/issues/3562)).
*   Inspector:
    *   Support retrieving XMP metadata from MP4 files using
        `MetadataRetriever`.
    *   Support extracting `mebx` boxed timed metadata tracks in
        `MediaExtractorCompat` as `MimeTypes.APPLICATION_MEBX`.
    *   Fix an issue where cancelling the future returned by
        `MetadataRetriever.retrieveDurationUs()` prevented `close()` from
        releasing the underlying `MediaSource`
        ([#3468](https://github.com/androidx/media/issues/3468)).
    *   Fix `MediaExtractorCompat` to return `MediaFormat.KEY_FRAME_RATE` as an
        integer, matching the platform `MediaExtractor`.
    *   Fix `MediaExtractorCompat.getSampleCryptoInfo` to copy all array fields
        into the caller's `MediaCodec.CryptoInfo`, matching the platform
        `MediaExtractor` and preventing subsequent calls or reads from
        overwriting previously returned arrays.
    *   Fix `ParserException` in `MetadataRetriever` when retrieving metadata
        from MP4 and MOV files with MPEG (MP1, MP2, MP3) or DTS audio tracks.
*   Inspector Frame:
    *   Fix clipping of wide-gamut BT.2020 colors in the SDR base image when
        extracting Ultra HDR frames with `FrameExtractor`. Out-of-gamut colors
        are now softly compressed into the sRGB gamut instead of being clamped.
*   Audio:
    *   Add workaround for devices that invoke
        `android.media.AudioDeviceCallback` on the wrong thread
        ([#3386](https://github.com/androidx/media/issues/3386)).
    *   Fix potential stuck playbacks after track transitions with compressed
        offload.
    *   Work around an issue on Amazon Fire TV sticks where AC-3 audio could
        freeze during period transitions
        ([#3448](https://github.com/androidx/media/issues/3448)).
    *   Support trimming end-of-stream encoder padding for Ogg and WebM/Matroska
        Opus gapless playback
        ([#2576](https://github.com/androidx/media/issues/2576)).
    *   Fix dynamic offload gapless delay and padding updates during track
        transitions so they apply to the incoming track rather than the playing
        track.
    *   Trim encoder end-padding on single streams and the final stream in a
        playlist in addition to mid-playlist gapless transitions
        ([#2576](https://github.com/androidx/media/issues/2576)).
    *   Avoid unnecessary audio buffer copies in `TrimmingAudioProcessor` after
        start-of-stream encoder delay trimming has completed and no
        end-of-stream padding needs to be trimmed.
    *   Fix an issue where buffered skipped silence was included in
        `AudioSink.getCurrentPositionUs(boolean)` and reported using
        `AudioSink.Listener.onSilenceSkipped()` before playback reached the
        skipped region ([#3472](https://github.com/androidx/media/issues/3472)).
    *   Set codec provenance using `AudioTrack.Builder.setCodecProvenance` on
        API 37+ when playing spatialized multichannel PCM audio decoded from a
        compressed format.
    *   Fix `AudioTrack` initialization retries being skipped when 1 second of
        audio is at least as large as the initial buffer size, which made DTS-HD
        passthrough fail on devices with limited audio memory
        ([#3487](https://github.com/androidx/media/issues/3487)).
    *   Fix an issue during consecutive offloaded audio playback where
        `AudioTrack` timestamps could continue polling at 10-second intervals
        across a track transition, losing up to 10 seconds from the reported
        playback position.
*   Video:
    *   Fix reporting of late video frames with identical release timestamps so
        that they are reported as dropped instead of skipped.
    *   Allow falling back to an H.265/HEVC decoder for backward-compatible
        Dolby Vision Profile 7 streams, and no longer fall back to an AV1
        decoder for Profile 10 streams whose base layer signals full range with
        unspecified transfer characteristics
        ([#3486](https://github.com/androidx/media/issues/3486)).
    *   Fix decoder selection in `MediaCodecUtil` to avoid selecting primary
        decoders that don't functionally support the format's profile (such as a
        Dolby Vision decoder for a different profile) when no decoder fully
        supports the format
        ([#3486](https://github.com/androidx/media/issues/3486)).
*   Text:
    *   Add `MediaItem.SubtitleConfiguration.timeOffsetUs` to shift the
        timestamps of sideloaded subtitles relative to the media. The offset can
        be changed during playback with `Player.replaceMediaItem(int,
        MediaItem)` without interrupting playback
        ([#1976](https://github.com/androidx/media/issues/1976)).
    *   SubRip: Add support for injecting a `CharsetDetector` into
        `DefaultSubtitleParserFactory` to detect the character encoding of
        standalone SubRip subtitles without a byte order mark
        ([#2247](https://github.com/androidx/media/issues/2247)).
    *   Reduce memory usage in `DvbParser` by rendering subtitle regions
        directly into region-sized bitmaps instead of retaining a full-screen
        scratch bitmap.
    *   Fix `IndexOutOfBoundsException` when parsing a WebVTT cue with multiple
        `<ruby>` tags nested inside another tag
        ([#3549](https://github.com/androidx/media/issues/3549)).
*   Effect:
    *   Fix a `NullPointerException` in `DefaultVideoFrameProcessor` when
        flushing (for example, while seeking or scrubbing in
        `CompositionPlayer`)
        ([#3470](https://github.com/androidx/media/pull/3470)).
    *   Fix `DefaultGlObjectsProvider.release` throwing a `GlException` when the
        provider is reused after a release
        ([#2016](https://github.com/androidx/media/issues/2016)).
*   Effect Play services:
    *   Introduce a new `media3-effect-play-services` module providing Google
        Play services media effects, including `EnhancementSessionDecorator` for
        video enhancement and `StudioSoundAudioProcessor` for audio source
        separation.
*   Muxers:
    *   Fix `dOps` box writing for Opus in `Mp4Muxer` and `FragmentedMp4Muxer`
        where `PreSkip`, `InputSampleRate`, and `OutputGain` were written in
        little-endian instead of big-endian
        ([#3431](https://github.com/androidx/media/issues/3431)).
    *   Support writing GPS altitude in `Mp4LocationData` using `Mp4Muxer`.
    *   Add `Muxer.Factory.create(ParcelFileDescriptor)` to allow muxing
        directly to a `ParcelFileDescriptor`.
    *   Write `tfdt` (Track Fragment Base Media Decode Time) box by default in
        `traf` boxes of fragmented MP4 files to provide media decode timestamps.
    *   Support writing E-AC-3 and E-AC-3 JOC (Dolby Atmos) `dec3` container
        boxes in `Mp4Muxer`.
    *   Add WebM format support to `MediaMuxerCompat`.
    *   Write `mfra` (Movie Fragment Random Access) box at the end of fragmented
        MP4 files to allow seeking in `FragmentedMp4Extractor` using
        `FLAG_READ_MFRA_FOR_SEEK_MAP`.
    *   Fix crash in `Mp4Writer` and `FragmentedMp4Writer` when writing an EOS
        sample before any other samples are written.
    *   Fix container compliance when muxing Dolby content into MP4 or
        Fragmented MP4 files by advertising the `dby1` compatible brand in the
        container header ([#3369](https://github.com/androidx/media/pull/3369)).
    *   Support 32-bit float PCM audio tracks in `Mp4Muxer` and
        `FragmentedMp4Muxer`
        ([#3389](https://github.com/androidx/media/issues/3389)).
    *   Reject unsupported Dolby Vision profiles in `Mp4Muxer` and
        `FragmentedMp4Muxer` when adding tracks.
    *   Support 24-bit and 32-bit integer PCM audio tracks in `Mp4Muxer` and
        `FragmentedMp4Muxer`.
    *   Validate the track `Format` when adding a track to `Mp4Muxer` or
        `FragmentedMp4Muxer`, instead of failing later when writing samples or
        closing the muxer.
    *   Make repeated calls to `Muxer.close()` a no-op in all library `Muxer`
        implementations, and treat the muxer as closed even if `close()` throws.
        Calling any other method after `close()` now throws an
        `IllegalStateException`.
*   IMA extension:
    *   Forward player pause and resume events to the IMA SDK in
        `ImaServerSideAdInsertionMediaSource`.
    *   Support the IMA SDK's `ResizablePlayer` interface to allow interactive
        ads to resize and reposition the video player view within the ad
        container, and add
        `ImaAdsLoader.requestAds(DataSpec, Object, AdViewProvider)` (deprecating
        `ImaAdsLoader.requestAds(DataSpec, Object, ViewGroup)`).
*   Session:
    *   Add `MediaConstants.EXTRAS_KEY_PLAYLIST_ID`,
        `MediaConstants.EXTRAS_KEY_PLAYLIST_TITLE`,
        `MediaConstants.EXTRAS_KEY_PLAYLIST_ARTWORK_URI`, and
        `MediaConstants.EXTRAS_KEY_CATEGORIES` to populate playlist and item
        metadata from legacy metadata and descriptions, and
        `MediaConstants.EXTRAS_KEY_SUGGESTED_TYPE` and
        `MediaConstants.EXTRAS_KEY_TTL_SECONDS` for suggestion
        `LibraryParams.extras`.
    *   Fix `SecurityException` crash when creating or releasing a
        `MediaSession` on devices that enforce strict `PendingIntent` limits.
    *   Fix issue where `MediaSession.getControllerForCurrentRequest()` returned
        `null` during play requests on Android 12 (API 31 and 32) when
        `MediaSessionService` was not yet in the foreground.
    *   Fix `IllegalArgumentException` crash when a `MediaController` connects
        to a legacy session that reports a negative maximum volume.
    *   Fix an issue where calling `MediaController.setMediaItem` or
        `setMediaItems` followed by `play()` on a paused legacy
        `MediaSessionCompat` could dispatch an unsupported `onPrepareFrom*`
        callback instead of `onPlayFrom*`, or dispatch `onPlay()` without
        re-initializing the requested media item.
    *   Fix `NullPointerException` in legacy `MediaBrowser` when receiving a
        custom command response
        ([#3432](https://github.com/androidx/media/issues/3432)).
    *   Fix `IllegalArgumentException` crash when receiving legacy metadata with
        duplicate keys in its underlying `Bundle`.
    *   Coalesce outgoing `MediaControllerCompat.TransportControls` calls made
        within the same `Looper` iteration when controlling a legacy
        `MediaSessionCompat` (for example, calling `setMediaItem`, `prepare`,
        and `play` together now dispatches a single `onPlayFrom*` callback).
    *   Stabilize media button preferences APIs.
    *   Reduce memory usage by no longer retaining compressed artwork data in
        `CacheBitmapLoader`.
    *   Avoid redundant `MediaSession.setQueue(null)` calls on timeline updates
        when the platform session queue is already `null` (for example, when
        `Player.COMMAND_GET_TIMELINE` is unavailable).
    *   Fix an issue where `MediaSessionService` did not give a service
        implementation the option to recover properly by not attempting to
        create a new session
        ([#3490](https://github.com/androidx/media/issues/3490)).
    *   Report `Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE` instead of
        `Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED` when a legacy
        `MediaSessionCompat` metadata update modifies the active queue item's
        metadata or duration without changing the queue.
    *   Fix missing artwork for legacy sessions that set a `null`
        `METADATA_KEY_DISPLAY_ICON` (or artwork URI) alongside a valid
        `METADATA_KEY_ALBUM_ART`: null artwork values are now skipped when
        converting legacy metadata.
    *   Fix a bug where controllers from apps with notification listener access
        were marked as untrusted when the controller package wasn't explicitly
        queried in the session app's manifest (fixed for platform and legacy
        controllers on API 33+, and for all controllers on API 30+ when the
        listener service is exported)
        ([#3507](https://github.com/androidx/media/issues/3507)).
    *   Add a Gradle dependency constraint requiring
        `androidx.mediarouter:mediarouter` `1.9.1` or later when also used by
        the app, avoiding `BadParcelableException` and `ClassCastException`
        crashes when unparceling route descriptor bundles on API 30+.
*   UI:
    *   Fix RTL subtitle punctuation positioning and span range preservation
        when bidirectional text wrapping is enabled
        ([#3454](https://github.com/androidx/media/issues/3454),
        [#3455](https://github.com/androidx/media/issues/3455)).
    *   Add `TrackSelectionState` and `TrackSelectionParametersState` classes
        and their corresponding Composable state remember functions to the
        `media3-ui-compose` module.
    *   Introduce `PresentationState.videoAspectRatio` and make
        `Modifier.resizeWithContentScale` take `aspectRatio: Float?` instead of
        `sourceSizeDp: Size?`.
    *   Add `CuesState` class and `rememberCuesState` Composable to the
        `media3-ui-compose` module for listening to player's current cues.
    *   Add scrubbing mode support to `ProgressSlider` if it is based on
        `ExoPlayer` or `CompositionPlayer`.
    *   Add `showArtwork` support to `PresentationState` and use it to time
        rendering of the provided optional `artwork` Composable in
        `ContentFrame` and `Player`. Add `Artwork` Composable to be used as the
        default value for the `artwork` slot.
    *   Add new fields to `PlayPauseButtonState` (`showBuffering`, `showRetry`,
        `showReplay`) and use them in `PlayPauseButton` to render more icons and
        a buffering indicator.
    *   Add `PlaybackState` class to allow custom playback state observation,
        and introduce `BufferingIndicator` as a button-independent component.
    *   Fix an issue where `PlayerView` and `PlayerControlView` showed ad
        markers at period boundaries for live postroll placeholders in
        multi-period livestreams.
    *   Composable slots of `Player`, `ContentFrame`, `PlayerDefaults` and
        `MiniController` no longer receive the player or the controls visibility
        as parameters. Capture them from the calling scope instead (for example,
        `topControls` is now `@Composable BoxScope.() -> Unit`). This is a
        breaking change on an unstable API.
    *   Add `alignment` parameter to `ContentFrame`, `Player` and
        `Modifier.resizeWithContentScale` to position the scaled content within
        its container, and clip the content of `ContentFrame` to its bounds, so
        that video scaled with `ContentScale.Crop` no longer draws outside it.
    *   Add livestream UI support to `ProgressSlider`,
        `ProgressStateWithTickCount` and `ProgressStateWithTickInterval` by
        exposing `isLive` and `liveOffsetMs`. Add `LiveButton` Composable to
        `media3-ui-compose-material3`
        ([#2213](https://github.com/google/ExoPlayer/issues/2213)).
    *   Add a `subtitles` Composable slot to `ContentFrame` and `Player`, with
        default support in `media3-ui-compose-material3` for rendering bitmap
        and horizontal text subtitle cues.
    *   Add `SubtitleView.setTextDirectionHeuristic` to allow customizing the
        text direction heuristic used for bidirectional subtitle text wrapping
        ([#3454](https://github.com/androidx/media/issues/3454)).
    *   Animate all control slots in `Player` in `media3-ui-compose-material3`,
        including custom ones, and remove the `visible` parameter from
        `PlayerDefaults.TopControls`, `CenterControls` and `BottomControls`.
        This is a breaking change on an unstable API.
    *   Support `AdViewProvider.getAdVideoView()` in `PlayerView` by wrapping
        `exo_content_frame` in `exo_content_frame_container`.
    *   Reduce memory usage in `SubtitleView` by releasing cached subtitle
        bitmaps and text layouts when cues are cleared, and fix an issue where
        stale subtitle text could remain visible when a cue has insufficient
        width to lay out.
    *   Fix an issue where `PlayerSurface` and `ContentFrame` with
        `SURFACE_TYPE_SURFACE_VIEW` turned surrounding Compose backgrounds black
        on Android 11 and earlier
        ([#2638](https://github.com/androidx/media/issues/2638),
        [#3285](https://github.com/androidx/media/issues/3285),
        [#3466](https://github.com/androidx/media/issues/3466)).
    *   Configure a width-based fractional seek tolerance in
        `ExoPlayer.getScrubbingModeParameters()` when `ProgressSlider` in
        `media3-ui-compose-material3` is used with `ExoPlayer`.
    *   Fix `PlayerControlView` settings popup alignment when the control view
        or its parent has padding or window insets applied
        ([#234](https://github.com/androidx/media/issues/234)).
    *   Apply the user's system caption style and text size in `SubtitleView`
        (and therefore `PlayerView`) even if the system "Show captions" setting
        is off, so that subtitles turned on in the app match the user's
        preferences. This is guarded by
        `Flags.FLAG_APPLY_USER_CAPTION_STYLE_IF_CAPTIONS_DISABLED`, which is
        enabled in canary mode.
*   Ktor extension:
    *   Fix an issue where `KtorDataSource` could treat mid-stream connection
        failures as end-of-input instead of throwing an
        `HttpDataSourceException`
        ([#3460](https://github.com/androidx/media/pull/3460)).
*   OkHttp extension:
    *   Fix the error code of failures in `OkHttpDataSource.open` before a
        response arrives, which was always
        `ERROR_CODE_IO_NETWORK_CONNECTION_FAILED`. For example, a timeout now
        gets `ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT`, and a cleartext request
        that the network security policy blocks now throws
        `CleartextNotPermittedException`.
*   HLS extension:
    *   Parse `VIDEO-RANGE` (`PQ` and `HLG`) on `EXT-X-STREAM-INF` and
        `EXT-X-I-FRAME-STREAM-INF` into `Format.colorInfo`
        ([#3441](https://github.com/androidx/media/issues/3441)).
    *   Fix `NullPointerException` when parsing MPEG-TS `EXT-X-MAP`
        initialization segments that contain PES media samples
        ([#3456](https://github.com/androidx/media/issues/3456)).
    *   Fix regression where `Format.id` and `Format.metadata` were `null` for
        exposed HLS tracks
        ([#3402](https://github.com/androidx/media/issues/3402)).
    *   Clip asset-list ads to `X-PLAYOUT-LIMIT` and skip those that fall
        entirely past the limit, and default the content resume offset to 0 when
        an interstitial omits `X-RESUME-OFFSET` and its duration is unknown even
        if `X-PLAYOUT-LIMIT` is set.
    *   Fix an issue where resolving an `X-ASSET-LIST` interstitial overwrote
        the content resume offset contributions of other interstitials in the
        same ad group.
    *   Fix issues where reloading a failed or canceled HLS media chunk could
        retain partially buffered samples without discarding or splicing, or
        reset the load position to an outdated seek position
        ([#3362](https://github.com/androidx/media/issues/3362)).
    *   Fix `IllegalStateException` when seeking to the start of a buffered
        segment after an adaptive track switch.
    *   Fix several playback issues when switching pathways with HLS Content
        Steering ([#3465](https://github.com/androidx/media/issues/3465)).
    *   Fix playback failure for multivariant playlists that declare a
        non-positive `FRAME-RATE` (for example `FRAME-RATE=0.000`), which are
        now parsed as having an unknown frame rate
        ([#3540](https://github.com/androidx/media/issues/3540)).
*   DASH extension:
    *   Support parsing Alternative MPD Insertion
        (`urn:mpeg:dash:event:alternativeMPD:insert:2025`) and Replacement
        (`urn:mpeg:dash:event:alternativeMPD:replace:2025`) events in
        `DashManifestParser` and expose them as `AlternativeMpdEvent` instances
        in `Period.alternativeMpdEvents`. This is a breaking change for apps
        that subclass `DashManifestParser`: `DashManifestParser.buildPeriod` now
        takes an additional `List<AlternativeMpdEvent>` parameter and the
        previous overload has been removed. Apps overriding
        `DashManifestParser.parseEventStream(XmlPullParser)` must override
        `DashManifestParser.parseEventStream(XmlPullParser, String)` instead, as
        the former is deprecated and will be made private in a future release.
    *   Parse CICP color information (`ColourPrimaries`,
        `TransferCharacteristics`, `MatrixCoefficients`, and
        `VideoFullRangeFlag`) from `EssentialProperty` and
        `SupplementalProperty` descriptors into `Format.colorInfo`
        ([#3426](https://github.com/androidx/media/issues/3426)).
    *   Support whitespace-separated lists of `@id` values in trick mode
        (`http://dashif.org/guidelines/trickmode`) descriptor `@value`
        attributes ([#3315](https://github.com/androidx/media/issues/3315)).
    *   Support parsing `<ProducerReferenceTime>` in `DashManifestParser`,
        exposing it in `AdaptationSet.producerReferenceTimes`, and using it to
        populate `Timeline.Window.presentationStartTimeMs` and
        `Timeline.Window.windowStartTimeMs` for VOD streams.
    *   Add support for DASH Content Steering
        ([#1689](https://github.com/androidx/media/issues/1689)).
    *   Fix a `NullPointerException` that could occur when parsing a DASH
        manifest with a missing attribute in `<UTCTiming>` element
        ([#3436](https://github.com/androidx/media/issues/3436)).
    *   Fix duplicated or garbled CEA-608 subtitles when a stream has multiple
        embedded caption tracks
        ([#887](https://github.com/androidx/media/issues/887)).
*   RTSP extension:
    *   Fix an `IllegalStateException` crash that occurred when processing
        delayed network responses after the RTSP client was closed.
    *   Fix issue where rapid scrubbing could incorrectly trigger the TCP
        protocol fallback mechanic.
    *   Fix an `IllegalStateException` crash that can occur when processing
        delayed network responses after the RTSP client resets state during
        track reselection, session teardown, or uri redirection.
    *   Fix issue where seeking again prior to playback restart could cause an
        `IllegalStateException` crash.
    *   Fix issue where seeking backward while a seek is already pending could
        cause audio dropout and video playback freeze.
    *   Fix an issue where H.264 and H.265 keyframe access units ending with an
        aggregation or non-IDR packet were not flagged as keyframes, causing
        playback to remain stuck in buffering
        ([#3434](https://github.com/androidx/media/issues/3434)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   Opus extension: Fix JNI crash when decoding invalid Opus data.
    *   Opus extension: Fix discard padding being ignored when pre-skip and
        discard padding fall on the same packet
        ([#2576](https://github.com/androidx/media/issues/2576)).
*   Cast extension:
    *   Introduce `SessionAvailabilityListener.SessionUnavailableReason` to
        represent the reason for session unavailability, and provide an
        overloaded method for
        `SessionAvailabilityListener.onCastSessionUnavailable` to expose it.
    *   Fix an issue where playback would unexpectedly resume locally after
        stopping a Cast session.
    *   Log an error when `RemoteMediaClient` operations (such as play, pause,
        speed change, repeat mode, volume, mute, or track selection) fail in
        `RemoteCastPlayer`
        ([#3373](https://github.com/androidx/media/issues/3373)).
    *   Fix `ArrayIndexOutOfBoundsException` in `RemoteCastPlayer` when the Cast
        receiver queue changes or shrinks while a seek operation is pending
        ([#3372](https://github.com/androidx/media/issues/3372)).
    *   Fix an issue with the default Cast receiver where the timeline only
        populated media items immediately surrounding the active item rather
        than the entire playlist
        ([#3129](https://github.com/androidx/media/issues/3129)).
    *   Update the timeline and playback position immediately when modifying the
        playlist (`setMediaItems`, `addMediaItems`, `moveMediaItems`,
        `removeMediaItems`) or seeking in `RemoteCastPlayer`, and queue
        successive playlist operations so they execute reliably in order
        ([#2639](https://github.com/androidx/media/issues/2639),
        [#3272](https://github.com/androidx/media/issues/3272)).
    *   Fix an issue where calling `addMediaItems` on an empty queue in
        `RemoteCastPlayer` failed to load the media items on the Cast receiver
        ([#2402](https://github.com/androidx/media/issues/2402)).
    *   Fix an issue in `RemoteCastPlayer` where reaching the end of the Cast
        receiver queue cleared the timeline instead of retaining the playlist.
    *   Fix an issue where `playWhenReady`, `repeatMode`, and
        `playbackParameters` were not transferred or applied when set on
        `RemoteCastPlayer` before loading media items (for example, during
        local-to-remote playback transfer in `CastPlayer`)
        ([#889](https://github.com/androidx/media/issues/889)).
    *   Fix an issue where `RemoteCastPlayer` load requests were dropped by
        Android TV receivers
        ([#3462](https://github.com/androidx/media/issues/3462)).
    *   Update `com.google.android.gms:play-services-cast-framework` dependency
        to `23.0.0`.
    *   Add `CastParams.Builder.setSystemOutputSwitcherEnabled(boolean)` to
        configure whether Cast devices appear in the system output switcher
        without requiring `MediaTransferReceiver` to be declared in
        `AndroidManifest.xml`, and enable the system output switcher by default
        for apps targeting API 37+ on devices running API 37+.
    *   Support predefined Cast `MediaMetadata` fields in
        `DefaultMediaItemConverter` by mapping fields without a dedicated
        `MediaItem.mediaMetadata` property to and from
        `MediaItem.mediaMetadata.extras`, and preserve custom extras in
        `MediaInfo.customData`.
    *   Stop throwing exceptions in `DefaultMediaItemConverter` when a playback
        URI is missing or conversion fails, preserving the media ID and metadata
        in the `CastPlayer` timeline for Cast queue items without a playback
        URI.
    *   Add `SessionAvailabilityListener.onCastSessionAvailable(boolean)` to
        indicate whether an available Cast session was started using
        [intent to join](https://developers.google.com/cast/docs/android_sender/intent_to_join),
        and preserve remote playback state instead of overwriting it with local
        player state when joining a Cast session using intent to join in
        `CastPlayer`.
    *   Populate `MediaInfo` and timeline durations from
        `MediaMetadata.durationMs` for non-live items in
        `DefaultMediaItemConverter` and `RemoteCastPlayer`, and retain
        receiver-resolved durations and livestream status across queue seeks.
    *   Fix an issue where `RemoteCastPlayer` cleared its timeline before
        transferring playback state back to the local player in `CastPlayer`
        when the receiver app stopped externally
        ([#2182](https://github.com/androidx/media/issues/2182)).
    *   Update `androidx.mediarouter:mediarouter` dependency to `1.9.1`, fixing
        a race condition when selecting a newly visible route via the system
        output switcher, crashes when unparceling route descriptor bundles with
        unknown `Parcelable` classes or unexpected types, and accessibility
        click activation in `MediaRouteChooserDialog`.
*   Demo app:
    *   Add support for DRM-protected media items and an additional HLS sample
        stream to the session demo app catalog.
    *   Configure `RemoteCastPlayer` with a `CastTrackSelector` in the session
        demo app to enable subtitle and audio track selection while casting.
    *   Allow reordering playlist items by dragging in the session demo app.
*   Remove deprecated symbols:
    *   Remove `androidx.media3.transformer.TextureAssetLoader`. Use
        `androidx.media3.transformer.RawAssetLoader` instead.
    *   Remove `DashUtil.buildDataSpec(Representation, RangedUri, int)` and
        `DashUtil.buildDataSpec(Representation, String, RangedUri, int)`. Use
        `DashUtil.buildDataSpec(Representation, BaseUrl, RangedUri, int,
        Map<String, String>)` instead.
    *   Remove public `DefaultDecoderFactory` constructors. Use
        `DefaultDecoderFactory.Builder` instead.
    *   Remove `DefaultLoadErrorHandlingPolicy.DEFAULT_TRACK_BLACKLIST_MS`. Use
        `DefaultLoadErrorHandlingPolicy.DEFAULT_TRACK_EXCLUSION_MS` instead.
    *   Remove
        `DefaultVideoFrameProcessor.Factory.Builder.setRequireRegisteringAllInputFrames(boolean)`.
        Use
        `VideoFrameProcessor.INPUT_TYPE_SURFACE_AUTOMATIC_FRAME_REGISTRATION`
        instead.
    *   Remove
        `EditedMediaItemSequence.Builder.experimentalSetForceAudioTrack(boolean)`
        and
        `EditedMediaItemSequence.Builder.experimentalSetForceVideoTrack(boolean)`.
        Use `EditedMediaItemSequence.Builder(Set)` instead.
    *   Remove `EditedMediaItemSequence.forceAudioTrack`. Use
        `trackTypes.contains(C.TRACK_TYPE_AUDIO)` instead.
    *   Remove `EditedMediaItemSequence.forceVideoTrack`. Use
        `trackTypes.contains(C.TRACK_TYPE_VIDEO)` instead.
    *   Remove `ExportResult.durationMs` and
        `ExportResult.Builder.setDurationMs`. Use
        `ExportResult.approximateDurationMs` and
        `ExportResult.Builder.setApproximateDurationMs` instead.
    *   Remove `SilenceSkippingAudioProcessor.DEFAULT_PADDING_SILENCE_US`.
        Specify silence behavior using `silenceRetentionRatio` instead.
    *   Remove `Timeline.getPeriodPosition(Window, Period, int, long, long)`.
        Use `Timeline.getPeriodPositionUs(Window, Period, int, long, long)`
        instead.
*   Build:
    *   Increase Gradle `minSdk` to 24.

### 1.12.0-rc02 (2026-12-21)

Use the 1.12.0 [stable version](#1120-2027-01-06).

### 1.12.0-rc01 (2026-11-25)

Use the 1.12.0 [stable version](#1120-2027-01-06).

### 1.12.0-beta01 (2026-11-11)

Use the 1.12.0 [stable version](#1120-2027-01-06).

### 1.12.0-alpha02 (2026-10-26)

Use the 1.12.0 [stable version](#1120-2027-01-06).

### 1.12.0-alpha01 (2026-10-21)

Use the 1.12.0 [stable version](#1120-2027-01-06).

## 1.11

### 1.11.2 (2026-12-21)

This release includes the following changes since the
[1.11.1 release](#1111-2026-09-10):

*   Audio:
    *   Fix an issue during consecutive offloaded audio playback where
        `AudioTrack` timestamps could continue polling at 10-second intervals
        across a track transition, losing up to 10 seconds from the reported
        playback position.

### 1.11.1 (2026-09-10)

This release includes the following changes since the
[1.11.0 release](#1110-2026-08-05):

*   ExoPlayer:
    *   Move the flag to enable/disable HAGC metadata for progressive media from
        `MediaSource.Factory` to `ExtractorsFactory`. The previous
        `setExperimentalEnableHagcPlayback` method is removed and replaced by
        `ExtractorsFactory.setParseHagcMetadata`. This also resolves an issue
        where disabling didn't work for Matroska/WebM containers.
    *   Fix a playback stall caused when prewarming a non-transitioning
        secondary renderer.
    *   Fix pre-warming issue where the `Surface` should be returned to the
        primary renderer when a seek resets and disables both renderers.
    *   Fix `ArrayIndexOutOfBoundsException` when a live timeline refresh moves
        the default position past a server-side inserted ad that is currently
        being played ([#3348](https://github.com/androidx/media/issues/3348)).
    *   Fix a scrubbing mode issue where stale video frames could be briefly
        displayed when seeking with
        `ScrubbingModeParameters.allowSkippingMediaCodecFlush` enabled.
*   Extractors:
    *   Matroska: Fix issue where Tracks placed after clusters wouldn't result
        in a seekable timeline
        ([#3377](https://github.com/androidx/media/issues/3377)).
*   Audio:
    *   Fix buffer size calculation in `SilenceSkippingAudioProcessor` so that
        the minimum silence duration is not incorrectly scaled down by the frame
        size ([#3271](https://github.com/androidx/media/pull/3271)).
    *   Fix 8-bit PCM handling in `PcmAudioUtil` to treat samples as unsigned as
        defined by Android
        ([#3271](https://github.com/androidx/media/pull/3271)).
    *   Fix offload issue in which playback could stall during pre-roll or
        gapless transitions due to limited hardware buffer sizes.
    *   Fix bug in `DefaultAudioSink` where release count doesn't decrease when
        playback thread is no longer alive
        ([#3338](https://github.com/androidx/media/issues/3338)).
*   Session:
    *   Fix `NullPointerException` when an in-process `MediaController` is
        released from a `Player.Listener` callback
        ([#3375](https://github.com/androidx/media/issues/3375)).
    *   Fix deadlock on the main thread when a legacy `MediaBrowser` connects to
        a service returning an asynchronous result from `onGetLibraryRoot()` or
        `onConnectAsync()`
        ([#3393](https://github.com/androidx/media/issues/3393)).
*   HLS extension:
    *   Fix calculation of content resume offset when the target segment for
        snapping is not yet in the playlist
        ([#3322](https://github.com/androidx/media/issues/3322)).
    *   Fix an issue where a fully consumed `HlsMediaChunk` retries loading on
        receiving `EOFException` from the extractor
        ([#3350](https://github.com/androidx/media/issues/3350)).
*   DASH extension:
    *   Fix incorrect sample timestamp calculation for image tracks with a
        `presentationTimeOffset`
        ([#3334](https://github.com/androidx/media/issues/3334)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   Opus: Fix memory corruption when multiple `OpusDecoder` instances are
        initialized concurrently.
    *   MPEG-H: Fix memory leak, truncation of non-ASCII characters, and
        potential native crash under low-memory conditions when sending commands
        to the `MpeghUiManager`
        ([#3365](https://github.com/androidx/media/issues/3365)).

### 1.11.0 (2026-08-05)

This release includes the following changes since the
[1.10.1 release](#1101-2026-05-12):

*   Common library:
    *   Add `Format.channelMask` to explicitly represent the audio channel mask,
        and a new `Util.getAudioTrackChannelConfig(Format)` overload to safely
        resolve it.
    *   Upgrade Kotlin from 2.0.20 to 2.2.0.
*   ExoPlayer:
    *   Fix a timing-dependent concurrency bug that could cause an
        `IllegalStateException` or `IndexOutOfBoundsException` in ExoPlayer.
    *   Relax ad group count checks in `AdsMediaSource` to allow the ad group
        count to decrease when an ad group is fully processed
        (`hasUnplayedAds()` is `false`), accommodating dynamic ad group resizing
        during reset workflows.
    *   Add `getFlags()` and `FLAG_STRICT_DURATION` to `SampleStream` to allow
        streams to report flags, and update renderers to check these flags
        dynamically.
    *   Fall back to the frame rate estimator in `MediaCodecVideoRenderer` and
        to the codec output format in `MediaCodecAudioRenderer` to calculate the
        codec operating rate when the stream formats do not provide a valid
        value, and avoid unnecessary codec resets.
    *   Remove clipping of content for client-side inserted ads in the core
        player. Instead, `AdsMediaSource` takes care of the clipping logic.
        Custom client-side inserted ads sources need to be updated to implement
        the content clipping internally.
    *   Mark tracks with a well-formed but unrecognized codec profile or level
        as `supported=NO_EXCEEDS_CAPABILITIES` instead of `supported=YES` (which
        is how tracks with missing or malformed profile or level info are
        marked). This ensures these tracks (which are unlikely to be supported
        by the device) are not selected when there are better-supported
        alternatives.
    *   Add `DefaultPreloadManager.SimpleRankingDataComparator`, which is a
        `RankingDataComparator` that compares the ranks of the media items based
        on their distances to the index of the current playing media item. Apps
        can override its `compare(Integer, Integer)` method if a more fine-tuned
        comparison logic is needed. The custom `SimpleRankingDataComparator` can
        be injected via a new constructor of `DefaultPreloadManager.Builder`.
    *   Reduce the OOM risk of
        `DefaultLoadControl.prioritizeTimeOverSizeThresholds` by falling back to
        buffer byte size limits if available heap memory seems tight.
    *   Align handling of still images when `MediaItem.imageDurationUs` is not
        set: JPEG and HEIC still images now 'play' with a very short default
        duration (the same way PNG and other images previously behaved).
    *   Add `MediaSource.prepareSource(MediaSourceCaller, PlayerId,
        BandwidthMeter)` to plumb `BandwidthMeter` to `MediaSource`. The
        deprecated method with custom implementation will still be called by
        default though, it is recommended to implement the new method and use
        `BandwidthMeter.getTransferListener()` to get parity to the old method.
    *   In `DefaultBandwidthMeter`, add support for a custom
        `InitialBitrateSupplier`. This allows apps to provide their own logic
        for determining the initial bitrate estimate, which will be used on
        creation of `DefaultBandwidthMeter` and on network type changes. The
        supplier can be set via
        `DefaultBandwidthMeter.Builder.setInitialBitrateSupplier()`.
    *   Enable dynamic scheduling by default. `ExoPlayer` playback work loop
        will run dynamically as opposed to on a static interval.
    *   Remove an unnecessary reset that can occur when joining tracks with
        pre-roll samples to active playback.
    *   In `DefaultBandwidthMeter`, optimize
        `getInitialBitrateCountryGroupAssignment` to return the country group
        assignments packed into a 32-bit integer instead of an array, reducing
        code size and avoiding allocations.
    *   Fix `AudioTrack` initialization failures on some devices by ensuring the
        retry logic always attempts a minimum of 1 second buffer size if other
        retries (by halving the buffer size) are unsuccessful
        ([#3207](https://github.com/androidx/media/issues/3207)).
    *   Fix codec issue on some devices where the codec was swallowing all
        samples if previously flushed before receiving input buffers.
    *   Add experimental `ExoPlayer.Builder.enablePerStreamMediaProgression()`
        to allow advancing media processing on a per-stream basis. This reduces
        startup latency between playlist items and avoids playback becoming
        "stuck" with very short content
        ([#3122](https://github.com/androidx/media/issues/3122)).
    *   Fix race condition related to audio session id usage where the initial
        audio session id auto-generated by `ExoPlayer` would be used instead of
        the value set by `setAudioSessionId`
        ([#3241](https://github.com/androidx/media/issues/3241)).
    *   Add experimental HAGC (ST 2094-50) timed metadata playback support for
        progressive media (e.g. MP4, Matroska). The player automatically merges
        HAGC metadata tracks with the associated video track and delivers the
        metadata out-of-band to the decoder on API 37+ devices. This behavior
        can be disabled via
        `DefaultMediaSourceFactory.setExperimentalEnableHagcPlayback(false)`.
    *   Add `Format.selectionPriority` representing the relative preference of
        the `Format` in track selection
        ([#3236](https://github.com/androidx/media/pull/3236)).
    *   Fix potential scrubbing mode issue where scrubbing could stall when
        seeking to 'end of stream'.
*   CompositionPlayer:
    *   Fix an issue where `TrackSelector` instances were not being released.
*   Transformer:
    *   Fix an issue where `ExportResult.fileSizeBytes` may be over-reported.
*   Track selection:
    *   Expose `BaseTrackSelection.DEFAULT_FORMAT_COMPARATOR` and add
        `AdaptiveTrackSelection.Factory.setTrackFormatComparator` to allow
        custom format ordering and ABR selection priority beyond bitrate-only
        ordering.
    *   Fix a timing-dependent concurrency issue where rapid sequential updates
        to track selection parameters could result in some updates being lost or
        overwritten.
*   Extractors:
    *   MP4, MP3, and FLAC: Add `FLAG_DISABLE_ARTWORK_METADATA` to allow
        discarding attached pictures and cover art metadata during container
        parsing to reduce runtime memory consumption
        ([#2077](https://github.com/androidx/media/issues/2077)). This can also
        be enabled centrally via
        `DefaultExtractorsFactory.setDisableArtworkMetadata`.
    *   MP4: Add support for extracting ITU-T T.35 (`it35`) timed metadata
        tracks.
    *   MP4: Add support for extracting chapter metadata (both Nero and
        QuickTime formats). QuickTime chapters are preferred if both are
        present. The extracted chapter information is exposed as `Chapter`
        entries within the track's `Metadata`, allowing for native chapter
        navigation in MP4, M4A, and M4B files (such as audiobooks and podcasts)
        ([#2803](https://github.com/androidx/media/issues/2803)).
    *   WAV, Matroska, and MP4: Add support for 64-bit floating point PCM audio
        ([#3090](https://github.com/androidx/media/pull/3090)).
    *   Matroska: Use codec bitstream metadata to populate accurate `ColorInfo`.
    *   MP4: Add support for seeking in fragmented MP4 files using the `mfra`
        box when a `sidx` box is not present. To enable this, provide
        `FLAG_READ_MFRA_FOR_SEEK_MAP` to the `FragmentedMp4Extractor`, which is
        now done by default in `DefaultExtractorsFactory`
        ([#3088](https://github.com/androidx/media/issues/3088)).
    *   Ignore `av1C` data with unsupported version.
    *   MP4: Add support for big-endian floating point PCM in `fpcm` boxes.
    *   Matroska: Parse chapter info to `Chapter` entries in a track's
        `Metadata`.
    *   MPEG-TS: Improve extraction of DTS-HD and DTS Express streams by
        combining the Core and Extension Substream into a single sample, fixing
        playback issues where the two were previously output as separate samples
        ([#3147](https://github.com/androidx/media/pull/3147)).
    *   MP4: Prevent infinite loops and out-of-bounds reads when parsing empty
        `ilst` metadata tag items
        ([#3191](https://github.com/androidx/media/pull/3191)).
    *   MPEG-TS: Ensure the last frame is rendered for streams where the last
        PES packet has a known length
        ([#3206](https://github.com/androidx/media/pull/3206)).
    *   MP3: Fix bitrate reporting for files with Xing and VBRI header.
    *   Matroska: Handle tracks defined in the last cluster
        ([#3250](https://github.com/androidx/media/issues/3250)).
    *   Matroska: Add support for ALAC
        ([#3268](https://github.com/androidx/media/pull/3268)).
    *   MP4: Allow variable length `sgpd` boxes in fragmented MP4 files
        ([#3243](https://github.com/androidx/media/pull/3243)).
    *   AVI: Fix an issue where playing files without keyframe flags on audio
        tracks caused audio loss and `OutOfMemoryError`.
    *   MP3: Use gapless-aware durations from Xing/Info headers
        ([#3183](https://github.com/androidx/media/issues/3183)).
    *   MP3: Adjust LAME/Xing encoder delay and padding metadata to match
        decoded PCM trimming
        ([#3200](https://github.com/androidx/media/pull/3200)).
*   Audio:
    *   Add a 100ms grace period in ExoPlayer's audio renderers when
        transitioning from ready to not-ready state, to debounce transient
        underruns and avoid unexpected buffering states during active playout
        ([#3210](https://github.com/androidx/media/issues/3210)).
    *   Change the default PCM buffer size logic in
        `DefaultAudioTrackBufferSizeProvider` to use a fixed 500ms buffer to
        make it less device dependent.
    *   Update `MediaCodecAudioRenderer` to extract the spatial channelMask from
        the platform decoder, allowing `DefaultAudioSink` to use this explicit
        mask instead of inferring one from the channel count.
    *   Convert parameters of `AudioSink.configure` to data class. Custom
        overrides of `ForwardingAudioSink.configure` need to be migrated to the
        new method signature.
    *   Add support for maintaining pitch when time-stretching an audio stream
        with `EditedMediaItem.Builder#setSpeed(SpeedParameters)`.
    *   Enhance `ToFloatPcmAudioProcessor` to support converting 8-bit PCM,
        16-bit big-endian PCM, and 64-bit floating point PCM to 32-bit floating
        point PCM ([#3090](https://github.com/androidx/media/pull/3090)).
    *   Change return value of `DecoderAudioRenderer.getChannelMapping` to
        `ImmutableIntArray`.
    *   Fix bug where playback gets stuck when playing a playlist of gapless
        audio in compressed offload mode.
    *   Forward `Timeline` and period UID to `AudioSink.configure` and
        `AudioProcessor.StreamMetadata` to provide playlist context to the audio
        processors ([#418](https://github.com/androidx/media/issues/418)).
    *   Set correct `AudioProcessor.StreamMetadata.positionOffsetUs` to allow
        time-based audio processing
        ([#418](https://github.com/androidx/media/issues/418)).
    *   Add support for big endian 32-bit and 64-bit floating point PCM.
    *   Remove fallback path of EAC3-JOC to EAC3 for playback on Google Pixel
        devices as their standard EAC3 decoders cannot decode EAC3-JOC streams
        ([#3257](https://github.com/androidx/media/pull/3257)).
*   Video:
    *   Fix video joining logic to count dropped buffers during joining as
        skipped instead of dropped.
    *   Fix immediate rendering decision when setting new surface to avoid frame
        drops on devices that don't support placeholder surfaces.
    *   Fix frame rate estimation in `MediaCodecVideoRenderer` to be more
        accurate by accounting for dropped or skipped frames.
    *   Allow configuration of the threshold used to schedule frames early. The
        default is 50ms but one can customize the value through
        `MediaCodecVideoRenderer.Builder.setMaxEarlyUsThreshold()`.
    *   Fix bug in `VideoFrameReleaseHelper` where display changes could trigger
        redundant `Choreographer` callbacks and excessive CPU wakeups on the
        main thread.
*   Text:
    *   TTML: Fallback to `displayAlign` from `style` for regions
        ([#2559](https://github.com/androidx/media/issues/2559)).
    *   TTML: Inherit cue start time from parent of `<p>` elements
        ([#3246](https://github.com/androidx/media/issues/3246)).
*   Metadata:
    *   Add `MediaMetadata.discSubtitle` field and parse it from ID3v2.4 `TSST`
        and Vorbis `DISCSUBTITLE` data.
    *   Parse disc number & count from ID3 `TPOS` frame.
*   Effect:
    *   Clear redraw state in `FinalShaderProgramWrapper` when flushing to
        prevent the player from freezing when seeking.
*   Muxers:
    *   Add support for track references (the `tref` box) in `Mp4Muxer` via a
        new `addTrackReference` API. This allows establishing relationships
        between tracks, such as linking a metadata track to the video track it
        describes.
    *   Add `OggMuxer` to allow muxing of `OPUS` or `VORBIS` media streams into
        the `ogg` file format.
    *   Add `WavMuxer` for WAV file generation (supports integer and
        floating-point PCM).
    *   Add `setAttemptStreamableOutputEnabled` to `InAppMp4Muxer.Factory` to
        allow writing smaller non-streamable files without reserved space.
    *   Add support for IAMF audio in `Mp4Muxer` and `FragmentedMp4Muxer`.
*   IMA extension:
    *   Add
        `ImaServerSideAdInsertionMediaSource.AdsLoader.Builder.setPauseAdSlot`
        to allow providing an ad slot to use for pause ads.
    *   Fix bug where back-to-back skippable VAST ads show the skip button
        immediately on the second ad
        ([#3165](https://github.com/androidx/media/issues/3165)).
*   Session:
    *   Fix potential deadlocks and `IllegalStateException` crashes inside
        `MediaNotificationManager` when using a session with a background thread
        player looper.
    *   Enforce stricter threading requirements for `MediaSession` methods. Void
        methods now automatically post execution to the application looper
        thread, and state accessors (getters) explicitly throw an
        `IllegalStateException` if called from a thread other than the
        application looper.
    *   Fix an out-of-bounds timeline merge crash (`IllegalStateException` in
        `MediaUtils.mergePlayerInfo`) by tracking state consistency
        per-controller on the session side.
    *   Add `androidx.media3.session.MediaSessionManager` to provide support for
        querying active media sessions and returning Media3 `SessionToken`
        instances.
    *   Change default behavior of `MediaSession.Callback.onConnect` if the
        method is not overridden to only provide read access to untrusted
        controllers.
    *   Add support to override package name while creating `MediaSession` via a
        new API `MediaSession.Builder#setPackageNameOverride`. The caller must
        have `android.permission.OVERRIDE_MEDIA_SESSION_OWNER` permission to
        override the package name of the session.
    *   Add `MediaSession.Callback.onConnectAsync()`. The new method allows to
        asynchronously process the connection attempt of a controller. Apps can
        return an immediate `Future` with
        `Futures.immediateFuture(ConnectionResult)` to achieve the previous
        behaviour. It's recommended to migrate to the new method because
        `Callback.onConnect` is a candidate to be deprecated.
    *   Fix issue where Bluetooth AVRCP browsing didn't recognise
        `MediaLibraryService` on API 36 and 37.
    *   Fix double-downscaling of artwork in `MediaSession` when the image size
        is close to the platform limit, resolving blurriness in notifications
        ([#3134](https://github.com/androidx/media/issues/3134)).
    *   Fix `ForegroundServiceStartNotAllowedException` crash in
        `MediaNotificationManager` when an asynchronous artwork bitmap load
        callback attempts to start the foreground service while the app is in
        the background ([#3270](https://github.com/androidx/media/issues/3270)).
    *   Fix an issue where `PositionInfo` objects received by a
        `MediaController` were missing their original `Timeline` UIDs. The
        session now reliably translates and propagates these UIDs during state
        updates.
    *   Fix crash by catching `ForegroundServiceStartNotAllowedException` in
        `MediaSessionService.stopSelfSafely()`
        ([#3310](https://github.com/androidx/media/issues/3310)).
    *   Fix unexpected `onMediaItemTransition()` callback on `MediaController`
        when seeking inside the same media item
        ([#3248](https://github.com/androidx/media/issues/3248)).
*   UI:
    *   Fix first frame rendering at the wrong size when `ContentFrame` is
        recomposed mid-playback
        ([#3238](https://github.com/androidx/media/issues/3238)).
    *   Add `CurrentMediaItemState` class and the corresponding
        `rememberCurrentMediaItemState` Composable to `media3-ui-compose`
        module. This state holder is used in `demo-compose` to display various
        metadata information about the currently playing `MediaItem`.
    *   Add `PlaylistState` class and the corresponding `rememberPlaylistState`
        Composable to `media3-ui-compose` module. This state holder is used in
        `demo-compose` to display various metadata information about the
        `MediaItems` set on the Player.
    *   Add fastforwarding/slow motion API to `PlaybackSpeedState`. Use this
        functionality in `demo-compose` to showcase fastforwarding with a long
        press.
    *   Add `MiniController` composable to `media3-ui-compose-material3` module.
        It provides a compact affordance to control the `Player` while
        displaying the title, artist, artwork, and progress of the current media
        item.
    *   Add `ErrorState` class and the corresponding `rememberErrorState`
        Composable to `media3-ui-compose` module. Add `ErrorText` Composable to
        `media3-ui-compose-material3` and make it a default overlay on the
        `Player`.
    *   Publish `PlayerDefaults` object with composables for `TopControls`,
        `CenterControls`, `BottomControls`, and `ErrorOverlay`.
    *   Add `FocusRequester` to `Player` Composable and its content slots.
    *   Publish `PlayerPool` (`common-ktx`) and `rememberPooledPlayer`
        (`ui-compose`) to support preloading of `MediaItems` in sliding window
        UI environments. Showcase this functionality in `demo-compose` with a
        new `ShortFormPlayerScreen`.
    *   Fix shutter suppression bug in `PlayerView` and Compose
        `PresentationState` that caused crashes on timelines that do not support
        period UID lookup
        ([#3264](https://github.com/androidx/media/issues/3264)).
*   Downloads:
    *   Resolve HLS variables in media playlist when fetched for download
        ([#3258](https://github.com/androidx/media/issues/3258)).
*   Ktor extension:
    *   Add a new `media3-datasource-ktor` extension module providing a
        `KtorDataSource` backed by the [Ktor](https://ktor.io/) HTTP stack.
    *   Fix `KtorDataSource` loading the entire HTTP response body into memory
        when opening a connection
        ([#3305](https://github.com/androidx/media/issues/3305)).
*   HLS extension:
    *   Add support for HLS Content Steering and Pathway Cloning
        ([#1689](https://github.com/androidx/media/issues/1689)).
    *   Add `setWithAssetListReset` to `HlsInterstitialsAdsLoader` to allow apps
        to reset fully processed asset list interstitials back to an unavailable
        state for on-demand re-resolution.
    *   Parse `SCORE` attribute of `EXT-X-STREAM-INF` and
        `EXT-X-I-FRAME-STREAM-INF`, and populate it to
        `Format.selectionPriority`
        ([#3236](https://github.com/androidx/media/pull/3236)).
    *   Fix bug where scheduled HLS playlist refreshes continue even if the
        playlist is no longer primary or active
        ([#3254](https://github.com/androidx/media/issues/3254)).
    *   Fix calculation of content resume offset when resolving interstitial
        asset lists ([#3322](https://github.com/androidx/media/issues/3322)).
    *   Fix unexpected audio track timestamp discontinuity when resuming low
        latency live playback after a playlist request failure
        ([#3311](https://github.com/androidx/media/issues/3311)).
    *   Fix bug in `HlsMediaPeriod.getStreamKeys()` where the ID3 track in audio
        renditions is considered as subtitles
        ([#3333](https://github.com/androidx/media/issues/3333)).
*   DASH extension:
    *   Separate CEA closed captions into different `TrackGroup`s based on
        language ([#3113](https://github.com/androidx/media/issues/3113)).
    *   Add support for parsing multiple `Location` elements from the manifest
        (MPD) and performing location fallback in `DashMediaSource` when
        manifest loads fail.
    *   Fix crash (`IndexOutOfBoundsException`) when opening manifests with an
        empty `<SegmentTimeline/>` element
        ([#3326](https://github.com/androidx/media/issues/3326)).
*   RTSP extension:
    *   Fix transient playback stalls or failures during RTSP playback
        preparation caused by UDP port binding errors.
*   Cast extension:
    *   Add new `CastParams` class to allow configuration of Cast by calling
        `Cast.initialize(CastParams)`.
    *   Add new `CastParams.getShowSystemOutputSwitcherOnCastIconClick()`
        option, which triggers the use of the SystemUI Output Switcher instead
        of the in-app Cast device picker when available.
    *   Add `MediaRouteButtonState` and `rememberMediaRouteButtonState` to
        support observing the visibility state of the media route picker, and
        add `state` parameter to `MediaRouteButton`
        ([#3172](https://github.com/androidx/media/issues/3172)).
    *   Fix bug where `RemoteCastPlayer` could get permanently stuck in a
        track-masking state after a track selection, causing it to ignore
        subsequent track updates from the Cast receiver
        ([#3237](https://github.com/androidx/media/issues/3237)).
    *   Fix bug where `DefaultMediaItemConverter` throws a
        `NullPointerException` when trying to join a cast session started from a
        non-Media3 sender.
    *   Prevent `CastPlayer` from transferring `MediaItems` that are not
        playable when changing the active player
        ([#3199](https://github.com/androidx/media/issues/3199)).
    *   Fix bug where unconfigured live streams (`liveConfiguration == UNSET`)
        were queued as `STREAM_TYPE_BUFFERED`
        ([#3318](https://github.com/androidx/media/issues/3318)).
*   Test utilities:
    *   Expand `DataSourceContractTest` to include support for `POST` requests
        with headers & bodies, add some `POST` resources to
        `HttpDataSourceTestEnv`, and add assertions for the expected HTTP
        method, headers & body in `WebServerDispatcher`.
    *   Tighten assertions in `DataSourceContractTest` for lengths returned from
        `DataSource.open()`. Resources that may result in `C.LENGTH_UNSET`
        should indicate this by using
        `TestResource.Builder.setMayResolveToUnknownLength(boolean)`.
    *   Add `setPlaybackLooper` to `TestExoPlayerBuilder`.
*   Remove deprecated symbols:
    *   Remove `androidx.media3.exoplayer.MetadataRetriever`. Use
        `androidx.media3.inspector.MetadataRetriever` instead.
    *   Remove `androidx.media3.exoplayer.MediaExtractorCompat`. Use
        `androidx.media3.inspector.MediaExtractorCompat` instead.
    *   Remove `Mp4Extractor.FLAG_READ_MOTION_PHOTO_METADATA`. Use
        `HeifExtractor` to extract motion photo metadata from HEIC files
        instead.
    *   Remove `androidx.media3.extractor.metadata.mp4.MotionPhotoMetadata`. Use
        `androidx.media3.extractor.metadata.MotionPhotoMetadata` instead.
    *   Remove `androidx.media3.extractor.DummyTrackOutput`. Use
        `androidx.media3.extractor.DiscardingTrackOutput` instead.
    *   Remove `androidx.media3.extractor.DummyExtractorOutput`. Use
        `androidx.media3.extractor.NoOpExtractorOutput` instead.
    *   Remove `androidx.media3.common.C.generateAudioSessionIdV21`. Use
        `androidx.media3.common.util.Util.generateAudioSessionId` instead.
*   Build
    *   Updated the `README.md` instructions for depending on Media3 locally to
        use Gradle Composite Builds (`includeBuild`). The `core_settings.gradle`
        script has been removed, and the `androidxMediaModulePrefix` and
        `androidxMediaEnableMidiModule` properties are no longer used.

### 1.11.0-rc01 (2026-07-22)

Use the 1.11.0 [stable version](#1110-2026-08-05).

### 1.11.0-beta01 (2026-07-08)

Use the 1.11.0 [stable version](#1110-2026-08-05).

### 1.11.0-alpha01 (2026-06-23)

Use the 1.11.0 [stable version](#1110-2026-08-05).

## 1.10

### 1.10.2 (2026-12-21)

This release includes the following changes since the
[1.10.1 release](#1101-2026-05-12):

*   Audio:
    *   Fix an issue during consecutive offloaded audio playback where
        `AudioTrack` timestamps could continue polling at 10-second intervals
        across a track transition, losing up to 10 seconds from the reported
        playback position.

### 1.10.1 (2026-05-12)

This release includes the following changes since [1.10.0](#1100-2026-03-25):

*   Common library:
    *   Fix handling of `onAudioSessionIdChanged` in `SimpleBasePlayer` and
        `ForwardingSimpleBasePlayer`.
*   ExoPlayer:
    *   Fix race condition related to audio session id generation that could
        lead to an `IllegalStateException` with tunneling mode.
        ([#3099](https://github.com/androidx/media/issues/3099)).
    *   Fix possible app crashes when recovering from decoder errors with
        renderer prewarming.
    *   Fix issue where video artifacts were caused by supplying initialization
        data when using an AV1-based Dolby Vision codec
        ([#3153](https://github.com/androidx/media/pull/3153)).
*   Track selection:
    *   Adjust track selection logic in `VideoTrackInfo` to resolve fallback
        MIME types and move HDR and codec score preferences to quality
        preferences ([#3135](https://github.com/androidx/media/issues/3135)).
*   Extractors:
    *   MP3: Ignore Xing data length if it is longer than the known stream
        length ([#3117](https://github.com/androidx/media/issues/3117)).
    *   Fix `ArrayIndexOutOfBoundsException` in `Mp4Extractor` when
        `FLAG_OMIT_TRACK_SAMPLE_TABLE` is set and the track lacks a sync sample
        (`stss`) box.
*   Audio:
    *   Fix bug where audio events may be misrouted if multiple audio renderers
        are added to the player.
*   Video:
    *   Adjust logic for codec reuse at frame rate changes on API below 30 to
        avoid codec resets where they are not beneficial
        ([#3120](https://github.com/androidx/media/issues/3120)).
    *   Disable forced synchronization workaround in `queueSecureInputBuffer`
        for API 31+. The workaround was an artificial bottleneck that forced
        decryption to run serially which prevented garbled video due to a
        framework issue existing prior to API 31.
*   Image:
    *   Fix issue in scrubbing mode where image updates would only take effect
        when the user "stops scrubbing"
        ([#2815](https://github.com/androidx/media/issues/2815)).
*   Session:
    *   Fix bug where `ForegroundServiceStartNotAllowedException` wasn't
        propagated across thread boundaries in case the application thread is
        not the main thread
        ([#2499](https://github.com/androidx/media/issues/2499)).
    *   Fix bug where `COMMAND_SEEK_TO_MEDIA_ITEM` is not available in a
        `MediaController` when connecting to a platform-only session that
        supports seeking to other items but no playlist modifications.
    *   Fix issue where `MediaController` can't set media items on platform
        media sessions that don't allow `PREPARE_FROM` actions.
    *   Fix bug where own process wasn't marked with `Controller.isTrusted()` on
        API 27 or before when connecting via platform controllers.
*   HLS extension:
    *   Fix a bug where an `ArrayIndexOutOfBoundsException` is thrown during
        stream fallback if the track selection is a subset of the available
        tracks ([#3161](https://github.com/androidx/media/issues/3161)).
    *   Fix an issue where the initialization segment was not carried over
        across media playlist updates if the `#EXT-X-MAP` tag was not repeated
        in subsequent updates
        ([#3105](https://github.com/androidx/media/issues/3105)).
*   DASH extension:
    *   Fix crash in `SampleQueue` when seeking into a chunk that is currently
        being canceled.

### 1.10.0 (2026-03-25)

This release includes the following changes since
[1.9.1 release](#191-2026-01-26):

*   Common library:
    *   Promote `Player.mute()` and `Player.unmute()` from `UnstableApi` to
        stable.
    *   Promote `Format.pcmEncoding` and `C.PcmEncoding` from `UnstableApi` to
        stable.
    *   Add `Format.primaryTrackGroupId` to identify the primary group of
        embedded `Format` instances
        ([#294](https://github.com/androidx/media/issues/294)).
*   ExoPlayer:
    *   Add clipping capabilities to `AdsMediaSource`.
    *   Add support for dynamic scheduling in `MediaCodecVideoRenderer` to
        better align scheduling work and CPU wake-cycles to when video frames
        can be processed. You can enable this using
        `experimentalSetEnableMediaCodecVideoRendererDurationToProgressUs()` in
        the `DefaultRenderersFactory`.
    *   Allow setting a custom `DataSource.Factory` in
        `DefaultPreloadManager.Builder`.
    *   Allow `ExoPlayer` to be mocked without Robolectric by moving some
        default constants to `ExoPlayer.Builder`. Mocking this complex interface
        is not generally encouraged - only when the usage is
        minimal/simple/incidental
        ([#2985](https://github.com/androidx/media/issues/2985)).
        *   This required moving `DEFAULT_STUCK_PLAYING_DETECTION_TIMEOUT_MS`
            from `ExoPlayer` to `ExoPlayer.Builder` (without deprecation).
    *   Fix a bug where `ProgressiveMediaSource` propagates out-of-date timeline
        info to the player, and the queued periods unexpectedly get removed
        ([#3016](https://github.com/androidx/media/issues/3016)).
    *   Fix issue where ExoPlayer would not request delayed audio focus when
        playback is requested during phone calls.
    *   Fix bug where transitions from on-demand to live content may cause
        re-buffers at the end of the on-demand content
        ([#3052](https://github.com/androidx/media/issues/3052)).
    *   Add support for Dolby Vision Profile 10
        ([#2830](https://github.com/androidx/media/pull/2830)).
    *   Fix bug where an uninitialized pre roll ad produced an
        `ArrayIndexOutOfBoundsException`
        ([#3125](https://github.com/androidx/media/issues/3125)).
*   CompositionPlayer:
    *   Add support for `EditedMediaItem.removeVideo`.
*   Transformer:
    *   `EditedMediaItem.Builder.setFrameRate()` can now set a maximum output
        frame rate for video, which is particularly helpful when increasing
        media speed with `setSpeed()`.
*   Track selection:
    *   Change signature of `DefaultTrackSelector.selectAllTracks` to include
        the output array as a parameter, pre-populated with track overrides.
    *   Fix issue where embedded metadata tracks are selected irrespective of
        whether the corresponding primary track is selected
        ([#294](https://github.com/androidx/media/issues/294)).
    *   Stabilize `TrackSelectionParameters` options for
        `preferredVideoLanguages`, `preferredVideoLabels`,
        `preferredAudioLabels`, `preferredTextLabels` and `selectTextByDefault`.
*   Extractors:
    *   MP4: Support files with large `uuid` boxes before other boxes like
        `moov` ([#3046](https://github.com/androidx/media/issues/3046)).
    *   MP4: Add support for Versatile Video Coding (VVC) tracks in MP4
        containers.
*   Inspector:
    *   Breaking change: remove `FrameExtractor`. Users should now depend on the
        new `:media3-inspector-frame` module and update imports to
        `androidx.media3.inspector.frame.FrameExtractor`.
    *   Introduce a new module for extracting and processing decoded video
        frames.
*   Audio:
    *   Change underlying decoding library for the IAMF decoder extension from
        `libiamf` to `iamf_tools`.
    *   IAMF decoding supports binaural output either through the decoder (when
        using the IAMF decoder extension) or through the Android Spatializer.
    *   Correctly remove support for `AC4Profile22` and other legacy profiles
        when assessing AC-4 decoder support in Automotive scenarios
        ([#2609](https://github.com/androidx/media/pull/2609)).
    *   Improve the retry logic of `AudioOutput` initialization in
        `DefaultAudioSink`
        ([#2905](https://github.com/androidx/media/issues/2905)).
    *   Attempt to match the output layout of the speakers (or Spatializer if
        applicable) when decoding IAMF, both with the IAMF extension and media
        codec decoders, supported by new fields and logic in AudioCapabilities
        and AudioCapabilitiesReceiver.
    *   Fix bug where playback gets stuck when playing a playlist of gapless
        audio in compressed offload mode.
*   Text:
    *   VobSub: Use `START` and `STOP` SPU control commands to derive cue
        duration instead of always defaulting to 5 seconds
        ([#2935](https://github.com/androidx/media/issues/2935)).
*   Metadata:
    *   Increase default count of metadata renderers to four to cover all
        potential metadata tracks published by HLS variants and renditions
        ([#3043](https://github.com/androidx/media/issues/3043)).
*   Effect:
    *   Move `LottieOverlay` to a new `:media3-effect-lottie` module (which also
        involved renaming it from `androidx.media3.effect.LottieOverlay` to
        `androidx.media3.effect.lottie.LottieOverlay`).
*   Effect Lottie:
    *   Introduce a new `:media3-effect-lottie` module which provides
        functionality for applying lottie effects to video frames.
*   IMA extension:
    *   Update the IMA SDK version to 3.39.0 in order to have access to the
        latest Ad media info API.
    *   Fix a bug where the ad MIME type did not match the MIME type provided in
        the IMA LOADED event. The fix now maps the ad MIME type using the ad
        media info provided by IMA.
    *   Add `setEnableCustomTabs` to `ImaAdsLoader` and
        `ImaServerSideAdInsertionMediaSource`, allowing users to control whether
        ad click-through URLs are launched using Custom Tabs.
    *   Add the `ImaAdTagUriBuilder`, a class that offers an alternative way to
        construct an `adTagUri`. It contains the `setPreferredLinearOrientation`
        API. This is an API in alpha testing that will allow you to set your
        preferred orientation for linear ads. If you want to join the alpha
        testing group, please reach out to your account partner.
*   Session:
    *   Fix a bug where large arrays in `MediaMetadata.artworkData` can crash
        the app.
    *   Use type int for `@Player.Command` argument in the `ActionFactory`
        interface ([#2933](https://github.com/androidx/media/issues/2933)).
    *   Make `MediaSessionService` and `MediaLibraryService` a
        `LifecycleService`, allowing to attach lifecycle-aware operations to the
        service's lifecycle
        ([#187](https://github.com/androidx/media/issues/187)).
    *   Stop supporting device volume change commands from `MediaController` and
        `MediaBrowser` for local playbacks. Apps shouldn't change the local
        device volume, and if required, can use `AudioManager` APIs for this
        purpose.
    *   Detect stale `Intent` instances that started the service as a foreground
        service. This prevents a `ForegroundServiceDidNotStartInTimeException`
        being thrown by the system. This is a breaking change on an unstable API
        for apps implementing a custom `MediaNotification.Provider` as there is
        a new required method.
    *   Add builders for `PendingIntent` instances to be used with home screen
        widgets ([#2933](https://github.com/androidx/media/issues/2933)).
    *   Add static methods for creating `Intent` instances for Compose-based
        home screen widgets
        ([#2933](https://github.com/androidx/media/issues/2933)).
    *   Fix a bug where the media item transition wasn't reported to controllers
        when playback transitioned from a given media item index to another with
        the same media item for discontinuity reason 'AUTO' and 'SEEK'
        ([#2997](https://github.com/androidx/media/issues/2997)).
    *   Fix issue where system UI button placement workaround negatively affects
        other UI surface like Android Auto or manufacturers not needing the
        workaround ([#3041](https://github.com/androidx/media/issues/3041)).
    *   Fix issue where access to subscriptions was not synchronized
        ([#3056](https://github.com/androidx/media/issues/3056)).
    *   Workaround SysUI bug on API 29 where media session artwork in a
        particular size can crash SysUI and force the device to reboot
        ([#3118](https://github.com/androidx/media/issues/3118)).
    *   Fix notification artwork icon scaling on Android Q
        ([#3084](https://github.com/androidx/media/issues/3084)).
*   UI:
    *   Add `PlaybackSpeedControl` Composable to `media3-ui-compose` for
        displaying and modifying playback speed.
    *   Add `PlaybackSpeedToggleButton` Composable to
        `media3-ui-compose-material3` for controlling playback speed.
    *   Add `ProgressSlider` Composable to `media3-ui-compose-material3` for
        displaying player progress and performing seeks using dragging and
        tapping ([#2288](https://github.com/androidx/media/issues/2288)).
    *   Avoid large offscreen buffer in animating PlayerControlView.
    *   Add `Player` Composable to `media3-ui-compose-material3` which combines
        a `ContentFrame` with customizable controls aligned to top, center, and
        bottom.
    *   Hide playback position from the accessibility service to prevent
        continuous announcement update when `PlayerControlView` is visible.
*   HLS extension:
    *   Support X-PLAYOUT-LIMIT with HLS interstitials
        ([#2484](https://github.com/androidx/media/issues/2484)).
    *   Support the `QUERYPARAM` attribute with `#EXT-X-DEFINE`
        ([#1854](https://github.com/androidx/media/issues/1854)).
    *   Optimize HLS playlist parsing by caching regular expression matchers
        ([#3008](https://github.com/androidx/media/pull/3008)).
    *   Expose ID3 (EMSG) metadata track in audio renditions
        ([#3043](https://github.com/androidx/media/issues/3043)).
    *   Allow location fallback upon encountering load errors, if redundant
        streams from different locations are available
        ([#1988](https://github.com/androidx/media/issues/1988)).
    *   Fix X-SNAP behaviour for HLS interstitials to correctly calculate start
        and resumption position
        ([#3013](https://github.com/androidx/media/issues/3013)).
*   DASH extension:
    *   Fix issue where tracks with unaligned segment start times cause delays
        or missed samples at the beginning of playback
        ([#3057](https://github.com/androidx/media/issues/3057)).
    *   Fix bug where timestamps of inband EMSG v0 metadata are not set
        correctly ([#3024](https://github.com/androidx/media/issues/3024)).
*   RTSP extension:
    *   Fixed regression in H.264 and H.265 streaming that would incorrectly
        parse samples of the same access unit that spanned multiple RTP packets.
        This resulted in visual artifacts and corruption in the video
        ([#3121](https://github.com/androidx/media/issues/3121)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   Add MPEG-H UI manager support to the MPEG-H decoder extension
        ([#3066](https://github.com/androidx/media/pull/3066)).
*   Cast extension:
    *   Add `RemoteCastPlayer.Builder#setTrackSelector` method that enables the
        implementation of track selection for Cast playbacks.
*   Remove deprecated symbols:
    *   Remove `ExperimentalFrameExtractor`. Use
        `androidx.media3.inspector.frame.FrameExtractor` instead.
    *   Remove `ChannelMixingMatrix.create()`. Use
        `ChannelMixingMatrix.createForConstantGain()` instead.
    *   Remove `androidx.media3.extractor.metadata.flac.VorbisComment`. Use
        `androidx.media3.extractor.metadata.vorbis.VorbisComment` instead.
    *   Remove `MediaSource.prepareSource(MediaSourceCaller, TransferListener)`.
        Use `MediaSource.prepareSource(MediaSourceCaller, TransferListener,
        PlayerId)` instead.

### 1.10.0-rc03 (2026-03-25)

Use the 1.10.0 [stable version](#1100-2026-03-25).

### 1.10.0-rc02 (2026-03-16)

Use the 1.10.0 [stable version](#1100-2026-03-25).

### 1.10.0-rc01 (2026-03-10)

Use the 1.10.0 [stable version](#1100-2026-03-25).

### 1.10.0-beta01 (2026-02-23)

Use the 1.10.0 [stable version](#1100-2026-03-25).

### 1.10.0-alpha01 (2026-02-06)

Use the 1.10.0 [stable version](#1100-2026-03-25).

## 1.9

### 1.9.5 (2026-12-21)

This release includes the following changes since the
[1.9.4 release](#194-2026-05-16):

*   Audio:
    *   Fix an issue during consecutive offloaded audio playback where
        `AudioTrack` timestamps could continue polling at 10-second intervals
        across a track transition, losing up to 10 seconds from the reported
        playback position.

### 1.9.4 (2026-05-16)

This release includes the following changes since the
[1.9.3 release](#193-2026-03-13):

*   Effect:
    *   Explicitly set `GL_DRAW_BUFFER` and `GL_READ_BUFFER` when transitioning
        from surfaceless context.

### 1.9.3 (2026-03-13)

This release includes the following changes since
[1.9.2 release](#192-2026-02-06):

*   Audio:
    *   Fix bug where playback gets stuck when playing a playlist of gapless
        audio in compressed offload mode.

### 1.9.2 (2026-02-06)

This release includes the following changes since
[1.9.1 release](#191-2026-01-26):

*   ExoPlayer:
    *   Fix bug where `ProgressiveMediaSource` propagates out-of-date timeline
        info to player and the queued periods unexpectedly get removed
        ([#3016](https://github.com/androidx/media/issues/3016)).
*   Session:
    *   Fix issue where system UI button placement workaround negatively affects
        other UI surface like Android Auto or manufacturers not needing the
        workaround ([#3041](https://github.com/androidx/media/issues/3041)).
*   Cast extension:
    *   Fix bug where transferring from Cast to local playback was broken.

### 1.9.1 (2026-01-26)

This release includes the following changes since
[1.9.0 release](#190-2025-12-17):

*   Common Library:
    *   Support date-time strings with only hours in the timezone offset
        ([#2929](https://github.com/androidx/media/issues/2929)).
*   ExoPlayer:
    *   Allow dynamic scheduling to slow `doSomeWork` interval only after audio
        starts to support smoother A/V sync at beginning of playback.
    *   Fix bug in `DefaultLoadErrorHandlingPolicy` where
        `FileNotFoundException` and similar exception types were retried
        multiple times.
    *   Fix bug with dynamic scheduling where the calculated time for the next
        `doSomeWork` was mistakenly reduced by the elapsed time of the current
        iteration of `doSomeWork`. Addressing this hopefully extends CPU idle
        time and saves power.
    *   Fix issue where some playbacks of Dolby Vision files fail when
        attempting to use a fallback AVC or HEVC codec.
    *   Fix bug where loading continues after playback ended when removing the
        currently playing item from a playlist
        ([#2873](https://github.com/androidx/media/issues/2873)).
    *   Avoid leaking `MediaItem` instances when repeatedly using
        `ExoPlayer.replaceMediaItem` on the same item
        ([#2993](https://github.com/androidx/media/issues/2993)).
    *   Prevent potential ANRs caused by emergency wake lock releases
        ([#2979](https://github.com/androidx/media/issues/2979)).
*   Extractors:
    *   MP3: Parse LAME ReplayGain data
        ([#2840](https://github.com/androidx/media/pull/2840)).
*   Audio:
    *   Correctly remove support for `AC4Profile22` and other legacy profiles
        when assessing AC-4 decoder support in Automotive scenarios
        ([#2609](https://github.com/androidx/media/pull/2609)).
*   Video:
    *   Discard video codecs on devices below API 30 when the content frame rate
        changes to avoid stuttering playback
        ([#2941](https://github.com/androidx/media/issues/2941)).
*   Text:
    *   VobSub: Fix some missing subtitles by correctly handling SPUs that
        either contain only a single control sequence, or have critical info
        split across multiple control sequences
        ([#2935](https://github.com/androidx/media/issues/2935)).
*   IMA extension:
    *   Bug fix: Corrected an issue where the ad MIME type did not match the
        MIME type provided in the IMA LOADED event. The fix now maps the ad MIME
        type using the ad pod index and ad position.
    *   Add a null check before accessing result of `getAdsManager()` and
        `AdEvent.getAd()`.
*   Session:
    *   Fix bug where stopping a `MediaController` connected to a platform
        session crashed the app if stop happened during ad playback
        ([#2948](https://github.com/androidx/media/issues/2948)).
    *   Add additional verifications on `extras` `Bundle` instances in various
        classes to guard against malformed `Bundle` instances sent from other
        processes.
    *   Fix issue where missing commands for `COMMAND_SEEK_NEXT` or
        `COMMAND_SEEK_BACK` can cause gaps in the system media notification
        ([#2976](https://github.com/androidx/media/issues/2976)).
    *   Move bitmap scaling for notification icon off the main thread
        ([#2829](https://github.com/androidx/media/issues/2829)).
    *   Fix bug where author, writer and composer were not used as a fallback
        when converting from legacy `MediaMetadataCompat` and
        `MediaDescriptionCompat`
        ([#3018](https://github.com/androidx/media/issues/3018)).
*   Downloads:
    *   Fix potential infinite loops when a `PriorityTooLowException` is handled
        by `SegmentDownloader` (for DASH, HLS and SmoothStreaming). Custom
        overrides of `SegmentDownloader` using the protected `execute` method
        need to provide their task wrapped in a `Supplier` so it can be
        recreated ([#2931](https://github.com/androidx/media/issues/2931)).
*   HLS extension:
    *   Pass the raw asset list JSON document to
        `Listener.onAssetListLoadCompleted` callback. This is a breaking change
        in an unstable API that requires apps that implement this callback to
        add an additional argument of type `JSONObject`
        ([#2950](https://github.com/androidx/media/issues/2950)).
*   RTSP extension:
    *   Correctly handle RTP Packets with timestamps that wrap around
        ([#2930](https://github.com/androidx/media/issues/2930)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   Fix potential `NullPointerException` that can occur when seeking prior
        to processing the first video frame
        ([#2965](https://github.com/androidx/media/issues/2965)).
*   Cast extension:
    *   Fix bug preventing the `RemoteCastPlayer` timeline from updating
        correctly when replacing the playlist.

### 1.9.0 (2025-12-17)

*   Common Library:
    *   Update `minSdk` to `23` in line with other AndroidX libraries.
    *   Add `PlayerTransferState`, which facilitates transferring the playback
        state across `Player` instances.
    *   Add `void mute()` and `void unmute()` methods to Player that preserve
        and consequently restore Player's volume before and after setting it to
        zero.
    *   Publish utility classes `WakeLockManager`, `WifiLockManager`,
        `AudioFocusManager`, `AudioBecomingNoisyManager` and
        `StuckPlayerDetector` previously used by `ExoPlayer` internally to allow
        reuse for other players
        ([#1893](https://github.com/androidx/media/issues/1893)).
    *   Fix `ForwardingPlayer` listener handling when the underlying delegate
        player uses reference equality for comparing listener instances
        ([#2675](https://github.com/androidx/media/issues/2675)).
    *   Add a `Player.listenTo` suspending extension function in the
        `media3-common-ktx` library that specifies the particular
        `Player.Events` that should be acted upon.
    *   Fix a crash in `BasePlayer.getBufferedPercentage` resulting from integer
        overflow when the reported buffered position is implausibly much larger
        than the reported duration
        ([#2750](https://github.com/androidx/media/issues/2750)).
    *   Fix auto-detection of `TrackGroup` track type by not ignoring custom
        sample MIME type and falling back to using the potentially wrong track
        type from the container MIME type
        ([#2860](https://github.com/androidx/media/issues/2860)).
*   ExoPlayer:
    *   Add a stuck player detection that triggers a `StuckPlayerException`
        player error if the player seems stuck. This happens in the following
        cases, where each default timeout can be configured in
        `ExoPlayer.Builder` if required:
        *   After 10 minutes of `STATE_BUFFERING` while trying to play and no
            buffering progress.
        *   After 10 seconds of `STATE_READY` while trying to play and no
            playback progress.
        *   After 1 minute of `STATE_READY` beyond the declared duration without
            reaching the end of the item.
        *   After 10 minutes with a playback suppression reason while trying to
            play.
    *   Enable wake lock handling by default to fix issues with buffering during
        background playback. This is equivalent to setting
        `ExoPlayer.Builder.setWakeMode` to `C.WAKE_MODE_LOCAL`.
    *   Add listening logic to automatically update the virtual device ID when a
        change is reported to the `Context` originally passed to
        `ExoPlayer.Builder`.
    *   Add `ExoPlayer.setVirtualDeviceId` to manually update the virtual device
        ID obtained from the `Context` passed to `ExoPlayer.Builder`.
    *   Ensure renderers don't consume data from the next playlist item more
        than 10 seconds before the end of the current item.
    *   Add `setSeekBackIncrementMs`, `setSeekForwardIncrementMs` and
        `setMaxSeekToPreviousPositionMs` to `ExoPlayer` to update these settings
        after construction
        ([#2736](https://github.com/androidx/media/issues/2736)).
    *   Add pre-caching functionality in `DefaultPreloadManager`. Apps now can
        return
        `DefaultPreloadManager.PreloadStatus.specifiedRangeCached(startPositionMs,
        durationMs)` or
        `DefaultPreloadManager.PreloadStatus.specifiedRangeCached(durationMs)`
        via `TargetPreloadStatusControl.getTargetPreloadStatus(T rankingData)`
        to indicate that a media item needs to be pre-cached.
    *   Use pre-caching functionality of `DefaultPreloadManager` in shortform
        demo app.
    *   Add `DefaultLoadControl.Builder` setters for local playback and adjust
        default values of `DefaultLoadControl` to work well with a wide range of
        local files.
    *   Fix bug where setting an empty playlist can leave the player in
        `STATE_READY` or `STATE_BUFFERING`.
    *   Enhance the preload manager APIs:
        *   Add `addMediaItems(List<MediaItem>, List<T>)` and
            `addMediaSources(List<MediaSource>, List<T>)` that add the media
            items or media sources in batch, and automatically call
            `invalidate()` afterwards.
        *   Add `removeMediaItems((List<MediaItem>)` and
            `removeMediaSources(List<MediaSource>)` that remove the media items
            or media sources in batch, and make sure that preload manager does
            not start to preload or continue preloading any of them after
            removal.
        *   Allow `DefaultPreloadManager.setCurrentPlayingIndex(int)` to
            invalidate itself automatically. Apps don't need to call
            `invalidate()` explicitly anymore after updating the current playing
            index.
    *   Add capability to skip keyframe reset for forward seeks within the same
        group of pictures while in scrubbing mode.
    *   Add `DefaultLoadControl.Builder.setPlayerTargetBufferBytes(String, int)`
        for apps to set a value of target buffer bytes for a player with the
        specified `playerName`. The `DefaultLoadControl` can now make decisions
        of each player separately based on its own allocated bytes and target
        buffer bytes.
    *   Add `SkipInfo` to the `AdPlaybackState.AdGroup` to carry skip
        information for each ad in the ad group.
    *   Fix bug where calling `removeMediaItems(List)` during playing a
        post-roll created a crash
        ([#2746](https://github.com/androidx/media/issues/2746)).
    *   Fix some stuttering in playlist playback where frames were mistakenly
        always set as the last sample and rendered.
    *   Enable retry path if player fails to generate audio session ID
        ([#2382](https://github.com/androidx/media/issues/2382),
        [#2678](https://github.com/google/ExoPlayer/issues/2678)).
    *   Add support to control the total buffer bytes for the sources in
        `DefaultPreloadManager` to avoid total buffer bytes for preloading from
        growing arbitrarily. To use the default control logic, Apps can set the
        target buffer bytes for preloading via
        `DefaultLoadControl.Builder.setPlayerTargetBufferBytes(String, int)` for
        a `playerName` of `PlayerId.Preload.name` ("preload"), and inject the
        created `DefaultLoadControl` via
        `DefaultPreloadManager.Builder.setLoadControl(LoadControl)`.
    *   Add `cloneAndSet(int, int)` to `ShuffleOrder` with a default
        implementation ([#2834](https://github.com/androidx/media/pull/2834)).
    *   Append content resume offset when skipping ad playback after seek
        adjustment or auto transition
        ([#2484](https://github.com/androidx/media/issues/2484)).
    *   Add API to set and observe codec parameters for audio and video tracks.
        This feature is implemented for `MediaCodec` based renderers and
        requires API 29+.
        *   Use `ExoPlayer.setAudioCodecParameters()` and
            `ExoPlayer.setVideoCodecParameters()` to apply parameters.
        *   Use `ExoPlayer.addAudioCodecParametersChangeListener()` and
            `ExoPlayer.addVideoCodecParametersChangeListener()` to listen for
            changes. Observing vendor-specific keys requires API 31+.
    *   Fix `IllegalStateException` caused by setting an empty media source
        after seeking to a non-zero position and then preparing the player with
        a non-empty media source.
    *   Fix bug where seeking into other media items while in scrubbing mode
        could cause `IllegalStateException`.
    *   Fix potential `NullPointerException` in `DefaultPlaybackSessionManager`
        ([#2885](https://github.com/androidx/media/issues/2885)).
    *   Enable improvements in seeking performance for eligible videos.
    *   Re-enable use of asynchronous decryption in MediaCodec on API 36+ where
        timeout issues with this platform API have been fixed
        ([#1641](https://github.com/androidx/media/issues/1641)).
    *   Change the default value of
        `MediaCodecVideoRenderer.experimentalSetLateThresholdToDropDecoderInputUs`
        to 15ms and enable more efficient dropping of video frames before
        decoding for eligible videos.
    *   Add maximum memory limit to the automatic memory calculation in
        `DefaultLoadControl`. This should only take effect if an excessive
        number of tracks get selected
        ([#2860](https://github.com/androidx/media/issues/2860)).
    *   Fix bug where, if playing in a playlist or repeat mode, seeking in scrub
        mode near the end could cause a seek to the next media item.
*   CompositionPlayer:
    *   Publish `CompositionPlayer` under a new `@ExperimentalApi` annotation to
        indicate it is available for experimentation, but is still under
        development. Some APIs are likely to change significantly in future
        releases, and there are known issues and limitations with some use-cases
        (some undocumented).
    *   Add support for `COMMAND_SET_AUDIO_ATTRIBUTES` and audio focus handling
        in `CompositionPlayer`.
    *   Add support for speed changing in secondary sequences in
        `CompositionPlayer`.
    *   Add support for `EditedMediaItem.removeVideo`.
*   Transformer:
    *   Use `InAppMp4Muxer` as default muxer.
    *   Add `EditedMediaItem.Builder#setSpeed()` and deprecate
        `Effects#createExperimentalSpeedChangingEffects()`.
    *   Replace `forceAudioTrack` and `forceVideoTrack` with `trackTypes` in
        `EditedMediaItemSequence`.
*   Track Selection:
    *   Add `TrackSelectionParameters.selectTextByDefault` to prefer the
        selection of any text track without specifying other more specific
        preferences.
    *   Add `preferredVideoLabels`, `preferredAudioLabels` and
        `preferredTextLabels` in `TrackSelectionParameters` to specify a
        preference for tracks with a specific label, for example those read from
        HLS NAME tags ([#1666](https://github.com/androidx/media/issues/1666)).
*   Extractors:
    *   FLAC: Tighten header detection to reduce the chance of finding spurious
        headers in the encoded FLAC data, resulting in decoding errors
        ([#558](https://github.com/androidx/media/issues/558)).
    *   MP3: Allow gaps between (and before) ID3 tags at the beginning of MP3
        files ([#811](https://github.com/androidx/media/issues/811),
        [#5718](https://github.com/google/ExoPlayer/issues/5718)).
    *   MP3: Increase sniffing limit to 128kB to match the existing search limit
        for a sync byte
        ([#2713](https://github.com/androidx/media/issues/2713)).
    *   MP3: Change `FLAG_ENABLE_INDEX_SEEKING` to prefer seeking information
        from metadata headers (like Xing and VBRI) when available, falling back
        to index-based seeking if no other seeking information is present. This
        improves performance for files with seeking metadata
        ([#2839](https://github.com/androidx/media/issues/2839)).
    *   MP3: Change `Mp3Extractor` to default to a constant bitrate (CBR)
        assumption when no seeking metadata (e.g., Xing, VBRI) is found, even
        when `FLAG_ENABLE_INDEX_SEEKING` is set. This is based on the MP3
        specification's history, where CBR was standard and VBR requires
        explicit headers. This improves immediate seekability for files without
        metadata at the cost of potential accuracy for VBR files lacking
        headers. Index seeking is now used as a fallback if the CBR assumption
        is not seekable (e.g., for streams of unknown length)
        ([#2848](https://github.com/androidx/media/issues/2848)).
    *   MP4: Disambiguate between `audio/mpeg` (MP3), `audio/mpeg-L1` and
        `audio/mpeg-L2` MIME types by peeking the layer value of the first
        sample before emitting a track format from the extractor
        ([#2683](https://github.com/androidx/media/issues/2683)).
    *   MP4: Improve sniffing efficiency of very large files by assuming a
        `stbl` box larger than 1MB implies the file must be non-fragmented
        ([#2650](https://github.com/androidx/media/issues/2650)).
    *   MP4: Add support for `©mvn` (movement name) and `©mvi` (movement index)
        metadata, these are now emitted as `TextInformationFrame` objects in
        `Format.metadata` with IDs of `MVNM` and `MVIN` respectively
        ([#2754](https://github.com/androidx/media/issues/2754)).
    *   MP4: Ignore tracks with missing `stsd` box (instead of failing to parse
        the whole file).
    *   Matroska: Add support for DTS-HD detection
        ([#6225](https://github.com/google/ExoPlayer/issues/6225)).
    *   Fix an issue in `MatroskaExtractor` where seeking could be inaccurate
        for files with multiple tracks. Cue points are now correctly associated
        with their respective tracks, leading to more precise seeking.
    *   MPEG-TS: Fix `IllegalArgumentException` from `ReorderingBufferQueue`
        caused by PES packets with no timestamp
        ([#2764](https://github.com/androidx/media/issues/2764)).
    *   Add support for extracting HEIC Motion Photos. The `HeifExtractor` can
        now parse HEIC files containing embedded video and audio tracks.
*   Inspector:
    *   Introduced a new `:media3-inspector` module to serve as the dedicated
        home for media inspection utilities. This module now houses a new
        `androidx.media3.inspector.MetadataRetriever`, which will provide a
        unified API for both metadata and frame extraction. The existing
        `androidx.media3.exoplayer.MetadataRetriever` is now deprecated in favor
        of this new version.
    *   Introduced `androidx.media3.inspector.FrameExtractor`, a new public API
        for frame extraction. This `AutoCloseable` class provides a way to
        extract frames with support for HDR video, video effects, and custom
        decoder selection. It should be created via its `Builder` for a specific
        `MediaItem`.
    *   FrameExtractor: Add `getThumbnail()` to extract a representative
        thumbnail frame from a media file without requiring a specific
        timestamp.
    *   Add `androidx.media3.inspector.MediaExtractorCompat`, a drop-in
        replacement for the platform's `android.media.MediaExtractor` that
        provides a way to extract raw, encoded media samples from a media file.
        The existing `androidx.media3.exoplayer.MediaExtractorCompat` is now
        deprecated in favor of this new class.
*   Audio:
    *   Make `AudioProcessor` instances aware of seeking.
    *   Allow injecting the new `AudioOutputProvider` interface into
        `DefaultAudioSink.Builder` to support custom audio output paths. The
        default is `AudioTrackAudioOutputProvider`.
    *   Handle seeks in `GainProcessor`.
    *   Utilize AC-4 decoder profile and level capabilities in track format
        support assessment
        ([#2580](https://github.com/androidx/media/pull/2580)).
    *   Avoid potential delays caused by handling routing change callbacks at
        the beginning of playback
        ([#2646](https://github.com/androidx/media/issues/2646)).
    *   Allow codec reuse for EAC3, EAC3-JOC and AC-4 formats
        ([#1346](https://github.com/androidx/media/pull/1346)).
    *   Add support for float PCM samples in `Sonic`.
    *   Add support for 16 bit PCM samples in `ToFloatPcmAudioProcessor`.
*   Video:
    *   Disable codec reuse for Dolby-Vision content with different profiles.
    *   Re-enable workaround for wrongly reported performance points for secure
        codecs ([#2856](https://github.com/androidx/media/issues/2856)).
*   Text:
    *   Fix parsing of CEA-6/708 subtitles in Dolby Vision content
        ([#2775](https://github.com/androidx/media/issues/2775)).
*   Image:
    *   Fix ScrubbingMode issue where player gets stuck while scrubbing a DASH
        thumbnail track
        ([#2815](https://github.com/androidx/media/issues/2815)).
*   DRM:
    *   Change the return type of `MediaDrmCallback` methods from `byte[]` to a
        new `MediaDrmCallback.Response` type, to allow returning extra optional
        information. This is a source breaking change, but breakages can be
        easily resolved by wrapping the previous `byte[]` return value with `new
        Response` before returning.
    *   Add key request info like URL and latency to
        `AnalyticsListener.onDrmKeysLoaded`
        ([#1001](https://github.com/androidx/media/issues/1001)).
    *   Move provisioning request data from a URL parameter to the POST body.
*   Effect:
    *   Add `Presentation.copyWithUnsetSideRoundedTo` to round the unset output
        side when `Presentation` is created with a single side length.
*   Muxers:
    *   Add `MediaMuxerCompat`, a drop-in replacement for framework
        `MediaMuxer`.
    *   Add `MuxerUtil.createMotionPhotoFromJpegImageAndBmffVideo()` to allow
        Motion Photo creation.
    *   Add `WebmMuxer` to allow muxing of `OPUS`, `VORBIS`, `VP8` and `VP9`
        media streams into a `webm` file format.
*   IMA extension:
    *   Removal of custom proguard rules, so that apps can use those released in
        IMA android archive instead.
    *   Add `ImaServerSideAdInsertionUriBuilder.setNetworkCode`, a new API for
        setting the Google Ad Manager network code for the IMA SDK to handle ads
        identifiers as specified in Google Ad Manager settings. Network codes
        are optional but recommended for Full service stream requests. To find
        the network code, see
        [this article](http://support.google.com/admanager/answer/7674889).
    *   Bump IMA dependency to 3.37.0 which requires enabling core library
        desugaring. This must also be enabled by dependent apps too. See IMA's
        [config notes](https://developers.google.com/interactive-media-ads/docs/sdks/android/client-side/get-started#2.-add-the-ima-sdk-to-your-project).
    *   Support IMA DAI custom UI options in SSAI URI builder. Custom UI options
        for server side ad insertion include “Skippable” and “About This Ad”
        rendering support. The feature is currently available for selected
        publishers behind an allow list. This change also upgrades the IMA SDK
        version to 3.38.0
        ([release notes](https://developers.google.com/interactive-media-ads/docs/sdks/android/client-side/history))
        to access the custom UI options API.
    *   Fix issue where content preparation error for content after an ad would
        be wrongly reported as an ad playback error
        ([#2656](https://github.com/androidx/media/issues/2656)).
*   Session:
    *   Add new parameter to `MediaSession.Callback.onPlaybackResumption` to
        indicate if the call happens to gather information only or to start
        playback ([#1764](https://github.com/androidx/media/issues/1764)).
    *   Update `MediaSession.ControllerInfo.isTrusted` to also declare
        controllers from the own app as trusted
        ([#2542](https://github.com/androidx/media/issues/2542)).
    *   Add `MediaSessionService.triggerNotificationUpdate` to manually trigger
        a notification update
        ([#1833](https://github.com/androidx/media/issues/1833)).
    *   Add `ProgressListener` to custom command methods.
    *   Change the default value for
        `MediaLibrarySession.Builder.setLibraryErrorReplicationMode` to non
        fatal.
    *   Add a `Context` parameter to
        `MediaButtonReceiver.onForegroundServiceStartNotAllowedException`
        ([#2625](https://github.com/androidx/media/pull/2625)).
    *   Read the volume control ID from the platform `PlaybackInfo` instead of
        fetching it via binder. This ensures that playback type and volume
        control ID are read atomically and do match to each other.
    *   Fix bug where `ACTION_UP` key events were filtered out before passing
        them to the callback for custom handling. This brings parity with what
        media1 did and the platform does
        ([#2637](https://github.com/androidx/media/issues/2637)).
    *   Fix bug where `getCurrentTimeline()` was called by `PlayerWrapper` even
        when the command isn't available
        ([#2665](https://github.com/androidx/media/issues/2665)).
    *   Fix bug where a message was left in the message queue of the main looper
        which caused a memory leak after the service terminated
        ([#2692](https://github.com/androidx/media/issues/2692)).
    *   When connected to a legacy session app with a `MediaBrowser`, custom
        commands are sent to the session only if the custom action is advertised
        as a custom action in `PlaybackStateCompat` of the legacy session. All
        other custom actions are sent to the service.
    *   Implemented `onAudioSessionIdChanged` to notify media controllers when
        an audio session ID is set by the session
        ([#244](https://github.com/androidx/media/issues/244)).
    *   Fix bug where `KEYCODE_HEADSETHOOK` did not start the player upon and
        media key event `Intent` arriving in `onStartCommand()`. This is fixed
        by handling 'KEYCODE_HEADSETHOOK' just like `KEYCODE_MEDIA_PLAY_PAUSE`
        ([#2816](https://github.com/androidx/media/pull/2816)).
    *   Fix a bug where Surface size was not communicated between the session
        and the controller, resulting in the failure to apply video effects in
        demo-session. If you are using a controller, this might be a breaking
        change if your player cannot handle a `setVideoSurfaceHolder` call.
    *   Fix propagation of non-`String` `CharSequence` metadata values like
        span-styled strings
        ([#2853](https://github.com/androidx/media/issues/2853)).
    *   Add `CommandButton.executeAction` so that controllers can more easily
        trigger the intended action. Also allow to specify parameters for some
        player and session commands to define which action to trigger.
    *   Add backwards-compatibility for `CommandButton` instances using
        `Player.Command` or non-custom `SessionCommand` to define their action.
        These are now correctly represented in platform media sessions, for
        example for System UI or Android Auto.
    *   Fix issue where the same `Bitmap` is compressed multiple times when
        connecting a `MediaController` to a platform media session.
*   UI:
    *   Add `ProgressStateWithTickInterval` class and the corresponding
        `rememberProgressStateWithTickInterval` Composable to
        `media3-ui-compose` module. This state holder is used in `demo-compose`
        to display the current position and duration in text form.
    *   Add `MuteButtonState` to `ui-compose` that handles muting of the
        `Player` volume. This state holder is used in `demo-compose` to display
        mute/unmute toggle button.
    *   Add `ProgressStateWithTickCount` classes and the corresponding
        `rememberProgressStateWithTickCount` Composable to `media3-ui-compose`
        module. This state holder is used in `demo-compose` to display progress
        as a horizontal read-only progress bar.
    *   Add `ContentFrame` Composable to `media3-ui-compose` which combines
        `PlayerSurface` management with aspect ratio resizing and covering with
        a shutter.
    *   Work around a known API 34 platform bug causing stretched/cropped videos
        when using `SurfaceView` inside a Compose `AndroidView` and hence
        affecting `ContentFrame` and `PlayerSurface` Composables with
        `SURFACE_TYPE_SURFACE_VIEW`
        ([#1237](https://github.com/androidx/media/issues/1237),
        [#2811](https://github.com/androidx/media/issues/2811)).
    *   Create a new `media3-ui-compose-material3` module and add
        Material3-themed Composables (PlayPauseButton, NextButton,
        PreviousButton, SeekBackButton, SeekForwardButton, RepeatButton,
        ShuffleButton, MuteButton) to it.
    *   Add `TimeText` composable to `media3-ui-compose-material3` for
        displaying player progress in a textual form. It can be configured to
        show the current position, duration, or remaining time.
    *   Add support for placing a media route button in the `PlayerView`.
    *   Use `BidiFormatter` to correctly display punctuation in RTL text
        subtitles ([#11214](https://github.com/google/ExoPlayer/issues/11214)).
*   HLS extension:
    *   Parse HLS interstitial skip attributes.
    *   Map skip control attributes from the HLS playlist and the asset list
        document into the `AdPlaybackState` for public access.
    *   Fix bug where the start time of the playlist was dropped when the
        EXT-X-PROGRAM-START-DATE tag defining the start time was removed from a
        playlist ([#2760](https://github.com/androidx/media/issues/2760)).
    *   Use binary search to find the segment index of a given position in the
        playlist ([#2826](https://github.com/androidx/media/pull/2826)).
    *   Add `HlsInterstitialsAdsLoader.skipCurrentAd()` and
        `skipCurrentAdGroup()` and corresponding methods to skip ads and ad
        groups by index.
    *   Add `HlsInterstitialsAdsLoader.Listener.onAdStarted` to report the start
        of an ad period
        ([#2859](https://github.com/androidx/media/issues/2859)).
    *   Accept space as a date/time separator in ISO 8601 date-time strings.
    *   Properly handle fetching the next chunk for an `HlsMediaPlaylist` with
        no segments ([#2821](https://github.com/androidx/media/issues/2821)).
    *   Use the default start position for pre rolls with live streams.
*   DASH extension:
    *   Fix `UnsupportedOperationException` when playing DASH streams with a
        non-hierarchical `data:` URI manifest
        ([#2688](https://github.com/androidx/media/issues/2688)).
    *   Reset `LiveConfiguration` to the value provided by the `MediaItem` of
        the `DashMediaSource` when released and when the media item is updated
        by the user ([#2606](https://github.com/androidx/media/issues/2606)).
    *   Avoid crashes caused by invalid manifest updates that were not reported
        as player errors
        ([#2805](https://github.com/androidx/media/issues/2805)).
*   RTSP extension:
    *   Handle error of missing RTP packets when processing fragmented NAL units
        for H264 and H265
        ([#2613](https://github.com/androidx/media/issues/2613)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   AV1 Extension: The AV1 software decoder now uses the high-performance
        `dav1d` library, replacing the previous `libgav1` implementation for
        improved decoding speed.
    *   FFmpeg extension: Fix an issue that prevented some FLAC files from
        playing by ensuring the `STREAMINFO` block is correctly parsed and
        passed to the decoder
        ([#2887](https://github.com/androidx/media/issues/2887)).
*   Cast extension:
    *   Add `CastPlayer.Builder`, which enables `CastPlayer` to do both local
        and Cast playback. To keep the old `CastPlayer` behavior of supporting
        only Cast playback, you can use `RemoteCastPlayer`. The pre-existing
        `CastPlayer` constructors keep their old behavior, but are deprecated in
        favour of using the `CastPlayer` or `RemoteCastPlayer` builders instead.
    *   Stop enforcing a non-null mime type in `DefaultMediaItemConverter`.
    *   Use `MediaItem.mediaMetadata.mediaType` to infer the Cast MEDIA_TYPE to
        use in `DefaultCastOptionsProvider#toMediaQueueItem`, when available.
    *   Enable remote to local transfers in `DefaultCastOptionsProvider`.
    *   Add support for Cast in the Session demo.
    *   Add support for displaying a media route button on a Composable UI.
    *   Add support for displaying a media route button on an action bar menu.
    *   Add support for displaying a media route button as a View UI.
    *   Change the Cast media channel message type used to populate the Cast
        receiver's media queue from "QUEUE_LOAD" to "LOAD"
        ([CAF docs](https://developers.google.com/cast/docs/reference/web_receiver/cast.framework.messages#.MessageType)).
        This may affect receiver applications' relying on a specific message
        format to load the media queue
        ([#3080](https://github.com/androidx/media/issues/3080)).
*   Test Utilities:
    *   Add maximum time diff for the auto-advancing behavior of `FakeClock`. It
        defaults to 1 second, but is configurable via `FakeClock.Builder`.
    *   Add maximum time diff between messages for
        `RobolectricUtil.runMainLooperUntil` (and `runLooperUntil`). It defaults
        to 1 second, but is configurable via new overloads of these methods.
    *   Move `CapturingRenderersFactory` from `test-utils` to
        `test-utils-robolectric`.
*   Remove deprecated symbols:
    *   Remove deprecated `DefaultPreloadManager` constructor. Use
        `DefaultPreloadManager.Builder` instead.
    *   Removed deprecated `EditedMediaItemSequence` constructors. Use
        `EditedMediaItemSequence.Builder` instead.
    *   Remove `BitmapFactoryImageDecoder.BitmapDecoder`. Use
        `ExternallyLoadedImageDecoder` instead.
    *   Remove deprecated `ShadowMediaCodecConfig.forAllSupportedMimeTypes()`.
        Use `ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()` instead.
    *   Remove deprecated
        `ShadowMediaCodecConfig.withNoDefaultSupportedMimeTypes()`. Use
        `ShadowMediaCodecConfig.withNoDefaultSupportedCodecs()` instead.

### 1.9.0-rc01 (2025-12-01)

Use the 1.9.0 [stable version](#190-2025-12-17).

### 1.9.0-beta01 (2025-11-13)

Use the 1.9.0 [stable version](#190-2025-12-17).

### 1.9.0-alpha01 (2025-10-22)

Use the 1.9.0 [stable version](#190-2025-12-17).

## 1.8

### 1.8.0 (2025-07-30)

This release includes the following changes since the
[1.7.1 release](#171-2025-05-16):

*   Common Library:
    *   Add support for replacing the player in `ForwardingSimpleBasePlayer`.
*   ExoPlayer:
    *   Add getter for shuffle mode to the `ExoPlayer` interface
        ([#2522](https://github.com/androidx/media/pull/2522)).
    *   More clearly throw an exception if `DefaultAudioSink` is accessed from
        multiple threads. If this happens due to a call to
        `RendererCapabilities.getFormatSupport` outside of the player, make sure
        to call this method on the same thread as ExoPlayer's playback thread or
        use a different instance than the one used for playback
        ([#1191](https://github.com/androidx/media/issues/1191)).
    *   Fix bug where non-stereo audio formats on TVs may be marked as
        unsupported by `DefaultTrackSelector`.
    *   Ensure the last frame is correctly rendered when using MediaCodec's
        `DECODE_ONLY` flag (which is enabled by default in scrubbing mode).
    *   Add support for using the virtual device ID from the `Context` passed to
        `ExoPlayer.Builder`.
    *   Enable dynamic scheduling by default in scrubbing mode.
    *   Avoid unnecessary reload of a source when seeking to the end of an item.
    *   Use `MediaCodec.BUFFER_FLAG_DECODE_ONLY` by default in scrubbing mode.
    *   Throw `IllegalStateException` when `PreloadMediaSource` is played by an
        `ExoPlayer` with a playback thread that is different than the preload
        thread ([#2495](https://github.com/androidx/media/issues/2495)).
    *   Add `cloneAndMove` to `ShuffleMode` with a default implementation
        ([#2226](https://github.com/androidx/media/pull/2226)).
    *   Change default behavior of `Renderer.getMinDurationToProgressUs` to
        return a larger value if no call to `render` is required.
    *   Fix bug where internal scheduling delayed last frame when seeking to the
        end while paused. For now, the bug fix only takes effect if
        `ExoPlayer.Builder.experimentalSetDynamicSchedulingEnabled` is enabled.
    *   Add `ExoPlayer.setScrubbingModeEnabled(boolean)` method. This optimizes
        the player for many frequent seeks (for example, from a user dragging a
        scrubber bar around). The behavior of scrubbing mode can be customized
        with `setScrubbingModeParameters(..)` on `ExoPlayer` and
        `ExoPlayer.Builder`.
    *   Allow customizing fractional seek tolerance in scrubbing mode.
    *   Increase codec operating rate in scrubbing mode.
    *   Fix bug where prepare errors in the content of `AdsMediaSource` may be
        never reported ([#2337](https://github.com/androidx/media/issues/2337)).
    *   Fix memory leak in `MergingMediaSource`, for example used when
        sideloading subtitles
        ([#2338](https://github.com/androidx/media/issues/2338)).
    *   Allow `CmcdConfiguration.Factory` to return `null` to disable CMCD
        logging for specific media items
        ([#2386](https://github.com/androidx/media/pull/2386)).
    *   Increase default image buffer size from 128kB (copy-paste mistake from
        text tracks) to 26MB, which is large enough for 50MP Ultra HDR images
        ([#2417](https://github.com/androidx/media/issues/2417)).
    *   Add `PreCacheHelper` that allows apps to pre-cache a single media with
        specified start position and duration.
    *   Add support of preloading from specified position in
        `DefaultPreloadManager`.
*   Transformer:
    *   Add `CodecDbLite` that enables chipset specific optimizations of video
        encoding settings.
    *   Add `setEnableCodecDbLite` flag to the `DefaultEncoderFactory` to enable
        CodecDB Lite settings optimization. By default, this flag is set to
        false.
    *   Filling an initial gap (added via `addGap()`) with silent audio now
        requires explicitly setting `experimentalSetForceAudioTrack(true)` in
        `EditedMediaItemSequence.Builder`. If the gap is in the middle of the
        sequence, then this flag is not required.
    *   Move `Muxer` interface from `media3-transformer` to `media3-muxer`.
    *   Make setting `MediaItem.Builder().setImageDuration(long)` mandatory to
        import a media item as an image.
    *   Add
        `Transformer.Builder().experimentalSetMp4EditListTrimEnabled(boolean)`
        which includes an MP4 edit list when trimming to instruct players to
        ignore samples between the key frame before the trim start point, and
        the trim start point.
    *   Update Composition Demo app to use Kotlin and Jetpack Compose, and add a
        custom `VideoCompositorSettings` to arrange sequences into a 2x2 or PiP
        layout.
*   Extractors:
    *   Parse metadata from fragmented MP4 files
        ([#2084](https://github.com/androidx/media/issues/2084)).
    *   JPEG: Support motion photos that don't have an Exif segment at the start
        ([#2552](https://github.com/androidx/media/issues/2552)).
    *   Add support for seeking in fragmented MP4 with multiple `sidx` atoms.
        This behavior can be enabled using the `FLAG_MERGE_FRAGMENTED_SIDX` flag
        on `FragmentedMp4Extractor`
        ([#9373](https://github.com/google/ExoPlayer/issues/9373)).
    *   Ignore empty seek tables in FLAC files (including those containing only
        placeholder seek points), and fall back to binary search seeking if the
        duration of the file is known
        ([#2327](https://github.com/androidx/media/issues/2327)).
    *   Fix parsing of H.265 SEI units to fully skip unrecognized SEI types
        ([#2456](https://github.com/androidx/media/issues/2456)).
    *   Update `WavExtractor` to use the header extension's SubFormat data for
        the audio format when parsing a `WAVE_FORMAT_EXTENSIBLE` type file.
    *   MP4: Add support for `ipcm` and `fpcm` boxes defining raw PCM audio
        tracks (64-bit floating point PCM is not supported).
    *   MP4: Handle the rotation part of `tkhd` transformation matrices that
        both rotate and reflect the video. This ensures that reflected videos
        taken by the iPhone front facing camera display the right way up, but
        incorrectly reflected in the y-axis
        ([#2012](https://github.com/androidx/media/issues/2012)).
    *   MP3: Use duration and data size from unseekable Xing, VBRI and similar
        variable bitrate metadata when falling back to constant bitrate seeking
        due to `FLAG_ENABLE_CONSTANT_BITRATE_SEEKING(_ALWAYS)`
        ([#2194](https://github.com/androidx/media/issues/2194)).
*   Audio:
    *   Fix bug where `AnalyticsListener.onAudioPositionAdvancing` is not called
        when the audio playback is started very close to the end of the media.
    *   Add support for all linear PCM sample formats in
        `ChannelMappingAudioProcessor` and `TrimmingAudioProcessor`.
    *   Add support for audio gaps in `CompositionPlayer`.
    *   Remove spurious call to `BaseAudioProcessor#flush()` from
        `BaseAudioProcessor#reset()`.
    *   Allow constant power upmixing/downmixing in DefaultAudioMixer.
    *   Make `ChannelMappingAudioProcessor`, `TrimmingAudioProcessor` and
        `ToFloatPcmAudioProcessor` public
        ([#2339](https://github.com/androidx/media/issues/2339)).
    *   Use `AudioTrack#getUnderrunCount()` in `AudioTrackPositionTracker` to
        detect underruns in `DefaultAudioSink` instead of best-effort
        estimation.
    *   Improve audio timestamp smoothing for unexpected position drift from the
        audio output device.
    *   Fix bug where A/V sync is broken for the first 10 seconds after resuming
        from pause when connected to Bluetooth devices.
    *   Fix bug that `AnalyticsListener.onAudioPositionAdvancing` was not
        reporting the time when the audio started advancing but the time of the
        first measurement.
    *   Fix recovery to multichannel audio after fallback to stereo audio on
        some devices ([#2258](https://github.com/androidx/media/issues/2258)).
*   Video:
    *   Extend detached surface workaround to "lenovo" and "motorola" devices
        ([#2059](https://github.com/androidx/media/issues/2059)).
    *   Improve smooth video frame release at startup when audio samples don't
        start at exactly the requested position.
    *   Extend detached surface workaround to "realme" devices
        ([#2059](https://github.com/androidx/media/issues/2059)).
    *   Add experimental `ExoPlayer` API to include the
        `MediaCodec.BUFFER_FLAG_DECODE_ONLY` flag when queuing decode-only input
        buffers. This flag will signal the decoder to skip the decode-only
        buffers thereby resulting in faster seeking. Enable it with
        `DefaultRenderersFactory.experimentalSetEnableMediaCodecBufferDecodeOnlyFlag`.
    *   Improve codec performance checks for software video codecs. This may
        lead to some additional tracks being marked as `EXCEEDS_CAPABILITIES`.
    *   Fix VP9 Widevine playback errors on some devices
        ([#2408](https://github.com/androidx/media/issues/2408)).
*   Text:
    *   Add support for VobSub tracks in MP4 files
        ([#2510](https://github.com/androidx/media/issues/2510)).
    *   Fix a playback stall when a subtitle segment initially fails to load and
        later loads successfully, followed by several empty subtitle segments
        ([#2517](https://github.com/androidx/media/issues/2517)).
    *   Fix SSA and SubRip to display an in-progress cue when enabling subtitles
        ([#2309](https://github.com/androidx/media/issues/2309)).
    *   Fix playback getting stuck when switching from a stream with a subtitle
        error to a live stream with an empty subtitle track
        ([#2328](https://github.com/androidx/media/issues/2328)).
    *   Fix garbled CEA-608 subtitles when playing H.262 streams containing
        B-frames ([#2372](https://github.com/androidx/media/issues/2372)).
    *   Add support for SSA subtitles with `CodecId = S_TEXT/SSA` in Matroska
        files. Previously `MatroskaExtractor` only supported `CodecId =
        S_TEXT/ASS` which is meant to represent the 'advanced' (v4+) variant of
        SubStation Alpha subtitles (but ExoPlayer's parsing logic is the same
        for both variants)
        ([#2384](https://github.com/androidx/media/issues/2384)).
    *   Add support for the `layer` property in SubStation Alpha (SSA) subtitle
        files which is used to define the z-order of cues when more than one is
        shown on screen at the same time
        ([#2124](https://github.com/androidx/media/issues/2124)).
*   Metadata:
    *   Added support for retrieving media duration and `Timeline` to
        `MetadataRetriever` and migrated it to an instance-based,
        `AutoCloseable` API. Use the new `Builder` to create an instance for a
        `MediaItem`, then call `retrieveTrackGroups()`, `retrieveTimeline()`,
        and `retrieveDurationUs()` to get `ListenableFuture`s for the metadata.
        The previous static methods are now deprecated
        ([#2462](https://github.com/androidx/media/issues/2462)).
*   Image:
    *   Limit decoded bitmaps to the display size in
        `BitmapFactoryImageDecoder`, to avoid an app crashing with `Canvas:
        trying to draw too large bitmap.` from `PlayerView` when trying to
        display very large (e.g. 50MP) images.
    *   Change the signature of
        `DefaultRenderersFactory.getImageDecoderFactory()` to take a `Context`
        parameter.
    *   Align the max bitmap output size used in `CompositionPlayer` with that
        already used in `Transformer` (meaning `CompositionPlayer` does not
        consider the display size when decoding bitmaps, unlike `ExoPlayer`).
*   DRM:
    *   Add new overload of `OfflineLicenseHelper.newWidevineInstance` accepting
        a `MediaItem.DrmConfiguration` so that HTTP request headers can be
        applied correctly
        ([#2169](https://github.com/androidx/media/issues/2169)).
*   Effect:
    *   Add `Presentation.createForShortSide(int)` that creates a `Presentation`
        that ensures the shortest side always matches the given value,
        regardless of input orientation.
*   Muxers:
    *   Fix a bug where correct sample flags were not set for audio samples in
        fragmented MP4.
    *   `writeSampleData()` API now uses muxer specific `BufferInfo` class
        instead of `MediaCodec.BufferInfo`.
    *   Add `Muxer.Factory#supportsWritingNegativeTimestampsInEditList` which
        defaults to false.
*   IMA extension:
    *   Fix a bug where a load error in one ad may accidentally invalidate
        another ad group.
    *   Fix bug where ad groups after the end of a VOD window stalled playback.
        Ads groups with a start time after the window are not enqueued into the
        `MediaPeriodQueue` anymore
        ([#2215](https://github.com/androidx/media/issues/2215)).
*   Session:
    *   Fix bug where connections from third-party non-privileged Media3
        controllers are ignored.
    *   Remove check for available commands when sending custom commands to a
        legacy `MediaBrowserServiceCompat`. This is in parity with the behavior
        of legacy controllers/browsers when connected to a legacy app.
    *   Fix a bug that causes a player's first playback error to be incorrectly
        treated as a persistent custom exception. This prevents the application
        from recovering.
    *   Fix bug where some controller changes that are not handled by the
        session may cause `IllegalStateExceptions`.
    *   Fix bug where controller actions that are not handled by the session may
        leave the controller in an invalid state.
    *   Fix StrictMode unsafe launch violation warning
        ([#2330](https://github.com/androidx/media/pull/2330)).
    *   Fix bug where calling `setSessionExtras` from the main thread when
        running the player from a different application thread then the main
        thread caused an `IllegalStateException`
        ([#2265](https://github.com/androidx/media/pull/2265)).
    *   Don't automatically show a notification if a player is set up with media
        items without preparing or playing them
        ([#2423]()https://github.com/androidx/media/issues/2423). This behavior
        is configurable via
        `MediaSessionService.setShowNotificationForIdlePlayer`.
    *   Add custom `PlaybackException` for all or selected controllers.
    *   Fix bug where seeking in a live stream on a `MediaController` can cause
        an `IllegalArgumentException`.
    *   For live streams, stop publishing a playback position and the ability to
        seek in the current item for platform media controllers, to avoid
        position artefacts in the Android Auto UI (and other controllers using
        this information from the platform media session)
        ([#1758](https://github.com/androidx/media/issues/1758)).
    *   Fix a bug where passing null into `getLibraryRoot` of a `MediaBrowser`
        connected to a legacy `MediaBrowserServiceCompat` produced a
        `NullPointerException`.
    *   Fix a bug where sending custom actions, a search result or a getItem
        request crashed the legacy session app with a `ClassNotFoundException`.
    *   Fix a bug where `MediaItem.LocalConfiguration.uri` was shared to the
        platform sessions's `MediaMetadata`. To intentionally share a URI to
        allow controllers to re-request the media, set
        `MediaItem.RequestMetadata.mediaUri` instead.
*   UI:
    *   Fix bug where `PlayerSurface` inside re-usable components like
        `LazyColumn` didn't work correctly
        ([#2493](https://github.com/androidx/media/issues/2493)).
    *   Fix a Compose bug which resulted in a gap between setting the initial
        button states and observing the change in state (e.g. icon shapes or
        being enabled). Any changes made to the Player outside of the
        observation period are now picked up
        ([#2313](https://github.com/androidx/media/issues/2313)).
    *   Add state holders and composables to the `media3-ui-compose` module for
        `SeekBackButtonState` and `SeekForwardButtonState`.
    *   Add support for ExoPlayer's scrubbing mode to `PlayerControlView`. When
        enabled, this puts the player into scrubbing mode when the user starts
        dragging the scrubber bar, issues a `player.seekTo` call for every
        movement, and then exits scrubbing mode when the touch is lifted from
        the screen. This integration can be enabled with either
        `time_bar_scrubbing_enabled = true` in XML or the
        `setTimeBarScrubbingEnabled(boolean)` method from Java/Kotlin.
    *   Make `PlayerSurface` accept a nullable `Player` argument.
*   Downloads:
    *   Add partial download support for progressive streams. Apps can prepare a
        progressive stream with `DownloadHelper`, and request a
        `DownloadRequest` from the helper with specifying the time-based media
        start and end positions that the download should cover. The returned
        `DownloadRequest` carries the resolved byte range, with which a
        `ProgressiveDownloader` can be created and download the content
        correspondingly.
    *   Add `DownloadHelper.Factory` with which the static
        `DownloadHelper.forMediaItem()` methods are replaced.
    *   Add `Factory` for `SegmentDownloader` implementations.
    *   Add partial download support for adaptive streams. Apps can prepare an
        adaptive stream with `DownloadHelper`, and request a `DownloadRequest`
        from the helper with specifying the time-based media start and end
        positions that the download should cover. The returned `DownloadRequest`
        carries the resolved time range, with which a concrete
        `SegmentDownloader` can be created and download the content
        correspondingly.
*   Cronet extension:
    *   Add automatic cookie handling
        ([#5975](https://github.com/google/ExoPlayer/issues/5975)).
*   HLS extension:
    *   Fix bug where `HlsSampleStreamWrapper` attempts to seek inside buffer
        when there are no chunks available in the buffer
        [#2598](https://github.com/androidx/media/issues/2598).
    *   Fix bug where track selection changes after loading low-latency parts
        and preload hints can cause playback to get stuck or freeze
        ([#2299](https://github.com/androidx/media/issues/2299)).
    *   Prevent excessive reloads by waiting for half the target duration when
        `CAN-BLOCK-RELOAD=YES` is not honored by the server
        ([#2317](https://github.com/androidx/media/pull/2317)).
    *   Fix bug where playback was stalled when starting an interstitials stream
        before a mid roll and asset list resolution was attempted for the wrong
        ad ([#2558](https://github.com/androidx/media/issues/2558)).
    *   Fix playlist parsing to accept `\f` (form feed) in quoted string
        attribute values
        ([#2420](https://github.com/androidx/media/issues/2420)).
    *   Support updating interstitials with the same ID
        ([#2427](https://github.com/androidx/media/pull/2427)).
    *   Fix bug where playlist load errors are sometimes not propagated once a
        live stream runs out of segments to load
        ([#2401]()https://github.com/androidx/media/issues/2401).
    *   Group subtitle renditions by NAME tag, similar to how audio renditions
        are grouped already
        ([#1666](https://github.com/androidx/media/issues/1666)).
    *   Support X-ASSET-LIST and live streams with `HlsInterstitialsAdsLoader`.
*   DASH extension:
    *   Fix issue where trick-play adaptation set is merged with its main
        adaptation set to form an invalid `TrackGroup`
        ([#2148](https://github.com/androidx/media/issues/2148)).
    *   Fix bug where shortening a DASH period duration can throw an exception
        when samples beyond the new duration have already been read by the
        rendering pipeline
        ([#2440](https://github.com/androidx/media/issues/2440)).
    *   Fix bug where redirect wasn't followed when using CMCD query parameters
        ([#2475](https://github.com/androidx/media/issues/2475)).
*   RTSP extension:
    *   Add support for RTP Aggregation Packet for H265 in accordance with RFC
        7798#4.4.2 ([#2413](https://github.com/androidx/media/pull/2413)).
    *   Fix `RtspClient` to use the location uri as provided when processing an
        HTTP 302 response
        ([#2398](https://github.com/androidx/media/issues/2398)).
    *   Add parsing support for SessionDescriptions containing lines with
        trailing whitespace characters
        ([#2357](https://github.com/androidx/media/issues/2357)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   Fix bug where
        `DefaultTrackSelector.setAllowInvalidateSelectionsOnRendererCapabilitiesChange`
        has no effect for audio decoder extensions
        ([#2258](https://github.com/androidx/media/issues/2258)).
*   Cast extension:
    *   Add support for `setVolume()`, and `getVolume()`
        ([#2279](https://github.com/androidx/media/pull/2279)).
    *   Prevent CastPlayer from entering STATE_BUFFERING while the timeline is
        empty.
    *   Add support for `getDeviceVolume()`, `setDeviceVolume()`,
        `getDeviceMuted()`, and `setDeviceMuted()`
        ([#2089](https://github.com/androidx/media/issues/2089)).
*   Test Utilities:
    *   Add `advance(player).untilPositionAtLeast` and `untilMediaItemIndex` to
        `TestPlayerRunHelper` in order to advance the player until a specified
        position is reached. In most cases, these methods are more reliable than
        the existing `untilPosition` and `untilStartOfMediaItem` methods.
    *   Move `FakeDownloader` to `test-utils-robolectric` module for reuse in
        other tests.
    *   Removed `transformer.TestUtil.addAudioDecoders(String...)`,
        `transformer.TestUtil.addAudioEncoders(String...)`, and
        `transformer.TestUtil.addAudioEncoders(ShadowMediaCodec.CodecConfig,
        String...)`. Use `ShadowMediaCodecConfig` to configure shadow encoders
        and decoders instead.
    *   Replaced the "exotest" prefix with "media3" in codec names reported by
        `ShadowMediaCodecConfig`.
*   Remove deprecated symbols:
    *   Removed deprecated `SegmentDownloader` constructor
        `SegmentDownloader(MediaItem, Parser<M>, CacheDataSource.Factory,
        Executor)` and the corresponding constructors in its subclasses
        `DashDownloader`, `HlsDownloader` and `SsDownloader`.
    *   Removed deprecated `Player.hasNext()`, `Player.hasNextWindow()`. Use
        `Player.hasNextMediaItem()` instead.
    *   Removed deprecated `Player.next()`. Use `Player.seekToNextMediaItem()`
        instead.
    *   Removed deprecated `Player.seekToPreviousWindow()`. Use
        `Player.seekToPreviousMediaItem()` instead.
    *   Removed deprecated `Player.seekToNextWindow()`. Use
        `Player.seekToNextMediaItem()` instead.
    *   Removed deprecated `BaseAudioProcessor` in `exoplayer` module. Use
        `BaseAudioProcessor` under `common` module.
    *   Remove deprecated `MediaCodecVideoRenderer` constructor
        `MediaCodecVideoRenderer(Context, MediaCodecAdapter.Factor,
        MediaCodecSelector, long, boolean, @Nullable Handler, @Nullable
        VideoRendererEventListener, int, float, @Nullable VideoSinkProvider)`.

### 1.8.0-rc02 (2025-07-24)

Use the 1.8.0 [stable version](#180-2025-07-30).

### 1.8.0-rc01 (2025-07-16)

Use the 1.8.0 [stable version](#180-2025-07-30).

### 1.8.0-beta01 (2025-06-24)

Use the 1.8.0 [stable version](#180-2025-07-30).

### 1.8.0-alpha01 (2025-05-19)

Use the 1.8.0 [stable version](#180-2025-07-30).

## 1.7

### 1.7.1 (2025-05-16)

This release has the same code as 1.6.1 and is being released to ensure it
appears as a 'newer' release than 1.7.0, which was an alpha release accidentally
tagged as stable (see below).

### 1.7.0 (2025-05-16)

This release should have been `1.7.0-alpha01`, but was accidentally tagged
`1.7.0` (i.e. stable) on maven.google.com. **Please do not use it.** Stay on
1.6.1 or upgrade to 1.7.1 (which has the same code as 1.6.1).

## 1.6

### 1.6.1 (2025-04-14)

This release includes the following changes since the
[1.6.0 release](#160-2025-03-26):

*   Common Library:
    *   Add `PlaybackParameters.withPitch(float)` method for easily copying a
        `PlaybackParameters` with a new `pitch` value
        ([#2257](https://github.com/androidx/media/issues/2257)).
*   ExoPlayer:
    *   Fix issue where media item transition fails due to recoverable renderer
        error during initialization of the next media item
        ([#2229](https://github.com/androidx/media/issues/2229)).
    *   Fix issue where `ProgressiveMediaPeriod` throws an
        `IllegalStateException` as `PreloadMediaSource` attempts to call its
        `getBufferedDurationUs()` before it is prepared
        ([#2315](https://github.com/androidx/media/issues/2315)).
    *   Fix sending `CmcdData` in manifest requests for DASH, HLS, and
        SmoothStreaming ([#2253](https://github.com/androidx/media/pull/2253)).
    *   Ensure `AdPlaybackState.withAdDurationsUs(long[][])` can be used after
        ad groups have been removed. The user still needs to pass in an array of
        durations for removed ad groups which can be empty or null
        ([#2267](https://github.com/androidx/media/issues/2267)).
*   Extractors:
    *   MP4: Parse `alternate_group` from the `tkhd` box and expose it as an
        `Mp4AlternateGroupData` entry in each track's `Format.metadata`
        ([#2242](https://github.com/androidx/media/issues/2242)).
*   Audio:
    *   Fix offload issue where the position might get stuck when playing a
        playlist of short content
        ([#1920](https://github.com/androidx/media/issues/1920)).
*   Session:
    *   Lower aggregation timeout for platform `MediaSession` callbacks from 500
        to 100 milliseconds and add an experimental setter to allow apps to
        configure this value.
    *   Fix issue where notifications reappear after they have been dismissed by
        the user ([#2302](https://github.com/androidx/media/issues/2302)).
    *   Fix a bug where the session returned a single-item timeline when the
        wrapped player is actually empty. This happened when the wrapped player
        doesn't have `COMMAND_GET_TIMELINE` available while
        `COMMAND_GET_CURRENT_MEDIA_ITEM` is available and the wrapped player is
        empty ([#2320](https://github.com/androidx/media/issues/2320)).
    *   Fix a bug where calling
        `MediaSessionService.setMediaNotificationProvider` is silently ignored
        after other interactions with the service like
        `setForegroundServiceTimeoutMs`
        ([#2305](https://github.com/androidx/media/issues/2305)).
*   UI:
    *   Enable `PlayerSurface` to work with `ExoPlayer.setVideoEffects` and
        `CompositionPlayer`.
    *   Fix bug where `PlayerSurface` can't be recomposed with a new `Player`.
*   HLS extension:
    *   Fix issue where chunk duration wasn't set in `CmcdData` for HLS media,
        causing an assertion failure when processing encrypted media segments
        ([#2312](https://github.com/androidx/media/issues/2312)).
*   RTSP extension:
    *   Add support for URI with RTSPT scheme as a way to configure the RTSP
        session to use TCP
        ([#1484](https://github.com/androidx/media/issues/1484)).
*   Cast extension:
    *   Add support for playlist metadata
        ([#2235](https://github.com/androidx/media/pull/2235)).

### 1.6.0 (2025-03-26)

This release includes the following changes since the
[1.5.1 release](#151-2024-12-19):

*   Common Library:
    *   Add `AudioManagerCompat` and `AudioFocusRequestCompat` to replace the
        equivalent classes in `androidx.media`.
    *   Upgrade Kotlin from 1.9.20 to 2.0.20 and use Compose Compiler Gradle
        plugin. Upgrade KotlinX Coroutines library from 1.8.1 to 1.9.0.
    *   Remove `Format.toBundle(boolean excludeMetadata)` method, use
        `Format.toBundle()` instead.
    *   Fix bug in `SimpleBasePlayer` where setting a new
        `currentMediaItemIndex` in `State` after `setPlaylist` with `null`
        `MediaMetadata` does not reevaluate the metadata
        ([#1940](https://github.com/androidx/media/issues/1940)).
    *   Change `SimpleBasePlayer.State` access from protected to public to make
        it easier to handle updates in other classes
        ([#2128](https://github.com/androidx/media/issues/2128)).
*   ExoPlayer:
    *   Add `MediaExtractorCompat`, a new class that provides equivalent
        features to platform `MediaExtractor`.
    *   Add experimental 'ExoPlayer' pre-warming support for playback using
        `MediaCodecVideoRenderer`. You can configure `DefaultRenderersFactory`
        through `experimentalSetEnableMediaCodecVideoRendererPrewarming` to
        provide a secondary `MediaCodecVideoRenderer` to `ExoPlayer`. If
        enabled, `ExoPlayer` pre-processes the video of consecutive media items
        during playback to reduce media item transition latency.
    *   Reduce default values for `bufferForPlaybackMs` and
        `bufferForPlaybackAfterRebufferMs` in `DefaultLoadControl` to 1000 and
        2000 ms respectively.
    *   Initialize `DeviceInfo` and device volume asynchronously (if enabled
        using `setDeviceVolumeControlEnabled`). These values aren't available
        instantly after `ExoPlayer.Builder.build()`, and `Player.Listener`
        notifies changes through `onDeviceInfoChanged` and
        `onDeviceVolumeChanged`.
    *   Initial audio session id is no longer immediately available after
        creating the player. You can use
        `AnalyticsListener.onAudioSessionIdChanged` to listen to the initial
        update if required.
    *   Consider language when selecting a video track. By default, select a
        'main' video track that matches the language of the selected audio
        track, if available. Explicit video language preferences can be
        expressed with
        `TrackSelectionParameters.Builder.setPreferredVideoLanguage(s)`.
    *   Add `selectedAudioLanguage` parameter to
        `DefaultTrackSelector.selectVideoTrack()` method.
    *   Add `retryCount` parameter to `MediaSourceEventListener.onLoadStarted`
        and corresponding `MediaSourceEventListener.EventDispatcher` methods.
    *   Fix bug where playlist items or periods in multi-period DASH streams
        with durations that don't match the actual content could cause frame
        freezes at the end of the item
        ([#1698](https://github.com/androidx/media/issues/1698)).
    *   Move `BasePreloadManager.Listener` to a top-level
        `PreloadManagerListener`.
    *   `RenderersFactory.createSecondaryRenderer` can be implemented to provide
        secondary renderers for pre-warming. Pre-warming enables quicker media
        item transitions during playback.
    *   Enable sending `CmcdData` for manifest requests in adaptive streaming
        formats DASH, HLS, and SmoothStreaming
        ([#1951](https://github.com/androidx/media/issues/1951)).
    *   Provide `MediaCodecInfo` of the codec that will be initialized in
        `MediaCodecRenderer.onReadyToInitializeCodec`
        ([#1963](https://github.com/androidx/media/pull/1963)).
    *   Change `AdsMediaSource` to allow the `AdPlaybackStates` to grow by
        appending ad groups. Invalid modifications are detected and throw an
        exception.
    *   Fix issue where additional decode-only frames may be displayed in quick
        succession when transitioning to content media after a mid-roll ad.
    *   Make `DefaultRenderersFactory` add two `MetadataRenderer` instances to
        enable apps to receive two different schemes of metadata by default.
    *   Reevaluate whether the ongoing load of a chunk should be cancelled when
        playback is paused
        ([#1785](https://github.com/androidx/media/pull/1785)).
    *   Add option to `ClippingMediaSource` to allow clipping in unseekable
        media.
    *   Fix bug where seeking with pre-warming could block following media item
        transition.
    *   Fix a bug where `ExoPlayer.isLoading()` remains `true` while it has
        transitioned to `STATE_IDLE` or `STATE_ENDED`
        ([#2133](https://github.com/androidx/media/issues/2133)).
    *   Add `lastRebufferRealtimeMs` to `LoadControl.Parameter`
        ([#2113](https://github.com/androidx/media/pull/2113)).
*   Transformer:
    *   Add support for transmuxing into alternative backward compatible
        formats.
    *   Add support for transcoding and transmuxing Dolby Vision (profile 8)
        format.
    *   Update parameters of `VideoFrameProcessor.registerInputStream` and
        `VideoFrameProcessor.Listener.onInputStreamRegistered` to use `Format`.
    *   Generate HDR static metadata when using `DefaultEncoderFactory`.
    *   Enable support for Android platform diagnostics using
        `MediaMetricsManager`. Transformer forwards editing events and
        performance data to the platform, which helps to provide system
        performance and debugging information on the device. This data may also
        be collected by Google
        [if sharing usage and diagnostics data is enabled](https://support.google.com/accounts/answer/6078260)
        by the user of the device. Apps can opt-out of contributing to platform
        diagnostics for Transformer with
        `Transformer.Builder.setUsePlatformDiagnostics(false)`.
    *   Split `InAppMuxer` into `InAppMp4Muxer` and `InAppFragmentedMp4Muxer`.
        You use `InAppMp4Muxer` to produce a non-fragmented MP4 file, while
        `InAppFragmentedMp4Muxer` is for producing a fragmented MP4 file.
    *   Move `Muxer` interface from `media3-muxer` to `media3-transformer`.
    *   Add `MediaProjectionAssetLoader`, which provides media from a
        `MediaProjection` for screen recording, and add support for screen
        recording to the Transformer demo app.
    *   Add `#getInputFormat()` to `Codec` interface.
    *   Shift the responsibility to release the `GlObjectsProvider` onto the
        caller in `DefaultVideoFrameProcessor` and `DefaultVideoCompositor` when
        possible.
*   Extractors:
    *   AVI: Fix handling of files with constant bitrate compressed audio where
        the stream header stores the number of bytes instead of the number of
        chunks.
    *   Fix handling of NAL units with lengths expressed in 1 or 2 bytes (rather
        than 4).
    *   Fix `ArrayIndexOutOfBoundsException` in MP4 edit lists when the edit
        list starts at a non-sync frame with no preceding sync frame
        ([#2062](https://github.com/androidx/media/issues/2062)).
    *   Fix issue where TS streams can get stuck on some devices
        ([#2069](https://github.com/androidx/media/issues/2069)).
    *   FLAC: Add support for 32-bit FLAC files. Previously these would fail to
        play with `IllegalStateException: Playback stuck buffering and not
        loading` ([#2197](https://github.com/androidx/media/issues/2197)).
*   Audio:
    *   Fix `onAudioPositionAdvancing` to be called when playback resumes
        (previously it was called when playback was paused).
    *   Don't bypass `SonicAudioProcessor` when `SpeedChangingAudioProcessor` is
        configured with default parameters.
    *   Fix underflow in `Sonic#getOutputSize()` that could cause
        `DefaultAudioSink` to stall.
    *   Fix `MediaCodecAudioRenderer.getDurationToProgressUs()` and
        `DecoderAudioRenderer.getDurationToProgressUs()` so that seeks correctly
        reset the provided durations.
    *   Make `androidx.media3.common.audio.SonicAudioProcessor` final.
    *   Add support for float PCM to `ChannelMappingAudioProcessor` and
        `TrimmingAudioProcessor`.
*   Video:
    *   Change `MediaCodecVideoRenderer.shouldUsePlaceholderSurface` to
        protected so that applications can override to block usage of
        placeholder surfaces
        ([#1905](https://github.com/androidx/media/pull/1905)).
    *   Add experimental `ExoPlayer` AV1 sample dependency parsing to speed up
        seeking. Enable it with the new
        `DefaultRenderersFactory.experimentalSetParseAv1SampleDependencies` API.
    *   Add experimental `ExoPlayer` API to drop late `MediaCodecVideoRenderer`
        decoder input buffers that are not depended on. Enable it with
        `DefaultRenderersFactory.experimentalSetLateThresholdToDropDecoderInputUs`.
    *   Fix issue where a player without a surface was ready immediately and
        very slow decoding any pending frames
        ([#1973](https://github.com/androidx/media/issues/1973)).
    *   Exclude Xiaomi and OPPO devices from detached surface mode to avoid
        screen flickering
        ([#2059](https://github.com/androidx/media/issues/2059)).
*   Text:
    *   Add support for VobSub subtitles
        ([#8260](https://github.com/google/ExoPlayer/issues/8260)).
    *   Stop eagerly loading all subtitle files configured with
        `MediaItem.Builder.setSubtitleConfigurations`, and instead only load one
        if it is selected by track selection
        ([#1721](https://github.com/androidx/media/issues/1721)).
    *   TTML: Add support for referencing `tts:origin` and `tts:extent` using
        `style` ([#2953](https://github.com/google/ExoPlayer/issues/2953)).
    *   Restrict WebVTT and SubRip timestamps to exactly 3 decimal places.
        Previously we incorrectly parsed any number of decimal places but always
        assumed the value was in milliseconds, leading to incorrect timestamps
        ([#1997](https://github.com/androidx/media/issues/1997)).
    *   Fix playback hanging when a playlist contains clipped items with CEA-608
        or CEA-708 captions.
    *   Fix `IllegalStateException` when an SSA file contains a cue with zero
        duration (start and end time equal)
        ([#2052](https://github.com/androidx/media/issues/2052)).
    *   Suppress (and log) subtitle parsing errors when subtitles are muxed into
        the same container as audio and video
        ([#2052](https://github.com/androidx/media/issues/2052)).
    *   Fix handling of multi-byte UTF-8 characters in WebVTT files using CR
        line endings ([#2167](https://github.com/androidx/media/issues/2167)).
*   DRM:
    *   Fix `MediaCodec$CryptoException: Operation not supported in this
        configuration` error when playing ClearKey content on API below 27
        ([#1732](https://github.com/androidx/media/issues/1732)).
*   Effect:
    *   Moved the functionality of `OverlaySettings` into
        `StaticOverlaySettings`. `OverlaySettings` can be subclassed to allow
        dynamic overlay settings.
*   Muxers:
    *   Moved `MuxerException` out of `Muxer` interface to avoid a very long
        fully qualified name.
    *   Renamed `setSampleCopyEnabled()` method to `setSampleCopyingEnabled()`
        in both `Mp4Muxer.Builder` and `FragmentedMp4Muxer.Builder`.
    *   `Mp4Muxer.addTrack()` and `FragmentedMp4Muxer.addTrack()` now return an
        `int` track ID instead of a `TrackToken`.
    *   `Mp4Muxer` and `FragmentedMp4Muxer` no longer implement `Muxer`
        interface.
    *   Disable `Mp4Muxer` sample batching and copying by default.
    *   Fix a bug in `FragmentedMp4Muxer` that creates a lot of fragments when
        only audio track is written.
*   Session:
    *   Keep foreground service state for an additional 10 minutes when playback
        pauses, stops or fails. This allows users to resume playback within this
        timeout without risking foreground service restrictions on various
        devices. Note that simply calling `player.pause()` can no longer be used
        to stop the foreground service before `stopSelf()` when overriding
        `onTaskRemoved`, use `MediaSessionService.pauseAllPlayersAndStopSelf()`
        instead.
    *   Keep notification visible when playback enters an error or stopped
        state. The notification is only removed if the playlist is cleared or
        the player is released.
    *   Improve handling of Android platform MediaSession actions ACTION_PLAY
        and ACTION_PAUSE to only set one of them according to the available
        commands and also accept if only one of them is set.
    *   Add `Context` as a parameter to
        `MediaButtonReceiver.shouldStartForegroundService`
        ([#1887](https://github.com/androidx/media/issues/1887)).
    *   Fix bug where calling a `Player` method on a `MediaController` connected
        to a legacy session dropped changes from a pending update.
    *   Make `MediaSession.setSessionActivity(PendingIntent)` accept null
        ([#2109](https://github.com/androidx/media/issues/2109)).
    *   Fix bug where a stale notification stays visible when the playlist is
        cleared ([#2211](https://github.com/androidx/media/issues/2211)).
*   UI:
    *   Add state holders and composables to the `media3-ui-compose` module for
        `PlayerSurface`, `PresentationState`, `PlayPauseButtonState`,
        `NextButtonState`, `PreviousButtonState`, `RepeatButtonState`,
        `ShuffleButtonState` and `PlaybackSpeedState`.
*   Downloads:
    *   Fix bug in `CacheWriter` that leaves data sources open and cache areas
        locked in case the data source throws an `Exception` other than
        `IOException`
        ([#9760](https://github.com/google/ExoPlayer/issues/9760)).
*   HLS extension:
    *   Add a first version of `HlsInterstitialsAdsLoader`. The ads loader reads
        the HLS interstitials of an HLS media playlist and maps them to the
        `AdPlaybackState` that is passed to the `AdsMediaSource`. This initial
        version only supports HLS VOD streams with `X-ASSET-URI` attributes.
    *   Add `HlsInterstitialsAdsLoader.AdsMediaSourceFactory`. Apps can use it
        to create `AdsMediaSource` instances that use an
        `HlsInterstitialsAdsLoader` in a convenient and safe way.
    *   Parse `SUPPLEMENTAL-CODECS` tag from HLS playlist to detect Dolby Vision
        formats ([#1785](https://github.com/androidx/media/pull/1785)).
    *   Loosen the condition for seeking to sync positions in an HLS stream
        ([#2209](https://github.com/androidx/media/issues/2209)).
*   DASH extension:
    *   Add AC-4 Level-4 format support for DASH
        ([#1898](https://github.com/androidx/media/pull/1898)).
    *   Fix issue when calculating the update interval for ad insertion in
        multi-period live streams
        ([#1698](https://github.com/androidx/media/issues/1698)).
    *   Parse `scte214:supplementalCodecs` attribute from DASH manifest to
        detect Dolby Vision formats
        ([#1785](https://github.com/androidx/media/pull/1785)).
    *   Improve handling of period transitions in live streams where the period
        contains media samples beyond the declared period duration
        ([#1698](https://github.com/androidx/media/issues/1698)).
    *   Fix issue where adaptation sets marked with `adaptation-set-switching`
        but different languages or role flags are merged together
        ([#2222](https://github.com/androidx/media/issues/2222)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   Add the MPEG-H decoder module which uses the native MPEG-H decoder
        module to decode MPEG-H audio
        ([#1826](https://github.com/androidx/media/pull/1826)).
*   MIDI extension:
    *   Plumb custom `AudioSink` and `AudioRendererEventListener` instances into
        `MidiRenderer`.
*   Cast extension:
    *   Bump the `play-services-cast-framework` dependency to 21.5.0 to fix a
        `FLAG_MUTABLE` crash in apps targeting API 34+ on devices with Google
        Play services installed but disabled
        ([#2178](https://github.com/androidx/media/issues/2178)).
*   Demo app:
    *   Extend `demo-compose` with additional buttons and enhance
        `PlayerSurface` integration with scaling and shutter support.
*   Remove deprecated symbols:
    *   Remove deprecated `AudioMixer.create()` method. Use
        `DefaultAudioMixer.Factory().create()` instead.
    *   Remove the following deprecated `Transformer.Builder` methods:
        *   `setTransformationRequest()`, use `setAudioMimeType()`,
            `setVideoMimeType()`, and `setHdrMode()` instead.
        *   `setAudioProcessors()`, set the audio processor in an
            `EditedMediaItem.Builder.setEffects()`, and pass it to
            `Transformer.start()` instead.
        *   `setVideoEffects()`, set video effect in an
            `EditedMediaItem.Builder.setEffects()`, and pass it to
            `Transformer.start()` instead.
        *   `setRemoveAudio()`, use `EditedMediaItem.Builder.setRemoveAudio()`
            to remove the audio from the `EditedMediaItem` passed to
            `Transformer.start()` instead.
        *   `setRemoveVideo()`, use `EditedMediaItem.Builder.setRemoveVideo()`
            to remove the video from the `EditedMediaItem` passed to
            `Transformer.start()` instead.
        *   `setFlattenForSlowMotion()`, use
            `EditedMediaItem.Builder.setFlattenForSlowMotion()` to flatten the
            `EditedMediaItem` passed to `Transformer.start()` instead.
        *   `setListener()`, use `addListener()`, `removeListener()` or
            `removeAllListeners()` instead.
    *   Remove the following deprecated `Transformer.Listener` methods:
        *   `onTransformationCompleted(MediaItem)`, use
            `onCompleted(Composition, ExportResult)` instead.
        *   `onTransformationCompleted(MediaItem, TransformationResult)`, use
            `onCompleted(Composition, ExportResult)` instead.
        *   `onTransformationError(MediaItem, Exception)`, use
            `onError(Composition, ExportResult, ExportException)` instead.
        *   `onTransformationError(MediaItem, TransformationException)`, use
            `onError(Composition, ExportResult, ExportException)` instead.
        *   `onTransformationError(MediaItem, TransformationResult,
            TransformationException)`, use `onError(Composition, ExportResult,
            ExportException)` instead.
        *   `onFallbackApplied(MediaItem, TransformationRequest,
            TransformationRequest)`, use `onFallbackApplied(Composition,
            TransformationRequest, TransformationRequest)` instead.
    *   Remove deprecated `TransformationResult` class. Use `ExportResult`
        instead.
    *   Remove deprecated `TransformationException` class. Use `ExportException`
        instead.
    *   Remove deprecated `Transformer.PROGRESS_STATE_NO_TRANSFORMATION`. Use
        `Transformer.PROGRESS_STATE_NOT_STARTED` instead.
    *   Remove deprecated `Transformer.setListener()`. Use
        `Transformer.addListener()`, `Transformer.removeListener()` or
        `Transformer.removeAllListeners()` instead.
    *   Remove deprecated `Transformer.startTransformation()`. Use
        `Transformer.start(MediaItem, String)` instead.
    *   Remove deprecated `SingleFrameGlShaderProgram`. Use
        `BaseGlShaderProgram` instead.
    *   Remove `Transformer.flattenForSlowMotion`. Use
        `EditedMediaItem.flattenForSlowMotion` instead.
    *   Removed `ExoPlayer.VideoComponent`, `ExoPlayer.AudioComponent`,
        `ExoPlayer.TextComponent` and `ExoPlayer.DeviceComponent`.
    *   Removed `androidx.media3.exoplayer.audio.SonicAudioProcessor`.
    *   Removed the following deprecated `DownloadHelper` methods:
        *   Constructor `DownloadHelper(MediaItem, @Nullable MediaSource,
            TrackSelectionParameters, RendererCapabilities[])`, use
            `DownloadHelper(MediaItem, @Nullable MediaSource,
            TrackSelectionParameters, RendererCapabilitiesList)` instead.
        *   `getRendererCapabilities(RenderersFactory)`, equivalent
            functionality can be achieved by creating a
            `DefaultRendererCapabilitiesList` with a `RenderersFactory`, and
            calling `DefaultRendererCapabilitiesList.getRendererCapabilities()`.
    *   Removed
        `PlayerNotificationManager.setMediaSessionToken(MediaSessionCompat)`
        method. Use
        `PlayerNotificationManager.setMediaSessionToken(MediaSession.Token)` and
        pass in `(MediaSession.Token) compatToken.getToken()` instead.

### 1.6.0-rc02 (2025-03-18)

Use the 1.6.0 [stable version](#160-2025-03-26).

### 1.6.0-rc01 (2025-03-12)

Use the 1.6.0 [stable version](#160-2025-03-26).

### 1.6.0-beta01 (2025-02-26)

Use the 1.6.0 [stable version](#160-2025-03-26).

### 1.6.0-alpha03 (2025-02-06)

Use the 1.6.0 [stable version](#160-2025-03-26).

### 1.6.0-alpha02 (2025-01-30)

Use the 1.6.0 [stable version](#160-2025-03-26).

### 1.6.0-alpha01 (2024-12-20)

Use the 1.6.0 [stable version](#160-2025-03-26).

## 1.5

### 1.5.1 (2024-12-19)

This release includes the following changes since the
[1.5.0 release](#150-2024-11-27):

*   ExoPlayer:
    *   Disable use of asynchronous decryption in MediaCodec to avoid reported
        codec timeout issues with this platform API
        ([#1641](https://github.com/androidx/media/issues/1641)).
*   Extractors:
    *   MP3: Don't stop playback early when a `VBRI` frame's table of contents
        doesn't cover all the MP3 data in a file
        ([#1904](https://github.com/androidx/media/issues/1904)).
*   Video:
    *   Rollback of using `MediaCodecAdapter` supplied pixel aspect ratio values
        when provided while processing `onOutputFormatChanged`
        ([#1371](https://github.com/androidx/media/pull/1371)).
*   Text:
    *   Fix bug in `ReplacingCuesResolver.discardCuesBeforeTimeUs` where the cue
        active at `timeUs` (started before but not yet ended) was incorrectly
        discarded ([#1939](https://github.com/androidx/media/issues/1939)).
*   Metadata:
    *   Extract disc/track numbering and genre from Vorbis comments into
        `MediaMetadata`
        ([#1958](https://github.com/androidx/media/issues/1958)).

### 1.5.0 (2024-11-27)

This release includes the following changes since the
[1.4.1 release](#141-2024-08-23):

*   Common Library:
    *   Add `ForwardingSimpleBasePlayer` that allows forwarding to another
        player with small adjustments while ensuring full consistency and
        listener handling
        ([#1183](https://github.com/androidx/media/issues/1183)).
    *   Replace `SimpleBasePlayer.State.playlist` by `getPlaylist()` method.
    *   Add override for `SimpleBasePlayer.State.Builder.setPlaylist()` to
        directly specify a `Timeline` and current `Tracks` and `Metadata`
        instead of building a playlist structure.
    *   Increase `minSdk` to 21 (Android Lollipop). This is aligned with all
        other AndroidX libraries.
    *   Add `androidx.media3:media3-common-ktx` artifact which provides
        Kotlin-specific functionality built on top of the Common library
    *   Add `Player.listen` suspending extension function to spin a coroutine to
        listen to `Player.Events` to the `media3-common-ktx` library.
    *   Remove `@DoNotInline` annotations from manually out-of-lined inner
        classes designed to avoid
        [runtime class verification failures](https://chromium.googlesource.com/chromium/src/+/HEAD/build/android/docs/class_verification_failures.md).
        Recent versions of [R8](https://developer.android.com/build/shrink-code)
        now automatically out-of-line calls like these to avoid the runtime
        failures (so the manual out-of-lining is no longer required). All Gradle
        users of the library must already be a using a version of the Android
        Gradle Plugin that uses a version of R8 which does this,
        [due to `compileSdk = 35`](https://issuetracker.google.com/345472586#comment7).
        Users of the library with non-Gradle build systems will need to ensure
        their R8-equivalent shrinking/obfuscating step does a similar automatic
        out-of-lining process in order to avoid runtime class verification
        failures. This change has
        [already been done in other AndroidX libraries](http://r.android.com/3156141).
*   ExoPlayer:
    *   `MediaCodecRenderer.onProcessedStreamChange()` can now be called for
        every media item. Previously it was not called for the first one. Use
        `MediaCodecRenderer.experimentalEnableProcessedStreamChangedAtStart()`
        to enable this.
    *   Add `PreloadMediaSource.PreloadControl.onPreloadError` to allow
        `PreloadMediaSource.PreloadControl` implementations to take actions when
        error occurs.
    *   Add `BasePreloadManager.Listener` to propagate preload events to apps.
    *   Allow changing SNTP client timeout and retry alternative addresses on
        timeout ([#1540](https://github.com/androidx/media/issues/1540)).
    *   Remove `MediaCodecAdapter.Configuration.flags` as the field was always
        zero.
    *   Allow the user to select the built-in speaker for playback on Wear OS
        API 35+ (where the device advertises support for this).
    *   Defer the blocking call to
        `Context.getSystemService(Context.AUDIO_SERVICE)` until audio focus
        handling is enabled. This ensures the blocking call isn't done if audio
        focus handling is not enabled
        ([#1616](https://github.com/androidx/media/pull/1616)).
    *   Allow playback regardless of buffered duration when loading fails
        ([#1571](https://github.com/androidx/media/issues/1571)).
    *   Add `AnalyticsListener.onRendererReadyChanged()` to signal when
        individual renderers allow playback to be ready.
    *   Fix `MediaCodec.CryptoException` sometimes being reported as an
        "unexpected runtime error" when `MediaCodec` is operated in asynchronous
        mode (default behaviour on API 31+).
    *   Pass `bufferedDurationUs` instead of `bufferedPositionUs` with
        `PreloadMediaSource.PreloadControl.onContinueLoadingRequested()`. Also
        changes `DefaultPreloadManager.Status.STAGE_LOADED_TO_POSITION_MS` to
        `DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS`, apps then
        need to pass a value representing a specific duration from the default
        start position for which the corresponding media source has to be
        preloaded with this IntDef, instead of a position.
    *   Add `ForwardingRenderer` implementation that forwards all method calls
        to another renderer
        ([1703](https://github.com/androidx/media/pull/1703)).
    *   Add playlist preloading for the next item in the playlist. Apps can
        enable preloading by calling
        `ExoPlayer.setPreloadConfiguration(PreloadConfiguration)` accordingly.
        By default preloading is disabled. When opted-in and to not interfere
        with playback, `DefaultLoadControl` restricts preloading to start and
        continue only when the player is not loading for playback. Apps can
        change this behaviour by implementing
        `LoadControl.shouldContinuePreloading()` accordingly (like when
        overriding this method in `DefaultLoadControl`). The default
        implementation of `LoadControl` disables preloading in case an app is
        using a custom implementation of `LoadControl`.
    *   Add method `MediaSourceEventListener.EventDispatcher.dispatchEvent()` to
        allow invoking events of subclass listeners
        ([1736](https://github.com/androidx/media/pull/1736)).
    *   Add `DefaultPreloadManager.Builder` that builds the
        `DefaultPreloadManager` and `ExoPlayer` instances with consistently
        shared configurations.
    *   Remove `Renderer[]` parameter from `LoadControl.onTracksSelected()` as
        `DefaultLoadControl` implementation can retrieve the stream types from
        `ExoTrackSelection[]`.
    *   Deprecated `DefaultLoadControl.calculateTargetBufferBytes(Renderer[],
        ExoTrackSelection[])` and marked method as final to prevent overrides.
        The new
        `DefaultLoadControl.calculateTargetBufferBytes(ExoTrackSelection[])`
        should be used instead.
    *   Report `MediaSourceEventListener` events from secondary sources in
        `MergingMediaSource`. This will result in load
        start/error/cancelled/completed events being reported for sideloaded
        subtitles (those added with
        `MediaItem.LocalConfiguration.subtitleConfigurations`), which may appear
        as duplicate load events emitted from `AnalyticsListener`.
    *   Prevent subtitle & metadata errors from completely stopping playback.
        Instead the problematic track is disabled and playback of the remaining
        tracks continues
        ([#1722](https://github.com/google/ExoPlayer/issues/1722)).
        *   In new subtitle handling (during extraction), associated parse (e.g.
            invalid subtitle data) and load errors (e.g. HTTP 404) are emitted
            via `onLoadError` callbacks.
        *   In legacy subtitle handling (during rendering), only associated load
            errors are emitted via `onLoadError` callbacks while parse errors
            are silently ignored (this is pre-existing behaviour).
    *   Fix bug where playlist items or periods in multi-period DASH streams
        with durations that don't match the actual content could cause frame
        freezes at the end of the item
        ([#1698](https://github.com/androidx/media/issues/1698)).
    *   Add a setter to `SntpClient` to set the max elapsed time since the last
        update after which the client is re-initialized
        ([#1794](https://github.com/androidx/media/pull/1794)).
*   Transformer:
    *   Add `SurfaceAssetLoader`, which supports queueing video data to
        Transformer via a `Surface`.
    *   `ImageAssetLoader` reports unsupported input via `AssetLoader.onError`
        instead of throwing an `IllegalStateException`.
    *   Make setting the image duration using
        `MediaItem.Builder.setImageDurationMs` mandatory for image export.
    *   Add export support for gaps in sequences of audio EditedMediaItems.
*   Track Selection:
    *   `DefaultTrackSelector`: Prefer object-based audio over channel-based
        audio when other factors are equal.
*   Extractors:
    *   Allow `Mp4Extractor` and `FragmentedMp4Extractor` to identify H264
        samples that are not used as reference by subsequent samples.
    *   Add option to enable index-based seeking in `AmrExtractor`.
    *   Treat MP3 files with more than 128kB between valid frames as truncated
        (instead of invalid). This means files with non-MP3 data at the end,
        with no other metadata to indicate the length of the MP3 bytes, now stop
        playback at the end of the MP3 data instead of failing with
        `ParserException: Searched too many bytes.{contentIsMalformed=true,
        dataType=1}` ([#1563](https://github.com/androidx/media/issues/1563)).
    *   Fix preroll sample handling for non-keyframe media start positions when
        processing edit lists in MP4 files
        ([#1659](https://github.com/google/ExoPlayer/issues/1659)).
    *   Improved frame rate calculation by using media duration from the `mdhd`
        box in `Mp4Extractor` and `FragmentedMp4Extractor`
        ([#1531](https://github.com/androidx/media/issues/1531)).
    *   Fix incorrect scaling of `media_time` in MP4 edit lists. While
        `segment_duration` was already correctly scaled using the movie
        timescale, `media_time` is now properly scaled using the track
        timescale, as specified by the MP4 format standard
        ([#1792](https://github.com/androidx/media/issues/1792)).
    *   Handle out-of-order frames in `endIndices` calculation for MP4 with edit
        list ([#1797](https://github.com/androidx/media/issues/1797)).
    *   Fix media duration parsing in `mdhd` box of MP4 files to handle `-1`
        values ([#1819](https://github.com/androidx/media/issues/1819)).
    *   Add support for identifying `h263` box in MP4 files for H.263 video
        ([#1821](https://github.com/androidx/media/issues/1821)).
    *   Add AC-4 Level-4 ISO base media file format support
        ([#1265](https://github.com/androidx/media/pull/1265)).
*   DataSource:
    *   Update `HttpEngineDataSource` to allow use starting at version S
        extension 7 instead of API level 34
        ([#1262](https://github.com/androidx/media/issues/1262)).
    *   `DataSourceContractTest`: Assert that `DataSource.getUri()` returns the
        resolved URI (as documented). Where this is different to the requested
        URI, tests can indicate this using the new
        `DataSourceContractTest.TestResource.Builder.setResolvedUri()` method.
    *   `DataSourceContractTest`: Assert that `DataSource.getUri()` and
        `getResponseHeaders()` return their 'open' value after a failed call to
        `open()` (due to a 'not found' resource) and before a subsequent
        `close()` call.
        *   Overriding `DataSourceContractTest.getNotFoundResources()` allows
            test sub-classes to provide multiple 'not found' resources, and to
            provide any expected headers too. This allows to distinguish between
            HTTP 404 (with headers) and "server not found" (no headers).
*   Audio:
    *   Automatically configure CTA-2075 loudness metadata on the codec if
        present in the media.
    *   Ensure smooth volume ramp down when seeking.
    *   Fix pop sounds that may occur during seeks.
    *   Fix truncation error accumulation for Sonic's
        time-stretching/pitch-shifting algorithm.
    *   Fix bug in `SpeedChangingAudioProcessor` that causes dropped output
        frames.
*   Video:
    *   `MediaCodecVideoRenderer` avoids decoding samples that are neither
        rendered nor used as reference by other samples.
    *   On API 35 and above, `MediaCodecAdapter` may now receive a `null`
        `Surface` in `configure` and calls to a new method `detachOutputSurface`
        to remove a previously set `Surface` if the codec supports this
        (`MediaCodecInfo.detachedSurfaceSupported`).
    *   Use `MediaCodecAdapter` supplied pixel aspect ratio values if provided
        when processing `onOutputFormatChanged`
        ([#1371](https://github.com/androidx/media/pull/1371)).
    *   Add workaround for a device issue on Galaxy Tab S7 FE that causes 60fps
        secure H264 streams to be marked as unsupported
        ([#1619](https://github.com/androidx/media/issues/1619)).
    *   Add workaround for codecs that get stuck after the last sample without
        returning an end-of-stream signal.
*   Text:
    *   Add a custom `VoiceSpan` and populate it for
        [WebVTT voice spans](https://www.w3.org/TR/webvtt1/#webvtt-cue-voice-span)
        ([#1632](https://github.com/androidx/media/issues/1632)).
    *   Ensure WebVTT in HLS with very large subtitle timestamps (which overflow
        a 64-bit `long` when represented as microseconds and multiplied by the
        `90,000` MPEG timebase) are displayed
        ([#1763](https://github.com/androidx/media/issues/1763)).
    *   Support CEA-608 subtitles in Dolby Vision content
        ([#1820](https://github.com/androidx/media/issues/1820)).
    *   Fix playback hanging on DASH multi-period streams when CEA-608 subtitles
        are enabled ([#1863](https://github.com/androidx/media/issues/1863)).
*   Metadata:
    *   Assign the `C.TRACK_TYPE_METADATA` type to tracks containing icy or
        vnd.dvb.ait content.
*   Image:
    *   Add `ExternallyLoadedImageDecoder` for simplified integration with
        external image loading libraries like Glide or Coil.
*   DataSource:
    *   Add `FileDescriptorDataSource`, a new `DataSource` that can be used to
        read from a `FileDescriptor`
        ([#3757](https://github.com/google/ExoPlayer/issues/3757)).
*   Effect:
    *   Add `DefaultVideoFrameProcessor` workaround for minor `SurfaceTexture`
        scaling. `SurfaceTexture` may include a small scaling that cuts off a
        1-texel border around the edge of a cropped buffer. This is now handled
        such that output is closer to expected.
    *   Speed up `DefaultVideoFrameProcessor.queueInputBitmap()`. As a result,
        exporting images to videos with `Transformer` is faster.
*   IMA extension:
    *   Fix bug where clearing the playlist may cause an
        `ArrayIndexOutOfBoundsException` in
        `ImaServerSideAdInsertionMediaSource`.
    *   Fix bug where server-side inserted DAI streams without a preroll can
        result in an `ArrayIndexOutOfBoundsException` when playing past the last
        midroll ([#1741](https://github.com/androidx/media/issues/1741)).
*   Session:
    *   Add `MediaButtonReceiver.shouldStartForegroundService(Intent)` to allow
        apps to suppress a play command coming in for playback resumption by
        overriding this method. By default, the service is always started and
        playback can't be suppressed without the system crashing the service
        with a `ForegroundServiceDidNotStartInTimeException`
        ([#1528](https://github.com/google/ExoPlayer/issues/1528)).
    *   Fix bug that caused custom commands sent from a `MediaBrowser` being
        dispatched to the `MediaSessionCompat.Callback` instead of the
        `MediaBrowserServiceCompat` variant of the method when connected to a
        legacy service. This prevented the `MediaBrowser` to receive the actual
        return value sent back by the legacy service
        ([#1474](https://github.com/androidx/media/issues/1474)).
    *   Handle `IllegalArgumentException` thrown by devices of certain
        manufacturers when setting the broadcast receiver for media button
        intents ([#1730](https://github.com/androidx/media/issues/1730)).
    *   Add command buttons for media items. This adds the Media3 API for what
        was known as `Custom browse actions` with the legacy library with
        `MediaBrowserCompat`. Note that with Media3 command buttons for media
        items are available for both, `MediaBrowser` and `MediaController`. See
        [Custom Browse actions of AAOS](https://developer.android.com/training/cars/media#custom_browse_actions).
    *   Fix bug where a Media3 controller was sometimes unable to let a session
        app start a foreground service after requesting `play()`.
    *   Restrict `CommandButton.Builder.setIconUri` to only accept content Uris.
    *   Pass connection hints of a Media3 browser to the initial
        `MediaBrowserCompat` when connecting to a legacy `MediaBrowserCompat`.
        The service can receive the connection hints passed in as root hints
        with the first call to `onGetRoot()`.
    *   Fix bug where a `MediaBrowser` connected to a legacy browser service,
        didn't receive an error sent by the service after the browser has
        subscribed to a `parentid`.
    *   Improve interoperability behavior, so that a Media3 browser that is
        connected to a legacy `MediaBrowserService` doesn't request the children
        of a `parentId` twice when subscribing to a parent.
*   UI:
    *   Make the stretched/cropped video in
        `PlayerView`-in-Compose-`AndroidView` workaround opt-in, due to issues
        with XML-based shared transitions. Apps using `PlayerView` inside
        `AndroidView` need to call
        `PlayerView.setEnableComposeSurfaceSyncWorkaround` in order to opt-in
        ([#1237](https://github.com/androidx/media/issues/1237),
        [#1594](https://github.com/androidx/media/issues/1594)).
    *   Add `setFullscreenButtonState` to `PlayerView` to allow updates of
        fullscreen button's icon on demand, i.e. out-of-band and not reactively
        to a click interaction
        ([#1590](https://github.com/androidx/media/issues/1590),
        [#184](https://github.com/androidx/media/issues/184)).
    *   Fix bug where the "None" choice in the text selection is not working if
        there are app-defined text track selection preferences.
*   DASH extension:
    *   Add support for periods starting in the middle of a segment
        ([#1440](https://github.com/androidx/media/issues/1440)).
*   Smooth Streaming extension:
    *   Fix a `Bad magic number for Bundle` error when playing SmoothStreaming
        streams with text tracks
        ([#1779](https://github.com/androidx/media/issues/1779)).
*   RTSP extension:
    *   Fix user info removal for URLs that contain encoded @ characters
        ([#1138](https://github.com/androidx/media/pull/1138)).
    *   Fix crashing when parsing of RTP packets with header extensions
        ([#1225](https://github.com/androidx/media/pull/1225)).
*   Decoder extensions (FFmpeg, VP9, AV1, etc.):
    *   Add the IAMF decoder module, which provides support for playback of MP4
        files containing IAMF tracks using the libiamf native library to
        synthesize audio.
        *   Playback is enabled with a stereo layout as well as 5.1 with
            spatialization together with optional head tracking enabled, but
            binaural playback support is currently not available.
    *   Add 16 KB page support for decoder extensions on Android 15
        ([#1685](https://github.com/androidx/media/issues/1685)).
*   Cast extension:
    *   Stop cleaning the timeline after the CastSession disconnects, which
        enables the sender app to resume playback locally after a disconnection.
    *   Populate CastPlayer's `DeviceInfo` when a `Context` is provided. This
        enables linking the `MediaSession` to a `RoutingSession`, which is
        necessary for integrating Output Switcher
        ([#1056](https://github.com/androidx/media/issues/1056)).
*   Test Utilities:
    *   `DataSourceContractTest` now includes tests to verify:
        *   Input stream `read position` is updated.
        *   Output buffer `offset` is applied correctly.
*   Demo app
    *   Resolve the memory leaks in demo short-form app
        ([#1839](https://github.com/androidx/media/issues/1839)).
*   Remove deprecated symbols:
    *   Remove deprecated `Player.hasPrevious`, `Player.hasPreviousWindow()`.
        Use `Player.hasPreviousMediaItem()` instead.
    *   Remove deprecated `Player.previous()`method. Use
        `Player.seekToPreviousMediaItem()` instead.
    *   Remove deprecated `DrmSessionEventListener.onDrmSessionAcquired` method.
    *   Remove deprecated `DefaultEncoderFactory` constructors. Use
        `DefaultEncoderFactory.Builder` instead.

### 1.5.0-rc02 (2024-11-19)

Use the 1.5.0 [stable version](#150-2024-11-27).

### 1.5.0-rc01 (2024-11-13)

Use the 1.5.0 [stable version](#150-2024-11-27).

### 1.5.0-beta01 (2024-10-30)

Use the 1.5.0 [stable version](#150-2024-11-27).

### 1.5.0-alpha01 (2024-09-06)

Use the 1.5.0 [stable version](#150-2024-11-27).

## 1.4

### 1.4.1 (2024-08-23)

This release includes the following changes since the
[1.4.0 release](#140-2024-07-24):

*   ExoPlayer:
    *   Handle preload callbacks asynchronously in `PreloadMediaSource`
        ([#1568](https://github.com/androidx/media/issues/1568)).
    *   Allow playback regardless of buffered duration when loading fails
        ([#1571](https://github.com/androidx/media/issues/1571)).
*   Extractors:
    *   MP3: Fix `Searched too many bytes` error by correctly ignoring trailing
        non-MP3 data based on the length field in an `Info` frame
        ([#1480](https://github.com/androidx/media/issues/1480)).
*   Text:
    *   TTML: Fix handling of percentage `tts:fontSize` values to ensure they
        are correctly inherited from parent nodes with percentage `tts:fontSize`
        values.
    *   Fix `IndexOutOfBoundsException` in `LegacySubtitleUtil` due to
        incorrectly handling the case of the requested output start time being
        greater than or equal to the final event time in the `Subtitle`
        ([#1516](https://github.com/androidx/media/issues/1516)).
*   DRM:
    *   Fix `android.media.MediaCodec$CryptoException: Operation not supported
        in this configuration: ERROR_DRM_CANNOT_HANDLE` error on API 31+ devices
        playing L1 Widevine content. This error is caused by an incomplete
        implementation of the framework
        [`MediaDrm.requiresSecureDecoder`](https://developer.android.com/reference/android/media/MediaDrm#requiresSecureDecoder\(java.lang.String\))
        method ([#1603](https://github.com/androidx/media/issues/1603)).
*   Effect:
    *   Add a `release()` method to `GlObjectsProvider`.
*   Session:
    *   Transform a double-tap of `KEYCODE_HEADSETHOOK` into a 'seek to next'
        action, as
        [documented](https://developer.android.com/reference/androidx/media3/session/MediaSession#media-key-events-mapping)
        ([#1493](https://github.com/androidx/media/issues/1493)).
    *   Handle `KEYCODE_HEADSETHOOK` as a 'play' command in
        `MediaButtonReceiver` when deciding whether to ignore it to avoid a
        `ForegroundServiceDidNotStartInTimeException`
        ([#1581](https://github.com/androidx/media/issues/1581)).
*   RTSP extension:
    *   Skip invalid Media Descriptions in SDP parsing
        ([#1087](https://github.com/androidx/media/issues/1472)).

### 1.4.0 (2024-07-24)

This release includes the following changes since the
[1.3.1 release](#131-2024-04-11):

*   Common Library:
    *   Forward presumed no-op seek calls to the protected `BasePlayer.seekTo()`
        and `SimpleBasePlayer.handleSeek()` methods instead of ignoring them. If
        you are implementing these methods in a custom player, you may need to
        handle these additional calls with `mediaItemIndex == C.INDEX_UNSET`.
    *   Remove compile dependency on enhanced Java 8 desugaring
        ([#1312](https://github.com/androidx/media/issues/1312)).
    *   Ensure the duration passed to `MediaItem.Builder.setImageDurationMs()`
        is ignored for a non-image `MediaItem` (as documented).
    *   Add `Format.customData` to store app-provided custom information about
        `Format` instances.
*   ExoPlayer:
    *   Add `BasePreloadManager` which coordinates the preloading for multiple
        sources based on the priorities defined by their `rankingData`.
        Customization is possible by extending this class. Add
        `DefaultPreloadManager` which uses `PreloadMediaSource` to preload media
        samples of the sources into memory, and uses an integer `rankingData`
        that indicates the index of an item on the UI.
    *   Add `PlayerId` to most methods of `LoadControl` to enable `LoadControl`
        implementations to support multiple players.
    *   Remove `Buffer.isDecodeOnly()` and `C.BUFFER_FLAG_DECODE_ONLY`. There is
        no need to set this flag as renderers and decoders will decide to skip
        buffers based on timestamp. Custom `Renderer` implementations should
        check if the buffer time is at least
        `BaseRenderer.getLastResetPositionUs()` to decide whether a sample
        should be shown. Custom `SimpleDecoder` implementations can check
        `isAtLeastOutputStartTimeUs()` if needed or mark other buffers with
        `DecoderOutputBuffer.shouldBeSkipped` to skip them.
    *   Allow a null value to be returned by
        `TargetPreloadStatusControl.getTargetPreloadStatus(T)` to indicate not
        to preload a `MediaSource` with the given `rankingData`.
    *   Add `remove(MediaSource)` to `BasePreloadManager`.
    *   Add `reset()` to `BasePreloadManager` to release all the holding sources
        while keep the preload manager instance.
    *   Add `ExoPlayer.setPriority()` (and `Builder.setPriority()`) to define
        the priority value used in `PriorityTaskManager` and for MediaCodec
        importance from API 35.
    *   Fix issue with updating the last rebuffer time which resulted in
        incorrect `bs` (buffer starvation) key in CMCD
        ([#1124](https://github.com/androidx/media/issues/1124)).
    *   Add
        `PreloadMediaSource.PreloadControl.onLoadedToTheEndOfSource(PreloadMediaSource)`
        to indicate that the source has loaded to the end. This allows the
        `DefaultPreloadManager` and the custom
        `PreloadMediaSource.PreloadControl` implementations to preload the next
        source or take other actions.
    *   Fix bug where silence skipping at the end of items can trigger a
        playback exception.
    *   Add `clear` to `PreloadMediaSource` to discard the preloading period.
    *   Add new error code
        `PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED` that is used
        when codec resources are reclaimed for higher priority tasks.
    *   Let `AdsMediaSource` load preroll ads before initial content media
        preparation completes
        ([#1358](https://github.com/androidx/media/issues/1358)).
    *   Fix bug where playback moved to `STATE_ENDED` when re-preparing a
        multi-period DASH live stream after the original period was already
        removed from the manifest.
    *   Rename `onTimelineRefreshed()` to `onSourcePrepared()` and
        `onPrepared()` to `onTracksSelected()` in
        `PreloadMediaSource.PreloadControl`. Also rename the IntDefs in
        `DefaultPreloadManager.Stage` accordingly.
    *   Add experimental support for dynamic scheduling to better align work
        with CPU wake-cycles and delay waking up to when renderers can progress.
        You can enable this using `experimentalSetDynamicSchedulingEnabled()`
        when setting up your ExoPlayer instance.
    *   Add `Renderer.getDurationToProgressUs()`. A `Renderer` can implement
        this method to return to ExoPlayer the duration that playback must
        advance for the renderer to progress. If `ExoPlayer` is set with
        `experimentalSetDynamicSchedulingEnabled()` then `ExoPlayer` will call
        this method when calculating the time to schedule its work task.
    *   Add `MediaCodecAdapter#OnBufferAvailableListener` to alert when input
        and output buffers are available for use by `MediaCodecRenderer`.
        `MediaCodecRenderer` will signal `ExoPlayer` when receiving these
        callbacks and if `ExoPlayer` is set with
        `experimentalSetDynamicSchedulingEnabled()`, then `ExoPlayer` will
        schedule its work loop as renderers can make progress.
    *   Use data class for `LoadControl` methods instead of individual
        parameters.
    *   Add `ExoPlayer.isReleased()` to check whether `Exoplayer.release()` has
        been called.
    *   Add `ExoPlayer.Builder.setMaxSeekToPreviousPositionMs()` to configure
        the maximum position for which `seekToPrevious()` seeks to the previous
        item ([#1425](https://github.com/androidx/media/issues/1425)).
    *   Fix some audio focus inconsistencies, e.g. not reporting full or
        transient focus loss while the player is paused
        ([#1436](https://github.com/androidx/media/issues/1436)).
    *   Fix potential `IndexOutOfBoundsException` caused by extractors reporting
        additional tracks after the initial preparation step
        ([#1476](https://github.com/androidx/media/issues/1476)).
    *   `Effects` in `ExoPlayer.setVideoEffect()` will receive the timestamps
        with the renderer offset removed
        ([#1098](https://github.com/androidx/media/issues/1098)).
    *   Fix potential `IllegalArgumentException` when handling player error that
        happened while reading ahead into another playlist item
        ([#1483](https://github.com/androidx/media/issues/1483)).
*   Transformer:
    *   Add `audioConversionProcess` and `videoConversionProcess` to
        `ExportResult` indicating how the respective track in the output file
        was made.
    *   Relax trim optimization H.264 level checks.
    *   Add support for changing between SDR and HDR input media in a sequence.
    *   Add support for composition-level audio effects.
    *   Add support for transcoding Ultra HDR images into HDR videos.
    *   Fix issue where the `DefaultAudioMixer` does not output the correct
        amount of bytes after being reset and reused.
    *   Work around a decoder bug where the number of audio channels was capped
        at stereo when handling PCM input.
    *   When selecting tracks in `ExoPlayerAssetLoader`, ignore audio channel
        count constraints as they only apply for playback.
    *   Replace `androidx.media3.transformer.Muxer` interface with
        `androidx.media3.muxer.Muxer` and remove
        `androidx.media3.transformer.Muxer`.
    *   Fix HEIC image loading from content URI schemes.
        ([#1373](https://github.com/androidx/media/issues/1373)).
    *   Adjust audio track duration in `AudioGraphInput` to improve AV sync.
    *   Remove `ExportResult.processedInputs` field. If you use this field for
        codec details, then use `DefaultDecoderFactory.listener` instead. In
        case of a codec exception, codec details will be available in the
        `ExportException.codecInfo`.
*   Extractors:
    *   MPEG-TS: Roll forward the change ensuring the last frame is rendered by
        passing the last access unit of a stream to the sample queue
        ([#7909](https://github.com/google/ExoPlayer/issues/7909)).
        Incorporating fixes to resolve the issues that emerged in I-frame only
        HLS streams([#1150](https://github.com/androidx/media/issues/1150)) and
        H.262 HLS streams
        ([#1126](https://github.com/androidx/media/issues/1126)).
    *   MP3: Prefer the data size from an `Info` frame over the size reported by
        the underlying stream (e.g. file size, or HTTP `Content-Length` header).
        This helps to exclude non-playable trailer data (e.g. album artwork)
        from constant bitrate seeking calculations, making seeks more accurate
        ([#1376](https://github.com/androidx/media/issues/1376)).
    *   MP3: Use the frame count and other data in an `Info` frame (if present)
        to compute an average bitrate for constant bitrate seeking, rather than
        extrapolating from the bitrate of the frame after the `Info` frame,
        which may be artificially small, e.g. `PCUT` frame
        ([#1376](https://github.com/androidx/media/issues/1376)).
    *   Fix PCM audio format extraction in AVI containers.
*   Audio:
    *   Fix DTS:X Profile 2 encoding attributes for passthrough playback
        ([#1299](https://github.com/androidx/media/pull/1299)).
    *   For offloaded playback, reset the tracking field for stream completion
        in `DefaultAudioSink` prior to calling `AudioTrack.stop()` so that
        `AudioTrack.StreamEventCallback#onPresentationEnded` correctly
        identifies when all pending data has been played.
    *   Fix bug in `SilenceSkippingAudioProcessor` where transitions between
        different audio formats (for example stereo to mono) can cause the
        processor to throw an exception
        ([#1352](https://github.com/androidx/media/issues/1352)).
    *   Implement `MediaCodecAudioRenderer.getDurationToProgressUs()` so that
        ExoPlayer will dynamically schedule its main work loop to when the
        MediaCodecAudioRenderer can make progress.
*   Video:
    *   Fix issue where `Listener.onRenderedFirstFrame()` arrives too early when
        switching surfaces mid-playback.
    *   Fix decoder fallback logic for Dolby Vision to use a compatible AV1
        decoder if needed
        ([#1389](https://github.com/androidx/media/pull/1389)).
    *   Fix codec exception that may be caused by enabling a video renderer
        mid-playback.
*   Text:
    *   Fix issue where subtitles starting before a seek position are skipped.
        This issue was only introduced in Media3 1.4.0-alpha01.
    *   Change default subtitle parsing behavior so it happens during extraction
        instead of during rendering (see
        [ExoPlayer's architecture diagram](https://developer.android.com/media/media3/exoplayer/glossary#exoplayer)
        for the difference between extraction and rendering).
        *   This change can be overridden by calling **both**
            `MediaSource.Factory.experimentalParseSubtitlesDuringExtraction(false)`
            and `TextRenderer.experimentalSetLegacyDecodingEnabled(true)`. See
            the
            [docs on customization](https://developer.android.com/media/media3/exoplayer/customization)
            for how to plumb these components into an `ExoPlayer` instance.
            These methods (and all support for legacy subtitle decoding) will be
            removed in a future release.
        *   Apps with custom `SubtitleDecoder` implementations need to update
            them to implement `SubtitleParser` instead (and
            `SubtitleParser.Factory` instead of `SubtitleDecoderFactory`).
    *   PGS: Fix run-length decoding to resolve `0` as a color index, instead of
        a literal color value
        ([#1367](https://github.com/androidx/media/pull/1367)).
    *   CEA-708: Ignore `rowLock` value. The CEA-708-E S-2023 spec states that
        `rowLock` and `columnLock` should both be assumed to be true, regardless
        of the values present in the stream (`columnLock` support is not
        implemented, so it's effectively assumed to always be false).
        *   This was originally included in the `1.3.0-alpha01` release notes,
            but the change was accidentally reverted before the `1.3.0-rc01`
            release. This is now fixed, so the change is present again.
    *   CEA-708: Avoid duplicate newlines being added by ExoPlayer's naive
        handling of the 'set pen location' command
        ([#1315](https://github.com/androidx/media/pull/1315)).
    *   Fix an `IllegalArgumentException` from `LegacySubtitleUtil` when a
        WebVTT subtitle sample contains no cues, e.g. as part of a DASH stream
        ([#1516](https://github.com/androidx/media/issues/1516)).
*   Metadata:
    *   Fix mapping of MP4 to ID3 sort tags. Previously the 'album sort'
        (`soal`), 'artist sort' (`soar`) and 'album artist sort' (`soaa`) MP4
        tags were wrongly mapped to the `TSO2`, `TSOA` and `TSOP` ID3 tags
        ([#1302](https://github.com/androidx/media/issues/1302)).
    *   Fix reading of MP4 (/iTunes) numeric `gnre` (genre) and `tmpo` (tempo)
        tags when the value is more than one byte long.
    *   Propagate ID3 `TCON` frame to `MediaMetadata.genre`
        ([#1305](https://github.com/androidx/media/issues/1305)).
*   Image:
    *   Add support for non-square DASH thumbnail grids
        ([#1300](https://github.com/androidx/media/pull/1300)).
    *   Add support for AVIF for API 34+.
    *   Allow `null` as parameter for `ExoPlayer.setImageOutput()` to clear a
        previously set `ImageOutput`.
*   DataSource:
    *   Implement support for `android.resource://package/id` raw resource URIs
        where `package` is different to the package of the current application.
        This wasn't previously documented to work, but is a more efficient way
        of accessing resources in another package than by name.
    *   Eagerly check `url` is non-null in the `DataSpec` constructors. This
        parameter was already annotated to be non-null.
    *   Allow `ByteArrayDataSource` to resolve a URI to a byte array during
        `open()`, instead of being hard-coded at construction
        ([#1405](https://github.com/androidx/media/issues/1405)).
*   DRM:
    *   Allow setting a `LoadErrorHandlingPolicy` on
        `DefaultDrmSessionManagerProvider`
        ([#1271](https://github.com/androidx/media/issues/1271)).
*   Effect:
    *   Support multiple speed changes within the same `EditedMediaItem` or
        `Composition` in `SpeedChangeEffect`.
    *   Support for HLG and PQ output from ultra HDR bitmap input.
    *   Add support for EGL_GL_COLORSPACE_BT2020_HLG_EXT, which improves HLG
        surface output in ExoPlayer.setVideoEffect and Transformer's Debug
        SurfaceView.
    *   Update Overlay matrix implementation to make it consistent with the
        documentation by flipping the x and y values applied in
        `setOverlayFrameAnchor()`. If using
        `OverlaySettings.Builder.setOverlayFrameAnchor()`, flip their x and y
        values by multiplying them by `-1`.
    *   Fix bug where `TimestampWrapper` crashes when used with
        `ExoPlayer#setVideoEffects`
        ([#821](https://github.com/androidx/media/issues/821)).
    *   Change default SDR color working space from linear colors to electrical
        BT 709 SDR video. Also provide third option to retain the original
        colorspace.
    *   Allow defining indeterminate z-order of EditedMediaItemSequences
        ([#1055](https://github.com/androidx/media/pull/1055)).
    *   Maintain a consistent luminance range across different pieces of HDR
        content (uses the HLG range).
    *   Add support for Ultra HDR (bitmap) overlays on HDR content.
    *   Allow `SeparableConvolution` effects to be used before API 26.
    *   Remove unused `OverlaySettings.useHdr` since dynamic range of overlay
        and frame must match.
    *   Add HDR support for `TextOverlay`. Luminance of the text overlay can be
        adjusted with `OverlaySettings.Builder.setHdrLuminanceMultiplier()`.
*   IMA extension:
    *   Promote API that is required for apps to play
        [DAI ad streams](https://developers.google.com/ad-manager/dynamic-ad-insertion/full-service)
        to stable.
    *   Add `replaceAdTagParameters(Map <String, String>)` to
        `ImaServerSideAdInsertionMediaSource.AdLoader` that allows replacing ad
        tag parameters at runtime.
    *   Fix bug where `VideoAdPlayer.VideoAdPlayerCallback.onError()` was not
        called when a player error happened during ad playback
        ([#1334](https://github.com/androidx/media/issues/1334)).
    *   Bump IMA SDK version to 3.33.0 to fix a `NullPointerException` when
        using `data://` ad tag URIs
        ([#700](https://github.com/androidx/media/issues/700)).
*   Session:
    *   Change default of `CommandButton.enabled` to `true` and ensure the value
        can stay false for controllers even if the associated command is
        available.
    *   Add icon constants for `CommandButton` that should be used instead of
        custom icon resources.
    *   Add `MediaSessionService.isPlaybackOngoing()` to let apps query whether
        the service needs to be stopped in `onTaskRemoved()`
        ([#1219](https://github.com/androidx/media/issues/1219)).
    *   Add `MediaSessionService.pauseAllPlayersAndStopSelf()` that conveniently
        allows to pause playback of all sessions and call `stopSelf()` to
        terminate the lifecycle of the `MediaSessionService`.
    *   Override `MediaSessionService.onTaskRemoved(Intent)` to provide a safe
        default implementation that keeps the service running in the foreground
        if playback is ongoing or stops the service otherwise.
    *   Hide seekbar in the media notification for live streams by not setting
        the duration into the platform session metadata
        ([#1256](https://github.com/androidx/media/issues/1256)).
    *   Align conversion of `MediaMetadata` to `MediaDescriptionCompat`, to use
        the same preferred order and logic when selecting metadata properties as
        in media1.
    *   Add `MediaSession.sendError()` that allows sending non-fatal errors to
        Media3 controller. When using the notification controller (see
        `MediaSession.getMediaNotificationControllerInfo()`), the custom error
        is used to update the `PlaybackState` of the platform session to an
        error state with the given error information
        ([#543](https://github.com/androidx/media/issues/543)).
    *   Add `MediaSession.Callback.onPlayerInteractionFinished()` to inform
        sessions when a series of player interactions from a specific controller
        finished.
    *   Add `SessionError` and use it in `SessionResult` and `LibraryResult`
        instead of the error code to provide more information about the error
        and how to resolve the error if possible.
    *   Publish the code for the media3 controller test app that can be used to
        test interactions with apps publishing a media session.
    *   Propagate extras passed to media3's
        `MediaSession[Builder].setSessionExtras()` to a media1 controller's
        `PlaybackStateCompat.getExtras()`.
    *   Map fatal and non-fatal errors to and from the platform session. A
        `PlaybackException` is mapped to a fatal error state of the
        `PlaybackStateCompat`. A `SessionError` sent to the media notification
        controller with `MediaSession.sendError(ControllerInfo, SessionError)`
        is mapped to a non-fatal error in `PlaybackStateCompat` which means that
        error code and message are set but the state of the platform session
        remains different to `STATE_ERROR`.
    *   Allow the session activity to be set per controller to override the
        global session activity. The session activity can be defined for a
        controller at connection time by creating a `ConnectionResult` with
        `AcceptedResultBuilder.setSessionActivivty(PendingIntent)`. Once
        connected, the session activity can be updated with
        `MediaSession.setSessionActivity(ControllerInfo, PendingIntent)`.
    *   Improve error replication of calls to `MediaLibrarySession.Callback`.
        Error replication can now be configured by using
        `MediaLibrarySession.Builder.setLibraryErrorReplicationMode()` for
        choosing the error type or opt-ing out of error replication which is on
        by default.
*   UI:
    *   Add image display support to `PlayerView` when connected to an
        `ExoPlayer` ([#1144](https://github.com/androidx/media/issues/1144)).
    *   Add customization of various icons in `PlayerControlView` through xml
        attributes to allow different drawables per `PlayerView` instance,
        rather than global overrides
        ([#1200](https://github.com/androidx/media/issues/1200)).
    *   Work around a platform bug causing stretched/cropped video when using
        `SurfaceView` inside a Compose `AndroidView` on API 34
        ([#1237](https://github.com/androidx/media/issues/1237)).
*   Downloads:
    *   Ensure that `DownloadHelper` does not leak unreleased `Renderer`
        instances, which can eventually result in an app crashing with
        `IllegalStateException: Too many receivers, total of 1000, registered
        for pid` ([#1224](https://github.com/androidx/media/issues/1224)).
*   Cronet extension:
    *   Fix `SocketTimeoutException` in `CronetDataSource`. In some versions of
        Cronet, the request provided by the callback is not always the same.
        This leads to callback not completing and request timing out
        (https://issuetracker.google.com/328442628).
*   HLS extension:
    *   Fix bug where pending EMSG samples waiting for a discontinuity were
        delegated in `HlsSampleStreamWrapper` with an incorrect offset causing
        an `IndexOutOfBoundsException` or an `IllegalArgumentException`
        ([#1002](https://github.com/androidx/media/issues/1002)).
    *   Fix bug where non-primary playlists keep reloading for LL-HLS streams
        ([#1240](https://github.com/androidx/media/issues/1240)).
    *   Fix bug where enabling CMCD for HLS with initialization segments
        resulted in `Source Error` and `IllegalArgumentException`.
    *   Fix bug where non-primary playing playlists are not refreshed during
        live playback ([#1240](https://github.com/androidx/media/issues/1240)).
    *   Fix bug where enabling CMCD for HLS live streams causes
        `ArrayIndexOutOfBoundsException`
        ([#1395](https://github.com/androidx/media/issues/1395)).
*   DASH extension:
    *   Fix bug where re-preparing a multi-period live stream can throw an
        `IndexOutOfBoundsException`
        ([#1329](https://github.com/androidx/media/issues/1329)).
    *   Add support for `dashif:Laurl` license urls
        ([#1345](https://github.com/androidx/media/issues/1345)).
*   Cast extension:
    *   Fix bug that converted the album title of the `MediaQueueItem` to the
        artist in the Media3 media item
        ([#1255](https://github.com/androidx/media/pull/1255)).
*   Test Utilities:
    *   Implement `onInit()` and `onRelease()` in `FakeRenderer`.
    *   Change `TestPlayerRunHelper.runUntil()/playUntil()` methods to fail on
        nonfatal errors (e.g. those reported to
        `AnalyticsListener.onVideoCodecError()`). Use the new
        `TestPlayerRunHelper.run(player).ignoringNonFatalErrors().untilXXX()`
        method chain to disable this behavior.
*   Demo app:
    *   Use `DefaultPreloadManager` in the short form demo app.
    *   Allow setting repeat mode with `Intent` arguments from command line
        ([#1266](https://github.com/androidx/media/pull/1266)).
    *   Use `HttpEngineDataSource` as the `HttpDataSource` when supported by the
        device.
*   Remove deprecated symbols:
    *   Remove `CronetDataSourceFactory`. Use `CronetDataSource.Factory`
        instead.
    *   Remove some `DataSpec` constructors. Use `DataSpec.Builder` instead.
    *   Remove `setContentTypePredicate(Predicate)` method from
        `DefaultHttpDataSource`, `OkHttpDataSource` and `CronetDataSource`. Use
        the equivalent method on each `XXXDataSource.Factory` instead.
    *   Remove `OkHttpDataSource` constructors and `OkHttpDataSourceFactory`.
        Use `OkHttpDataSource.Factory` instead.
    *   Remove `PlayerMessage.setHandler(Handler)`. Use `setLooper(Looper)`
        instead.
    *   Remove `Timeline.Window.isLive` field. Use the `isLive()` method
        instead.
    *   Remove `DefaultHttpDataSource` constructors. Use
        `DefaultHttpDataSource.Factory` instead.
    *   Remove `DashMediaSource.DEFAULT_LIVE_PRESENTATION_DELAY_MS`. Use
        `DashMediaSource.DEFAULT_FALLBACK_TARGET_LIVE_OFFSET_MS` instead.
    *   Remove `MediaCodecInfo.isSeamlessAdaptationSupported(Format, Format,
        boolean)`. Use `MediaCodecInfo.canReuseCodec(Format, Format)` instead.
    *   Remove `DrmSessionManager.DUMMY` and `getDummyDrmSessionManager()`
        method. Use `DrmSessionManager.DRM_UNSUPPORTED` instead.
    *   Remove `AnalyticsListener.onAudioInputFormatChanged(EventTime, Format)`,
        `AnalyticsListener.onVideoInputFormatChanged(EventTime, Format)`,
        `AudioRendererEventListener.onAudioInputFormatChanged(Format)`,
        `VideoRendererEventListener.onVideoInputFormatChanged(Format)`. Use the
        overloads that take a `DecoderReuseEvaluation` instead.
    *   Remove `RendererSupport.FormatSupport` IntDef and `FORMAT_HANDLED`,
        `FORMAT_EXCEEDS_CAPABILITIES`, `FORMAT_UNSUPPORTED_DRM`,
        `FORMAT_UNSUPPORTED_SUBTYPE`, `FORMAT_UNSUPPORTED_TYPE` constants. Use
        the equivalent IntDef and constants in `androidx.media3.common.C`
        instead (e.g. `C.FORMAT_HANDLED`).
    *   Remove `Bundleable` interface. This includes removing all
        `Bundleable.Creator<Foo> CREATOR` constant fields. Callers should use
        the `Bundle toBundle()` and `static Foo fromBundle(Bundle)` methods on
        each type instead.

### 1.4.0-rc01 (2024-07-11)

Use the 1.4.0 [stable version](#140-2024-07-24).

### 1.4.0-beta01 (2024-06-21)

Use the 1.4.0 [stable version](#140-2024-07-24).

### 1.4.0-alpha02 (2024-06-06)

Use the 1.4.0 [stable version](#140-2024-07-24).

### 1.4.0-alpha01 (2024-04-11)

Use the 1.4.0 [stable version](#140-2024-07-24).

## 1.3

### 1.3.1 (2024-04-11)

This release includes the following changes since the
[1.3.0 release](#130-2024-03-06):

*   Common Library:
    *   Add `Format.labels` to allow localized or other alternative labels.
*   ExoPlayer:
    *   Fix issue where `PreloadMediaPeriod` cannot retain the streams when it
        is preloaded again.
    *   Apply the correct corresponding `TrackSelectionResult` to the playing
        period in track reselection.
    *   Start early-enabled renderers only after advancing the playing period
        when transitioning between media items
        ([#1017](https://github.com/androidx/media/issues/1017)).
    *   Add missing return type to proguard `-keepclasseswithmembers` rule for
        `DefaultVideoFrameProcessor.Factory.Builder.build()`
        ([#1187](https://github.com/androidx/media/issues/1187)).
*   Transformer:
    *   Add workaround for exception thrown due to `MediaMuxer` not supporting
        negative presentation timestamps before API 30.
*   Track Selection:
    *   `DefaultTrackSelector`: Prefer video tracks with a 'reasonable' frame
        rate (>=10fps) over those with a lower or unset frame rate. This ensures
        the player selects the 'real' video track in MP4s extracted from motion
        photos that can contain two HEVC tracks where one has a higher
        resolution but a very small number of frames
        ([#1051](https://github.com/androidx/media/issues/1051)).
*   Extractors:
    *   Fix issue where padding was not skipped when reading odd-sized chunks
        from WAV files ([#1117](https://github.com/androidx/media/pull/1117)).
    *   MP3: Populate `Format.averageBitrate` from metadata frames such as
        `XING` and `VBRI`.
    *   MPEG-TS: Revert a change that aimed to ensure the last frame is rendered
        by passing the last access unit of a stream to the sample queue
        ([#7909](https://github.com/google/ExoPlayer/issues/7909)). This is due
        to the change causing new problems with I-frame only HLS streams
        ([#1150](https://github.com/androidx/media/issues/1150)) and H.262 HLS
        streams ([#1126](https://github.com/androidx/media/issues/1126)).
*   Audio:
    *   Allow renderer recovery by disabling offload if audio track fails to
        initialize in offload mode.
    *   For offloaded playback, use the `AudioTrack.StreamEventCallback` method
        `onPresentationEnded` to identify when all pending data has been played.
*   Video:
    *   Add workaround for a device issue on Galaxy Tab S7 FE, Chromecast with
        Google TV, and Lenovo M10 FHD Plus that causes 60fps H265 streams to be
        marked as unsupported
    *   Add workaround that ensures the first frame is always rendered while
        tunneling even if the device does not do this automatically as required
        by the API ([#1169](https://github.com/androidx/media/issues/1169)).
        ([#966](https://github.com/androidx/media/issues/966)).
    *   Fix issue where HDR color info handling causes codec misbehavior and
        prevents adaptive format switches for SDR video tracks
        ([#1158](https://github.com/androidx/media/issues/1158)).
*   Text:
    *   WebVTT: Prevent directly consecutive cues from creating spurious
        additional `CuesWithTiming` instances from `WebvttParser.parse`
        ([#1177](https://github.com/androidx/media/issues/1177)).
*   DRM:
    *   Work around a `NoSuchMethodError` which can be thrown by the `MediaDrm`
        framework instead of `ResourceBusyException` or
        `NotProvisionedException` on some Android 14 devices
        ([#1145](https://github.com/androidx/media/issues/1145)).
*   Effect:
    *   Improved PQ to SDR tone-mapping by converting color spaces.
*   Session:
    *   Fix issue where the current position jumps back when the controller
        replaces the current item
        ([#951](https://github.com/androidx/media/issues/951)).
    *   Fix issue where `MediaMetadata` with just non-null `extras` is not
        transmitted between media controllers and sessions
        ([#1176](https://github.com/androidx/media/issues/1176)).
*   UI:
    *   Fallback to include audio track language name if `Locale` cannot
        identify a display name
        ([#988](https://github.com/androidx/media/issues/988)).
*   DASH extension:
    *   Populate all `Label` elements from the manifest into `Format.labels`
        ([#1054](https://github.com/androidx/media/pull/1054)).
*   RTSP extension:
    *   Skip empty session information values (i-tags) in SDP parsing
        ([#1087](https://github.com/androidx/media/issues/1087)).
*   Decoder extensions (FFmpeg, VP9, AV1, MIDI, etc.):
    *   Disable the MIDI extension as a local dependency by default because it
        requires an additional Maven repository to be configured. Users who need
        this module from a local dependency
        [can re-enable it](https://github.com/androidx/media/blob/main/README.md#midi-module).

### 1.3.0 (2024-03-06)

This release includes the following changes since the
[1.2.1 release](#121-2024-01-09):

*   Common Library:
    *   Implement support for `android.resource://package/[type/]name` raw
        resource URIs where `package` is different to the package of the current
        application. This has always been documented to work, but wasn't
        correctly implemented until now.
    *   Normalize MIME types set by app code or read from media to be fully
        lower-case.
    *   Define ads with a full `MediaItem` instead of a single `Uri` in
        `AdPlaybackState`.
    *   Increase `minSdk` to 19 (Android KitKat). This is
        [aligned with all other AndroidX libraries](https://android-developers.googleblog.com/2023/10/androidx-minsdkversion-19.html),
        and is required for us to upgrade to the latest versions of our AndroidX
        dependencies.
    *   Populate both `artworkUri` and `artworkData` in
        `MediaMetadata.Builder.populate(MediaMetadata)` when at least one of
        them is non-null ([#964](https://github.com/androidx/media/issues/964)).
*   ExoPlayer:
    *   Add `PreloadMediaSource` and `PreloadMediaPeriod` that allows apps to
        preload a content media source at a specific start position before
        playback. `PreloadMediaSource` takes care of preparing the content media
        source to receive the `Timeline`, preparing and caching the period at
        the given start position, selecting tracks and loading media data for
        the period. Apps control the preload progress by implementing
        `PreloadMediaSource.PreloadControl` and set the preloaded source to the
        player for playback.
    *   Add `ExoPlayer.setImageOutput` that allows apps to set
        `ImageRenderer.ImageOutput`.
    *   `DefaultRenderersFactory` now provides an `ImageRenderer` to the player
        by default with null `ImageOutput` and `ImageDecoder.Factory.DEFAULT`.
    *   Emit `Player.Listener.onPositionDiscontinuity` event when silence is
        skipped ([#765](https://github.com/androidx/media/issues/765)).
    *   Add experimental support for parsing subtitles during extraction. You
        can enable this using
        `MediaSource.Factory.experimentalParseSubtitlesDuringExtraction()`.
    *   Support adaptive media sources with `PreloadMediaSource`.
    *   Implement `HttpEngineDataSource`, an `HttpDataSource` using the
        [HttpEngine](https://developer.android.com/reference/android/net/http/HttpEngine)
        API.
    *   Prevent subclassing `CompositeSequenceableLoader`. This component was
        [previously made extensible](https://github.com/androidx/media/commit/0de57cbfae7165dd3bb829e323d089cd312b4b1b)
        but was never subclassed within the library. Customizations can be done
        by wrapping an instance using the
        [decorator pattern](https://en.wikipedia.org/wiki/Decorator_pattern) and
        implementing a custom `CompositeSequenceableLoaderFactory`.
    *   Fix issue where repeating the same time causes metadata from this item
        to be cleared ([#1007](https://github.com/androidx/media/issues/1007)).
    *   Rename `experimentalSetSubtitleParserFactory` methods on
        `BundledChunkExtractor.Factory` and `DefaultHlsExtractorFactory` to
        `setSubtitleParserFactory` and disallow passing `null`. Use the new
        `experimentalParseSubtitlesDuringExtraction(boolean)` methods to control
        parsing behaviour.
    *   Add support for customising the `SubtitleParser.Factory` used during
        extraction. This can be achieved with
        `MediaSource.Factory.setSubtitleParserFactory()`.
    *   Add source prefix to all `Format.id` fields generated from
        `MergingMediaSource`. This helps to identify which source produced a
        `Format` ([#883](https://github.com/androidx/media/issues/883)).
    *   Fix the regex used for validating custom Common Media Client Data (CMCD)
        key names by modifying it to only check for hyphen
        ([#1028](https://github.com/androidx/media/issues/1028)).
    *   Stop double-encoding CMCD query parameters
        ([#1075](https://github.com/androidx/media/issues/1075)).
*   Transformer:
    *   Add support for flattening H.265/HEVC SEF slow motion videos.
    *   Increase transmuxing speed, especially for 'remove video' edits.
    *   Add API to ensure that the output file starts on a video frame. This can
        make the output of trimming operations more compatible with player
        implementations that don't show the first video frame until its
        presentation timestamp
        ([#829](https://github.com/androidx/media/issues/829)).
    *   Add support for optimizing single asset mp4 trim operations.
    *   Add support to ensure a video frame has the first timestamp in the
        output file. Fixes output files beginning with black frame on iOS based
        players ([#829](https://github.com/androidx/media/issues/829)).
*   Track Selection:
    *   Add `DefaultTrackSelector.selectImageTrack` to enable image track
        selection.
    *   Add `TrackSelectionParameters.isPrioritizeImageOverVideoEnabled` to
        determine whether to select an image track if both an image track and a
        video track are available. The default value is `false` which means
        selecting a video track is prioritized.
*   Extractors:
    *   Add additional AV1C parsing to MP4 extractor to retrieve
        `ColorInfo.colorSpace`, `ColorInfo.colorTransfer`, and
        `ColorInfo.colorRange` values
        ([#692](https://github.com/androidx/media/pull/692)).
    *   MP3: Use constant bitrate (CBR) seeking for files with an `Info` header
        (the CBR equivalent of the `Xing` header). Previously we used the seek
        table from the `Info` header, but this results in less precise seeking
        than if we ignore it and assume the file is CBR.
    *   MPEG2-TS: Add DTS, DTS-LBR and DTS:X Profile2 support
        ([#275](https://github.com/androidx/media/pull/275)).
    *   Extract audio types from TS descriptors and map them to role flags,
        allowing users to make better-informed audio track selections
        ([#973](https://github.com/androidx/media/pull/973)).
*   Audio:
    *   Improve silence skipping algorithm with smooth volume ramp; retained
        minimal silence and more natural silence durations
        ([#7423](https://github.com/google/ExoPlayer/issues/7423)).
    *   Report the skipped silence more deterministically
        ([#1035](https://github.com/androidx/media/issues/1035)).
*   Video:
    *   Change the `MediaCodecVideoRenderer` constructor that takes a
        `VideoFrameProcessor.Factory` argument and replace it with a constructor
        that takes a `VideoSinkProvider` argument. Apps that want to inject a
        custom `VideoFrameProcessor.Factory` can instantiate a
        `CompositingVideoSinkProvider` that uses the custom
        `VideoFrameProcessor.Factory` and pass the video sink provider to
        `MediaCodecVideoRenderer`.
*   Text:
    *   Fix serialization of bitmap cues to resolve `Tried to marshall a Parcel
        that contained Binder objects` error when using
        `DefaultExtractorsFactory.setTextTrackTranscodingEnabled`
        ([#836](https://github.com/androidx/media/issues/836)).
    *   CEA-708: Ignore `rowLock` value. The CEA-708-E S-2023 spec states that
        `rowLock` and `columnLock` should both be assumed to be true, regardless
        of the values present in the stream (`columnLock` support is not
        implemented, so it's effectively assumed to always be false).
*   Image:
    *   Add support for DASH thumbnails. Grid images are cropped and individual
        thumbnails are provided to `ImageOutput` close to their presentation
        times.
*   DRM:
    *   Play 'clear lead' unencrypted samples in DRM content immediately by
        default, even if the keys for the later encrypted samples aren't ready
        yet. This may lead to mid-playback stalls if the keys still aren't ready
        when the playback position reaches the encrypted samples (but previously
        playback wouldn't have started at all by this point). This behavior can
        be disabled with
        [`MediaItem.DrmConfiguration.Builder.setPlayClearContentWithoutKey`](https://developer.android.com/reference/androidx/media3/common/MediaItem.DrmConfiguration.Builder#setPlayClearContentWithoutKey\(boolean\))
        or
        [`DefaultDrmSessionManager.Builder.setPlayClearSamplesWithoutKeys`](https://developer.android.com/reference/androidx/media3/exoplayer/drm/DefaultDrmSessionManager.Builder#setPlayClearSamplesWithoutKeys\(boolean\)).
*   IMA extension:
    *   Fix issue where DASH and HLS ads without the appropriate file extension
        can't be played.
*   Session:
    *   Disable double-click detection for TV apps
        ([#962](https://github.com/androidx/media/issues/962)).
    *   Fix issue where `MediaItem.RequestMetadata` with just non-null extras is
        not transmitted between media controllers and sessions.
    *   Add constructor to `MediaLibrarySession.Builder` that only takes a
        `Context` instead of a `MediaLibraryService`.
*   HLS extension:
    *   Reduce `HlsMediaPeriod` to package-private visibility. This type
        shouldn't be directly depended on from outside the HLS package.
    *   Resolve seeks to beginning of a segment more efficiently
        ([#1031](https://github.com/androidx/media/pull/1031)).
*   Decoder extensions (FFmpeg, VP9, AV1, MIDI, etc.):
    *   MIDI decoder: Ignore SysEx event messages
        ([#710](https://github.com/androidx/media/pull/710)).
*   Test Utilities:
    *   Don't pause playback in `TestPlayerRunHelper.playUntilPosition`. The
        test keeps the playback in a playing state, but suspends progress until
        the test is able to add assertions and further actions.
*   Demo app:
    *   Add a shortform demo module to demo the usage of `PreloadMediaSource`
        with the short-form content use case.

### 1.3.0-rc01 (2024-02-22)

Use the 1.3.0 [stable version](#130-2024-03-06).

### 1.3.0-beta01 (2024-02-07)

Use the 1.3.0 [stable version](#130-2024-03-06).

### 1.3.0-alpha01 (2024-01-15)

Use the 1.3.0 [stable version](#130-2024-03-06).

## 1.2

### 1.2.1 (2024-01-09)

This release includes the following changes since the
[1.2.0 release](#120-2023-11-15):

*   ExoPlayer:
    *   Fix issue where manual seeks outside of the
        `LiveConfiguration.min/maxOffset` range keep adjusting the offset back
        to `min/maxOffset`.
    *   Fix issue that OPUS and VORBIS channel layouts are wrong for 3, 5, 6, 7
        and 8 channels
        ([#8396](https://github.com/google/ExoPlayer/issues/8396)).
    *   Fix issue where track selections after seek to zero in a live stream
        incorrectly let the stream start at its default position
        ([#9347](https://github.com/google/ExoPlayer/issues/9347)).
    *   Fix the issue where new instances of `CmcdData.Factory` were receiving
        negative values for `bufferedDurationUs` from chunk sources, resulting
        in an `IllegalArgumentException`
        ([#888](https://github.com/androidx/media/issues/888)).
*   Transformer:
    *   Work around an issue where the encoder would throw at configuration time
        due to setting a high operating rate.
*   Extractors:
    *   Mark secondary (unplayable) HEVC tracks in JPEG motion photos as
        `ROLE_FLAG_ALTERNATE` to prevent them being automatically selected for
        playback because of their higher resolution.
    *   Fix wrong keyframe detection for TS H264 streams
        ([#864](https://github.com/androidx/media/pull/864)).
    *   Fix duration estimation of TS streams that are longer than 47721 seconds
        ([#855](https://github.com/androidx/media/issues/855)).
*   Audio:
    *   Fix handling of EOS for `SilenceSkippingAudioProcessor` when called
        multiple times ([#712](https://github.com/androidx/media/issues/712)).
*   Video:
    *   Add workaround for a device issue on Galaxy Tab S7 FE, Chromecast with
        Google TV, and Lenovo M10 FHD Plus that causes 60fps AVC streams to be
        marked as unsupported
        ([#693](https://github.com/androidx/media/issues/693)).
*   Metadata:
    *   Fix bug where `MediaMetadata` was only populated from Vorbis comments
        with upper-case keys
        ([#876](https://github.com/androidx/media/issues/876)).
    *   Catch `OutOfMemoryError` when parsing very large ID3 frames, meaning
        playback can continue without the tag info instead of playback failing
        completely.
*   DRM:
    *   Extend workaround for spurious ClearKey `https://default.url` license
        URL to API 33+ (previously the workaround only applied on API 33
        exactly) ([#837](https://github.com/androidx/media/pull/837)).
    *   Fix `ERROR_DRM_SESSION_NOT_OPENED` when switching from encrypted to
        clear content without a surface attached to the player. The error was
        due to incorrectly using a secure decoder to play the clear content.
*   Session:
    *   Put the custom keys and values in `MediaMetadataCompat` to
        `MediaMetadata.extras` and `MediaMetadata.extras` to
        `MediaMetadataCompat`
        ([#756](https://github.com/androidx/media/issues/756),
        [#802](https://github.com/androidx/media/issues/802)).
    *   Fix broadcasting `notifyChildrenChanged` for legacy controllers
        ([#644](https://github.com/androidx/media/issues/644)).
    *   Fix a bug where setting a negative time for a disabled `setWhen` timer
        of the notification caused a crash on some devices
        ([#903](https://github.com/androidx/media/issues/903)).
    *   Fix `IllegalStateException` when the media notification controller
        hasn't completed connecting when the first notification update is
        requested ([#917](https://github.com/androidx/media/issues/917)).
*   UI:
    *   Fix issue where forward and rewind buttons are not visible when used
        with Material Design in a BottomSheetDialogFragment
        ([#511](https://github.com/androidx/media/issues/511)).
    *   Fix issue where the numbers in the fast forward button of the
        `PlayerControlView` were misaligned
        ([#547](https://github.com/androidx/media/issues/547)).
*   DASH extension:
    *   Parse "f800" as channel count of 5 for Dolby in DASH manifest
        ([#688](https://github.com/androidx/media/issues/688)).
*   Decoder extensions (FFmpeg, VP9, AV1, MIDI, etc.):
    *   MIDI: Fix issue where seeking forward skips the Program Change events
        ([#704](https://github.com/androidx/media/issues/704)).
    *   Migrate to FFmpeg 6.0 and update supported NDK to `r26b`
        ([#707](https://github.com/androidx/media/pull/707),
        [#867](https://github.com/androidx/media/pull/867)).
*   Cast extension:
    *   Sanitize creation of a `Timeline` to not crash the app when loading
        media fails on the cast device
        ([#708](https://github.com/androidx/media/issues/708)).

### 1.2.0 (2023-11-15)

This release includes the following changes since the
[1.1.1 release](#111-2023-08-14):

*   Common Library:
    *   Add a `@Nullable Throwable` parameter to the methods in the `Log.Logger`
        interface. The `message` parameter to these methods no longer contains
        any information about the `Throwable` passed to the `Log.{d,i,w,e}()`
        methods, so implementations will need to manually append this
        information if desired (possibly using
        `Logger.appendThrowableString(String, Throwable)`).
    *   Fix Kotlin compatibility issue where nullable generic type parameters
        and nullable array element types are not detected as nullable. Examples
        are `TrackSelectorResult` and `SimpleDecoder` method parameters
        ([#6792](https://github.com/google/ExoPlayer/issues/6792)).
    *   Change default UI and notification behavior in
        `Util.shouldShowPlayButton` to show a "play" button while playback is
        temporarily suppressed (e.g. due to transient audio focus loss). The
        legacy behavior can be maintained by using
        `PlayerView.setShowPlayButtonIfPlaybackIsSuppressed(false)` or
        `MediaSession.Builder.setShowPlayButtonIfPlaybackIsSuppressed(false)`
        ([#11213](https://github.com/google/ExoPlayer/issues/11213)).
    *   Upgrade `androidx.annotation:annotation-experimental` to `1.3.1` to fix
        https://issuetracker.google.com/251172715.
    *   Move `ExoPlayer.setAudioAttributes` to the `Player` interface.
*   ExoPlayer:
    *   Fix seeking issues in AC4 streams caused by not identifying decode-only
        samples correctly
        ([#11000](https://github.com/google/ExoPlayer/issues/11000)).
    *   Add suppression of playback on unsuitable audio output devices (e.g. the
        built-in speaker on Wear OS devices) when this feature is enabled via
        `ExoPlayer.Builder.setSuppressPlaybackOnUnsuitableOutput`. The playback
        suppression reason will be updated as
        `Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT` if playback
        is attempted when no suitable audio outputs are available, or if all
        suitable outputs are disconnected during playback. The suppression
        reason will be removed when a suitable output is connected.
    *   Add `MediaSource.canUpdateMediaItem` and `MediaSource.updateMediaItem`
        to accept `MediaItem` updates after creation via
        `Player.replaceMediaItem(s)`.
    *   Allow `MediaItem` updates for all `MediaSource` classes provided by the
        library via `Player.replaceMediaItem(s)`
        ([#33](https://github.com/androidx/media/issues/33),
        [#9978](https://github.com/google/ExoPlayer/issues/9978)).
    *   Rename `MimeTypes.TEXT_EXOPLAYER_CUES` to
        `MimeTypes.APPLICATION_MEDIA3_CUES`.
    *   Add `PngExtractor` that sends and reads a whole PNG file into the
        `TrackOutput` as one sample.
    *   Enhance `SequenceableLoader.continueLoading(long)` method in the
        `SequenceableLoader` interface to
        `SequenceableLoader.continueLoading(LoadingInfo loadingInfo)`.
        `LoadingInfo` contains additional parameters, including `playbackSpeed`
        and `lastRebufferRealtimeMs` in addition to the existing
        `playbackPositionUs`.
    *   Enhance `ChunkSource.getNextChunk(long, long, List, ChunkHolder)` method
        in the `ChunkSource` interface to `ChunkSource.getNextChunk(LoadingInfo,
        long, List, ChunkHolder)`.
    *   Add additional fields to Common Media Client Data (CMCD) logging: buffer
        starvation (`bs`), deadline (`dl`), playback rate (`pr`) and startup
        (`su`) ([#8699](https://github.com/google/ExoPlayer/issues/8699)).
    *   Add luma and chroma bitdepth to `ColorInfo`
        ([#491](https://github.com/androidx/media/pull/491)).
    *   Add additional fields to Common Media Client Data (CMCD) logging: next
        object request (`nor`) and next range request (`nrr`)
        ([#8699](https://github.com/google/ExoPlayer/issues/8699)).
    *   Add functionality to transmit Common Media Client Data (CMCD) data using
        query parameters ([#553](https://github.com/androidx/media/issues/553)).
    *   Fix `ConcurrentModificationException` in `ExperimentalBandwidthMeter`
        ([#612](https://github.com/androidx/media/issues/612)).
    *   Add `MediaPeriodId` parameter to
        `CompositeMediaSource.getMediaTimeForChildMediaTime`.
    *   Support `ClippingMediaSource` (and other sources with period/window time
        offsets) in `ConcatenatingMediaSource2`
        ([#11226](https://github.com/google/ExoPlayer/issues/11226)).
    *   Change `BaseRenderer.onStreamChanged()` to also receive a
        `MediaPeriodId` argument.
*   Transformer:
    *   Parse EXIF rotation data for image inputs.
    *   Remove `TransformationRequest.HdrMode` annotation type and its
        associated constants. Use `Composition.HdrMode` and its associated
        constants instead.
    *   Simplify the `OverlaySettings` to fix rotation issues.
    *   Changed `frameRate` and `durationUs` parameters of
        `SampleConsumer.queueInputBitmap` to `TimestampIterator`.
*   Track Selection:
    *   Add `DefaultTrackSelector.Parameters.allowAudioNonSeamlessAdaptiveness`
        to explicitly allow or disallow non-seamless adaptation. The default
        stays at its current behavior of `true`.
*   Extractors:
    *   MPEG-TS: Ensure the last frame is rendered by passing the last access
        unit of a stream to the sample queue
        ([#7909](https://github.com/google/ExoPlayer/issues/7909)).
    *   Fix typo when determining `rotationDegrees`. Changed
        `projectionPosePitch` to `projectionPoseRoll`
        ([#461](https://github.com/androidx/media/pull/461)).
    *   Remove the assumption that `Extractor` instances can be directly
        inspected with `instanceof`. If you want runtime access to the
        implementation details of an `Extractor` you must first call
        `Extractor.getUnderlyingInstance`.
    *   Add `BmpExtractor`.
    *   Add `WebpExtractor`.
    *   Add `HeifExtractor`.
    *   Add
        [QuickTime classic](https://developer.apple.com/standards/qtff-2001.pdf)
        support to `Mp4Extractor`.
*   Audio:
    *   Add support for 24/32-bit big-endian PCM in MP4 and Matroska, and parse
        PCM encoding for `lpcm` in MP4.
    *   Add support for extracting Vorbis audio in MP4.
    *   Add `AudioSink.getFormatOffloadSupport(Format)` that retrieves level of
        offload support the sink can provide for the format through a
        `DefaultAudioOffloadSupportProvider`. It returns the new
        `AudioOffloadSupport` that contains `isFormatSupported`,
        `isGaplessSupported`, and `isSpeedChangeSupported`.
    *   Add `AudioSink.setOffloadMode()` through which the offload configuration
        on the audio sink is configured. Default is
        `AudioSink.OFFLOAD_MODE_DISABLED`.
    *   Offload can be enabled through `setAudioOffloadPreference` in
        `TrackSelectionParameters`. If the set preference is to enable, the
        device supports offload for the format, and the track selection is a
        single audio track, then audio offload will be enabled.
    *   If `audioOffloadModePreference` is set to
        `AUDIO_OFFLOAD_MODE_PREFERENCE_REQUIRED`, then the
        `DefaultTrackSelector` will only select an audio track and only if that
        track's format is supported in offload. If no audio track is supported
        in offload, then no track will be selected.
    *   Disabling gapless support for offload when pre-API level 33 due to
        playback position issue after track transition.
    *   Remove parameter `enableOffload` from
        `DefaultRenderersFactory.buildAudioSink` method signature.
    *   Remove method `DefaultAudioSink.Builder.setOffloadMode`.
    *   Remove intdef value
        `DefaultAudioSink.OffloadMode.OFFLOAD_MODE_ENABLED_GAPLESS_DISABLED`.
    *   Add support for Opus gapless metadata during offload playback.
    *   Allow renderer recovery by disabling offload if failed at first write
        ([#627](https://github.com/androidx/media/issues/627)).
    *   Enable Offload Scheduling by default for audio-only offloaded playback.
    *   Delete `ExoPlayer.experimentalSetOffloadSchedulingEnabled` and
        `AudioOffloadListener.onExperimentalOffloadSchedulingEnabledChanged`.
    *   Renamed `onExperimentalSleepingForOffloadChanged` as
        `onSleepingForOffloadChanged` and `onExperimentalOffloadedPlayback` as
        `onOffloadedPlayback`.
    *   Move audio offload mode related `TrackSelectionParameters` interfaces
        and definitions to an inner `AudioOffloadPreferences` class.
    *   Add `onAudioTrackInitialized` and `onAudioTrackReleased` callbacks to
        `AnalyticsListener`, `AudioRendererEventListener` and
        `AudioSink.Listener`.
    *   Fix DTS Express audio buffer underflow issue
        ([#650](https://github.com/androidx/media/pull/650)).
    *   Fix bug where the capabilities check for E-AC3-JOC throws an
        `IllegalArgumentException`
        ([#677](https://github.com/androidx/media/issues/677)).
*   Video:
    *   Allow `MediaCodecVideoRenderer` to use a custom
        `VideoFrameProcessor.Factory`.
    *   Fix bug where the first frame couldn't be rendered if the audio stream
        starts with negative timestamps
        ([#291](https://github.com/androidx/media/issues/291)).
*   Text:
    *   Remove `ExoplayerCuesDecoder`. Text tracks with `sampleMimeType =
        application/x-media3-cues` are now directly handled by `TextRenderer`
        without needing a `SubtitleDecoder` instance.
*   Metadata:
    *   `MetadataDecoder.decode` will no longer be called for "decode-only"
        samples as the implementation must return null anyway.
*   Effect:
    *   Add `VideoFrameProcessor.queueInputBitmap(Bitmap, Iterator<Long>)`
        queuing bitmap input by timestamp.
    *   Change `VideoFrameProcessor.registerInputStream()` to be non-blocking.
        Apps must implement
        `VideoFrameProcessor.Listener#onInputStreamRegistered()`.
    *   Changed `frameRate` and `durationUs` parameters of
        `VideoFrameProcessor.queueInputBitmap` to `TimestampIterator`.
*   IMA extension:
    *   Fix bug where a multi-period DASH live stream that is not the first item
        in a playlist can throw an exception
        ([#571](https://github.com/androidx/media/issues/571)).
    *   Release StreamManager before calling `AdsLoader.destroy()`
    *   Bump IMA SDK version to 3.31.0.
*   Session:
    *   Set the notifications foreground service behavior to
        `FOREGROUND_SERVICE_IMMEDIATE` in `DefaultMediaNotificationProvider`
        ([#167](https://github.com/androidx/media/issues/167)).
    *   Use only
        `android.media.session.MediaSession.setMediaButtonBroadcastReceiver()`
        above API 31 to avoid problems with deprecated API on Samsung devices
        ([#167](https://github.com/androidx/media/issues/167)).
    *   Use the media notification controller as proxy to set available commands
        and custom layout used to populate the notification and the platform
        session.
    *   Convert media button events that are received by
        `MediaSessionService.onStartCommand()` within Media3 instead of routing
        them to the platform session and back to Media3. With this, the caller
        controller is always the media notification controller and apps can
        easily recognize calls coming from the notification in the same way on
        all supported API levels.
    *   Fix bug where `MediaController.getCurrentPosition()` is not advancing
        when connected to a legacy `MediaSessionCompat`.
    *   Add `MediaLibrarySession.getSubscribedControllers(mediaId)` for
        convenience.
    *   Override `MediaLibrarySession.Callback.onSubscribe()` to assert the
        availability of the parent ID for which the controller subscribes. If
        successful, the subscription is accepted and `notifyChildrenChanged()`
        is called immediately to inform the browser
        ([#561](https://github.com/androidx/media/issues/561)).
    *   Add session demo module for Automotive OS and enable session demo for
        Android Auto.
    *   Do not set the queue of the framework session when
        `COMMAND_GET_TIMELINE` is not available for the media notification
        controller. With Android Auto as the client controller reading from the
        framework session, this has the effect that the `queue` button in the UI
        of Android Auto is not displayed
        ([#339](https://github.com/androidx/media/issues/339)).
    *   Use `DataSourceBitmapLoader` by default instead of `SimpleBitmapLoader`
        ([#271](https://github.com/androidx/media/issues/271),
        [#327](https://github.com/androidx/media/issues/327)).
    *   Add `MediaSession.Callback.onMediaButtonEvent(Intent)` that allows apps
        to override the default media button event handling.
*   UI:
    *   Add a `Player.Listener` implementation for Wear OS devices that handles
        playback suppression due to
        `Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT` by
        launching a system dialog to allow a user to connect a suitable audio
        output (e.g. bluetooth headphones). The listener will auto-resume
        playback if a suitable device is connected within a configurable timeout
        (default is 5 minutes).
*   Downloads:
    *   Declare "data sync" foreground service type for `DownloadService` for
        Android 14 compatibility. When using this service, the app also needs to
        add `dataSync` as `foregroundServiceType` in the manifest and add the
        `FOREGROUND_SERVICE_DATA_SYNC` permission
        ([#11239](https://github.com/google/ExoPlayer/issues/11239)).
*   HLS extension:
    *   Refresh the HLS live playlist with an interval calculated from the last
        load start time rather than the last load completed time
        ([#663](https://github.com/androidx/media/issues/663)).
*   DASH extension:
    *   Allow multiple of the same DASH identifier in segment template url.
    *   Add experimental support for parsing subtitles during extraction. This
        has better support for merging overlapping subtitles, including
        resolving flickering when transitioning between subtitle segments. You
        can enable this using
        `DashMediaSource.Factory.experimentalParseSubtitlesDuringExtraction()`
        ([#288](https://github.com/androidx/media/issues/288)).
*   RTSP extension:
    *   Fix a race condition that could lead to `IndexOutOfBoundsException` when
        falling back to TCP, or playback hanging in some situations.
    *   Check state in RTSP setup when returning loading state of
        `RtspMediaPeriod`
        ([#577](https://github.com/androidx/media/issues/577)).
    *   Ignore custom Rtsp request methods in Options response public header
        ([#613](https://github.com/androidx/media/issues/613)).
    *   Use RTSP Setup Response timeout value in time interval of sending
        keep-alive RTSP Options requests
        ([#662](https://github.com/androidx/media/issues/662)).
*   Decoder extensions (FFmpeg, VP9, AV1, MIDI, etc.):
    *   Release the MIDI decoder module, which provides support for playback of
        standard MIDI files using the Jsyn library to synthesize audio.
    *   Add `DecoderOutputBuffer.shouldBeSkipped` to directly mark output
        buffers that don't need to be presented. This is preferred over
        `C.BUFFER_FLAG_DECODE_ONLY` that will be deprecated.
    *   Add `Decoder.setOutputStartTimeUs` and
        `SimpleDecoder.isAtLeastOutputStartTimeUs` to allow decoders to drop
        decode-only samples before the start time. This should be preferred to
        `Buffer.isDecodeOnly` that will be deprecated.
    *   Fix bug publishing MIDI decoder artifact to Maven repository. The
        artifact is renamed to `media3-exoplayer-midi`
        ([#734](https://github.com/androidx/media/issues/734)).
*   Leanback extension:
    *   Fix bug where disabling a surface can cause an `ArithmeticException` in
        Leanback code ([#617](https://github.com/androidx/media/issues/617)).
*   Test Utilities:
    *   Make `TestExoPlayerBuilder` and `FakeClock` compatible with Espresso UI
        tests and Compose UI tests. This fixes a bug where playback advances
        non-deterministically during Espresso or Compose view interactions.
*   Remove deprecated symbols:
    *   Remove
        `TransformationRequest.Builder.setEnableRequestSdrToneMapping(boolean)`
        and
        `TransformationRequest.Builder.experimental_setEnableHdrEditing(boolean)`.
        Use `Composition.Builder.setHdrMode(int)` and pass the `Composition` to
        `Transformer.start(Composition, String)` instead.
    *   Remove deprecated `DownloadNotificationHelper.buildProgressNotification`
        method, use a non deprecated method that takes a `notMetRequirements`
        parameter instead.

### 1.2.0-rc01 (2023-11-01)

Use the 1.2.0 [stable version](#120-2023-11-15).

### 1.2.0-beta01 (2023-10-18)

Use the 1.2.0 [stable version](#120-2023-11-15).

### 1.2.0-alpha02 (2023-09-29)

Use the 1.2.0 [stable version](#120-2023-11-15).

### 1.2.0-alpha01 (2023-08-17)

Use the 1.2.0 [stable version](#120-2023-11-15).

## 1.1

### 1.1.1 (2023-08-14)

This release corresponds to the
[ExoPlayer 2.19.1 release](https://github.com/google/ExoPlayer/releases/tag/r2.19.1).

This release includes the following changes since the
[1.1.0 release](#110-2023-07-05):

*   Common Library:
    *   Remove accidentally added `multidex` dependency from all modules
        ([#499](https://github.com/androidx/media/issues/499)).
*   ExoPlayer:
    *   Fix issue in `PlaybackStatsListener` where spurious `PlaybackStats` are
        created after the playlist is cleared.
    *   Add additional fields to Common Media Client Data (CMCD) logging:
        streaming format (sf), stream type (st), version (v), top birate (tb),
        object duration (d), measured throughput (mtp) and object type (ot)
        ([#8699](https://github.com/google/ExoPlayer/issues/8699)).
*   Audio:
    *   Fix a bug where `Player.getState()` never transitioned to `STATE_ENDED`
        when playing very short files
        ([#538](https://github.com/androidx/media/issues/538)).
*   Audio Offload:
    *   Prepend Ogg ID Header and Comment Header Pages to bitstream for
        offloaded Opus playback in accordance with RFC 7845.
*   Video:
    *   H.265/HEVC: Fix parsing SPS short and long term reference picture info.
*   Text:
    *   CEA-608: Change cue truncation logic to only consider visible text.
        Previously indent and tab offset were included when limiting the cue
        length to 32 characters (which was technically correct by the spec)
        ([#11019](https://github.com/google/ExoPlayer/issues/11019)).
*   IMA extension:
    *   Bump IMA SDK version to 3.30.3.
*   Session:
    *   Add custom layout to the state of the controller and provide a getter to
        access it. When the custom layout changes,
        `MediaController.Listener.onCustomLayoutChanged` is called. Apps that
        want to send different custom layouts to different Media3 controller can
        do this in `MediaSession.Callback.onConnect` by using an
        `AcceptedResultBuilder` to make sure the custom layout is available to
        the controller when connection completes.
    *   Fix cases where `MediaLibraryServiceLegacyStub` sent an error to a
        `Result` that didn't support this which produced an
        `UnsupportedOperationException`
        ([#78](https://github.com/androidx/media/issues/78)).
    *   Fix the way `PlayerWrapper` creates a `VolumeProviderCompat` by
        determining `volumeControlType` through both legacy commands
        (`COMMAND_ADJUST_DEVICE_VOLUME` and `COMMAND_SET_DEVICE_VOLUME`) and new
        commands (`COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS` and
        `COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS`)
        ([#554](https://github.com/androidx/media/issues/554)).

### 1.1.0 (2023-07-05)

This release corresponds to the
[ExoPlayer 2.19.0 release](https://github.com/google/ExoPlayer/releases/tag/r2.19.0).

This release contains the following changes since the
[1.0.2 release](#102-2023-05-18):

*   Common Library:
    *   Add suppression reason for unsuitable audio route and play when ready
        change reason for suppressed too long.
        ([#15](https://github.com/androidx/media/issues/15)).
    *   Add commands to Player:
        *   `COMMAND_GET_METADATA`
        *   `COMMAND_SET_PLAYLIST_METADATA`
        *   `COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS`
        *   `COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS`
    *   Add overloaded methods to Player which allow users to specify volume
        flags:
        *   `void setDeviceVolume(int, int)`
        *   `void increaseDeviceVolume(int)`
        *   `void decreaseDeviceVolume(int)`
        *   `void setDeviceMuted(boolean, int)`
    *   Add `Builder` for `DeviceInfo` and deprecate existing constructor.
    *   Add `DeviceInfo.routingControllerId` to specify the routing controller
        ID for remote playbacks.
    *   Add `Player.replaceMediaItem(s)` as a shortcut to adding and removing
        items at the same position
        ([#8046](https://github.com/google/ExoPlayer/issues/8046)).
*   ExoPlayer:
    *   Allow ExoPlayer to have control of device volume methods only if
        explicitly opted in. Use
        `ExoPlayer.Builder.setDeviceVolumeControlEnabled` to have access to:
        *   `getDeviceVolume()`
        *   `isDeviceMuted()`
        *   `setDeviceVolume(int)` and `setDeviceVolume(int, int)`
        *   `increaseDeviceVolume(int)` and `increaseDeviceVolume(int, int)`
        *   `decreaseDeviceVolume(int)` and `decreaseDeviceVolume(int, int)`
    *   Add `FilteringMediaSource` that allows to filter available track types
        from a `MediaSource`.
    *   Add support for including Common Media Client Data (CMCD) in the
        outgoing requests of adaptive streaming formats DASH, HLS, and
        SmoothStreaming. The following fields, `br`, `bl`, `cid`, `rtp`, and
        `sid`, have been incorporated
        ([#8699](https://github.com/google/ExoPlayer/issues/8699)). API
        structure and API methods:
        *   CMCD logging is disabled by default, use
            `MediaSource.Factory.setCmcdConfigurationFactory(CmcdConfiguration.Factory
            cmcdConfigurationFactory)` to enable it.
        *   All keys are enabled by default, override
            `CmcdConfiguration.RequestConfig.isKeyAllowed(String key)` to filter
            out which keys are logged.
        *   Override `CmcdConfiguration.RequestConfig.getCustomData()` to enable
            custom key logging.
    *   Add additional action to manifest of main demo to make it easier to
        start the demo app with a custom `*.exolist.json` file
        ([#439](https://github.com/androidx/media/pull/439)).
    *   Add `ExoPlayer.setVideoEffects()` for using `Effect` during video
        playback.
    *   Update `SampleQueue` to store `sourceId` as a `long` rather than an
        `int`. This changes the signatures of public methods
        `SampleQueue.sourceId` and `SampleQueue.peekSourceId`.
    *   Add parameters to `LoadControl` methods `shouldStartPlayback` and
        `onTracksSelected` that allow associating these methods with the
        relevant `MediaPeriod`.
    *   Change signature of
        `ServerSideAdInsertionMediaSource.setAdPlaybackStates(Map<Object,
        AdPlaybackState>)` by adding a timeline parameter that contains the
        periods with the UIDs used as keys in the map. This is required to avoid
        concurrency issues with multi-period live streams.
    *   Deprecate `EventDispatcher.withParameters(int windowIndex, @Nullable
        MediaPeriodId mediaPeriodId, long mediaTimeOffsetMs)` and
        `BaseMediaSource.createEventDispatcher(..., long mediaTimeOffsetMs)`.
        The variant of the methods without the `mediaTimeOffsetUs` can be called
        instead. Note that even for the deprecated variants, the offset is not
        anymore added to `startTimeUs` and `endTimeUs` of the `MediaLoadData`
        objects that are dispatched by the dispatcher.
    *   Rename `ExoTrackSelection.blacklist` to `excludeTrack` and
        `isBlacklisted` to `isTrackExcluded`.
    *   Fix inconsistent behavior between `ExoPlayer.setMediaItem(s)` and
        `addMediaItem(s)` when called on an empty playlist.
*   Transformer:
    *   Remove `Transformer.Builder.setMediaSourceFactory(MediaSource.Factory)`.
        Use `ExoPlayerAssetLoader.Factory(MediaSource.Factory)` and
        `Transformer.Builder.setAssetLoaderFactory(AssetLoader.Factory)`
        instead.
    *   Remove `Transformer.startTransformation(MediaItem,
        ParcelFileDescriptor)`.
    *   Fix a bug where transformation could get stuck (leading to muxer
        timeout) if the end of the video stream was signaled at the moment when
        an input frame was pending processing.
    *   Query codecs via `MediaCodecList` instead of using
        `findDecoder/EncoderForFormat` utilities, to expand support.
    *   Remove B-frame configuration in `DefaultEncoderFactory` because it
        doesn't work on some devices.
*   Track selection:
    *   Add
        `DefaultTrackSelector.Parameters.allowInvalidateSelectionsForRendererCapabilitiesChange`
        which is disabled by default. When enabled, the `DefaultTrackSelector`
        will trigger a new track selection when the renderer capabilities
        changed.
*   Extractors:
    *   Ogg: Fix bug when seeking in files with a long duration
        ([#391](https://github.com/androidx/media/issues/391)).
    *   FMP4: Fix issue where `TimestampAdjuster` initializes a wrong timestamp
        offset with metadata sample time from emsg atom
        ([#356](https://github.com/androidx/media/issues/356)).
*   Audio:
    *   Fix bug where some playbacks fail when tunneling is enabled and
        `AudioProcessors` are active, e.g. for gapless trimming
        ([#10847](https://github.com/google/ExoPlayer/issues/10847)).
    *   Encapsulate Opus frames in Ogg packets in direct playbacks (offload).
    *   Extrapolate current position during sleep with offload scheduling.
    *   Add `Renderer.release()` and `AudioSink.release()` for releasing the
        resources at the end of player's lifecycle.
    *   Listen to audio capabilities changes in `DefaultAudioSink`. Add a
        required parameter `context` in the constructor of `DefaultAudioSink`,
        with which the `DefaultAudioSink` will register as the listener to the
        `AudioCapabilitiesReceiver` and update its `audioCapabilities` property
        when informed with a capabilities change.
    *   Propagate audio capabilities changes via a new event
        `onAudioCapabilitiesChanged` in `AudioSink.Listener` interface, and a
        new interface `RendererCapabilities.Listener` which triggers
        `onRendererCapabilitiesChanged` events.
    *   Add `ChannelMixingAudioProcessor` for applying scaling/mixing to audio
        channels.
    *   Add new int value `DISCARD_REASON_AUDIO_BYPASS_POSSIBLE` to
        `DecoderDiscardReasons` to discard audio decoder when bypass mode is
        possible after audio capabilities change.
    *   Add direct playback support for DTS Express and DTS:X
        ([#335](https://github.com/androidx/media/pull/335)).
*   Video:
    *   Make `MediaCodecVideoRenderer` report a `VideoSize` with a width and
        height of 0 when the renderer is disabled.
        `Player.Listener.onVideoSizeChanged` is called accordingly when
        `Player.getVideoSize()` changes. With this change, ExoPlayer's video
        size with `MediaCodecVideoRenderer` has a width and height of 0 when
        `Player.getCurrentTracks` does not support video, or the size of the
        supported video track is not yet determined.
*   DRM:
    *   Reduce the visibility of several internal-only methods on
        `DefaultDrmSession` that aren't expected to be called from outside the
        DRM package:
        *   `void onMediaDrmEvent(int)`
        *   `void provision()`
        *   `void onProvisionCompleted()`
        *   `onProvisionError(Exception, boolean)`
*   Muxer:
    *   Add a new muxer library which can be used to create an MP4 container
        file.
*   IMA extension:
    *   Enable multi-period live DASH streams for DAI. Please note that the
        current implementation does not yet support seeking in live streams
        ([#10912](https://github.com/google/ExoPlayer/issues/10912)).
    *   Fix a bug where a new ad group is inserted in live streams because the
        calculated content position in consecutive timelines varies slightly.
*   Session:
    *   Add helper method `MediaSession.getControllerForCurrentRequest` to
        obtain information about the controller that is currently calling
        a`Player` method.
    *   Add `androidx.media3.session.MediaButtonReceiver` to enable apps to
        implement playback resumption with media button events sent by, for
        example, a Bluetooth headset
        ([#167](https://github.com/androidx/media/issues/167)).
    *   Add default implementation to `MediaSession.Callback.onAddMediaItems` to
        allow requested `MediaItems` to be passed onto `Player` if they have
        `LocalConfiguration` (e.g. URI)
        ([#282](https://github.com/androidx/media/issues/282)).
    *   Add "seek to previous" and "seek to next" command buttons on compact
        media notification view by default for Android 12 and below
        ([#410](https://github.com/androidx/media/issues/410)).
*   UI:
    *   Add Util methods `shouldShowPlayButton` and
        `handlePlayPauseButtonAction` to write custom UI elements with a
        play/pause button.
*   RTSP extension:
    *   For MPEG4-LATM, use default profile-level-id value if absent in Describe
        Response SDP message
        ([#302](https://github.com/androidx/media/issues/302)).
    *   Use base Uri for relative path resolution from the RTSP session if
        present in DESCRIBE response header
        ([#11160](https://github.com/google/ExoPlayer/issues/11160)).
*   DASH extension:
    *   Remove the media time offset from `MediaLoadData.startTimeMs` and
        `MediaLoadData.endTimeMs` for multi period DASH streams.
    *   Fix a bug where re-preparing a multi-period live Dash media source
        produced a `IndexOutOfBoundsException`
        ([#10838](https://github.com/google/ExoPlayer/issues/10838)).
*   HLS extension:
    *   Add
        `HlsMediaSource.Factory.setTimestampAdjusterInitializationTimeoutMs(long)`
        to set a timeout for the loading thread to wait for the
        `TimestampAdjuster` to initialize. If the initialization doesn't
        complete before the timeout, a `PlaybackException` is thrown to avoid
        the playback endless stalling. The timeout is set to zero by default
        ([#323](https://github.com/androidx/media/issues//323)).
*   Test Utilities:
    *   Check for URI scheme case insensitivity in `DataSourceContractTest`.
*   Remove deprecated symbols:
    *   Remove `DefaultAudioSink` constructors, use `DefaultAudioSink.Builder`
        instead.
    *   Remove `HlsMasterPlaylist`, use `HlsMultivariantPlaylist` instead.
    *   Remove `Player.stop(boolean)`. Use `Player.stop()` and
        `Player.clearMediaItems()` (if `reset` is `true`) instead.
    *   Remove two deprecated `SimpleCache` constructors, use a non-deprecated
        constructor that takes a `DatabaseProvider` instead for better
        performance.
    *   Remove `DefaultBandwidthMeter` constructor, use
        `DefaultBandwidthMeter.Builder` instead.
    *   Remove `DefaultDrmSessionManager` constructors, use
        `DefaultDrmSessionManager.Builder` instead.
    *   Remove two deprecated `HttpDataSource.InvalidResponseCodeException`
        constructors, use a non-deprecated constructor that accepts additional
        fields(`cause`, `responseBody`) to enhance error logging.
    *   Remove `DownloadHelper.forProgressive`, `DownloadHelper.forHls`,
        `DownloadHelper.forDash`, and `DownloadHelper.forSmoothStreaming`, use
        `DownloadHelper.forMediaItem` instead.
    *   Remove deprecated `DownloadService` constructor, use a non deprecated
        constructor that includes the option to provide a
        `channelDescriptionResourceId` parameter.
    *   Remove deprecated String constants for Charsets (`ASCII_NAME`,
        `UTF8_NAME`, `ISO88591_NAME`, `UTF16_NAME` and `UTF16LE_NAME`), use
        Kotlin Charsets from the `kotlin.text` package, the
        `java.nio.charset.StandardCharsets` or the
        `com.google.common.base.Charsets` instead.
    *   Remove deprecated `WorkManagerScheduler` constructor, use a non
        deprecated constructor that includes the option to provide a `Context`
        parameter instead.
    *   Remove the deprecated methods `createVideoSampleFormat`,
        `createAudioSampleFormat`, `createContainerFormat`, and
        `createSampleFormat`, which were used to instantiate the `Format` class.
        Instead use `Format.Builder` for creating instances of `Format`.
    *   Remove the deprecated methods `copyWithMaxInputSize`,
        `copyWithSubsampleOffsetUs`, `copyWithLabel`,
        `copyWithManifestFormatInfo`, `copyWithGaplessInfo`,
        `copyWithFrameRate`, `copyWithDrmInitData`, `copyWithMetadata`,
        `copyWithBitrate` and `copyWithVideoSize`, use `Format.buildUpon()` and
        setter methods instead.
    *   Remove deprecated `ExoPlayer.retry()`, use `prepare()` instead.
    *   Remove deprecated zero-arg `DefaultTrackSelector` constructor, use
        `DefaultTrackSelector(Context)` instead.
    *   Remove deprecated `OfflineLicenseHelper` constructor, use
        `OfflineLicenseHelper(DefaultDrmSessionManager,
        DrmSessionEventListener.EventDispatcher)` instead.
    *   Remove deprecated `DownloadManager` constructor, use the constructor
        that takes an `Executor` instead.
    *   Remove deprecated `Cue` constructors, use `Cue.Builder` instead.
    *   Remove deprecated `OfflineLicenseHelper` constructor, use
        `OfflineLicenseHelper(DefaultDrmSessionManager,
        DrmSessionEventListener.EventDispatcher)` instead.
    *   Remove four deprecated `AnalyticsListener` methods:
        *   `onDecoderEnabled`, use `onAudioEnabled` and/or `onVideoEnabled`
            instead.
        *   `onDecoderInitialized`, use `onAudioDecoderInitialized` and/or
            `onVideoDecoderInitialized` instead.
        *   `onDecoderInputFormatChanged`, use `onAudioInputFormatChanged`
            and/or `onVideoInputFormatChanged` instead.
        *   `onDecoderDisabled`, use `onAudioDisabled` and/or `onVideoDisabled`
            instead.
    *   Remove the deprecated `Player.Listener.onSeekProcessed` and
        `AnalyticsListener.onSeekProcessed`, use `onPositionDiscontinuity` with
        `DISCONTINUITY_REASON_SEEK` instead.
    *   Remove `ExoPlayer.setHandleWakeLock(boolean)`, use `setWakeMode(int)`
        instead.
    *   Remove deprecated
        `DefaultLoadControl.Builder.createDefaultLoadControl()`, use `build()`
        instead.
    *   Remove deprecated `MediaItem.PlaybackProperties`, use
        `MediaItem.LocalConfiguration` instead. Deprecated field
        `MediaItem.playbackProperties` is now of type
        `MediaItem.LocalConfiguration`.

### 1.1.0-rc01 (2023-06-21)

Use the 1.1.0 [stable version](#110-2023-07-05).

### 1.1.0-beta01 (2023-06-07)

Use the 1.1.0 [stable version](#110-2023-07-05).

### 1.1.0-alpha01 (2023-05-10)

Use the 1.1.0 [stable version](#110-2023-07-05).

## 1.0

### 1.0.2 (2023-05-18)

This release corresponds to the
[ExoPlayer 2.18.7 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.7).

This release contains the following changes since the
[1.0.1 release](#101-2023-04-18):

*   Core library:
    *   Add `Buffer.isLastSample()` that denotes if `Buffer` contains flag
        `C.BUFFER_FLAG_LAST_SAMPLE`.
    *   Fix issue where last frame may not be rendered if the last sample with
        frames is dequeued without reading the 'end of stream' sample.
        ([#11079](https://github.com/google/ExoPlayer/issues/11079)).
*   Extractors:
    *   Fix parsing of H.265 SPS in MPEG-TS files by re-using the parsing logic
        already used by RTSP and MP4 extractors
        ([#303](https://github.com/androidx/media/issues/303)).
*   Text:
    *   SSA: Add support for UTF-16 files if they start with a byte order mark
        ([#319](https://github.com/androidx/media/issues/319)).
*   Session:
    *   Fix issue where `MediaController` doesn't update its available commands
        when connected to a legacy `MediaSessionCompat` that updates its
        actions.
    *   Fix bug that prevented the `MediaLibraryService` from returning null for
        a call from System UI to `Callback.onGetLibraryRoot` with
        `params.isRecent == true` on API 30
        ([#355](https://github.com/androidx/media/issues/355)).
    *   Fix memory leak of `MediaSessionService` or `MediaLibraryService`
        ([#346](https://github.com/androidx/media/issues/346)).
    *   Fix bug where a combined `Timeline` and position update in a
        `MediaSession` may cause a `MediaController` to throw an
        `IllegalStateException`.

### 1.0.1 (2023-04-18)

This release corresponds to the
[ExoPlayer 2.18.6 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.6).

*   Core library:
    *   Reset target live stream override when seeking to default position
        ([#11051](https://github.com/google/ExoPlayer/pull/11051)).
    *   Fix bug where empty sample streams in the media could cause playback to
        be stuck.
*   Session:
    *   Fix bug where multiple identical queue items published by a legacy
        `MediaSessionCompat` result in an exception in `MediaController`
        ([#290](https://github.com/androidx/media/issues/290)).
    *   Add missing forwarding of `MediaSession.broadcastCustomCommand` to the
        legacy `MediaControllerCompat.Callback.onSessionEvent`
        ([#293](https://github.com/androidx/media/issues/293)).
    *   Fix bug where calling `MediaSession.setPlayer` doesn't update the
        available commands.
    *   Fix issue that `TrackSelectionOverride` instances sent from a
        `MediaController` are ignored if they reference a group with
        `Format.metadata`
        ([#296](https://github.com/androidx/media/issues/296)).
    *   Fix issue where `Player.COMMAND_GET_CURRENT_MEDIA_ITEM` needs to be
        available to access metadata via the legacy `MediaSessionCompat`.
    *   Fix issue where `MediaSession` instances on a background thread cause
        crashes when used in `MediaSessionService`
        ([#318](https://github.com/androidx/media/issues/318)).
    *   Fix issue where a media button receiver was declared by the library
        without the app having intended this
        ([#314](https://github.com/androidx/media/issues/314)).
*   DASH:
    *   Fix handling of empty segment timelines
        ([#11014](https://github.com/google/ExoPlayer/issues/11014)).
*   RTSP:
    *   Retry with TCP if RTSP Setup with UDP fails with RTSP Error 461
        UnsupportedTransport
        ([#11069](https://github.com/google/ExoPlayer/issues/11069)).

### 1.0.0 (2023-03-22)

This release corresponds to the
[ExoPlayer 2.18.5 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.5).

There are no changes since 1.0.0-rc02.

### 1.0.0-rc02 (2023-03-02)

This release corresponds to the
[ExoPlayer 2.18.4 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.4).

*   Core library:
    *   Fix network type detection on API 33
        ([#10970](https://github.com/google/ExoPlayer/issues/10970)).
    *   Fix `NullPointerException` when calling `ExoPlayer.isTunnelingEnabled`
        ([#10977](https://github.com/google/ExoPlayer/issues/10977)).
*   Downloads:
    *   Make the maximum difference of the start time of two segments to be
        merged configurable in `SegmentDownloader` and subclasses
        ([#248](https://github.com/androidx/media/pull/248)).
*   Audio:
    *   Fix broken gapless MP3 playback on Samsung devices
        ([#8594](https://github.com/google/ExoPlayer/issues/8594)).
    *   Fix bug where playback speeds set immediately after disabling audio may
        be overridden by a previous speed change
        ([#10882](https://github.com/google/ExoPlayer/issues/10882)).
*   Video:
    *   Map HEVC HDR10 format to `HEVCProfileMain10HDR10` instead of
        `HEVCProfileMain10`.
    *   Add workaround for a device issue on Chromecast with Google TV and
        Lenovo M10 FHD Plus that causes 60fps AVC streams to be marked as
        unsupported
        ([#10898](https://github.com/google/ExoPlayer/issues/10898)).
    *   Fix frame release performance issues when playing media with a frame
        rate far higher than the screen refresh rate.
*   Cast:
    *   Fix transient `STATE_IDLE` when transitioning between media items
        ([#245](https://github.com/androidx/media/issues/245)).
*   RTSP:
    *   Catch the IllegalArgumentException thrown in parsing of invalid RTSP
        Describe response messages
        ([#10971](https://github.com/google/ExoPlayer/issues/10971)).
*   Session:
    *   Fix a bug where notification play/pause button doesn't update with
        player state ([#192](https://github.com/androidx/media/issues/192)).
*   IMA extension:
    *   Fix a bug which prevented DAI streams without any ads from starting
        because the first (and in the case without ads the only) `LOADED` event
        wasn't received.

### 1.0.0-rc01 (2023-02-16)

This release corresponds to the
[ExoPlayer 2.18.3 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.3).

*   Core library:
    *   Tweak the renderer's decoder ordering logic to uphold the
        `MediaCodecSelector`'s preferences, even if a decoder reports it may not
        be able to play the media performantly. For example with default
        selector, hardware decoder with only functional support will be
        preferred over software decoder that fully supports the format
        ([#10604](https://github.com/google/ExoPlayer/issues/10604)).
    *   Add `ExoPlayer.Builder.setPlaybackLooper` that sets a pre-existing
        playback thread for a new ExoPlayer instance.
    *   Allow download manager helpers to be cleared
        ([#10776](https://github.com/google/ExoPlayer/issues/10776)).
    *   Add parameter to `BasePlayer.seekTo` to also indicate the command used
        for seeking.
    *   Use theme when loading drawables on API 21+
        ([#220](https://github.com/androidx/media/issues/220)).
    *   Add `ConcatenatingMediaSource2` that allows combining multiple media
        items into a single window
        ([#247](https://github.com/androidx/media/issues/247)).
*   Extractors:
    *   Throw a `ParserException` instead of a `NullPointerException` if the
        sample table (stbl) is missing a required sample description (stsd) when
        parsing trak atoms.
    *   Correctly skip samples when seeking directly to a sync frame in fMP4
        ([#10941](https://github.com/google/ExoPlayer/issues/10941)).
*   Audio:
    *   Use the compressed audio format bitrate to calculate the min buffer size
        for `AudioTrack` in direct playbacks (passthrough).
*   Text:
    *   Fix `TextRenderer` passing an invalid (negative) index to
        `Subtitle.getEventTime` if a subtitle file contains no cues.
    *   SubRip: Add support for UTF-16 files if they start with a byte order
        mark.
*   Metadata:
    *   Parse multiple null-separated values from ID3 frames, as permitted by
        ID3 v2.4.
    *   Add `MediaMetadata.mediaType` to denote the type of content or the type
        of folder described by the metadata.
    *   Add `MediaMetadata.isBrowsable` as a replacement for
        `MediaMetadata.folderType`. The folder type will be deprecated in the
        next release.
*   DASH:
    *   Add full parsing for image adaptation sets, including tile counts
        ([#3752](https://github.com/google/ExoPlayer/issues/3752)).
*   UI:
    *   Fix the deprecated
        `PlayerView.setControllerVisibilityListener(PlayerControlView.VisibilityListener)`
        to ensure visibility changes are passed to the registered listener
        ([#229](https://github.com/androidx/media/issues/229)).
    *   Fix the ordering of the center player controls in `PlayerView` when
        using a right-to-left (RTL) layout
        ([#227](https://github.com/androidx/media/issues/227)).
*   Session:
    *   Add abstract `SimpleBasePlayer` to help implement the `Player` interface
        for custom players.
    *   Add helper method to convert platform session token to Media3
        `SessionToken` ([#171](https://github.com/androidx/media/issues/171)).
    *   Use `onMediaMetadataChanged` to trigger updates of the platform media
        session ([#219](https://github.com/androidx/media/issues/219)).
    *   Add the media session as an argument of `getMediaButtons()` of the
        `DefaultMediaNotificationProvider` and use immutable lists for clarity
        ([#216](https://github.com/androidx/media/issues/216)).
    *   Add `onSetMediaItems` callback listener to provide means to modify/set
        `MediaItem` list, starting index and position by session before setting
        onto Player ([#156](https://github.com/androidx/media/issues/156)).
    *   Avoid double tap detection for non-Bluetooth media button events
        ([#233](https://github.com/androidx/media/issues/233)).
    *   Make `QueueTimeline` more robust in case of a shady legacy session state
        ([#241](https://github.com/androidx/media/issues/241)).
*   Cast extension:
    *   Bump Cast SDK version to 21.2.0.
*   IMA extension:
    *   Map `PLAYER_STATE_LOADING` to `STATE_BUFFERING`
        ([#245](\(https://github.com/androidx/media/issues/245\)).
*   IMA extension
    *   Remove player listener of the `ImaServerSideAdInsertionMediaSource` on
        the application thread to avoid threading issues.
    *   Add a property `focusSkipButtonWhenAvailable` to the
        `ImaServerSideAdInsertionMediaSource.AdsLoader.Builder` to request
        focusing the skip button on TV devices and set it to true by default.
    *   Add a method `focusSkipButton()` to the
        `ImaServerSideAdInsertionMediaSource.AdsLoader` to programmatically
        request to focus the skip button.
    *   Fix a bug which prevented playback from starting for a DAI stream
        without any ads.
    *   Bump IMA SDK version to 3.29.0.
*   Demo app:
    *   Request notification permission for download notifications at runtime
        ([#10884](https://github.com/google/ExoPlayer/issues/10884)).

### 1.0.0-beta03 (2022-11-22)

This release corresponds to the
[ExoPlayer 2.18.2 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.2).

*   Core library:
    *   Add `ExoPlayer.isTunnelingEnabled` to check if tunneling is enabled for
        the currently selected tracks
        ([#2518](https://github.com/google/ExoPlayer/issues/2518)).
    *   Add `WrappingMediaSource` to simplify wrapping a single `MediaSource`
        ([#7279](https://github.com/google/ExoPlayer/issues/7279)).
    *   Discard back buffer before playback gets stuck due to insufficient
        available memory.
    *   Close the Tracing "doSomeWork" block when offload is enabled.
    *   Fix session tracking problem with fast seeks in `PlaybackStatsListener`
        ([#180](https://github.com/androidx/media/issues/180)).
    *   Send missing `onMediaItemTransition` callback when calling `seekToNext`
        or `seekToPrevious` in a single-item playlist
        ([#10667](https://github.com/google/ExoPlayer/issues/10667)).
    *   Add `Player.getSurfaceSize` that returns the size of the surface on
        which the video is rendered.
    *   Fix bug where removing listeners during the player release can cause an
        `IllegalStateException`
        ([#10758](https://github.com/google/ExoPlayer/issues/10758)).
*   Build:
    *   Enforce minimum `compileSdkVersion` to avoid compilation errors
        ([#10684](https://github.com/google/ExoPlayer/issues/10684)).
    *   Avoid publishing block when included in another gradle build.
*   Track selection:
    *   Prefer other tracks to Dolby Vision if display does not support it.
        ([#8944](https://github.com/google/ExoPlayer/issues/8944)).
*   Downloads:
    *   Fix potential infinite loop in `ProgressiveDownloader` caused by
        simultaneous download and playback with the same `PriorityTaskManager`
        ([#10570](https://github.com/google/ExoPlayer/pull/10570)).
    *   Make download notification appear immediately
        ([#183](https://github.com/androidx/media/pull/183)).
    *   Limit parallel download removals to 1 to avoid excessive thread creation
        ([#10458](https://github.com/google/ExoPlayer/issues/10458)).
*   Video:
    *   Try alternative decoder for Dolby Vision if display does not support it.
        ([#9794](https://github.com/google/ExoPlayer/issues/9794)).
*   Audio:
    *   Use `SingleThreadExecutor` for releasing `AudioTrack` instances to avoid
        OutOfMemory errors when releasing multiple players at the same time
        ([#10057](https://github.com/google/ExoPlayer/issues/10057)).
    *   Adds `AudioOffloadListener.onExperimentalOffloadedPlayback` for the
        AudioTrack offload state.
        ([#134](https://github.com/androidx/media/issues/134)).
    *   Make `AudioTrackBufferSizeProvider` a public interface.
    *   Add `ExoPlayer.setPreferredAudioDevice` to set the preferred audio
        output device ([#135](https://github.com/androidx/media/issues/135)).
    *   Rename `androidx.media3.exoplayer.audio.AudioProcessor` to
        `androidx.media3.common.audio.AudioProcessor`.
    *   Map 8-channel and 12-channel audio to the 7.1 and 7.1.4 channel masks
        respectively on all Android versions
        ([#10701](https://github.com/google/ExoPlayer/issues/10701)).
*   Metadata:
    *   `MetadataRenderer` can now be configured to render metadata as soon as
        they are available. Create an instance with
        `MetadataRenderer(MetadataOutput, Looper, MetadataDecoderFactory,
        boolean)` to specify whether the renderer will output metadata early or
        in sync with the player position.
*   DRM:
    *   Work around a bug in the Android 13 ClearKey implementation that returns
        a non-empty but invalid license URL.
    *   Fix `setMediaDrmSession failed: session not opened` error when switching
        between DRM schemes in a playlist (e.g. Widevine to ClearKey).
*   Text:
    *   CEA-608: Ensure service switch commands on field 2 are handled correctly
        ([#10666](https://github.com/google/ExoPlayer/issues/10666)).
*   DASH:
    *   Parse `EventStream.presentationTimeOffset` from manifests
        ([#10460](https://github.com/google/ExoPlayer/issues/10460)).
*   UI:
    *   Use current overrides of the player as preset in
        `TrackSelectionDialogBuilder`
        ([#10429](https://github.com/google/ExoPlayer/issues/10429)).
*   Session:
    *   Ensure commands are always executed in the correct order even if some
        require asynchronous resolution
        ([#85](https://github.com/androidx/media/issues/85)).
    *   Add `DefaultMediaNotificationProvider.Builder` to build
        `DefaultMediaNotificationProvider` instances. The builder can configure
        the notification ID, the notification channel ID and the notification
        channel name used by the provider. Also, add method
        `DefaultMediaNotificationProvider.setSmallIcon(int)` to set the
        notifications small icon.
        ([#104](https://github.com/androidx/media/issues/104)).
    *   Ensure commands sent before `MediaController.release()` are not dropped
        ([#99](https://github.com/androidx/media/issues/99)).
    *   `SimpleBitmapLoader` can load bitmap from `file://` URIs
        ([#108](https://github.com/androidx/media/issues/108)).
    *   Fix assertion that prevents `MediaController` to seek over an ad in a
        period ([#122](https://github.com/androidx/media/issues/122)).
    *   When playback ends, the `MediaSessionService` is stopped from the
        foreground and a notification is shown to restart playback of the last
        played media item
        ([#112](https://github.com/androidx/media/issues/112)).
    *   Don't start a foreground service with a pending intent for pause
        ([#167](https://github.com/androidx/media/issues/167)).
    *   Manually hide the 'badge' associated with the notification created by
        `DefaultNotificationProvider` on API 26 and API 27 (the badge is
        automatically hidden on API 28+)
        ([#131](https://github.com/androidx/media/issues/131)).
    *   Fix bug where a second binder connection from a legacy MediaSession to a
        Media3 MediaController causes IllegalStateExceptions
        ([#49](https://github.com/androidx/media/issues/49)).
*   RTSP:
    *   Add H263 fragmented packet handling
        ([#119](https://github.com/androidx/media/pull/119)).
    *   Add support for MP4A-LATM
        ([#162](https://github.com/androidx/media/pull/162)).
*   IMA:
    *   Add timeout for loading ad information to handle cases where the IMA SDK
        gets stuck loading an ad
        ([#10510](https://github.com/google/ExoPlayer/issues/10510)).
    *   Prevent skipping mid-roll ads when seeking to the end of the content
        ([#10685](https://github.com/google/ExoPlayer/issues/10685)).
    *   Correctly calculate window duration for live streams with server-side
        inserted ads, for example IMA DAI
        ([#10764](https://github.com/google/ExoPlayer/issues/10764)).
*   FFmpeg extension:
    *   Add newly required flags to link FFmpeg libraries with NDK 23.1.7779620
        and above ([#9933](https://github.com/google/ExoPlayer/issues/9933)).
*   AV1 extension:
    *   Update CMake version to avoid incompatibilities with the latest Android
        Studio releases
        ([#9933](https://github.com/google/ExoPlayer/issues/9933)).
*   Cast extension:
    *   Implement `getDeviceInfo()` to be able to identify `CastPlayer` when
        controlling playback with a `MediaController`
        ([#142](https://github.com/androidx/media/issues/142)).
*   Transformer:
    *   Add muxer watchdog timer to detect when generating an output sample is
        too slow.
*   Remove deprecated symbols:
    *   Remove `Transformer.Builder.setOutputMimeType(String)`. This feature has
        been removed. The MIME type will always be MP4 when the default muxer is
        used.

### 1.0.0-beta02 (2022-07-21)

This release corresponds to the
[ExoPlayer 2.18.1 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.1).

*   Core library:
    *   Ensure that changing the `ShuffleOrder` with `ExoPlayer.setShuffleOrder`
        results in a call to `Player.Listener#onTimelineChanged` with
        `reason=Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED`
        ([#9889](https://github.com/google/ExoPlayer/issues/9889)).
    *   For progressive media, only include selected tracks in buffered position
        ([#10361](https://github.com/google/ExoPlayer/issues/10361)).
    *   Allow custom logger for all ExoPlayer log output
        ([#9752](https://github.com/google/ExoPlayer/issues/9752)).
    *   Fix implementation of `setDataSourceFactory` in
        `DefaultMediaSourceFactory`, which was non-functional in some cases
        ([#116](https://github.com/androidx/media/issues/116)).
*   Extractors:
    *   Fix parsing of H265 short term reference picture sets
        ([#10316](https://github.com/google/ExoPlayer/issues/10316)).
    *   Fix parsing of bitrates from `esds` boxes
        ([#10381](https://github.com/google/ExoPlayer/issues/10381)).
*   DASH:
    *   Parse ClearKey license URL from manifests
        ([#10246](https://github.com/google/ExoPlayer/issues/10246)).
*   UI:
    *   Ensure TalkBack announces the currently active speed option in the
        playback controls menu
        ([#10298](https://github.com/google/ExoPlayer/issues/10298)).
*   RTSP:
    *   Add VP8 fragmented packet handling
        ([#110](https://github.com/androidx/media/pull/110)).
    *   Support frames/fragments in VP9
        ([#115](https://github.com/androidx/media/pull/115)).
*   Leanback extension:
    *   Listen to `playWhenReady` changes in `LeanbackAdapter`
        ([10420](https://github.com/google/ExoPlayer/issues/10420)).
*   Cast:
    *   Use the `MediaItem` that has been passed to the playlist methods as
        `Window.mediaItem` in `CastTimeline`
        ([#25](https://github.com/androidx/media/issues/25),
        [#8212](https://github.com/google/ExoPlayer/issues/8212)).
    *   Support `Player.getMetadata()` and `Listener.onMediaMetadataChanged()`
        with `CastPlayer` ([#25](https://github.com/androidx/media/issues/25)).

### 1.0.0-beta01 (2022-06-16)

This release corresponds to the
[ExoPlayer 2.18.0 release](https://github.com/google/ExoPlayer/releases/tag/r2.18.0).

*   Core library:
    *   Enable support for Android platform diagnostics via
        `MediaMetricsManager`. ExoPlayer will forward playback events and
        performance data to the platform, which helps to provide system
        performance and debugging information on the device. This data may also
        be collected by Google
        [if sharing usage and diagnostics data is enabled](https://support.google.com/accounts/answer/6078260)
        by the user of the device. Apps can opt-out of contributing to platform
        diagnostics for ExoPlayer with
        `ExoPlayer.Builder.setUsePlatformDiagnostics(false)`.
    *   Fix bug that tracks are reset too often when using `MergingMediaSource`,
        for example when side-loading subtitles and changing the selected
        subtitle mid-playback
        ([#10248](https://github.com/google/ExoPlayer/issues/10248)).
    *   Stop detecting 5G-NSA network type on API 29 and 30. These playbacks
        will assume a 4G network.
    *   Disallow passing `null` to
        `MediaSource.Factory.setDrmSessionManagerProvider` and
        `MediaSource.Factory.setLoadErrorHandlingPolicy`. Instances of
        `DefaultDrmSessionManagerProvider` and `DefaultLoadErrorHandlingPolicy`
        can be passed explicitly if required.
    *   Add `MediaItem.RequestMetadata` to represent metadata needed to play
        media when the exact `LocalConfiguration` is not known. Also remove
        `MediaMetadata.mediaUrl` as this is now included in `RequestMetadata`.
    *   Add `Player.Command.COMMAND_SET_MEDIA_ITEM` to enable players to allow
        setting a single item.
*   Track selection:
    *   Flatten `TrackSelectionOverrides` class into `TrackSelectionParameters`,
        and promote `TrackSelectionOverride` to a top level class.
    *   Rename `TracksInfo` to `Tracks` and `TracksInfo.TrackGroupInfo` to
        `Tracks.Group`. `Player.getCurrentTracksInfo` and
        `Player.Listener.onTracksInfoChanged` have also been renamed to
        `Player.getCurrentTracks` and `Player.Listener.onTracksChanged`. This
        includes 'un-deprecating' the `Player.Listener.onTracksChanged` method
        name, but with different parameter types.
    *   Change `DefaultTrackSelector.buildUponParameters` and
        `DefaultTrackSelector.Parameters.buildUpon` to return
        `DefaultTrackSelector.Parameters.Builder` instead of the deprecated
        `DefaultTrackSelector.ParametersBuilder`.
    *   Add
        `DefaultTrackSelector.Parameters.constrainAudioChannelCountToDeviceCapabilities`
        which is enabled by default. When enabled, the `DefaultTrackSelector`
        will prefer audio tracks whose channel count does not exceed the device
        output capabilities. On handheld devices, the `DefaultTrackSelector`
        will prefer stereo/mono over multichannel audio formats, unless the
        multichannel format can be
        [Spatialized](https://developer.android.com/reference/android/media/Spatializer)
        (Android 12L+) or is a Dolby surround sound format. In addition, on
        devices that support audio spatialization, the `DefaultTrackSelector`
        will monitor for changes in the
        [Spatializer properties](https://developer.android.com/reference/android/media/Spatializer.OnSpatializerStateChangedListener)
        and trigger a new track selection upon these. Devices with a
        `television`
        [UI mode](https://developer.android.com/guide/topics/resources/providing-resources#UiModeQualifier)
        are excluded from these constraints and the format with the highest
        channel count will be preferred. To enable this feature, the
        `DefaultTrackSelector` instance must be constructed with a `Context`.
*   Video:
    *   Rename `DummySurface` to `PlaceholderSurface`.
    *   Add AV1 support to the `MediaCodecVideoRenderer.getCodecMaxInputSize`.
*   Audio:
    *   Use LG AC3 audio decoder advertising non-standard MIME type.
    *   Change the return type of `AudioAttributes.getAudioAttributesV21()` from
        `android.media.AudioAttributes` to a new `AudioAttributesV21` wrapper
        class, to prevent slow ART verification on API below 21.
    *   Query the platform (API 29+) or assume the audio encoding channel count
        for audio passthrough when the format audio channel count is unset,
        which occurs with HLS chunkless preparation
        ([#10204](https://github.com/google/ExoPlayer/issues/10204)).
    *   Configure `AudioTrack` with channel mask
        `AudioFormat.CHANNEL_OUT_7POINT1POINT4` if the decoder outputs 12
        channel PCM audio
        ([#10322](#https://github.com/google/ExoPlayer/pull/10322)).
*   DRM
    *   Ensure the DRM session is always correctly updated when seeking
        immediately after a format change
        ([#10274](https://github.com/google/ExoPlayer/issues/10274)).
*   Text:
    *   Change `Player.getCurrentCues()` to return `CueGroup` instead of
        `List<Cue>`.
    *   SSA: Support `OutlineColour` style setting when `BorderStyle == 3` (i.e.
        `OutlineColour` sets the background of the cue)
        ([#8435](https://github.com/google/ExoPlayer/issues/8435)).
    *   CEA-708: Parse data into multiple service blocks and ignore blocks not
        associated with the currently selected service number.
    *   Remove `RawCcExtractor`, which was only used to handle a Google-internal
        subtitle format.
*   Extractors:
    *   Add support for AVI
        ([#2092](https://github.com/google/ExoPlayer/issues/2092)).
    *   Matroska: Parse `DiscardPadding` for Opus tracks.
    *   MP4: Parse bitrates from `esds` boxes.
    *   Ogg: Allow duplicate Opus ID and comment headers
        ([#10038](https://github.com/google/ExoPlayer/issues/10038)).
*   UI:
    *   Fix delivery of events to `OnClickListener`s set on `PlayerView`, in the
        case that `useController=false`
        ([#9605](https://github.com/google/ExoPlayer/issues/9605)). Also fix
        delivery of events to `OnLongClickListener` for all view configurations.
    *   Fix incorrectly treating a sequence of touch events that exit the bounds
        of `PlayerView` before `ACTION_UP` as a click
        ([#9861](https://github.com/google/ExoPlayer/issues/9861)).
    *   Fix `PlayerView` accessibility issue where tapping might toggle playback
        rather than hiding the controls
        ([#8627](https://github.com/google/ExoPlayer/issues/8627)).
    *   Rewrite `TrackSelectionView` and `TrackSelectionDialogBuilder` to work
        with the `Player` interface rather than `ExoPlayer`. This allows the
        views to be used with other `Player` implementations, and removes the
        dependency from the UI module to the ExoPlayer module. This is a
        breaking change.
    *   Don't show forced text tracks in the `PlayerView` track selector, and
        keep a suitable forced text track selected if "None" is selected
        ([#9432](https://github.com/google/ExoPlayer/issues/9432)).
*   DASH:
    *   Parse channel count from DTS `AudioChannelConfiguration` elements. This
        re-enables audio passthrough for DTS streams
        ([#10159](https://github.com/google/ExoPlayer/issues/10159)).
    *   Disallow passing `null` to
        `DashMediaSource.Factory.setCompositeSequenceableLoaderFactory`.
        Instances of `DefaultCompositeSequenceableLoaderFactory` can be passed
        explicitly if required.
*   HLS:
    *   Fallback to chunkful preparation if the playlist CODECS attribute does
        not contain the audio codec
        ([#10065](https://github.com/google/ExoPlayer/issues/10065)).
    *   Disallow passing `null` to
        `HlsMediaSource.Factory.setCompositeSequenceableLoaderFactory`,
        `HlsMediaSource.Factory.setPlaylistParserFactory`, and
        `HlsMediaSource.Factory.setPlaylistTrackerFactory`. Instances of
        `DefaultCompositeSequenceableLoaderFactory`,
        `DefaultHlsPlaylistParserFactory`, or a reference to
        `DefaultHlsPlaylistTracker.FACTORY` can be passed explicitly if
        required.
*   Smooth Streaming:
    *   Disallow passing `null` to
        `SsMediaSource.Factory.setCompositeSequenceableLoaderFactory`. Instances
        of `DefaultCompositeSequenceableLoaderFactory` can be passed explicitly
        if required.
*   RTSP:
    *   Add RTP reader for H263
        ([#63](https://github.com/androidx/media/pull/63)).
    *   Add RTP reader for MPEG4
        ([#35](https://github.com/androidx/media/pull/35)).
    *   Add RTP reader for HEVC
        ([#36](https://github.com/androidx/media/pull/36)).
    *   Add RTP reader for AMR. Currently only mono-channel, non-interleaved AMR
        streams are supported. Compound AMR RTP payload is not supported.
        ([#46](https://github.com/androidx/media/pull/46))
    *   Add RTP reader for VP8
        ([#47](https://github.com/androidx/media/pull/47)).
    *   Add RTP reader for WAV
        ([#56](https://github.com/androidx/media/pull/56)).
    *   Fix RTSP basic authorization header.
        ([#9544](https://github.com/google/ExoPlayer/issues/9544)).
    *   Stop checking mandatory SDP fields as ExoPlayer doesn't need them
        ([#10049](https://github.com/google/ExoPlayer/issues/10049)).
    *   Throw checked exception when parsing RTSP timing
        ([#10165](https://github.com/google/ExoPlayer/issues/10165)).
    *   Add RTP reader for VP9
        ([#47](https://github.com/androidx/media/pull/64)).
    *   Add RTP reader for OPUS
        ([#53](https://github.com/androidx/media/pull/53)).
*   Session:
    *   Replace `MediaSession.MediaItemFiller` with
        `MediaSession.Callback.onAddMediaItems` to allow asynchronous resolution
        of requests.
    *   Support `setMediaItems(s)` methods when `MediaController` connects to a
        legacy media session.
    *   Remove `MediaController.setMediaUri` and
        `MediaSession.Callback.onSetMediaUri`. The same functionality can be
        achieved by using `MediaController.setMediaItem` and
        `MediaSession.Callback.onAddMediaItems`.
    *   Forward legacy `MediaController` calls to play media to
        `MediaSession.Callback.onAddMediaItems` instead of `onSetMediaUri`.
    *   Add `MediaNotification.Provider` and `DefaultMediaNotificationProvider`
        to provide customization of the notification.
    *   Add `BitmapLoader` and `SimpleBitmapLoader` for downloading artwork
        images.
    *   Add `MediaSession.setCustomLayout()` to provide backwards compatibility
        with the legacy session.
    *   Add `MediaSession.setSessionExtras()` to provide feature parity with
        legacy session.
    *   Rename `MediaSession.MediaSessionCallback` to `MediaSession.Callback`,
        `MediaLibrarySession.MediaLibrarySessionCallback` to
        `MediaLibrarySession.Callback` and
        `MediaSession.Builder.setSessionCallback` to `setCallback`.
    *   Fix NPE in `MediaControllerImplLegacy`
        ([#59](https://github.com/androidx/media/pull/59)).
    *   Update session position info on timeline
        change([#51](https://github.com/androidx/media/issues/51)).
    *   Fix NPE in `MediaControllerImplBase` after releasing controller
        ([#74](https://github.com/androidx/media/issues/74)).
    *   Fix `IndexOutOfBoundsException` when setting less media items than in
        the current playlist
        ([#86](https://github.com/androidx/media/issues/86)).
*   Ad playback / IMA:
    *   Decrease ad polling rate from every 100ms to every 200ms, to line up
        with Media Rating Council (MRC) recommendations.
*   FFmpeg extension:
    *   Update CMake version to `3.21.0+` to avoid a CMake bug causing
        AndroidStudio's gradle sync to fail
        ([#9933](https://github.com/google/ExoPlayer/issues/9933)).
*   Remove deprecated symbols:
    *   Remove `Player.Listener.onTracksChanged(TrackGroupArray,
        TrackSelectionArray)`. Use `Player.Listener.onTracksChanged(Tracks)`
        instead.
    *   Remove `Player.getCurrentTrackGroups` and
        `Player.getCurrentTrackSelections`. Use `Player.getCurrentTracks`
        instead. You can also continue to use `ExoPlayer.getCurrentTrackGroups`
        and `ExoPlayer.getCurrentTrackSelections`, although these methods remain
        deprecated.
    *   Remove `DownloadHelper`
        `DEFAULT_TRACK_SELECTOR_PARAMETERS_WITHOUT_VIEWPORT` and
        `DEFAULT_TRACK_SELECTOR_PARAMETERS` constants. Use
        `getDefaultTrackSelectorParameters(Context)` instead when possible, and
        `DEFAULT_TRACK_SELECTOR_PARAMETERS_WITHOUT_CONTEXT` otherwise.
    *   Remove constructor `DefaultTrackSelector(ExoTrackSelection.Factory)`.
        Use `DefaultTrackSelector(Context, ExoTrackSelection.Factory)` instead.
    *   Remove `Transformer.Builder.setContext`. The `Context` should be passed
        to the `Transformer.Builder` constructor instead.

### 1.0.0-alpha03 (2022-03-14)

This release corresponds to the
[ExoPlayer 2.17.1 release](https://github.com/google/ExoPlayer/releases/tag/r2.17.1).

*   Audio:
    *   Fix error checking audio capabilities for Dolby Atmos (E-AC3-JOC) in
        HLS.
*   Extractors:
    *   FMP4: Fix issue where emsg sample metadata could be output in the wrong
        order for streams containing both v0 and v1 emsg atoms
        ([#9996](https://github.com/google/ExoPlayer/issues/9996)).
*   Text:
    *   Fix the interaction of `SingleSampleMediaSource.Factory.setTrackId` and
        `MediaItem.SubtitleConfiguration.Builder.setId` to prioritise the
        `SubtitleConfiguration` field and fall back to the `Factory` value if
        it's not set
        ([#10016](https://github.com/google/ExoPlayer/issues/10016)).
*   Ad playback:
    *   Fix audio underruns between ad periods in live HLS SSAI streams.

### 1.0.0-alpha02 (2022-03-02)

This release corresponds to the
[ExoPlayer 2.17.0 release](https://github.com/google/ExoPlayer/releases/tag/r2.17.0).

*   Core Library:
    *   Add protected method `DefaultRenderersFactory.getCodecAdapterFactory()`
        so that subclasses of `DefaultRenderersFactory` that override
        `buildVideoRenderers()` or `buildAudioRenderers()` can access the codec
        adapter factory and pass it to `MediaCodecRenderer` instances they
        create.
    *   Propagate ICY header fields `name` and `genre` to
        `MediaMetadata.station` and `MediaMetadata.genre` respectively so that
        they reach the app via `Player.Listener.onMediaMetadataChanged()`
        ([#9677](https://github.com/google/ExoPlayer/issues/9677)).
    *   Remove null keys from `DefaultHttpDataSource#getResponseHeaders`.
    *   Sleep and retry when creating a `MediaCodec` instance fails. This works
        around an issue that occurs on some devices when switching a surface
        from a secure codec to another codec
        ([#8696](https://github.com/google/ExoPlayer/issues/8696)).
    *   Add `MediaCodecAdapter.getMetrics()` to allow users obtain metrics data
        from `MediaCodec`
        ([#9766](https://github.com/google/ExoPlayer/issues/9766)).
    *   Fix Maven dependency resolution
        ([#8353](https://github.com/google/ExoPlayer/issues/8353)).
    *   Disable automatic speed adjustment for live streams that neither have
        low-latency features nor a user request setting the speed
        ([#9329](https://github.com/google/ExoPlayer/issues/9329)).
    *   Rename `DecoderCounters#inputBufferCount` to `queuedInputBufferCount`.
    *   Make `SimpleExoPlayer.renderers` private. Renderers can be accessed via
        `ExoPlayer.getRenderer`.
    *   Updated some `AnalyticsListener.EventFlags` constant values to match
        values in `Player.EventFlags`.
    *   Split `AnalyticsCollector` into an interface and default implementation
        to allow it to be stripped by R8 if an app doesn't need it.
*   Track selection:
    *   Support preferred video role flags in track selection
        ([#9402](https://github.com/google/ExoPlayer/issues/9402)).
    *   Update video track selection logic to take preferred MIME types and role
        flags into account when selecting multiple video tracks for adaptation
        ([#9519](https://github.com/google/ExoPlayer/issues/9519)).
    *   Update video and audio track selection logic to only choose formats for
        adaptive selections that have the same level of decoder and hardware
        support ([#9565](https://github.com/google/ExoPlayer/issues/9565)).
    *   Update video track selection logic to prefer more efficient codecs if
        multiple codecs are supported by primary, hardware-accelerated decoders
        ([#4835](https://github.com/google/ExoPlayer/issues/4835)).
    *   Prefer audio content preferences (for example, the "default" audio track
        or a track matching the system locale language) over technical track
        selection constraints (for example, preferred MIME type, or maximum
        channel count).
    *   Fix track selection issue where overriding one track group did not
        disable other track groups of the same type
        ([#9675](https://github.com/google/ExoPlayer/issues/9675)).
    *   Fix track selection issue where a mixture of non-empty and empty track
        overrides is not applied correctly
        ([#9649](https://github.com/google/ExoPlayer/issues/9649)).
    *   Prohibit duplicate `TrackGroup`s in a `TrackGroupArray`. `TrackGroup`s
        can always be made distinguishable by setting an `id` in the
        `TrackGroup` constructor. This fixes a crash when resuming playback
        after backgrounding the app with an active track override
        ([#9718](https://github.com/google/ExoPlayer/issues/9718)).
    *   Amend logic in `AdaptiveTrackSelection` to allow a quality increase
        under sufficient network bandwidth even if playback is very close to the
        live edge ([#9784](https://github.com/google/ExoPlayer/issues/9784)).
*   Video:
    *   Fix decoder fallback logic for Dolby Vision to use a compatible
        H264/H265 decoder if needed.
*   Audio:
    *   Fix decoder fallback logic for Dolby Atmos (E-AC3-JOC) to use a
        compatible E-AC3 decoder if needed.
    *   Change `AudioCapabilities` APIs to require passing explicitly
        `AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES` instead of `null`.
    *   Allow customization of the `AudioTrack` buffer size calculation by
        injecting an `AudioTrackBufferSizeProvider` to `DefaultAudioSink`
        ([#8891](https://github.com/google/ExoPlayer/issues/8891)).
    *   Retry `AudioTrack` creation if the requested buffer size was > 1MB
        ([#9712](https://github.com/google/ExoPlayer/issues/9712)).
*   Extractors:
    *   WAV: Add support for RF64 streams
        ([#9543](https://github.com/google/ExoPlayer/issues/9543)).
    *   Fix incorrect parsing of H.265 SPS NAL units
        ([#9719](https://github.com/google/ExoPlayer/issues/9719)).
    *   Parse Vorbis Comments (including `METADATA_BLOCK_PICTURE`) in Ogg Opus
        and Ogg Vorbis files.
*   Text:
    *   Add a `MediaItem.SubtitleConfiguration.id` field which is propagated to
        the `Format.id` field of the subtitle track created from the
        configuration
        ([#9673](https://github.com/google/ExoPlayer/issues/9673)).
    *   Add basic support for WebVTT subtitles in Matroska containers
        ([#9886](https://github.com/google/ExoPlayer/issues/9886)).
    *   Prevent `Cea708Decoder` from reading more than the declared size of a
        service block.
*   DRM:
    *   Remove `playbackLooper` from `DrmSessionManager.(pre)acquireSession`.
        When a `DrmSessionManager` is used by an app in a custom `MediaSource`,
        the `playbackLooper` needs to be passed to `DrmSessionManager.setPlayer`
        instead.
*   Ad playback / IMA:
    *   Add support for
        [IMA Dynamic Ad Insertion (DAI)](https://support.google.com/admanager/answer/6147120)
        ([#8213](https://github.com/google/ExoPlayer/issues/8213)).
    *   Add a method to `AdPlaybackState` to allow resetting an ad group so that
        it can be played again
        ([#9615](https://github.com/google/ExoPlayer/issues/9615)).
    *   Enforce playback speed of 1.0 during ad playback
        ([#9018](https://github.com/google/ExoPlayer/issues/9018)).
    *   Fix issue where an ad group that failed to load caused an immediate
        playback reset
        ([#9929](https://github.com/google/ExoPlayer/issues/9929)).
*   UI:
    *   Fix the color of the numbers in `StyledPlayerView` rewind and
        fastforward buttons when using certain themes
        ([#9765](https://github.com/google/ExoPlayer/issues/9765)).
    *   Correctly translate playback speed strings
        ([#9811](https://github.com/google/ExoPlayer/issues/9811)).
*   DASH:
    *   Add parsed essential and supplemental properties to the `Representation`
        ([#9579](https://github.com/google/ExoPlayer/issues/9579)).
    *   Support the `forced-subtitle` track role
        ([#9727](https://github.com/google/ExoPlayer/issues/9727)).
    *   Stop interpreting the `main` track role as `C.SELECTION_FLAG_DEFAULT`.
    *   Fix base URL exclusion logic for manifests that do not declare the DVB
        namespace ([#9856](https://github.com/google/ExoPlayer/issues/9856)).
    *   Support relative `MPD.Location` URLs
        ([#9939](https://github.com/google/ExoPlayer/issues/9939)).
*   HLS:
    *   Correctly populate `Format.label` for audio only HLS streams
        ([#9608](https://github.com/google/ExoPlayer/issues/9608)).
    *   Use chunkless preparation by default to improve start up time. If your
        renditions contain muxed closed-caption tracks that are **not** declared
        in the master playlist, you should add them to the master playlist to be
        available for playback, or turn off chunkless preparation with
        `HlsMediaSource.Factory.setAllowChunklessPreparation(false)`.
    *   Support key-frame accurate seeking in HLS
        ([#2882](https://github.com/google/ExoPlayer/issues/2882)).
*   RTSP:
    *   Provide a client API to override the `SocketFactory` used for any server
        connection ([#9606](https://github.com/google/ExoPlayer/pull/9606)).
    *   Prefer DIGEST authentication method over BASIC if both are present
        ([#9800](https://github.com/google/ExoPlayer/issues/9800)).
    *   Handle when RTSP track timing is not available
        ([#9775](https://github.com/google/ExoPlayer/issues/9775)).
    *   Ignore invalid RTP-Info header values
        ([#9619](https://github.com/google/ExoPlayer/issues/9619)).
*   Transformer:
    *   Increase required min API version to 21.
    *   `TransformationException` is now used to describe errors that occur
        during a transformation.
    *   Add `TransformationRequest` for specifying the transformation options.
    *   Allow multiple listeners to be registered.
    *   Fix Transformer being stuck when the codec output is partially read.
    *   Fix potential NPE in `Transformer.getProgress` when releasing the muxer
        throws.
    *   Add a demo app for applying transformations.
*   MediaSession extension:
    *   By default, `MediaSessionConnector` now clears the playlist on stop.
        Apps that want the playlist to be retained can call
        `setClearMediaItemsOnStop(false)` on the connector.
*   Cast extension:
    *   Fix bug that prevented `CastPlayer` from calling `onIsPlayingChanged`
        correctly ([#9792](https://github.com/google/ExoPlayer/issues/9792)).
    *   Support audio metadata including artwork with
        `DefaultMediaItemConverter`
        ([#9663](https://github.com/google/ExoPlayer/issues/9663)).
*   FFmpeg extension:
    *   Make `build_ffmpeg.sh` depend on LLVM's bin utils instead of GNU's
        ([#9933](https://github.com/google/ExoPlayer/issues/9933)).
*   Android 12 compatibility:
    *   Upgrade the Cast extension to depend on
        `com.google.android.gms:play-services-cast-framework:20.1.0`. Earlier
        versions of `play-services-cast-framework` are not compatible with apps
        targeting Android 12, and will crash with an `IllegalArgumentException`
        when creating `PendingIntent`s
        ([#9528](https://github.com/google/ExoPlayer/issues/9528)).
*   Remove deprecated symbols:
    *   Remove `Player.EventListener`. Use `Player.Listener` instead.
    *   Remove `MediaSourceFactory.setDrmSessionManager`,
        `MediaSourceFactory.setDrmHttpDataSourceFactory`, and
        `MediaSourceFactory.setDrmUserAgent`. Use
        `MediaSourceFactory.setDrmSessionManagerProvider` instead.
    *   Remove `MediaSourceFactory.setStreamKeys`. Use
        `MediaItem.Builder.setStreamKeys` instead.
    *   Remove `MediaSourceFactory.createMediaSource(Uri)`. Use
        `MediaSourceFactory.createMediaSource(MediaItem)` instead.
    *   Remove `setTag` from `DashMediaSource`, `HlsMediaSource` and
        `SsMediaSource`. Use `MediaItem.Builder.setTag` instead.
    *   Remove `DashMediaSource.setLivePresentationDelayMs(long, boolean)`. Use
        `MediaItem.Builder.setLiveConfiguration` and
        `MediaItem.LiveConfiguration.Builder.setTargetOffsetMs` to override the
        manifest, or `DashMediaSource.setFallbackTargetLiveOffsetMs` to provide
        a fallback value.
    *   Remove `(Simple)ExoPlayer.setThrowsWhenUsingWrongThread`. Opting out of
        the thread enforcement is no longer possible.
    *   Remove `ActionFile` and `ActionFileUpgradeUtil`. Use ExoPlayer 2.16.1 or
        before to use `ActionFileUpgradeUtil` to merge legacy action files into
        `DefaultDownloadIndex`.
    *   Remove `ProgressiveMediaSource.setExtractorsFactory`. Use
        `ProgressiveMediaSource.Factory(DataSource.Factory, ExtractorsFactory)`
        constructor instead.
    *   Remove `ProgressiveMediaSource.Factory.setTag` and
        `ProgressiveMediaSource.Factory.setCustomCacheKey`. Use
        `MediaItem.Builder.setTag` and `MediaItem.Builder.setCustomCacheKey`
        instead.
    *   Remove `DefaultRenderersFactory(Context, @ExtensionRendererMode int)`
        and `DefaultRenderersFactory(Context, @ExtensionRendererMode int, long)`
        constructors. Use the `DefaultRenderersFactory(Context)` constructor,
        `DefaultRenderersFactory.setExtensionRendererMode`, and
        `DefaultRenderersFactory.setAllowedVideoJoiningTimeMs` instead.
    *   Remove all public `CronetDataSource` constructors. Use
        `CronetDataSource.Factory` instead.
*   Change the following `IntDefs` to `@Target(TYPE_USE)` only. This may break
    the compilation of usages in Kotlin, which can be fixed by moving the
    annotation to annotate the type (`Int`).
    *   `@AacAudioObjectType`
    *   `@Ac3Util.SyncFrameInfo.StreamType`
    *   `@AdLoadException.Type`
    *   `@AdtsExtractor.Flags`
    *   `@AmrExtractor.Flags`
    *   `@AspectRatioFrameLayout.ResizeMode`
    *   `@AudioFocusManager.PlayerCommand`
    *   `@AudioSink.SinkFormatSupport`
    *   `@BinarySearchSeeker.TimestampSearchResult.Type`
    *   `@BufferReplacementMode`
    *   `@C.BufferFlags`
    *   `@C.ColorRange`
    *   `@C.ColorSpace`
    *   `@C.ColorTransfer`
    *   `@C.CryptoMode`
    *   `@C.Encoding`
    *   `@C.PcmEncoding`
    *   `@C.Projection`
    *   `@C.SelectionReason`
    *   `@C.StereoMode`
    *   `@C.VideoOutputMode`
    *   `@CacheDataSource.Flags`
    *   `@CaptionStyleCompat.EdgeType`
    *   `@DataSpec.Flags`
    *   `@DataSpec.HttpMethods`
    *   `@DecoderDiscardReasons`
    *   `@DecoderReuseResult`
    *   `@DefaultAudioSink.OutputMode`
    *   `@DefaultDrmSessionManager.Mode`
    *   `@DefaultTrackSelector.SelectionEligibility`
    *   `@DefaultTsPayloadReaderFactory.Flags`
    *   `@EGLSurfaceTexture.SecureMode`
    *   `@EbmlProcessor.ElementType`
    *   `@ExoMediaDrm.KeyRequest.RequestType`
    *   `@ExtensionRendererMode`
    *   `@Extractor.ReadResult`
    *   `@FileTypes.Type`
    *   `@FlacExtractor.Flags` (in `com.google.android.exoplayer2.ext.flac`
        package)
    *   `@FlacExtractor.Flags` (in
        `com.google.android.exoplayer2.extractor.flac` package)
    *   `@FragmentedMp4Extractor.Flags`
    *   `@HlsMediaPlaylist.PlaylistType`
    *   `@HttpDataSourceException.Type`
    *   `@IllegalClippingException.Reason`
    *   `@IllegalMergeException.Reason`
    *   `@LoadErrorHandlingPolicy.FallbackType`
    *   `@MatroskaExtractor.Flags`
    *   `@Mp3Extractor.Flags`
    *   `@Mp4Extractor.Flags`
    *   `@NotificationUtil.Importance`
    *   `@PlaybackException.FieldNumber`
    *   `@PlayerNotificationManager.Priority`
    *   `@PlayerNotificationManager.Visibility`
    *   `@PlayerView.ShowBuffering`
    *   `@Renderer.State`
    *   `@RendererCapabilities.AdaptiveSupport`
    *   `@RendererCapabilities.Capabilities`
    *   `@RendererCapabilities.DecoderSupport`
    *   `@RendererCapabilities.FormatSupport`
    *   `@RendererCapabilities.HardwareAccelerationSupport`
    *   `@RendererCapabilities.TunnelingSupport`
    *   `@SampleStream.ReadDataResult`
    *   `@SampleStream.ReadFlags`
    *   `@StyledPlayerView.ShowBuffering`
    *   `@SubtitleView.ViewType`
    *   `@TextAnnotation.Position`
    *   `@TextEmphasisSpan.MarkFill`
    *   `@TextEmphasisSpan.MarkShape`
    *   `@Track.Transformation`
    *   `@TrackOutput.SampleDataPart`
    *   `@Transformer.ProgressState`
    *   `@TsExtractor.Mode`
    *   `@TsPayloadReader.Flags`
    *   `@WebvttCssStyle.FontSizeUnit`

### 1.0.0-alpha01

AndroidX Media is the new home for media support libraries, including ExoPlayer.
The first alpha contains early, functional implementations of libraries for
implementing media use cases, including:

*   ExoPlayer, an application-level media player for Android that is easy to
    customize and extend.
*   Media session functionality, for exposing and controlling playbacks. This
    new session module uses the same `Player` interface as ExoPlayer.
*   UI components for building media playback user interfaces.
*   Modules wrapping functionality in other libraries for use with ExoPlayer,
    for example, ad insertion via the IMA SDK.

ExoPlayer was previously hosted in a separate
[ExoPlayer GitHub project](https://github.com/google/ExoPlayer). In AndroidX
Media its package name is `androidx.media3.exoplayer`. We plan to continue to
maintain and release the ExoPlayer GitHub project for a while to give apps time
to migrate. AndroidX Media has replacements for all the ExoPlayer modules,
except for the legacy media2 and mediasession extensions, which are together
replaced by the new `media3-session` module. This provides direct integration
between players and media sessions without needing to use an adapter/connector
class.
