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
package androidx.media3.exoplayer.drm;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;
import static com.google.common.util.concurrent.Futures.immediateCancelledFuture;
import static com.google.common.util.concurrent.Futures.immediateFailedFuture;
import static com.google.common.util.concurrent.MoreExecutors.directExecutor;
import static java.lang.Math.min;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

import android.media.NotProvisionedException;
import android.media.ResourceBusyException;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Pair;
import androidx.media3.common.C;
import androidx.media3.common.DrmInitData.SchemeData;
import androidx.media3.common.util.CopyOnWriteMultiset;
import androidx.media3.common.util.Log;
import androidx.media3.common.util.Util;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.exoplayer.analytics.PlayerId;
import androidx.media3.exoplayer.drm.ExoMediaDrm.KeyRequest;
import androidx.media3.exoplayer.drm.ExoMediaDrm.ProvisionRequest;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningScheduledExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.checkerframework.checker.nullness.qual.EnsuresNonNullIf;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.checkerframework.checker.nullness.qual.RequiresNonNull;
import org.jspecify.annotations.Nullable;

/** A {@link DrmSession} that supports playbacks using {@link ExoMediaDrm}. */
/* package */ class DefaultDrmSession implements DrmSession {

  /** Thrown when an unexpected exception or error is thrown during provisioning or key requests. */
  public static final class UnexpectedDrmSessionException extends IOException {

    public UnexpectedDrmSessionException(@Nullable Throwable cause) {
      super(cause);
    }
  }

  /** Manages provisioning requests. */
  public interface ProvisioningManager {

    /**
     * Called when a session requires provisioning. The manager <em>may</em> call {@link
     * #provision()} to have this session perform the provisioning operation. The manager
     * <em>will</em> call {@link DefaultDrmSession#onProvisionCompleted()} when provisioning has
     * completed, or {@link DefaultDrmSession#onProvisionError} if provisioning fails.
     *
     * @param session The session.
     */
    void provisionRequired(DefaultDrmSession session);

    /**
     * Called by a session when it fails to perform a provisioning operation.
     *
     * @param error The error that occurred.
     * @param thrownByExoMediaDrm Whether the error originated in an {@link ExoMediaDrm} operation.
     *     False when the error originated in the provisioning request.
     */
    void onProvisionError(Throwable error, boolean thrownByExoMediaDrm);

    /** Called by a session when it successfully completes a provisioning operation. */
    void onProvisionCompleted();
  }

  /** Handles resource shortages when opening a session fails. */
  public interface ResourceShortageHandler {

    /**
     * Attempts to reclaim DRM session resources so {@code session} can retry opening.
     *
     * @param session The session that failed to open due to resource shortage.
     * @return Whether opening {@code session} should be retried.
     */
    boolean tryReclaimResources(DefaultDrmSession session);
  }

  /** Callback to be notified when the reference count of this session changes. */
  public interface ReferenceCountListener {

    /**
     * Called when the internal reference count of this session is incremented.
     *
     * @param session This session.
     * @param newReferenceCount The reference count after being incremented.
     */
    void onReferenceCountIncremented(DefaultDrmSession session, int newReferenceCount);

    /**
     * Called when the internal reference count of this session is decremented.
     *
     * <p>{@code newReferenceCount == 0} indicates this session is in {@link #STATE_RELEASED}.
     *
     * @param session This session.
     * @param newReferenceCount The reference count after being decremented.
     */
    void onReferenceCountDecremented(DefaultDrmSession session, int newReferenceCount);
  }

  private static final String TAG = "DefaultDrmSession";

  private static final int MAX_LICENSE_DURATION_TO_RENEW_SECONDS = 60;

  /** The DRM scheme datas, or null if this session uses offline keys. */
  public final @Nullable List<SchemeData> schemeDatas;

  private final ExoMediaDrm mediaDrm;
  private final ProvisioningManager provisioningManager;
  private final ResourceShortageHandler resourceShortageHandler;
  private final ReferenceCountListener referenceCountListener;
  private final @DefaultDrmSessionManager.Mode int mode;
  private final boolean playClearSamplesWithoutKeys;
  private final boolean isPlaceholderSession;
  private final HashMap<String, String> keyRequestParameters;
  private final CopyOnWriteMultiset<DrmSessionEventListener.EventDispatcher> eventDispatchers;
  private final LoadErrorHandlingPolicy loadErrorHandlingPolicy;
  private final PlayerId playerId;

  private final MediaDrmCallback callback;
  private final UUID uuid;
  private final Looper playbackLooper;
  private final Handler responseHandler;
  private final ListeningScheduledExecutorService requestExecutorService;

  private @DrmSession.State int state;
  private int referenceCount;
  private @Nullable CryptoConfig cryptoConfig;
  private @Nullable DrmSessionException lastException;
  private byte @Nullable [] sessionId;
  private byte @MonotonicNonNull [] offlineLicenseKeySetId;
  private @Nullable ListenableFuture<ResponseAndLoadInfos> currentKeyRequestFuture;
  private @Nullable ListenableFuture<ResponseAndLoadInfos> currentProvisionRequestFuture;

  /**
   * Instantiates a new DRM session.
   *
   * @param uuid The UUID of the drm scheme.
   * @param mediaDrm The media DRM.
   * @param provisioningManager The manager for provisioning.
   * @param resourceShortageHandler The handler for resource shortages during session opening.
   * @param referenceCountListener The {@link ReferenceCountListener}.
   * @param schemeDatas DRM scheme datas for this session, or null if an {@code
   *     offlineLicenseKeySetId} is provided or if {@code isPlaceholderSession} is true.
   * @param mode The DRM mode. Ignored if {@code isPlaceholderSession} is true.
   * @param playClearSamplesWithoutKeys Whether clear samples may be played prior to keys loading.
   * @param isPlaceholderSession Whether this session is not expected to acquire any keys.
   * @param offlineLicenseKeySetId The offline license key set identifier, or null when not using
   *     offline keys.
   * @param keyRequestParameters Key request parameters.
   * @param callback The media DRM callback.
   * @param playbackLooper The playback looper.
   * @param loadErrorHandlingPolicy The {@link LoadErrorHandlingPolicy} for key and provisioning
   *     requests.
   * @param playerId The {@link PlayerId}.
   */
  public DefaultDrmSession(
      UUID uuid,
      ExoMediaDrm mediaDrm,
      ProvisioningManager provisioningManager,
      ResourceShortageHandler resourceShortageHandler,
      ReferenceCountListener referenceCountListener,
      @Nullable List<SchemeData> schemeDatas,
      @DefaultDrmSessionManager.Mode int mode,
      boolean playClearSamplesWithoutKeys,
      boolean isPlaceholderSession,
      byte @Nullable [] offlineLicenseKeySetId,
      HashMap<String, String> keyRequestParameters,
      MediaDrmCallback callback,
      Looper playbackLooper,
      LoadErrorHandlingPolicy loadErrorHandlingPolicy,
      PlayerId playerId) {
    if (mode == DefaultDrmSessionManager.MODE_QUERY
        || mode == DefaultDrmSessionManager.MODE_RELEASE) {
      checkNotNull(offlineLicenseKeySetId);
    }
    this.uuid = uuid;
    this.provisioningManager = provisioningManager;
    this.resourceShortageHandler = resourceShortageHandler;
    this.referenceCountListener = referenceCountListener;
    this.mediaDrm = mediaDrm;
    this.mode = mode;
    this.playClearSamplesWithoutKeys = playClearSamplesWithoutKeys;
    this.isPlaceholderSession = isPlaceholderSession;
    if (offlineLicenseKeySetId != null) {
      this.offlineLicenseKeySetId = offlineLicenseKeySetId;
      this.schemeDatas = null;
    } else {
      this.schemeDatas = Collections.unmodifiableList(checkNotNull(schemeDatas));
    }
    this.keyRequestParameters = keyRequestParameters;
    this.callback = callback;
    this.eventDispatchers = new CopyOnWriteMultiset<>();
    this.loadErrorHandlingPolicy = loadErrorHandlingPolicy;
    this.playerId = playerId;
    state = STATE_OPENING;
    this.playbackLooper = playbackLooper;
    responseHandler = new Handler(playbackLooper);
    requestExecutorService =
        MoreExecutors.listeningDecorator(
            Util.newSingleThreadScheduledExecutor("ExoPlayer:DrmRequestHandler"));
  }

  public boolean hasSessionId(byte[] sessionId) {
    verifyPlaybackThread();
    return Arrays.equals(this.sessionId, sessionId);
  }

  /* package */ void onMediaDrmEvent(int what) {
    switch (what) {
      case ExoMediaDrm.EVENT_KEY_REQUIRED:
        onKeysRequired();
        break;
      default:
        break;
    }
  }

  // Provisioning implementation.

  /* package */ void provision() {
    if (currentProvisionRequestFuture != null) {
      currentProvisionRequestFuture.cancel(/* mayInterruptIfRunning= */ false);
      currentProvisionRequestFuture = null;
    }
    ProvisionRequest provisionRequest = mediaDrm.getProvisionRequest();
    ListenableFuture<ResponseAndLoadInfos> future =
        executeRequest(
            /* allowRetry= */ true, () -> callback.executeProvisionRequest(uuid, provisionRequest));
    currentProvisionRequestFuture = future;
    Futures.addCallback(
        future,
        new FutureCallback<ResponseAndLoadInfos>() {
          @Override
          @SuppressWarnings("ReferenceEquality") // Intentional check for future identity.
          public void onSuccess(ResponseAndLoadInfos result) {
            if (future != currentProvisionRequestFuture) {
              // This event is stale.
              return;
            }
            currentProvisionRequestFuture = null;
            onProvisionResponse(result.response);
          }

          @Override
          @SuppressWarnings("ReferenceEquality") // Intentional check for future identity.
          public void onFailure(Throwable error) {
            if (future != currentProvisionRequestFuture || (state != STATE_OPENING && !isOpen())) {
              // This event is stale.
              return;
            }
            currentProvisionRequestFuture = null;
            provisioningManager.onProvisionError(error, /* thrownByExoMediaDrm= */ false);
          }
        },
        responseHandler::post);
  }

  /* package */ void onProvisionCompleted() {
    if (isOpen()) {
      doLicense(/* allowRetry= */ true);
    } else if (state == STATE_OPENING && openInternal()) {
      doLicense(/* allowRetry= */ true);
    }
  }

  /* package */ void onProvisionError(Throwable error, boolean thrownByExoMediaDrm) {
    onError(
        error,
        thrownByExoMediaDrm
            ? DrmUtil.ERROR_SOURCE_EXO_MEDIA_DRM
            : DrmUtil.ERROR_SOURCE_PROVISIONING);
  }

  // DrmSession implementation.

  @Override
  public final @DrmSession.State int getState() {
    verifyPlaybackThread();
    return state;
  }

  @Override
  public boolean playClearSamplesWithoutKeys() {
    verifyPlaybackThread();
    return playClearSamplesWithoutKeys;
  }

  @Override
  public final @Nullable DrmSessionException getError() {
    verifyPlaybackThread();
    return state == STATE_ERROR ? lastException : null;
  }

  @Override
  public final UUID getSchemeUuid() {
    verifyPlaybackThread();
    return uuid;
  }

  @Override
  public final @Nullable CryptoConfig getCryptoConfig() {
    verifyPlaybackThread();
    return cryptoConfig;
  }

  @Override
  public @Nullable Map<String, String> queryKeyStatus() {
    verifyPlaybackThread();
    return sessionId == null ? null : mediaDrm.queryKeyStatus(sessionId);
  }

  @Override
  public byte @Nullable [] getOfflineLicenseKeySetId() {
    verifyPlaybackThread();
    return offlineLicenseKeySetId;
  }

  @Override
  public boolean requiresSecureDecoder(String mimeType) {
    verifyPlaybackThread();
    return mediaDrm.requiresSecureDecoder(checkNotNull(sessionId), mimeType);
  }

  @Override
  public void acquire(DrmSessionEventListener.@Nullable EventDispatcher eventDispatcher) {
    verifyPlaybackThread();
    if (referenceCount < 0) {
      Log.e(TAG, "Session reference count less than zero: " + referenceCount);
      referenceCount = 0;
    }
    if (eventDispatcher != null) {
      eventDispatchers.add(eventDispatcher);
    }
    if (++referenceCount == 1) {
      checkState(state == STATE_OPENING);
      if (openInternal()) {
        doLicense(true);
      }
    } else if (eventDispatcher != null
        && isOpen()
        && eventDispatchers.count(eventDispatcher) == 1) {
      // If the session is already open and this is the first instance of eventDispatcher we've
      // seen, then send the acquire event only to the provided dispatcher.
      eventDispatcher.drmSessionAcquired(state);
    }
    referenceCountListener.onReferenceCountIncremented(this, referenceCount);
  }

  @Override
  public void release(DrmSessionEventListener.@Nullable EventDispatcher eventDispatcher) {
    verifyPlaybackThread();
    if (referenceCount <= 0) {
      Log.e(TAG, "release() called on a session that's already fully released.");
      return;
    }
    if (--referenceCount == 0) {
      // Assigning null to various non-null variables for clean-up.
      state = STATE_RELEASED;
      if (currentKeyRequestFuture != null) {
        currentKeyRequestFuture.cancel(/* mayInterruptIfRunning= */ false);
        currentKeyRequestFuture = null;
      }
      if (currentProvisionRequestFuture != null) {
        currentProvisionRequestFuture.cancel(/* mayInterruptIfRunning= */ false);
        currentProvisionRequestFuture = null;
      }
      responseHandler.removeCallbacksAndMessages(null);
      requestExecutorService.shutdown();
      cryptoConfig = null;
      lastException = null;
      if (sessionId != null) {
        mediaDrm.closeSession(sessionId);
        sessionId = null;
      }
    }
    if (eventDispatcher != null) {
      eventDispatchers.remove(eventDispatcher);
      if (eventDispatchers.count(eventDispatcher) == 0) {
        // Release events are only sent to the last-attached instance of each EventDispatcher.
        eventDispatcher.drmSessionReleased();
      }
    }
    referenceCountListener.onReferenceCountDecremented(this, referenceCount);
  }

  // Internal methods.

  /**
   * Tries to open a session, performing provisioning or reclaiming resources if necessary.
   *
   * @return Whether the session is now open.
   */
  @EnsuresNonNullIf(result = true, expression = "sessionId")
  private boolean openInternal() {
    checkState(state == STATE_OPENING);
    try {
      sessionId = mediaDrm.openSession();
      mediaDrm.setPlayerIdForSession(sessionId, playerId);
      cryptoConfig = mediaDrm.createCryptoConfig(sessionId);
      state = STATE_OPENED;
      // Capture state into a local so a consistent value is seen by the lambda.
      int localState = state;
      dispatchEvent(eventDispatcher -> eventDispatcher.drmSessionAcquired(localState));
      checkNotNull(sessionId);
      return true;
    } catch (NotProvisionedException e) {
      provisioningManager.provisionRequired(this);
    } catch (Exception | NoSuchMethodError e) {
      // Work around b/291440132.
      if (DrmUtil.isFailureToConstructNotProvisionedException(e)) {
        provisioningManager.provisionRequired(this);
      } else {
        if (sessionId == null
            && (e instanceof ResourceBusyException
                || DrmUtil.isFailureToConstructResourceBusyException(e))
            && resourceShortageHandler.tryReclaimResources(this)) {
          // A listener on a released preacquired session may have released this session.
          return state == STATE_OPENING && openInternal();
        }
        onError(e, DrmUtil.ERROR_SOURCE_EXO_MEDIA_DRM);
      }
    }

    return false;
  }

  private void onProvisionResponse(MediaDrmCallback.Response response) {
    if (state != STATE_OPENING && !isOpen()) {
      // This event is stale.
      return;
    }

    try {
      mediaDrm.provideProvisionResponse(response.data);
    } catch (Exception e) {
      provisioningManager.onProvisionError(e, /* thrownByExoMediaDrm= */ true);
      return;
    }

    provisioningManager.onProvisionCompleted();
  }

  @RequiresNonNull("sessionId")
  private void doLicense(boolean allowRetry) {
    if (isPlaceholderSession) {
      return;
    }
    byte[] sessionId = Util.castNonNull(this.sessionId);
    switch (mode) {
      case DefaultDrmSessionManager.MODE_PLAYBACK:
      case DefaultDrmSessionManager.MODE_QUERY:
        if (offlineLicenseKeySetId == null) {
          requestKeys(sessionId, ExoMediaDrm.KEY_TYPE_STREAMING, allowRetry);
        } else if (state == STATE_OPENED_WITH_KEYS || restoreKeys()) {
          long licenseDurationRemainingSec = getLicenseDurationRemainingSec();
          if (mode == DefaultDrmSessionManager.MODE_PLAYBACK
              && licenseDurationRemainingSec <= MAX_LICENSE_DURATION_TO_RENEW_SECONDS) {
            Log.d(
                TAG,
                "Offline license has expired or will expire soon. "
                    + "Remaining seconds: "
                    + licenseDurationRemainingSec);
            requestKeys(sessionId, ExoMediaDrm.KEY_TYPE_OFFLINE, allowRetry);
          } else if (licenseDurationRemainingSec <= 0) {
            onError(new KeysExpiredException(), DrmUtil.ERROR_SOURCE_LICENSE_ACQUISITION);
          } else {
            state = STATE_OPENED_WITH_KEYS;
            dispatchEvent(DrmSessionEventListener.EventDispatcher::drmKeysRestored);
          }
        }
        break;
      case DefaultDrmSessionManager.MODE_DOWNLOAD:
        if (offlineLicenseKeySetId == null || restoreKeys()) {
          requestKeys(sessionId, ExoMediaDrm.KEY_TYPE_OFFLINE, allowRetry);
        }
        break;
      case DefaultDrmSessionManager.MODE_RELEASE:
        checkNotNull(offlineLicenseKeySetId);
        checkNotNull(this.sessionId);
        requestKeys(offlineLicenseKeySetId, ExoMediaDrm.KEY_TYPE_RELEASE, allowRetry);
        break;
      default:
        break;
    }
  }

  @RequiresNonNull({"sessionId", "offlineLicenseKeySetId"})
  private boolean restoreKeys() {
    try {
      mediaDrm.restoreKeys(sessionId, offlineLicenseKeySetId);
      return true;
    } catch (Exception | NoSuchMethodError e) {
      onError(e, DrmUtil.ERROR_SOURCE_EXO_MEDIA_DRM);
    }
    return false;
  }

  private long getLicenseDurationRemainingSec() {
    if (!C.WIDEVINE_UUID.equals(uuid)) {
      return Long.MAX_VALUE;
    }
    Pair<Long, Long> pair = checkNotNull(WidevineUtil.getLicenseDurationRemainingSec(this));
    return min(pair.first, pair.second);
  }

  private void requestKeys(byte[] scope, int type, boolean allowRetry) {
    if (currentKeyRequestFuture != null) {
      currentKeyRequestFuture.cancel(/* mayInterruptIfRunning= */ false);
      currentKeyRequestFuture = null;
    }
    try {
      KeyRequest keyRequest =
          mediaDrm.getKeyRequest(scope, schemeDatas, type, keyRequestParameters);
      ListenableFuture<ResponseAndLoadInfos> future =
          executeRequest(allowRetry, () -> callback.executeKeyRequest(uuid, keyRequest));
      currentKeyRequestFuture = future;
      Futures.addCallback(
          future,
          new FutureCallback<ResponseAndLoadInfos>() {
            @Override
            @SuppressWarnings("ReferenceEquality") // Intentional check for future identity.
            public void onSuccess(ResponseAndLoadInfos result) {
              if (future != currentKeyRequestFuture) {
                // This event is stale.
                return;
              }
              currentKeyRequestFuture = null;
              onKeyResponse(result);
            }

            @Override
            @SuppressWarnings("ReferenceEquality") // Intentional check for future identity.
            public void onFailure(Throwable error) {
              if (future != currentKeyRequestFuture || !isOpen()) {
                // This event is stale.
                return;
              }
              currentKeyRequestFuture = null;
              onKeysError(error, /* thrownByExoMediaDrm= */ false);
            }
          },
          responseHandler::post);
    } catch (Exception | NoSuchMethodError e) {
      onKeysError(e, /* thrownByExoMediaDrm= */ true);
    }
  }

  private void onKeyResponse(ResponseAndLoadInfos result) {
    if (!isOpen()) {
      // This event is stale.
      return;
    }

    try {
      byte[] responseData = result.response.data;

      if (mode == DefaultDrmSessionManager.MODE_RELEASE) {
        mediaDrm.provideKeyResponse(Util.castNonNull(offlineLicenseKeySetId), responseData);
        // TODO: http://github.com/androidx/media/issues/1001 - Plumb the KeyLoadInfo up into
        //  drmKeysRemoved.
        dispatchEvent(DrmSessionEventListener.EventDispatcher::drmKeysRemoved);
      } else {
        byte[] keySetId = mediaDrm.provideKeyResponse(sessionId, responseData);
        if ((mode == DefaultDrmSessionManager.MODE_DOWNLOAD
                || (mode == DefaultDrmSessionManager.MODE_PLAYBACK
                    && offlineLicenseKeySetId != null))
            && keySetId != null
            && keySetId.length != 0) {
          offlineLicenseKeySetId = keySetId;
        }
        state = STATE_OPENED_WITH_KEYS;
        KeyRequestInfo.Builder keyRequestInfoBuilder = new KeyRequestInfo.Builder();
        if (schemeDatas != null) {
          keyRequestInfoBuilder.setSchemeDatas(schemeDatas);
        }
        for (LoadEventInfo loadInfo : result.loadInfos) {
          keyRequestInfoBuilder.addLoadInfo(loadInfo);
        }
        KeyRequestInfo keyRequestInfo = keyRequestInfoBuilder.build();
        dispatchEvent(eventDispatcher -> eventDispatcher.drmKeysLoaded(keyRequestInfo));
      }
    } catch (Exception | NoSuchMethodError e) {
      onKeysError(e, /* thrownByExoMediaDrm= */ true);
    }
  }

  private void onKeysRequired() {
    if (mode == DefaultDrmSessionManager.MODE_PLAYBACK && state == STATE_OPENED_WITH_KEYS) {
      Util.castNonNull(sessionId);
      doLicense(/* allowRetry= */ false);
    }
  }

  /**
   * @param e Must be an instance of either {@link Exception} or {@link Error}.
   */
  private void onKeysError(Throwable e, boolean thrownByExoMediaDrm) {
    if (e instanceof NotProvisionedException
        || DrmUtil.isFailureToConstructNotProvisionedException(e)) {
      provisioningManager.provisionRequired(this);
    } else {
      onError(
          e,
          thrownByExoMediaDrm
              ? DrmUtil.ERROR_SOURCE_EXO_MEDIA_DRM
              : DrmUtil.ERROR_SOURCE_LICENSE_ACQUISITION);
    }
  }

  /**
   * @param e Must be an instance of either {@link Exception} or {@link Error}.
   */
  private void onError(Throwable e, @DrmUtil.ErrorSource int errorSource) {
    lastException =
        new DrmSessionException(e, DrmUtil.getErrorCodeForMediaDrmException(e, errorSource));
    Log.e(TAG, "DRM session error", e);
    if (e instanceof Exception) {
      dispatchEvent(eventDispatcher -> eventDispatcher.drmSessionManagerError((Exception) e));
    } else if (e instanceof Error) {
      // Re-throw all Error types except a NoSuchMethodError caused by b/291440132.
      if (!DrmUtil.isFailureToConstructResourceBusyException(e)
          && !DrmUtil.isFailureToConstructNotProvisionedException(e)) {
        throw (Error) e;
      }
    } else {
      throw new IllegalStateException("Unexpected Throwable subclass", e);
    }
    if (state != STATE_OPENED_WITH_KEYS) {
      state = STATE_ERROR;
    }
  }

  @EnsuresNonNullIf(result = true, expression = "sessionId")
  @SuppressWarnings("nullness:contracts.conditional.postcondition")
  private boolean isOpen() {
    return state == STATE_OPENED || state == STATE_OPENED_WITH_KEYS;
  }

  private void dispatchEvent(Consumer<DrmSessionEventListener.EventDispatcher> event) {
    for (DrmSessionEventListener.EventDispatcher eventDispatcher : eventDispatchers.elementSet()) {
      event.accept(eventDispatcher);
    }
  }

  private void verifyPlaybackThread() {
    if (Thread.currentThread() != playbackLooper.getThread()) {
      Log.w(
          TAG,
          "DefaultDrmSession accessed on the wrong thread.\nCurrent thread: "
              + Thread.currentThread().getName()
              + "\nExpected thread: "
              + playbackLooper.getThread().getName(),
          new IllegalStateException());
    }
  }

  private ListenableFuture<ResponseAndLoadInfos> executeRequest(
      boolean allowRetry, Callable<MediaDrmCallback.Response> request) {
    long taskId = LoadEventInfo.getNewId();
    long startTimeMs = SystemClock.elapsedRealtime();
    ListenableFuture<ResponseAndLoadInfos> future =
        scheduleRequestWithRetry(
            /* delayMs= */ 0,
            taskId,
            allowRetry,
            startTimeMs,
            /* errorCount= */ 0,
            /* loadInfos= */ ImmutableList.builder(),
            request);
    future.addListener(
        () -> loadErrorHandlingPolicy.onLoadTaskConcluded(taskId),
        // Every completion/cancellation path of future (including catchingAsync) runs on
        // playbackLooper; directExecutor() keeps onLoadTaskConcluded on playbackLooper and runs
        // it synchronously on cancel before release() clears responseHandler messages.
        directExecutor());
    return future;
  }

  private ListenableFuture<ResponseAndLoadInfos> scheduleRequestWithRetry(
      long delayMs,
      long taskId,
      boolean allowRetry,
      long startTimeMs,
      int errorCount,
      ImmutableList.Builder<LoadEventInfo> loadInfos,
      Callable<MediaDrmCallback.Response> request) {
    ListenableFuture<ResponseAndLoadInfos> attempt;
    try {
      attempt =
          requestExecutorService.schedule(
              () -> {
                MediaDrmCallback.Response response = request.call();
                if (response.loadEventInfo != null) {
                  loadInfos.add(
                      response
                          .loadEventInfo
                          .buildUpon()
                          .setLoadTaskId(taskId)
                          .setLoadDurationMs(SystemClock.elapsedRealtime() - startTimeMs)
                          .build());
                }
                return new ResponseAndLoadInfos(response, loadInfos.build());
              },
              delayMs,
              MILLISECONDS);
    } catch (RejectedExecutionException e) {
      return immediateCancelledFuture();
    }
    return Futures.catchingAsync(
        attempt,
        Throwable.class,
        throwable -> {
          if (!(throwable instanceof MediaDrmCallbackException)) {
            Log.w(
                TAG,
                "Key/provisioning request produced an unexpected exception. Not retrying.",
                throwable);
            return immediateFailedFuture(throwable);
          }
          long retryDelayMs =
              allowRetry
                  ? getRetryDelayMs(
                      taskId,
                      startTimeMs,
                      errorCount + 1,
                      loadInfos::add,
                      (MediaDrmCallbackException) throwable)
                  : C.TIME_UNSET;
          if (retryDelayMs == C.TIME_UNSET) {
            return immediateFailedFuture(throwable);
          }
          return scheduleRequestWithRetry(
              retryDelayMs,
              taskId,
              /* allowRetry= */ true,
              startTimeMs,
              errorCount + 1,
              loadInfos,
              request);
        },
        responseHandler::post);
  }

  private long getRetryDelayMs(
      long taskId,
      long startTimeMs,
      int errorCount,
      Consumer<LoadEventInfo> retryLoadInfoConsumer,
      MediaDrmCallbackException exception) {
    if (errorCount > loadErrorHandlingPolicy.getMinimumLoadableRetryCount(C.DATA_TYPE_DRM)) {
      return C.TIME_UNSET;
    }
    LoadEventInfo loadEventInfo =
        new LoadEventInfo.Builder(taskId, exception.dataSpec, SystemClock.elapsedRealtime())
            .setUri(exception.uriAfterRedirects)
            .setResponseHeaders(exception.responseHeaders)
            .setLoadDurationMs(SystemClock.elapsedRealtime() - startTimeMs)
            .setBytesLoaded(exception.bytesLoaded)
            .build();
    MediaLoadData mediaLoadData = new MediaLoadData(C.DATA_TYPE_DRM);
    IOException loadErrorCause =
        exception.getCause() instanceof IOException
            ? (IOException) exception.getCause()
            : new UnexpectedDrmSessionException(exception.getCause());
    long retryDelayMs =
        loadErrorHandlingPolicy.getRetryDelayMsFor(
            new LoadErrorInfo(loadEventInfo, mediaLoadData, loadErrorCause, errorCount));
    if (retryDelayMs == C.TIME_UNSET) {
      // The error is fatal.
      return C.TIME_UNSET;
    }
    retryLoadInfoConsumer.accept(loadEventInfo);
    return retryDelayMs;
  }

  // Internal classes.

  private static final class ResponseAndLoadInfos {

    final MediaDrmCallback.Response response;
    final ImmutableList<LoadEventInfo> loadInfos;

    ResponseAndLoadInfos(
        MediaDrmCallback.Response response, ImmutableList<LoadEventInfo> loadInfos) {
      this.response = response;
      this.loadInfos = loadInfos;
    }
  }
}
